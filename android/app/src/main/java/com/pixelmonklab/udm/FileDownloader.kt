package com.pixelmonklab.udm

import android.webkit.URLUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class LinkExpired(msg: String) : IOException(msg)
/** The server says "too many connections / busy" (429, 503): wait and use fewer connections. */
class Busy(val waitMs: Long) : IOException("server busy")
class Stopped : IOException("stopped")

/**
 * UDM's own file downloader for any file (zip, pdf, apk, music, video files...), like desktop UDM:
 * splits the file into parts, downloads them over several connections at once, and continues
 * from where it stopped after a pause, a lost connection or a phone restart.
 */
class FileDownloader(
    private val job: Job,
    private val dir: File,
    private val onProgress: (done: Long, total: Long, bytesPerSec: Long) -> Unit,
) {
    @Volatile private var stopped = false
    fun stop() { stopped = true; synchronized(lock) { lock.notifyAll() } }

    // How many connections may be open at once. Lowered automatically when the server says it's too many.
    private val lock = Object()
    private var active = 0
    @Volatile private var maxConn = 8
    /** connections that are receiving data right now */
    private val streaming = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastBusy = 0L

    private fun acquire() = synchronized(lock) {
        while (active >= maxConn && !stopped) lock.wait(500)
        active++
    }

    private fun release() = synchronized(lock) { active--; lock.notifyAll() }

    private fun busyWait(c: HttpURLConnection, tries: Int): Long =
        c.getHeaderField("Retry-After")?.trim()?.toLongOrNull()?.let { it * 1000 }?.coerceIn(1000, 60_000)
            ?: (2000L * tries).coerceAtMost(30_000)

    private class Part(val start: Long, val end: Long, var done: Long)

    private val stateFile = File(dir, "state.json")

    private fun open(url: String, from: Long?, to: Long? = null): HttpURLConnection {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 20_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", job.userAgent ?: DEFAULT_UA)
        job.referer?.let { c.setRequestProperty("Referer", it) }
        job.cookie?.takeIf { it.isNotBlank() }?.let { c.setRequestProperty("Cookie", it) }
        c.setRequestProperty("Accept-Encoding", "identity")
        if (from != null) c.setRequestProperty("Range", "bytes=$from-${to ?: ""}")
        return c
    }

    fun run(): File {
        dir.mkdirs()
        var state = runCatching { JSONObject(stateFile.readText()) }.getOrNull()
        var probe = open(job.url, 0)
        var code = -1
        for (attempt in 1..8) {
            try {
                code = probe.responseCode
                if ((code == 429 || code == 503) && attempt < 8) {
                    val w = busyWait(probe, attempt); probe.disconnect()
                    if (stopped) throw Stopped()
                    Thread.sleep(w); probe = open(job.url, 0); continue
                }
                break
            } catch (e: IOException) {
                probe.disconnect()
                if (e is Stopped || stopped || attempt >= 4) throw e
                Thread.sleep(1500L * attempt)
                probe = open(job.url, 0)
            }
        }
        if (code == 403 || code == 410 || code == 401) {
            probe.disconnect()
            throw LinkExpired("HTTP Error $code: the download address expired or was refused")
        }
        if (code == 404) { probe.disconnect(); throw IOException("HTTP Error 404: Not Found") }
        if (code !in 200..299) { probe.disconnect(); throw IOException("HTTP Error $code") }
        val ranges = code == 206
        val total = if (ranges) {
            probe.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: -1L
        } else probe.contentLengthLong
        val name = state?.optString("name")?.ifEmpty { null } ?: fileName(probe)
        probe.disconnect()

        // A different file size than before means the file changed on the server: start over.
        if (state != null && (state.optLong("total") != total || !ranges)) state = null
        val parts = mutableListOf<Part>()
        if (state != null) {
            val arr = state.getJSONArray("parts")
            for (i in 0 until arr.length()) arr.getJSONArray(i).let { parts += Part(it.getLong(0), it.getLong(1), it.getLong(2)) }
        } else {
            File(dir, "$name.part").delete()
            if (ranges && total > 0) {
                val n = when {
                    total < 2L shl 20 -> 1
                    total < 16L shl 20 -> 4
                    else -> 8
                }
                val size = total / n
                for (i in 0 until n) parts += Part(i * size, if (i == n - 1) total - 1 else (i + 1) * size - 1, 0)
            } else {
                parts += Part(0, -1, 0)  // one stream, size unknown or server can't resume
            }
        }
        val out = File(dir, "$name.part")
        val raf = RandomAccessFile(out, "rw")
        if (total > 0 && raf.length() != total) raf.setLength(total)
        raf.close()

        val doneAll = AtomicLong(parts.sumOf { it.done })
        val errors = mutableListOf<Throwable>()
        fun save() = synchronized(parts) {
            val arr = JSONArray()
            parts.forEach { arr.put(JSONArray().put(it.start).put(it.end).put(it.done)) }
            val t = File(dir, "state.json.tmp")
            t.writeText(JSONObject().put("name", name).put("total", total).put("parts", arr).toString())
            t.renameTo(stateFile)
        }
        save()

        maxConn = parts.size
        val threads = parts.filter { it.end < 0 || it.start + it.done <= it.end }.map { p ->
            thread(name = "udm-part") {
                var attempt = 0
                var busyTries = 0
                while (!stopped) {
                    acquire()
                    try {
                        if (stopped) return@thread
                        val from = p.start + p.done
                        val c = open(job.url, if (ranges) from else null, if (ranges && p.end >= 0) p.end else null)
                        val rc = c.responseCode
                        if (rc == 429 || rc == 503) { val w = busyWait(c, busyTries + 1); c.disconnect(); throw Busy(w) }
                        if (rc == 403 || rc == 410 || rc == 401) throw LinkExpired("HTTP Error $rc: the download address expired")
                        if (rc !in 200..299) throw IOException("HTTP Error $rc")
                        if (ranges && rc != 206) throw IOException("The server stopped allowing resume")
                        streaming.incrementAndGet()
                        try { RandomAccessFile(out, "rw").use { f ->
                            f.seek(from)
                            c.inputStream.use { inp ->
                                val buf = ByteArray(64 * 1024)
                                while (!stopped) {
                                    val want = if (p.end >= 0) minOf(buf.size.toLong(), p.end - (p.start + p.done) + 1).toInt() else buf.size
                                    if (want <= 0) break
                                    val r = inp.read(buf, 0, want)
                                    if (r < 0) break
                                    f.write(buf, 0, r)
                                    p.done += r
                                    doneAll.addAndGet(r.toLong())
                                }
                            }
                        } } finally { streaming.decrementAndGet() }
                        c.disconnect()
                        if (stopped) return@thread
                        if (p.end < 0 || p.start + p.done > p.end) return@thread
                        throw IOException("Connection closed early")
                    } catch (e: Busy) {
                        busyTries++
                        lastBusy = System.currentTimeMillis()
                        if (busyTries > 40) { synchronized(errors) { errors += IOException("HTTP Error 429: the server is too busy") }; stopped = true; return@thread }
                        release(); Thread.sleep(e.waitMs)
                        // after the wait: keep as many connections as the server is actually serving (at least 1)
                        synchronized(lock) { maxConn = maxOf(1, minOf(maxConn, streaming.get())) }
                        android.util.Log.i("UDM", "server busy: now up to $maxConn connections")
                        acquire()
                    } catch (e: LinkExpired) {
                        synchronized(errors) { errors += e }; stopped = true; return@thread
                    } catch (e: IOException) {
                        if (stopped) return@thread
                        android.util.Log.w("UDM", "part ${p.start}: ${e.message}")
                        if (!ranges) { synchronized(errors) { errors += e }; stopped = true; return@thread }
                        attempt++
                        if (attempt > 6) { synchronized(errors) { errors += e }; stopped = true; return@thread }
                        Thread.sleep(1000L * attempt)
                    } finally {
                        release()
                    }
                }
            }
        }

        var lastBytes = doneAll.get(); var lastT = System.currentTimeMillis(); var speed = 0L
        while (threads.any { it.isAlive }) {
            Thread.sleep(500)
            val now = System.currentTimeMillis()
            // the server was busy earlier but has been fine for 10 s: try one more connection again
            if (lastBusy > 0 && now - lastBusy > 10_000 && maxConn < parts.size) synchronized(lock) {
                maxConn++; lastBusy = now; lock.notifyAll()
                android.util.Log.i("UDM", "server ok again: up to $maxConn connections")
            }
            if (now - lastT >= 1000) {
                val b = doneAll.get()
                speed = ((b - lastBytes) * 1000 / (now - lastT)).let { if (speed == 0L) it else (speed * 2 + it) / 3 }
                lastBytes = b; lastT = now
                save()
            }
            onProgress(doneAll.get(), total, speed)
        }
        save()
        errors.firstOrNull()?.let { throw it }
        if (stopped) throw Stopped()
        if (total > 0 && doneAll.get() < total) throw IOException("Download incomplete")

        var dest = File(dir, name)
        if (dest.exists()) dest.delete()
        out.renameTo(dest)
        stateFile.delete()
        return dest
    }

    private fun fileName(c: HttpURLConnection): String {
        val cd = c.getHeaderField("Content-Disposition")
        val star = cd?.let { Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;]+)""").find(it)?.groupValues?.get(1) }
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val raw = job.fileName ?: star ?: URLUtil.guessFileName(c.url.toString(), cd, c.contentType?.substringBefore(';'))
        return raw.replace(Regex("""[\\/:*?"<>|\u0000-\u001f]"""), "_").trim().ifEmpty { "download" }.take(150)
    }

    companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
    }
}
