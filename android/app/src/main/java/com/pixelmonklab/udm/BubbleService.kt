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
    private var bubble: AssistiveBall? = null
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
        if (!wantBubble && bubble != null) { runCatching { wm.removeView(bubble) }; bubble = null; idle.removeCallbacks(tuck) }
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

    // ---------- the AssistiveTouch-style ball ----------

    private val idle = android.os.Handler(android.os.Looper.getMainLooper())
    private var tucked = false
    private val tuck = Runnable { setTucked(true) }

    /** After a few seconds without touch the ball fades and slides half into the screen edge, like AssistiveTouch. */
    private fun setTucked(t: Boolean) {
        val v = bubble ?: return
        val lp = bubbleParams ?: return
        if (menu != null) return
        tucked = t
        val screenW = resources.displayMetrics.widthPixels
        val left = lp.x + v.width / 2 < screenW / 2
        val target = when {
            !t -> if (left) dp(4) else screenW - v.width - dp(4)
            left -> -v.width / 3
            else -> screenW - v.width * 2 / 3
        }
        v.animate().alpha(if (t) 0.45f else 1f).setDuration(250).start()
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 250; interpolator = DecelerateInterpolator()
            addUpdateListener { lp.x = it.animatedValue as Int; runCatching { wm.updateViewLayout(v, lp) } }
            start()
        }
    }

    private fun wake() {
        idle.removeCallbacks(tuck)
        if (tucked) setTucked(false)
        idle.postDelayed(tuck, 3000)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun showBubble() {
        val size = dp(56)
        val screenW = resources.displayMetrics.widthPixels
        val (sx, sy) = Prefs.bubblePos(this)
        val lp = overlayParams(size, size).apply {
            x = if (sx < 0) screenW - size - dp(4) else sx
            y = sy
        }
        val v = AssistiveBall(this)
        v.contentDescription = "UDM menu"
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var dragging = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    idle.removeCallbacks(tuck)
                    v.alpha = 1f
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
                        } else { tucked = false; snapToEdge(v, lp); idle.postDelayed(tuck, 3000) }
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                        onBallTap()
                    }
                    true
                }
                else -> false
            }
        }
        wm.addView(v, lp)
        bubble = v; bubbleParams = lp
        idle.postDelayed(tuck, 3000)
    }

    private fun onBallTap() {
        // While recording, the ball is the Stop button.
        if (Recording.since.value != null) { Recording.stop(this); wake(); return }
        showMenu()
    }

    private fun snapToEdge(v: View, lp: WindowManager.LayoutParams) {
        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val target = if (lp.x + v.width / 2 < screenW / 2) dp(4) else screenW - v.width - dp(4)
        lp.y = lp.y.coerceIn(dp(40), screenH - v.height - dp(80))
        ValueAnimator.ofInt(lp.x, target).apply {
            duration = 220; interpolator = DecelerateInterpolator()
            addUpdateListener { lp.x = it.animatedValue as Int; runCatching { wm.updateViewLayout(v, lp) } }
            start()
        }
        Prefs.setBubblePos(this, target, lp.y)
    }

    // ---------- the menu that opens from the ball ----------

    private var menu: View? = null

    private fun showMenu() {
        if (menu != null) { hideMenu(); return }
        bubble?.visibility = View.INVISIBLE
        val d = resources.displayMetrics.density
        val root = android.widget.FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#59000000"))
            setOnClickListener { hideMenu() }
        }
        val panel = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = 30 * d; setColor(Color.parseColor("#E61C1D22"))
            }
            setPadding((14 * d).toInt(), (16 * d).toInt(), (14 * d).toInt(), (14 * d).toInt())
            isClickable = true   // taps on the panel don't close it
        }
        val active = Jobs.all.value.filter { it.status == Status.RUNNING || it.status == Status.QUEUED }
        panel.addView(android.widget.TextView(this).apply {
            text = if (active.isEmpty()) "UDM" else "${active.size} downloading · ${(active.map { it.progress }.average() * 100).toInt()}%"
            setTextColor(Color.parseColor("#CCFFFFFF")); textSize = 13f
            setPadding(0, 0, 0, (10 * d).toInt())
        })
        val recording = Recording.since.value != null
        val items = listOf(
            Triple(R.drawable.ic_m_link, "Download\ncopied link") { startActivity(PanelActivity.fromClipboard(this)) },
            Triple(if (recording) R.drawable.ic_m_stop else R.drawable.ic_m_record, if (recording) "Stop\nrecording" else "Record\nscreen") {
                if (recording) Recording.stop(this) else Recording.start(this) },
            Triple(R.drawable.ic_m_globe, "Browser") { BrowserActivity.open(this) },
            Triple(R.drawable.ic_m_list, "Downloads") {
                startActivity(Intent(this, MainActivity::class.java).putExtra("udm_tab", 1)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) },
            Triple(R.drawable.ic_udm_mono, "Open UDM") {
                startActivity(Intent(this, MainActivity::class.java).putExtra("udm_tab", 0)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)) },
            Triple(R.drawable.ic_m_close, "Hide ball") { Prefs.setBubble(this, false); hideMenu(); sync() },
        )
        val grid = android.widget.GridLayout(this).apply { columnCount = 3 }
        items.forEach { (icon, label, action) ->
            val cell = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt(), (6 * d).toInt())
                minimumWidth = (84 * d).toInt()
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(Color.parseColor("#33FFFFFF")), null,
                    android.graphics.drawable.GradientDrawable().apply { cornerRadius = 18 * d; setColor(Color.WHITE) })
                setOnClickListener { hideMenu(); action() }
                contentDescription = label.replace("\n", " ")
            }
            cell.addView(android.widget.ImageView(this).apply {
                setImageResource(icon)
                val pad = (13 * d).toInt(); setPadding(pad, pad, pad, pad)
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(Color.parseColor(if (icon == R.drawable.ic_m_stop || icon == R.drawable.ic_m_record) "#E5484D" else "#2E3035"))
                }
            }, android.widget.LinearLayout.LayoutParams((52 * d).toInt(), (52 * d).toInt()))
            cell.addView(android.widget.TextView(this).apply {
                text = label; setTextColor(Color.WHITE); textSize = 11.5f; gravity = Gravity.CENTER
                setPadding(0, (6 * d).toInt(), 0, 0); maxLines = 2
            })
            grid.addView(cell)
        }
        panel.addView(grid)
        root.addView(panel, android.widget.FrameLayout.LayoutParams(
            android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val lp = overlayParams(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
        panel.scaleX = 0.85f; panel.scaleY = 0.85f; panel.alpha = 0f
        root.alpha = 0f
        runCatching { wm.addView(root, lp) }.onFailure { bubble?.visibility = View.VISIBLE; return }
        menu = root
        root.animate().alpha(1f).setDuration(160).start()
        panel.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200).setInterpolator(android.view.animation.OvershootInterpolator(1.2f)).start()
    }

    private fun hideMenu() {
        val m = menu ?: return
        menu = null
        m.animate().alpha(0f).setDuration(120).withEndAction { runCatching { wm.removeView(m) } }.start()
        bubble?.visibility = View.VISIBLE
        wake()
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
        idle.removeCallbacksAndMessages(null)
        menu?.let { runCatching { wm.removeView(it) } }; menu = null
        hideClose()
        bubble?.let { runCatching { wm.removeView(it) } }
        bubble = null
        super.onDestroy()
    }
}

/**
 * The ball, drawn like iOS AssistiveTouch: a see-through dark rounded square with soft white rings.
 * While downloading, a blue progress ring runs around it; while recording, the middle turns into a red Stop button.
 */
private class AssistiveBall(ctx: Context) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#B31C1D22") }
    private val ring1 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#33FFFFFF") }
    private val ring2 = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#66FFFFFF") }
    private val core = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F2FFFFFF") }
    private val red = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#E5484D") }
    private val white = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3 * d; strokeCap = Paint.Cap.ROUND; color = Color.parseColor("#4DA3FF")
    }
    private val badge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#2F7DF6") }
    private val badgeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textAlign = Paint.Align.CENTER; textSize = 10 * d; isFakeBoldText = true
    }
    private val box = RectF()
    private var progress = -1f
    private var count = 0
    private var recording = false

    fun setProgress(p: Float, n: Int) { progress = p; count = n; invalidate() }
    fun setRecording(r: Boolean) { recording = r; invalidate() }
    fun pressed(p: Boolean) { animate().scaleX(if (p) 0.92f else 1f).scaleY(if (p) 0.92f else 1f).setDuration(90).start() }

    override fun performClick(): Boolean { super.performClick(); return true }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val cx = w / 2; val cy = h / 2
        box.set(2 * d, 2 * d, w - 2 * d, h - 2 * d)
        c.drawRoundRect(box, w * 0.28f, w * 0.28f, body)
        val r = w * 0.36f
        c.drawCircle(cx, cy, r, ring1)
        c.drawCircle(cx, cy, r * 0.78f, ring2)
        if (recording) {
            c.drawCircle(cx, cy, r * 0.56f, red)
            val q = r * 0.22f
            c.drawRoundRect(cx - q, cy - q, cx + q, cy + q, q / 3, q / 3, white)
            return
        }
        c.drawCircle(cx, cy, r * 0.56f, core)
        if (progress >= 0f) {
            box.set(cx - r, cy - r, cx + r, cy + r)
            c.drawArc(box, -90f, 360f * progress.coerceIn(0.03f, 1f), false, arc)
            if (count > 1) {
                val br = 8 * d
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
