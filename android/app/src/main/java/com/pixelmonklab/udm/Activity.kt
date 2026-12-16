package com.pixelmonklab.udm

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Background activity log: one line for each thing UDM does on its own (engine checks and updates, update checks,
 * downloads queued / finished / failed / retried, Firefox hand-overs ...). Stays on the phone, never holds cookies
 * or logins, kept small (1 MB + one old copy). Settings > Activity log shows it.
 */
object ActivityLog {
    private lateinit var file: File
    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun init(ctx: Context) { file = File(ctx.filesDir, "activity.log") }

    @Synchronized
    fun log(event: String, vararg info: Pair<String, Any?>) {
        if (!::file.isInitialized) return
        runCatching {
            if (file.length() > 1_000_000) file.renameTo(File(file.parentFile, "activity.old.log"))
            val o = JSONObject()
            info.forEach { (k, v) -> if (v != null && v.toString().isNotEmpty() && !k.contains("cookie", true)) o.put(k, v.toString()) }
            file.appendText(fmt.format(Date()) + "  " + event + (if (o.length() > 0) "  $o" else "") + "\n")
        }
    }

    fun read(lines: Int = 400): String =
        runCatching { file.readLines().takeLast(lines).reversed().joinToString("\n") }.getOrDefault("").ifEmpty { "Nothing logged yet." }

    fun path(): File? = if (::file.isInitialized) file else null
}
