package com.pixelmonklab.udm

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.hypot

/**
 * The floating UDM bubble that stays on top of every app, like a screen recorder's bubble.
 * Tap it: the download panel opens over the current app with the copied link.
 * Drag it anywhere; drop it on the ✕ at the bottom to close it.
 */
class BubbleService : Service() {
    companion object {
        private const val NOTE_ID = 2
        const val ACTION_STOP = "stop"

        fun canDraw(ctx: Context) = Settings.canDrawOverlays(ctx)

        /** Runs while the bubble or "Catch Firefox downloads" is on; stops when neither is. */
        fun refresh(ctx: Context) {
            val needed = (Prefs.bubble(ctx) && canDraw(ctx)) || Prefs.firefox(ctx)
            if (needed) runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, BubbleService::class.java)) }
            else ctx.stopService(Intent(ctx, BubbleService::class.java))
        }
    }

    private lateinit var wm: WindowManager
    private var bubble: BubbleView? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var closeTarget: CloseView? = null
    private var server: LocalServer? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WindowManager::class.java)
        // Show the window first: on Android 15 a foreground service may only start while an overlay is visible.
        if (Prefs.bubble(this) && canDraw(this)) showBubble()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTE_ID, note(), type)
        sync()
        scope.launch { Recording.since.collectLatest { bubble?.setRecording(it != null) } }
        scope.launch {
            Jobs.all.collectLatest { list ->
                val active = list.filter { it.status == Status.RUNNING || it.status == Status.QUEUED }
                bubble?.setProgress(if (active.isEmpty()) -1f else active.map { it.progress }.average().toFloat(), active.size)
            }
        }
    }

    private fun note(): android.app.Notification {
        val bubbleOn = bubble != null
        val firefox = Prefs.firefox(this)
        val stop = PendingIntent.getService(this, 3, Intent(this, BubbleService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, Notify.CH_BUBBLE)
            .setSmallIcon(R.drawable.ic_udm_mono)
            .setContentTitle(when {
                bubbleOn && firefox -> "UDM bubble is on · catching Firefox downloads"
                bubbleOn -> "UDM bubble is on"
                else -> "UDM is catching Firefox downloads"
            })
            .setContentText(if (bubbleOn) "Copy a video link in any app, then tap the bubble"
                else "Downloads from the UDM add-on in Firefox come to UDM")
            .setOngoing(true)
            .setContentIntent(Notify.openApp(this))
            .apply { if (bubbleOn) addAction(0, "Hide bubble", stop) }
            .build()
    }

    /** Matches the bubble and the Firefox connection to the settings; stops when neither is wanted. */
    private fun sync() {
        val wantBubble = Prefs.bubble(this) && canDraw(this)
        if (wantBubble && bubble == null) showBubble()
        if (!wantBubble && bubble != null) { runCatching { wm.removeView(bubble) }; bubble = null }
        if (Prefs.firefox(this)) { if (server == null) server = LocalServer(applicationContext).also { it.start() } }
        else { server?.stop(); server = null }
        if (bubble == null && server == null) { stopSelf(); return }
        runCatching { getSystemService(android.app.NotificationManager::class.java).notify(NOTE_ID, note()) }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) Prefs.setBubble(this, false)
        sync()
        return START_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun overlayParams(w: Int, h: Int, focusable: Boolean = false) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        (if (focusable) 0 else WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply { gravity = Gravity.TOP or Gravity.START }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(58)
        val screenW = resources.displayMetrics.widthPixels
        val (sx, sy) = Prefs.bubblePos(this)
        val lp = overlayParams(size, size).apply {
            x = if (sx < 0) screenW - size - dp(6) else sx
            y = sy
        }
        val v = BubbleView(this)
        v.contentDescription = "UDM: download copied link"
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; dragging = false
                    v.pressed(true); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && hypot(dx, dy) > slop) { dragging = true; showClose() }
                    if (dragging) {
                        lp.x = (startX + dx).toInt(); lp.y = (startY + dy).toInt()
                        runCatching { wm.updateViewLayout(v, lp) }
                        closeTarget?.hot = nearClose(e.rawX, e.rawY)
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.pressed(false)
                    if (dragging) {
                        val close = nearClose(e.rawX, e.rawY)
                        hideClose()
                        if (close) {
                            Prefs.setBubble(this, false); sync()
                        } else snapToEdge(v, lp)
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                        openPanel()
                    }
                    true
                }
                else -> false
            }
        }
        wm.addView(v, lp)
        bubble = v; bubbleParams = lp
    }

    private fun openPanel() {
        // While recording, the bubble is the Stop button.
        if (Recording.since.value != null) { Recording.stop(this); return }
        // Apps allowed to draw over other apps may open a screen from the background.
        startActivity(PanelActivity.fromClipboard(this))
    }

    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val target = if (lp.x + v.width / 2 < screenW / 2) dp(6) else screenW - v.width - dp(6)
        lp.y = lp.y.coerceIn(dp(40), screenH - v.height - dp(80))
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener { lp.x = it.animatedValue as Int; runCatching { wm.updateViewLayout(v, lp) } }
            start()
        }
        Prefs.setBubblePos(this, target, lp.y)
    }

    private fun showClose() {
        if (closeTarget != null) return
        val size = dp(64)
        val lp = overlayParams(size, size).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = dp(56)
        }
        closeTarget = CloseView(this).also { runCatching { wm.addView(it, lp) } }
    }

    private fun hideClose() {
        closeTarget?.let { runCatching { wm.removeView(it) } }
        closeTarget = null
    }

    private fun nearClose(x: Float, y: Float): Boolean {
        val cx = resources.displayMetrics.widthPixels / 2f
        val cy = resources.displayMetrics.heightPixels - dp(56 + 32).toFloat()
        return abs(x - cx) < dp(70) && abs(y - cy) < dp(90)
    }

    override fun onDestroy() {
        server?.stop()
        scope.cancel()
        hideClose()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        super.onDestroy()
    }
}

/** Round bubble with the UDM arrow and a progress ring while downloads run. */
private class BubbleView(ctx: Context) : View(ctx) {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2F7DF6") }
    private val shadow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#40000000") }
    private val ringBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.parseColor("#55FFFFFF"); strokeWidth = 5 * resources.displayMetrics.density
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND
        strokeWidth = 5 * resources.displayMetrics.density
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#22B573") }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 11 * resources.displayMetrics.density
        isFakeBoldText = true
    }
    private val icon: Drawable? = ContextCompat.getDrawable(ctx, R.drawable.ic_udm_mono)
    private var progress = -1f
    private var count = 0
    private var down = false
    private val oval = RectF()

    fun setProgress(p: Float, n: Int) { progress = p; count = n; invalidate() }
    private var recording = false
    fun setRecording(r: Boolean) { recording = r; invalidate() }
    private val stopSquare = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    fun pressed(p: Boolean) { down = p; alpha = if (p) 0.8f else 1f; invalidate() }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = minOf(w, h) / 2f - 3 * resources.displayMetrics.density
        c.drawCircle(w / 2, h / 2 + 2, r, shadow)
        if (recording) {
            bg.color = Color.parseColor("#E5484D")
            c.drawCircle(w / 2, h / 2, r, bg)
            val q = r * 0.32f
            c.drawRoundRect(w / 2 - q, h / 2 - q, w / 2 + q, h / 2 + q, q / 3, q / 3, stopSquare)
            return
        }
        bg.color = Color.parseColor("#2F7DF6")
        c.drawCircle(w / 2, h / 2, r, bg)
        val inset = r * 0.45f
        icon?.setBounds((w / 2 - inset).toInt(), (h / 2 - inset).toInt(), (w / 2 + inset).toInt(), (h / 2 + inset).toInt())
        icon?.draw(c)
        if (progress >= 0f) {
            val pad = ring.strokeWidth
            oval.set(w / 2 - r + pad, h / 2 - r + pad, w / 2 + r - pad, h / 2 + r - pad)
            c.drawArc(oval, 0f, 360f, false, ringBg)
            c.drawArc(oval, -90f, 360f * progress.coerceIn(0.02f, 1f), false, ring)
            if (count > 1) {
                val br = 9 * resources.displayMetrics.density
                c.drawCircle(w - br, br, br, badge)
                c.drawText(count.toString(), w - br, br + badgeText.textSize / 3, badgeText)
            }
        }
    }
}

/** The ✕ target that appears at the bottom while you drag the bubble. */
private class CloseView(ctx: Context) : View(ctx) {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val x = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 3 * resources.displayMetrics.density; strokeCap = Paint.Cap.ROUND
    }
    var hot = false
        set(v) { if (field != v) { field = v; invalidate() } }

    override fun onDraw(c: Canvas) {
        val w = width / 2f; val h = height / 2f
        bg.color = if (hot) Color.parseColor("#E5484D") else Color.parseColor("#B3202634")
        c.drawCircle(w, h, (if (hot) 1f else 0.82f) * minOf(w, h), bg)
        val s = minOf(w, h) * 0.3f
        c.drawLine(w - s, h - s, w + s, h + s, x)
        c.drawLine(w + s, h - s, w - s, h + s, x)
    }
}
