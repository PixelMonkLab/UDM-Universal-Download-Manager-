package com.pixelmonklab.udm

import android.content.Context
import android.net.Uri
import android.util.Log
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.concurrent.read
import kotlin.concurrent.write

/** One entry of the quality list ("1080p", "Audio MP3"...). */
data class Choice(
    val label: String,
    val detail: String,
    /** yt-dlp -f selector */
    val format: String,
    /** "mp3" / "m4a" when this choice is audio only */
    val audio: String? = null,
    val sizeBytes: Long = 0,
    /** a picture (e.g. a Pinterest picture pin): downloaded as a file from this address */
    val fileUrl: String? = null,
)

/** One item of a playlist / Pinterest board / carousel. */
data class ListItem(
    val n: Int,
    val title: String,
    val url: String,
    val thumbnail: String?,
    val durationSec: Long,
    val picture: Boolean,
    val size: String,
    val page: String?,
)

data class MediaList(val title: String, val kind: String, val items: List<ListItem>, val focus: Int? = null) {
    val pictures get() = items.count { it.picture }
    val videos get() = items.size - pictures
}

data class MediaInfo(
    val url: String,
    val title: String,
    val thumbnail: String?,
    val durationSec: Long,
    val uploader: String?,
    val site: String?,
    val choices: List<Choice>,
    val isVideo: Boolean,
    /** set when the link is a playlist / board / carousel */
    val list: MediaList? = null,
    /** a single YouTube video opened from a playlist: the whole playlist's link */
    val playlistUrl: String? = null,
)

/** The same engine as desktop UDM: yt-dlp + FFmpeg, running on the phone. */
object Engine {
    private const val TAG = "UDM"
    @Volatile private var ready = false
    /** Downloads share the engine; an engine update replaces its files, so it waits until none is using it. */
    private val lock = java.util.concurrent.locks.ReentrantReadWriteLock(true)

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        YoutubeDL.getInstance().init(app)
        FFmpeg.getInstance().init(app)
        ready = true
        Log.i(TAG, "engine ready")
    }

    /** Adds referer and (only for sites you logged in to) a cookies file; returns that file so it can be deleted. */
    private fun common(ctx: Context, req: YoutubeDLRequest, url: String, referer: String?): File? {
        if (!referer.isNullOrBlank()) req.addOption("--referer", referer)
        val c = Cookies.fileFor(ctx, url, referer?.takeIf { it.startsWith("http") })
        c?.let { req.addOption("--cookies", it.absolutePath) }
        return c
    }

    private fun youtube(url: String) = url.contains("youtube.com") || url.contains("youtu.be")

    /**
     * Reads a link. Any site: if the link belongs to a playlist / board / collection / multi-part video, its items
     * are listed (YouTube single videos stay single and offer "show the whole playlist"). [asList]: the Playlist /
     * Board buttons. LinkedIn posts the engine can't read get a second try through the post's public embed page.
     */
    suspend fun probe(ctx: Context, url: String, referer: String? = null, asList: Boolean = false): MediaInfo = withContext(Dispatchers.IO) {
        try {
            probeEngine(ctx, url, referer, asList)
        } catch (e: Throwable) {
            if (Regex("""(?i)linkedin\.com/|lnkd\.in/""").containsMatchIn(url)) LinkedIn.video(url)?.let { return@withContext it }
            ActivityLog.log("link couldn't be read", "url" to url, "error" to e.message?.lines()?.lastOrNull { it.contains("ERROR") }?.take(200))
            throw e
        }
    }

    private fun probeEngine(ctx: Context, url: String, referer: String?, asList: Boolean): MediaInfo {
        init(ctx)
        val req = YoutubeDLRequest(url)
        val cookieFile = common(ctx, req, url, referer)
        req.addOption("--dump-single-json")
        req.addOption(if (youtube(url) && !asList) "--no-playlist" else "--yes-playlist")
        req.addOption("--no-warnings")
        req.addOption("--flat-playlist")             // playlists: list the items without reading each one
        req.addOption("--ignore-no-formats-error")   // Pinterest picture pins have no video: keep them anyway
        val resp = try { lock.read { YoutubeDL.getInstance().execute(req, null, null) } } finally { cookieFile?.delete() }
        val json = JSONObject(resp.out.trim().lines().last { it.startsWith("{") })
        return parse(url, json).also { i ->
            i.list?.let { ActivityLog.log("list read", "kind" to it.kind, "items" to it.items.size) }
        }
    }

    private fun thumbs(j: JSONObject): List<Triple<String, Int, Int>> {
        val arr = j.optJSONArray("thumbnails") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val t = arr.optJSONObject(i) ?: return@mapNotNull null
            val u = t.optString("url").takeIf { it.startsWith("http") } ?: return@mapNotNull null
            Triple(u, t.optInt("width", 0), t.optInt("height", 0))
        }.sortedBy { it.second.toLong() * it.third }
    }

    /** The link was one video *inside* a playlist (a Bilibili part ?p=3, a video id in the path): which item. */
    private fun focusOf(items: List<ListItem>, url: String): Int? {
        val u = Uri.parse(url)
        val p = u.getQueryParameter("p")?.toIntOrNull()
        val path = u.path.orEmpty()
        items.firstOrNull { it.url.isNotEmpty() && !it.picture && Uri.parse(it.url).lastPathSegment?.let { s -> s.length >= 5 && path.contains(s) } == true
            && (p == null || it.url.contains("p=$p")) }?.let { return it.n }
        if (p != null && items.any { it.n == p }) return p
        return null
    }

    fun playlistOf(url: String): String? {
        val m = Regex("""[?&]list=([\w-]{10,})""").find(url) ?: return null
        val id = m.groupValues[1]
        if (!(url.contains("youtube.com") || url.contains("youtu.be")) || listOf("RD", "UL", "LL", "WL").any { id.startsWith(it) }) return null
        return "https://www.youtube.com/playlist?list=$id"
    }

    private fun parseList(url: String, j: JSONObject): MediaList {
        val entries = j.optJSONArray("entries") ?: JSONArray()
        val items = mutableListOf<ListItem>()
        for (i in 0 until minOf(entries.length(), 3000)) {
            val e = entries.optJSONObject(i) ?: continue
            val type = e.optString("_type", "video")
            val th = thumbs(e)
            val small = th.firstOrNull { it.second >= 200 }?.first ?: e.optString("thumbnail").ifEmpty { null } ?: th.lastOrNull()?.first
            val page = e.optString("webpage_url").ifEmpty { null } ?: e.optString("url").takeIf { it.startsWith("http") }
            val fmts = e.optJSONArray("formats")
            val video = (fmts != null && fmts.length() > 0) || type == "url" || type == "url_transparent" || e.optDouble("duration", 0.0) > 0
            // yt-dlp names untitled items "Pinterest video #e1_…": treat that as no title
            val title = e.optString("title").let { if (it == "null" || Regex("""^\w+ video #\S+$""").matches(it)) "" else it.trim() }
            if (video) {
                if (page == null) continue
                items += ListItem(i + 1, title, page, small, e.optDouble("duration", 0.0).toLong(), false, "", page)
            } else {
                val big = th.lastOrNull() ?: continue
                items += ListItem(i + 1, title, big.first, small, 0, true,
                    if (big.second > 0) "${big.second}×${big.third}" else "", page)
            }
        }
        val pinterest = url.contains("pinterest.") || url.contains("pin.it")
        return MediaList(j.optString("title").ifEmpty { "Playlist" },
            if (pinterest) "board" else if (items.size > 1) "playlist" else "post", items, focusOf(items, url))
    }

    internal fun parse(url: String, j: JSONObject): MediaInfo {
        if (j.optString("_type") == "playlist" || j.optString("_type") == "multi_video" || j.has("entries")) {
            val list = parseList(url, j)
            if (list.items.size > 1) return MediaInfo(url = url, title = list.title,
                thumbnail = list.items.first().thumbnail, durationSec = 0,
                uploader = j.optString("uploader").ifEmpty { j.optString("channel") }.ifEmpty { null },
                site = j.optString("extractor_key").ifEmpty { null }, choices = emptyList(), isVideo = true, list = list)
        }
        val formats = j.optJSONArray("formats") ?: JSONArray()
        val duration = j.optDouble("duration", 0.0).toLong()
        var bestAudioSize = 0L
        var bestAudioAbr = 0.0
        val heights = sortedMapOf<Int, Pair<Long, Double>>(compareByDescending { it })
        for (i in 0 until formats.length()) {
            val f = formats.getJSONObject(i)
            val v = f.optString("vcodec", "none")
            val a = f.optString("acodec", "none")
            val size = f.optLong("filesize", 0).takeIf { it > 0 } ?: f.optLong("filesize_approx", 0)
            val tbr = f.optDouble("tbr", 0.0).let { if (it.isNaN()) 0.0 else it }
            if (v == "none" && a != "none") {
                val abr = f.optDouble("abr", tbr).let { if (it.isNaN()) 0.0 else it }
                if (abr >= bestAudioAbr) { bestAudioAbr = abr; bestAudioSize = size }
                continue
            }
            val h = f.optInt("height", 0)
            if (h <= 0 || v == "none") continue
            val prev = heights[h]
            if (prev == null || tbr > prev.second) heights[h] = size to tbr
        }
        val choices = mutableListOf<Choice>()
        val isVideo = heights.isNotEmpty() || j.optString("vcodec", "") !in listOf("", "none")
        if (heights.isNotEmpty()) {
            for ((h, info) in heights) {
                val (size, tbr) = info
                val total = if (size > 0) size + bestAudioSize else (tbr * 1000 / 8 * duration).toLong()
                val detail = buildString {
                    append(quality(h))
                    if (tbr > 0) append(" · ${tbr.toInt()} kbps")
                    append(" · MP4")
                }
                choices += Choice("${h}p", detail, "bv*[height<=$h]+ba/b[height<=$h]", null, total)
            }
            choices.add(0, Choice("Best", "Highest quality available", "bv*+ba/b", null, choices.first().sizeBytes))
        } else if (formats.length() == 0 && j.optString("extractor_key").startsWith("Pinterest") && thumbs(j).isNotEmpty()) {
            // a picture post (e.g. a Pinterest picture pin): the full-size original picture
            val big = thumbs(j).last()
            choices += Choice("Picture", "Full-size original" + (if (big.second > 0) " · ${big.second}×${big.third}" else ""),
                "", null, 0, fileUrl = big.first)
        } else if (formats.length() == 0 && j.optString("url").isEmpty()) {
            // nothing downloadable came back (the site blocked it or wants a login): no choices -> clear message
        } else {
            val size = j.optLong("filesize", 0).takeIf { it > 0 } ?: j.optLong("filesize_approx", 0)
            val ext = j.optString("ext", "").uppercase()
            choices += Choice("Original", if (ext.isNotEmpty()) "Original file · $ext" else "Original file", "best/b", null, size)
        }
        if (choices.none { it.fileUrl != null } && (bestAudioSize > 0 || bestAudioAbr > 0 || heights.isNotEmpty())) {
            choices += Choice("Audio MP3", "Music only · 192 kbps MP3", "ba/b", "mp3",
                if (duration > 0) duration * 192_000 / 8 else 0)
            choices += Choice("Audio M4A", "Music only · original quality", "ba[ext=m4a]/ba/b", "m4a", bestAudioSize)
        }
        return MediaInfo(
            url = j.optString("webpage_url", url).ifEmpty { url },
            title = j.optString("title", "").takeIf { it.isNotEmpty() && it != "null" && !Regex("""^\w+ video #\S+$""").matches(it) }
                ?: j.optString("id", "Video"),
            thumbnail = j.optString("thumbnail", "").ifEmpty { null },
            durationSec = duration,
            uploader = j.optString("uploader", "").takeIf { it.isNotEmpty() && it != "null" },
            site = j.optString("extractor_key", "").ifEmpty { null },
            choices = choices,
            isVideo = isVideo,
            playlistUrl = playlistOf(url),
        )
    }

    private fun quality(h: Int) = when {
        h >= 2160 -> "4K"
        h >= 1440 -> "2K"
        h >= 1080 -> "Full HD"
        h >= 720 -> "HD"
        else -> "SD"
    }

    /**
     * Downloads [job] into [dir] (its own folder, so a paused download continues from its .part file).
     * Returns the finished file. Throws on failure; cancelled by [stop].
     */
    fun download(ctx: Context, job: Job, dir: File, onProgress: (Float, Long, String) -> Unit): File {
        init(ctx)
        dir.mkdirs()
        val req = YoutubeDLRequest(job.url)
        val cookieFile = common(ctx, req, job.url, job.referer)
        req.addOption("--no-playlist")
        req.addOption("--newline")
        req.addOption("--no-mtime")
        req.addOption("--continue")
        req.addOption("-N", "4")                 // several connections per file, like desktop UDM
        req.addOption("-f", job.format)
        val stem = job.fileName?.takeIf { it.isNotBlank() }?.replace("%", "%%")?.replace("/", "_") ?: "%(title).120B"
        req.addOption("-o", File(dir, "$stem.%(ext)s").absolutePath)
        if (job.audio != null) {
            req.addOption("-x")
            req.addOption("--audio-format", job.audio)
            if (job.audio == "mp3") req.addOption("--audio-quality", "192K")
        } else {
            req.addOption("--merge-output-format", "mp4")
        }
        try {
            lock.read { YoutubeDL.getInstance().execute(req, job.id) { p, eta, line -> onProgress(p, eta, line) } }
        } finally { cookieFile?.delete() }
        val partial = Regex("""\.(part|ytdl|temp)$|\.f\d+\.\w+$|\.part-Frag\d+""")
        return dir.listFiles()
            ?.filter { it.isFile && !partial.containsMatchIn(it.name) }
            ?.maxByOrNull { it.length() }
            ?: error("Download finished but no file was found")
    }

    fun stop(id: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(id) }
    }

    suspend fun updateEngine(ctx: Context): String = withContext(Dispatchers.IO) {
        init(ctx)
        val before = engineVersion(ctx)
        try {
            val status = lock.write { YoutubeDL.getInstance().updateYoutubeDL(ctx.applicationContext, YoutubeDL.UpdateChannel.STABLE) }
            ctx.getSharedPreferences("udm", Context.MODE_PRIVATE).edit().putLong("engine_updated", System.currentTimeMillis()).apply()
            ActivityLog.log("engine check", "before" to before, "now" to engineVersion(ctx), "result" to status?.name)
            status?.name ?: "DONE"
        } catch (e: Throwable) {
            ActivityLog.log("engine check failed", "error" to e.message?.take(200))
            throw e
        }
    }

    /** Silent background update, at most once a day (also right after the app is installed). */
    suspend fun updateIfDue(ctx: Context) {
        val last = ctx.getSharedPreferences("udm", Context.MODE_PRIVATE).getLong("engine_updated", 0)
        if (System.currentTimeMillis() - last > 24 * 3600_000L) runCatching { updateEngine(ctx) }
    }

    /** Errors that usually mean the site changed and a newer engine is needed. */
    val ENGINE_PROBLEM = Regex("""(?i)unable to extract|failed to extract|nsig|signature|player response|requested format is not available|no video formats|http error 403|please update|update yt-dlp""")

    fun engineVersion(ctx: Context): String =
        runCatching { YoutubeDL.getInstance().version(ctx.applicationContext) ?: "" }.getOrDefault("")
}
