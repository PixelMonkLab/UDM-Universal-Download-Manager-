package com.pixelmonklab.udm

import android.app.Application
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class UdmApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override fun onCreate() {
        super.onCreate()
        ActivityLog.init(this)
        ActivityLog.log("UDM started", "version" to BuildConfig.VERSION_NAME, "android" to android.os.Build.VERSION.SDK_INT)
        Notify.channels(this)
        Jobs.load(this)
        // Unpacking yt-dlp/Python/FFmpeg takes a moment the first time; do it right away in the background.
        scope.launch(Dispatchers.IO) {
            runCatching { Engine.init(this@UdmApp) }.onFailure { Log.e("UDM", "engine init failed", it) }
            // keep the video engine (yt-dlp) at the newest version: on start (once a day) and then every 12 hours
            while (true) {
                Engine.updateIfDue(this@UdmApp)
                kotlinx.coroutines.delay(12 * 3600_000L)
            }
        }
    }
}

object Prefs {
    private fun p(ctx: Context) = ctx.getSharedPreferences("udm", Context.MODE_PRIVATE)
    fun bubble(ctx: Context) = p(ctx).getBoolean("bubble", false)
    fun setBubble(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("bubble", on).apply()
    fun bubblePos(ctx: Context): Pair<Int, Int> = p(ctx).getInt("bx", -1) to p(ctx).getInt("by", 400)
    fun setBubblePos(ctx: Context, x: Int, y: Int) = p(ctx).edit().putInt("bx", x).putInt("by", y).apply()
    const val TERMS_VERSION = 1
    fun termsAccepted(ctx: Context) = p(ctx).getInt("terms", 0) >= TERMS_VERSION
    fun acceptTerms(ctx: Context) = p(ctx).edit().putInt("terms", TERMS_VERSION).apply()
    fun firefox(ctx: Context) = p(ctx).getBoolean("firefox", false)
    fun setFirefox(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("firefox", on).apply()
    fun lastChoice(ctx: Context) = p(ctx).getString("choice", "Best") ?: "Best"
    fun setLastChoice(ctx: Context, label: String) = p(ctx).edit().putString("choice", label).apply()
    fun askedNotifications(ctx: Context) = p(ctx).getBoolean("asked_notes", false)
    fun setAskedNotifications(ctx: Context) = p(ctx).edit().putBoolean("asked_notes", true).apply()
}
