package com.pixelmonklab.udm

import android.text.Html
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL

/**
 * Second try for LinkedIn posts the engine can't read (sign-in wall, other link formats, lnkd.in short links):
 * LinkedIn's public embed page of the post shows the video.
 */
object LinkedIn {
    private fun get(url: String): Pair<String, String>? = runCatching {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", FileDownloader.DEFAULT_UA)
        c.connectTimeout = 15000; c.readTimeout = 20000
        if (c.responseCode !in 200..299) return null
        c.url.toString() to c.inputStream.use { it.readBytes().decodeToString() }
    }.getOrNull()

    private fun unescape(s: String) = Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString()

    fun video(url: String): MediaInfo? {
        var u = url
        if (u.contains("lnkd.in/")) u = get(u)?.first ?: return null
        val m = Regex("""urn:li:(activity|ugcPost|share):(\d+)""").find(u) ?: Regex("""-(activity|ugcPost|share)-(\d+)-""").find(u) ?: return null
        val (kind, id) = m.destructured
        for (k in listOf(kind) + listOf("activity", "ugcPost", "share").filter { it != kind }) {
            val page = get("https://www.linkedin.com/embed/feed/update/urn:li:$k:$id")?.second ?: continue
            val v = Regex("""<video[^>]+data-sources="([^"]+)"""").find(page) ?: continue
            val arr = JSONArray(unescape(v.groupValues[1]))
            var best: String? = null; var rate = -1.0
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val r = o.optDouble("data-bitrate", 0.0)
                if (o.optString("src").startsWith("http") && r > rate) { rate = r; best = o.optString("src") }
            }
            val src = best ?: continue
            val title = Regex("""<title>([^<]*)</title>""").find(page)?.groupValues?.get(1)?.let { unescape(it).trim() } ?: "LinkedIn video $id"
            val poster = Regex("""data-poster-url="([^"]+)"""").find(page)?.groupValues?.get(1)?.let { unescape(it) }
            ActivityLog.log("linkedin fallback", "post" to "$k:$id")
            return MediaInfo(url = url, title = title, thumbnail = poster, durationSec = 0, uploader = null, site = "LinkedIn",
                choices = listOf(Choice("Original", "Video file · MP4" + if (rate > 0) " · ${(rate / 1000).toInt()} kbps" else "", "",
                    fileUrl = src)), isVideo = true)
        }
        return null
    }
}
