package com.pixelmonklab.udm

/** Turns yt-dlp's technical errors into one short sentence. */
object Errors {
    fun friendly(rawIn: String): String {
        val raw = rawIn.replace(Regex("""\s*\(caused by <[^>]*>\)"""), "")
        val line = raw.lines().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim()
            ?: raw.lines().firstOrNull { it.isNotBlank() }.orEmpty()
        // "[vimeo] 123: The web client only works when logged-in. Use --cookies ..." -> site + first sentence
        val site = Regex("""^\[(\w+)]""").find(line)?.groupValues?.get(1)?.replaceFirstChar { it.uppercase() }
        val body = line.replace(Regex("""^\[\w+]\s*[^:]*:\s*"""), "")
            .substringBefore(" Use --").substringBefore(" See  http").substringBefore(" See http").trim()
        return when {
            raw.contains("Unsupported URL", true) ->
                "This link isn't a video UDM can download. Open the video itself and copy its link."
            Regex("""logged[- ]in|log in|login required|sign in to|--cookies|cookies-from-browser|private video|This video is private""",
                RegexOption.IGNORE_CASE).containsMatchIn(raw) ->
                "${site ?: "This site"} wants you to be logged in to download this video."
            raw.contains("Unable to resolve host", true) || raw.contains("Network is unreachable", true) ->
                "No internet connection."
            raw.contains("HTTP Error 412", true) || raw.contains("HTTP Error 429", true) || raw.contains("Too Many Requests", true) ->
                "${site ?: "The site"} turned the request away (it limits some networks and fast repeated requests). Wait a little and try again, or log in to it in UDM's browser."
            raw.contains("HTTP Error 403", true) || raw.contains("HTTP Error 410", true) ->
                "The download address expired or was refused. Try again to get a fresh one."
            raw.contains("HTTP Error 404", true) -> "This video or file no longer exists."
            raw.contains("No space left", true) -> "Your phone is out of storage space."
            body.isNotBlank() -> (if (site != null) "$site: " else "") + body.take(180)
            else -> "Couldn't read this link."
        }
    }
}
