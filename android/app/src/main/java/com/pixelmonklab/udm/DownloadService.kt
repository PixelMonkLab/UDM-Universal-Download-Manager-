package com.pixelmonklab.udm

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object Notify {
    const val CH_PROGRESS = "progress"
    const val CH_DONE = "done"
    const val CH_BUBBLE = "bubble"

    fun channels(ctx: Context) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH_PROGRESS, "Downloads in progress", NotificationManager.IMPORTANCE_LOW))
        nm.createNotificationChannel(NotificationChannel(CH_DONE, "Finished downloads", NotificationManager.IMPORTANCE_DEFAULT))
        nm.createNotificationChannel(NotificationChannel(CH_BUBBLE, "Floating bubble", NotificationManager.IMPORTANCE_MIN))
    }

    fun openApp(ctx: Context): PendingIntent = PendingIntent.getActivity(
        ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    fun openFile(ctx: Context, job: Job): Intent? {
        val uri = job.contentUri ?: return null
        return Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), job.mime ?: "*/*")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}

/**
 * Runs downloads in the background with a progress notification (Pause / Cancel buttons),
 * so they keep going when you switch apps or lock the phone.
 */
class DownloadService : Service() {
    companion object {
        private const val TAG = "UDM"
        const val ACTION_KICK = "kick"
        const val ACTION_PAUSE = "pause"
        const val ACTION_RESUME = "resume"
        const val ACTION_CANCEL = "cancel"
        const val ACTION_PAUSE_ALL = "pause_all"
        const val EXTRA_ID = "id"
        private const val NOTE_ID = 1
        const val MAX_PARALLEL = 3

        fun send(ctx: Context, action: String, id: String? = null) {
            val i = Intent(ctx, DownloadService::class.java).setAction(action)
            if (id != null) i.putExtra(EXTRA_ID, id)
            try {
                ContextCompat.startForegroundService(ctx, i)
            } catch (e: Exception) {
                Log.w(TAG, "could not start download service now", e)
            }
        }

        /** Add a download and start it. */
        fun enqueue(ctx: Context, job: Job) {
            ActivityLog.log("download queued", "job" to job.id, "kind" to job.kind, "url" to job.url, "choice" to job.choiceLabel)
            Jobs.add(job)
            send(ctx, ACTION_KICK)
        }

        fun workDir(ctx: Context, id: String) = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "work/$id")
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<String, kotlinx.coroutines.Job>()
    private val pausing = ConcurrentHashMap.newKeySet<String>()
    private val files = ConcurrentHashMap<String, FileDownloader>()
    private val engineRetried = ConcurrentHashMap.newKeySet<String>()
    private var wake: PowerManager.WakeLock? = null
    private var lastNote = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        goForeground()
        wake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "udm:downloads").apply { setReferenceCounted(false) }
    }

    private fun goForeground() {
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTE_ID, buildNote(), type)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground()
        val id = intent?.getStringExtra(EXTRA_ID)
        when (intent?.action) {
            ACTION_PAUSE -> id?.let { pause(it) }
            ACTION_PAUSE_ALL -> Jobs.all.value.filter { it.active }.forEach { pause(it.id) }
            ACTION_RESUME -> id?.let { Jobs.edit(it) { j -> j.copy(status = Status.QUEUED, error = null) } }
            ACTION_CANCEL -> id?.let { cancel(it) }
        }
        pump()
        return START_STICKY
    }

    @Synchronized
    private fun pump() {
        val queued = Jobs.all.value.filter { it.status == Status.QUEUED && !running.containsKey(it.id) }.sortedBy { it.created }
        for (job in queued) {
            if (running.size >= MAX_PARALLEL) break
            running[job.id] = scope.launch { run(job.id) }
        }
        if (running.isEmpty()) finishIfIdle() else wake?.acquire(6 * 60 * 60 * 1000L)
        updateNote(force = true)
    }

    private fun run(id: String) {
        val job = Jobs.get(id) ?: return
        Jobs.edit(id) { it.copy(status = Status.RUNNING, error = null, speed = "Starting…") }
        val dir = workDir(this, id)
        try {
            val file = if (job.kind == "file") {
                val fd = FileDownloader(job, dir) { done, total, bps ->
                    Jobs.edit(id, force = false) {
                        it.copy(
                            progress = if (total > 0) done.toFloat() / total else 0f,
                            doneBytes = done, sizeBytes = if (total > 0) total else it.sizeBytes,
                            speed = if (bps > 0) bytes(bps) + "/s" else it.speed,
                            etaSec = if (bps > 0 && total > 0) (total - done) / bps else -1,
                        )
                    }
                    updateNote()
                }
                files[id] = fd
                try { fd.run() } finally { files.remove(id) }
            } else Engine.download(this, job, dir) { p, eta, line ->
                val speed = Regex("""at\s+(\S+/s)""").find(line)?.groupValues?.get(1)
                Jobs.edit(id, force = false) {
                    it.copy(
                        progress = if (p >= 0) p / 100f else it.progress,
                        etaSec = eta,
                        speed = speed ?: when {
                            line.contains("[Merger]") || line.contains("[ExtractAudio]") -> "Finishing…"
                            else -> it.speed
                        },
                    )
                }
                updateNote()
            }
            Jobs.edit(id) { it.copy(speed = "Saving…") }
            val size = file.length()
            val saved = Saver.publish(this, file, job.album)
            dir.deleteRecursively()
            Jobs.edit(id) {
                it.copy(status = Status.DONE, progress = 1f, speed = "", etaSec = -1,
                    sizeBytes = size, fileName = saved.name, contentUri = saved.uri.toString(), mime = saved.mime)
            }
            Jobs.get(id)?.let { doneNote(it) }
            ActivityLog.log("download done", "job" to id, "file" to saved.name, "size" to size)
        } catch (e: Throwable) {
            if (id in pausing || Jobs.get(id) == null) {
                Log.i(TAG, "stopped $id")
            } else if (job.kind != "file" && id !in engineRetried && Engine.ENGINE_PROBLEM.containsMatchIn(e.message.orEmpty())) {
                // the site changed: get the newest engine now and try this download once more
                engineRetried.add(id)
                ActivityLog.log("download retried with newer engine", "job" to id, "error" to e.message?.lines()?.lastOrNull { it.contains("ERROR") }?.take(160))
                runCatching { kotlinx.coroutines.runBlocking { Engine.updateEngine(this@DownloadService) } }
                Jobs.edit(id) { it.copy(status = Status.QUEUED, speed = "") }
            } else {
                Log.e(TAG, "download failed $id", e)
                val msg = Errors.friendly(e.message ?: e.javaClass.simpleName)
                ActivityLog.log("download error", "job" to id, "error" to msg)
                Jobs.edit(id) { it.copy(status = Status.ERROR, error = msg, speed = "") }
                errorNote(id, msg)
            }
        } finally {
            pausing.remove(id)
            running.remove(id)
            pump()
        }
    }

    private fun pause(id: String) {
        pausing.add(id)
        Jobs.edit(id) { it.copy(status = Status.PAUSED, speed = "") }
        files[id]?.stop()
        Engine.stop(id)
        if (!running.containsKey(id)) pausing.remove(id)
    }

    private fun cancel(id: String) {
        pausing.add(id)
        files[id]?.stop()
        Engine.stop(id)
        Jobs.remove(id)
        workDir(this, id).deleteRecursively()
        if (!running.containsKey(id)) pausing.remove(id)
    }

    private fun finishIfIdle() {
        if (running.isNotEmpty()) return
        wake?.let { if (it.isHeld) it.release() }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    // ---------- notifications ----------

    private fun action(act: String, id: String?, code: Int): PendingIntent {
        val i = Intent(this, DownloadService::class.java).setAction(act)
        if (id != null) i.putExtra(EXTRA_ID, id)
        return PendingIntent.getService(this, code, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun buildNote(): Notification {
        val active = Jobs.all.value.filter { it.status == Status.RUNNING }
        val b = NotificationCompat.Builder(this, Notify.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_udm_mono)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(Notify.openApp(this))
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (active.isEmpty()) {
            b.setContentTitle("UDM").setContentText("Preparing downloads…").setProgress(0, 0, true)
        } else if (active.size == 1) {
            val j = active[0]
            b.setContentTitle(j.title)
                .setContentText(listOfNotNull("${(j.progress * 100).toInt()}%", j.speed.ifEmpty { null }, eta(j.etaSec)).joinToString(" · "))
                .setProgress(1000, (j.progress * 1000).toInt(), j.progress <= 0f)
                .addAction(0, "Pause", action(ACTION_PAUSE, j.id, 11))
                .addAction(0, "Cancel", action(ACTION_CANCEL, j.id, 12))
        } else {
            val avg = active.map { it.progress }.average().toFloat()
            b.setContentTitle("Downloading ${active.size} files")
                .setContentText(active.joinToString(" · ") { "${(it.progress * 100).toInt()}%" })
                .setProgress(1000, (avg * 1000).toInt(), false)
                .addAction(0, "Pause all", action(ACTION_PAUSE_ALL, null, 13))
        }
        return b.build()
    }

    private fun eta(s: Long): String? = when {
        s <= 0 -> null
        s < 60 -> "${s}s left"
        s < 3600 -> "${s / 60}m ${s % 60}s left"
        else -> "${s / 3600}h ${(s % 3600) / 60}m left"
    }

    private fun updateNote(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNote < 700) return
        lastNote = now
        if (running.isEmpty() && !force) return
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTE_ID, buildNote()) }
    }

    private fun doneNote(j: Job) {
        if (j.album != null) {
            // one notification for a whole playlist / board instead of one per item
            val all = Jobs.all.value.filter { it.album == j.album }
            val done = all.count { it.status == Status.DONE }
            val n = NotificationCompat.Builder(this, Notify.CH_DONE)
                .setSmallIcon(R.drawable.ic_udm_mono)
                .setContentTitle(j.album)
                .setContentText(if (done >= all.size) "All $done items downloaded" else "$done of ${all.size} downloaded")
                .setOnlyAlertOnce(true).setAutoCancel(true)
                .setContentIntent(Notify.openApp(this))
                .build()
            runCatching { getSystemService(NotificationManager::class.java).notify(("album:" + j.album).hashCode(), n) }
            return
        }
        val open = Notify.openFile(this, j)?.let {
            PendingIntent.getActivity(this, j.id.hashCode(), it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        } ?: Notify.openApp(this)
        val n = NotificationCompat.Builder(this, Notify.CH_DONE)
            .setSmallIcon(R.drawable.ic_udm_mono)
            .setContentTitle("Downloaded")
            .setContentText(j.fileName ?: j.title)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, "Open", open)
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(j.id.hashCode(), n) }
    }

    private fun errorNote(id: String, msg: String) {
        val j = Jobs.get(id) ?: return
        val n = NotificationCompat.Builder(this, Notify.CH_DONE)
            .setSmallIcon(R.drawable.ic_udm_mono)
            .setContentTitle("Download failed: ${j.title}")
            .setContentText(msg)
            .setAutoCancel(true)
            .setContentIntent(Notify.openApp(this))
            .addAction(0, "Retry", action(ACTION_RESUME, id, id.hashCode()))
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(id.hashCode(), n) }
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15 limits background data transfers to 6 h a day: pause everything cleanly.
        Jobs.all.value.filter { it.active }.forEach { pause(it.id) }
        finishIfIdle()
    }

    override fun onDestroy() {
        scope.cancel()
        wake?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
}
