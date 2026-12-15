package com.pixelmonklab.udm

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

enum class Status { QUEUED, RUNNING, PAUSED, DONE, ERROR }

data class Job(
    val id: String = UUID.randomUUID().toString().take(12),
    val url: String,
    val title: String,
    val thumbnail: String? = null,
    val choiceLabel: String,
    val format: String,
    val audio: String? = null,
    val sizeBytes: Long = 0,
    val status: Status = Status.QUEUED,
    val progress: Float = 0f,
    val etaSec: Long = -1,
    val speed: String = "",
    val error: String? = null,
    val fileName: String? = null,
    val contentUri: String? = null,
    val mime: String? = null,
    val created: Long = System.currentTimeMillis(),
    /** "video" = yt-dlp (sites, streams); "file" = UDM's own multi-connection file downloader */
    val kind: String = "video",
    val referer: String? = null,
    val cookie: String? = null,
    val userAgent: String? = null,
    val doneBytes: Long = 0,
    /** saved in its own folder / Gallery album (playlist or Pinterest board name) */
    val album: String? = null,
) {
    val active get() = status == Status.QUEUED || status == Status.RUNNING

    fun toJson() = JSONObject().apply {
        put("id", id); put("url", url); put("title", title); put("thumbnail", thumbnail)
        put("choiceLabel", choiceLabel); put("format", format); put("audio", audio)
        put("sizeBytes", sizeBytes); put("status", status.name); put("progress", progress.toDouble())
        put("error", error); put("fileName", fileName); put("contentUri", contentUri)
        put("mime", mime); put("created", created)
        put("kind", kind); put("referer", referer); put("cookie", cookie); put("userAgent", userAgent)
        put("doneBytes", doneBytes); put("album", album)
    }

    companion object {
        fun fromJson(o: JSONObject) = Job(
            id = o.getString("id"), url = o.getString("url"), title = o.optString("title"),
            thumbnail = o.optStringOrNull("thumbnail"), choiceLabel = o.optString("choiceLabel"),
            format = o.optString("format", "bv*+ba/b"), audio = o.optStringOrNull("audio"),
            sizeBytes = o.optLong("sizeBytes"),
            status = runCatching { Status.valueOf(o.optString("status")) }.getOrDefault(Status.PAUSED),
            progress = o.optDouble("progress", 0.0).toFloat(), error = o.optStringOrNull("error"),
            fileName = o.optStringOrNull("fileName"), contentUri = o.optStringOrNull("contentUri"),
            mime = o.optStringOrNull("mime"), created = o.optLong("created"),
            kind = o.optString("kind", "video"), referer = o.optStringOrNull("referer"),
            cookie = o.optStringOrNull("cookie"), userAgent = o.optStringOrNull("userAgent"),
            doneBytes = o.optLong("doneBytes"), album = o.optStringOrNull("album"),
        )
    }
}

private fun JSONObject.optStringOrNull(k: String): String? =
    if (isNull(k)) null else optString(k).ifEmpty { null }

/** All downloads, saved to a small JSON file so they survive closing the app or restarting the phone. */
object Jobs {
    private val _all = MutableStateFlow<List<Job>>(emptyList())
    val all: StateFlow<List<Job>> = _all
    private lateinit var file: File
    private var lastSave = 0L

    fun load(ctx: Context) {
        file = File(ctx.filesDir, "jobs.json")
        val list = runCatching {
            val arr = JSONArray(file.readText())
            (0 until arr.length()).map { Job.fromJson(arr.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        // Anything that was downloading when the app was closed continues (it was "paused on quit").
        _all.value = list.map { if (it.status == Status.RUNNING) it.copy(status = Status.QUEUED, speed = "") else it }
    }

    fun get(id: String) = _all.value.firstOrNull { it.id == id }

    fun add(job: Job) { _all.update { listOf(job) + it }; save(true) }

    fun edit(id: String, force: Boolean = true, f: (Job) -> Job) {
        _all.update { list -> list.map { if (it.id == id) f(it) else it } }
        save(force)
    }

    fun remove(id: String) { _all.update { list -> list.filterNot { it.id == id } }; save(true) }

    fun clearFinished() { _all.update { list -> list.filterNot { it.status == Status.DONE } }; save(true) }

    @Synchronized
    private fun save(force: Boolean) {
        if (!::file.isInitialized) return
        val now = System.currentTimeMillis()
        if (!force && now - lastSave < 2000) return
        lastSave = now
        val arr = JSONArray()
        _all.value.forEach { arr.put(it.toJson()) }
        val tmp = File(file.parentFile, "jobs.json.tmp")
        tmp.writeText(arr.toString())
        tmp.renameTo(file)
    }
}
