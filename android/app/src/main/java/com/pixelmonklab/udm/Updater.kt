package com.pixelmonklab.udm

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class Release(val version: String, val notes: String, val apkUrl: String, val apkSize: Long, val page: String)

/** Checks GitHub for a newer UDM (same releases as desktop UDM), downloads the right APK and installs it. */
object Updater {
    private const val API = "https://api.github.com/repos/PixelMonkLab/UDM-Universal-Download-Manager-/releases/latest"
    private const val TAG = "UDM"

    fun abiAsset(): String = when (Build.SUPPORTED_ABIS.firstOrNull()) {
        "arm64-v8a" -> "UDM-Android-arm64.apk"
        "armeabi-v7a" -> "UDM-Android-arm32.apk"
        "x86_64" -> "UDM-Android-x86_64.apk"
        else -> "UDM-Android-arm64.apk"
    }

    /** "1.2.0-beta" -> [1,2,0,0]; a final release is newer than its beta. */
    private fun parts(v: String): List<Int> {
        val nums = Regex("""\d+""").findAll(v.substringBefore('-')).map { it.value.toInt() }.toMutableList()
        while (nums.size < 3) nums += 0
        nums += if (v.contains('-')) 0 else 1
        return nums
    }

    fun isNewer(remote: String, local: String): Boolean {
        val a = parts(remote); val b = parts(local)
        for (i in a.indices) if (a[i] != b.getOrElse(i) { 0 }) return a[i] > b.getOrElse(i) { 0 }
        return false
    }

    suspend fun check(): Release? = withContext(Dispatchers.IO) {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "UDM-Android/${BuildConfig.VERSION_NAME}")
        c.connectTimeout = 15000; c.readTimeout = 20000
        val j = c.inputStream.use { JSONObject(it.readBytes().decodeToString()) }
        val tag = j.optString("tag_name").removePrefix("v")
        val assets = j.optJSONArray("assets")
        var apk: JSONObject? = null
        if (assets != null) for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.optString("name") == abiAsset()) apk = a
        }
        ActivityLog.log("update check", "newest" to tag, "file_ready" to (apk != null))
        if (apk == null) return@withContext null   // this release has no phone app (yet)
        Release(tag, j.optString("body"), apk.optString("browser_download_url"), apk.optLong("size"), j.optString("html_url"))
    }

    fun canInstall(ctx: Context) = ctx.packageManager.canRequestPackageInstalls()

    fun askInstallPermission(ctx: Context) {
        ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Downloads the APK (with progress 0..1) and hands it to Android's installer. */
    suspend fun downloadAndInstall(ctx: Context, r: Release, onProgress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val dest = File(ctx.cacheDir, "update.apk")
        val c = URL(r.apkUrl).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "UDM-Android/${BuildConfig.VERSION_NAME}")
        val total = c.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
        c.inputStream.use { inp ->
            dest.outputStream().use { out ->
                val buf = ByteArray(1 shl 16); var done = 0L
                while (true) {
                    val n = inp.read(buf); if (n < 0) break
                    out.write(buf, 0, n); done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        if (r.apkSize > 0 && dest.length() != r.apkSize) error("The update download was incomplete. Please try again.")
        // Remember the notes so "What's new" can be shown after the update.
        ctx.getSharedPreferences("udm", Context.MODE_PRIVATE).edit()
            .putString("pending_version", r.version).putString("pending_notes", r.notes).apply()
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("udm.apk", 0, dest.length()).use { out -> dest.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val pi = PendingIntent.getBroadcast(ctx, id, Intent(ctx, InstallReceiver::class.java),
                PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            s.commit(pi.intentSender)
        }
    }

    /** After an update: returns (version, notes) once, for the "What's new" popup. */
    fun takeWhatsNew(ctx: Context): Pair<String, String>? {
        val p = ctx.getSharedPreferences("udm", Context.MODE_PRIVATE)
        val v = p.getString("pending_version", null) ?: return null
        if (isNewer(v, BuildConfig.VERSION_NAME)) return null   // update not installed (yet)
        val notes = p.getString("pending_notes", "") ?: ""
        p.edit().remove("pending_version").remove("pending_notes").apply()
        return v to notes
    }
}

/** Receives the installer's answer; if Android wants the user to confirm, shows its screen. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                    else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                confirm?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)?.let { ctx.startActivity(it) }
            }
            PackageInstaller.STATUS_SUCCESS -> Log.i("UDM", "update installed")
            else -> Log.w("UDM", "update failed: " + intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
