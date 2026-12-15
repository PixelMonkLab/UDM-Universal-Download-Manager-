package com.pixelmonklab.udm

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import java.io.File

/**
 * Logins made in UDM's browser (Instagram, Facebook, X...) are handed to the downloader,
 * so videos that need you to be logged in can be downloaded too. Nothing leaves the phone.
 */
object Cookies {
    private val twoPart = setOf("co", "com", "net", "org", "gov", "edu", "ac")

    fun header(url: String): String? =
        runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()?.takeIf { it.isNotBlank() }

    private fun baseDomain(host: String): String {
        val p = host.split('.')
        return if (p.size >= 3 && p[p.size - 2] in twoPart && p.last().length == 2) p.takeLast(3).joinToString(".")
        else p.takeLast(2).joinToString(".")
    }

    /** Writes a cookies.txt (Netscape format, what yt-dlp reads) for this link's site, or null if not logged in there. */
    fun fileFor(ctx: Context, vararg urls: String?): File? =
        runCatching { write(ctx, *urls) }.onFailure { android.util.Log.w("UDM", "cookies skipped", it) }.getOrNull()

    private fun write(ctx: Context, vararg urls: String?): File? {
        val lines = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val bases = urls.filterNotNull().mapNotNull { Uri.parse(it).host }.map { it to baseDomain(it) }.distinctBy { it.second }
        for ((host, base) in bases) {
            for (h in listOf(host, "www.$base", base, "m.$base").distinct()) {
                val c = header("https://$h/") ?: continue
                for (pair in c.split(';')) {
                    val name = pair.substringBefore('=').trim()
                    val value = pair.substringAfter('=', "").trim()
                    if (name.isEmpty() || !seen.add("$base/$name")) continue
                    lines += listOf(".$base", "TRUE", "/", "TRUE", "2147483647", name, value).joinToString("\t")
                }
            }
        }
        if (lines.isEmpty()) return null
        val f = File.createTempFile("cookies-", ".txt", ctx.cacheDir)   // own file per download, deleted afterwards
        f.writeText("# Netscape HTTP Cookie File\n" + lines.joinToString("\n") + "\n")
        return f
    }
}
