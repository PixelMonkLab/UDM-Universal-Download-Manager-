package com.pixelmonklab.udm

import android.content.Context
import android.util.Log
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * The same local address desktop UDM uses (127.0.0.1:5757), so the UDM browser add-on
 * (in Firefox for Android) sends its downloads to the phone app. Only reachable from this phone.
 */
class LocalServer(private val ctx: Context) {
    companion object {
        const val PORT = 5757
        private const val TAG = "UDM"
    }

    @Volatile private var server: ServerSocket? = null
    val running get() = server?.isClosed == false

    fun start() {
        if (running) return
        val s = runCatching { ServerSocket(PORT, 16, InetAddress.getByName("127.0.0.1")) }
            .onFailure { Log.w(TAG, "port $PORT is busy", it) }.getOrNull() ?: return
        server = s
        thread(name = "udm-server", isDaemon = true) {
            while (!s.isClosed) {
                val c = runCatching { s.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { serve(c) }.onFailure { Log.w(TAG, "request failed", it) }; runCatching { c.close() } }
            }
        }
        Log.i(TAG, "local server on 127.0.0.1:$PORT")
    }

    fun stop() { runCatching { server?.close() }; server = null }

    private fun serve(sock: Socket) {
        sock.soTimeout = 15000
        val inp = BufferedInputStream(sock.getInputStream())
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = inp.read(); if (b < 0) return
            head.write(b)
            last4 = (last4 shl 8) or b
            if (last4 == 0x0D0A0D0A || head.size() > 64 * 1024) break
        }
        val lines = head.toString("ISO-8859-1").split("\r\n")
        val (method, rawPath) = lines[0].split(" ").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "/") }
        val headers = lines.drop(1).filter { ':' in it }.associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        val body = ByteArray(len.coerceAtMost(4 shl 20)).also { var o = 0; while (o < it.size) { val n = inp.read(it, o, it.size - o); if (n < 0) break; o += n } }
        val path = rawPath.substringBefore('?')
        val origin = headers["origin"].orEmpty()

        val (code, json) = when {
            method == "OPTIONS" -> 204 to JSONObject()
            // like desktop UDM: only the add-on (with its header) or a page with no origin may call in
            headers["x-videograb"] != "1" -> 403 to JSONObject().put("error", "Forbidden")
            origin.isNotEmpty() && !origin.startsWith("moz-extension://") && !origin.startsWith("chrome-extension://") ->
                403 to JSONObject().put("error", "Forbidden")
            else -> runCatching { route(method, path, if (len > 0) JSONObject(String(body)) else JSONObject()) }
                .getOrElse { 400 to JSONObject().put("error", Errors.friendly(it.message ?: "Error")) }
        }
        val out = json.toString().toByteArray()
        val status = mapOf(200 to "OK", 204 to "No Content", 400 to "Bad Request", 403 to "Forbidden", 404 to "Not Found")[code] ?: "OK"
        val resp = buildString {
            append("HTTP/1.1 $code $status\r\n")
            append("Content-Type: application/json\r\n")
            append("Content-Length: ${out.size}\r\n")
            if (origin.startsWith("moz-extension://") || origin.startsWith("chrome-extension://")) {
                append("Access-Control-Allow-Origin: $origin\r\n")
                append("Access-Control-Allow-Headers: Content-Type, X-VideoGrab\r\n")
                append("Access-Control-Allow-Methods: GET, POST, OPTIONS\r\n")
            }
            append("Connection: close\r\n\r\n")
        }
        sock.getOutputStream().apply { write(resp.toByteArray()); write(out); flush() }
    }

    private fun public(j: Job) = JSONObject().apply {
        put("id", j.id); put("url", j.url); put("title", j.title)
        put("status", when (j.status) {
            Status.QUEUED -> "queued"; Status.RUNNING -> "downloading"; Status.PAUSED -> "paused"
            Status.DONE -> "done"; Status.ERROR -> "error"
        })
        put("percent", (j.progress * 100).toDouble())
        put("speed", j.speed); put("eta", if (j.etaSec > 0) "${j.etaSec}s" else "")
        put("filename", j.fileName); put("error", j.error)
        put("kind", j.kind); put("ts", j.created / 1000.0); put("source", "phone")
    }

    private fun route(method: String, path: String, d: JSONObject): Pair<Int, JSONObject> {
        val id = path.substringAfterLast('/')
        return when {
            path == "/api/ping" -> 200 to JSONObject()
                .put("app", "UDM").put("platform", "android")
                .put("version", BuildConfig.VERSION_NAME).put("version_label", BuildConfig.VERSION_NAME.replace("-beta", " Beta"))
                .put("folder", "Download/UDM").put("engine", Engine.engineVersion(ctx)).put("ffmpeg", true)
                .put("youtube_js", false).put("packaged", true).put("addon_version", "")
            path == "/api/desktop" -> 404 to JSONObject().put("error", "Not the desktop app")
            path == "/api/extension-hello" -> 200 to JSONObject().put("ok", true)
            path == "/api/info" -> {
                val info = runBlocking { Engine.probe(ctx, d.getString("url"), d.optString("referer").ifEmpty { null }) }
                val heights = info.choices.mapNotNull { it.label.removeSuffix("p").toIntOrNull() }
                200 to JSONObject().put("platform", info.site ?: "").put("title", info.title).put("uploader", info.uploader ?: "")
                    .put("thumbnail", info.thumbnail ?: "").put("duration", info.durationSec)
                    .put("heights", JSONArray(heights)).put("items", 1).put("has_subtitles", false)
            }
            path == "/api/stream-info" -> {
                val url = d.getString("url")
                val info = runBlocking { Engine.probe(ctx, url, d.optString("referer").ifEmpty { null }) }
                val variants = JSONArray()
                info.choices.filter { it.audio == null && it.label.endsWith("p") }.forEach {
                    variants.put(JSONObject().put("height", it.label.removeSuffix("p").toInt()).put("width", 0)
                        .put("bandwidth", 0).put("url", url))
                }
                200 to JSONObject().put("variants", variants).put("duration", info.durationSec).put("live", false)
                    .put("kind", if (url.contains(".m3u8")) "HLS stream" else if (url.contains(".mpd")) "DASH stream" else "Video file")
                    .put("title", info.title)
            }
            path == "/api/download" && method == "POST" -> {
                val url = d.getString("url")
                val audio = d.optString("mode") == "audio"
                val q = d.optString("quality").removeSuffix("p").toIntOrNull()
                val fmt = when {
                    audio -> "ba/b"
                    q != null -> "bv*[height<=$q]+ba/b[height<=$q]"
                    else -> "bv*+ba/b"
                }
                val af = d.optString("audio_format").lowercase().takeIf { it in setOf("mp3", "m4a", "opus", "wav", "flac") } ?: "mp3"
                val job = Job(url = url, title = d.optString("title").ifEmpty { d.optString("filename").ifEmpty { url } },
                    thumbnail = d.optString("thumbnail").ifEmpty { null },
                    choiceLabel = if (audio) "Audio ${af.uppercase()}" else if (q != null) "${q}p" else "Best",
                    format = fmt, audio = if (audio) af else null,
                    referer = d.optString("referer").ifEmpty { null })
                ActivityLog.log("firefox hand-over", "type" to "video", "url" to url)
                DownloadService.enqueue(ctx, job)
                200 to JSONObject().put("job_id", job.id).put("folder", "Download/UDM")
            }
            path == "/api/fetch" && method == "POST" -> {
                val url = d.getString("url").trim()
                if (!url.startsWith("http")) return 400 to JSONObject().put("error", "Please enter a link that starts with http:// or https://")
                val h = d.optJSONObject("headers") ?: JSONObject()
                val name = d.optString("filename").ifEmpty { null }
                val job = Job(url = url, title = name ?: url.substringBefore('?').substringAfterLast('/').ifEmpty { url },
                    choiceLabel = "File", format = "", kind = "file", fileName = name,
                    referer = d.optString("referer").ifEmpty { null },
                    cookie = h.optString("Cookie").ifEmpty { null } ?: Cookies.header(url),
                    userAgent = h.optString("user_agent").ifEmpty { null })
                ActivityLog.log("firefox hand-over", "type" to "file", "url" to url)
                DownloadService.enqueue(ctx, job)
                200 to JSONObject().put("job_id", job.id).put("job_ids", JSONArray().put(job.id))
            }
            path.startsWith("/api/progress/") -> Jobs.get(id)?.let { 200 to public(it) } ?: (404 to JSONObject().put("error", "Unknown download"))
            path == "/api/jobs" -> 200 to JSONObject().put("jobs", JSONArray(Jobs.all.value.map { public(it) }))
                .put("stats", JSONObject().put("running", Jobs.all.value.count { it.active }))
            path.startsWith("/api/pause/") -> { DownloadService.send(ctx, DownloadService.ACTION_PAUSE, id); 200 to JSONObject().put("ok", true) }
            path.startsWith("/api/resume/") || path.startsWith("/api/retry/") -> {
                DownloadService.send(ctx, DownloadService.ACTION_RESUME, id); 200 to JSONObject().put("ok", true)
            }
            path.startsWith("/api/cancel/") || path.startsWith("/api/remove/") || path.startsWith("/api/delete/") -> {
                DownloadService.send(ctx, DownloadService.ACTION_CANCEL, id); 200 to JSONObject().put("ok", true)
            }
            path == "/api/show-window" -> {
                ctx.startActivity(android.content.Intent(ctx, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                200 to JSONObject().put("ok", true)
            }
            else -> 404 to JSONObject().put("error", "Not available on the phone app")
        }
    }
}
