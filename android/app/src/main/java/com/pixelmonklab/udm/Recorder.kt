package com.pixelmonklab.udm

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

/**
 * "Record this video": for videos that have no link (or apps that don't share one), UDM records
 * the screen together with the sound that is playing, like a screen recorder.
 * Protected videos (Netflix, Prime...) show up black - Android blocks recording them on purpose.
 */
object Recording {
    /** null = not recording; otherwise the start time */
    val since = MutableStateFlow<Long?>(null)

    fun start(ctx: Context) = ctx.startActivity(
        Intent(ctx, RecordActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

    fun stop(ctx: Context) = ctx.startService(Intent(ctx, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
}

/** Invisible screen that asks Android for permission to record, then starts the recorder. */
class RecordActivity : ComponentActivity() {
    private val askAudio = registerForActivityResult(ActivityResultContracts.RequestPermission()) { askScreen() }
    private val askCapture = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) {
            ContextCompat.startForegroundService(this, Intent(this, RecorderService::class.java)
                .setAction(RecorderService.ACTION_START)
                .putExtra(RecorderService.EXTRA_CODE, r.resultCode)
                .putExtra(RecorderService.EXTRA_DATA, r.data))
            Toast.makeText(this, "Recording. Play the video; tap the bubble or Stop in the notification to finish.", Toast.LENGTH_LONG).show()
        }
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Recording.since.value != null) { Recording.stop(this); finish(); return }
        // The video's sound is recorded too (Android 10+); Android calls this the microphone permission.
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) askAudio.launch(Manifest.permission.RECORD_AUDIO)
        else askScreen()
    }

    private fun askScreen() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val intent = if (Build.VERSION.SDK_INT >= 34) mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            else mpm.createScreenCaptureIntent()
        askCapture.launch(intent)
    }
}

class RecorderService : Service() {
    companion object {
        const val ACTION_START = "start"
        const val ACTION_STOP = "stop"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"
        private const val NOTE_ID = 3
        private const val TAG = "UDM"
    }

    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    @Volatile private var running = false
    private var muxer: MediaMuxer? = null
    private val muxLock = Object()
    private var videoTrack = -1
    private var audioTrack = -1
    @Volatile private var muxStarted = false
    private var expectAudio = false
    private var out: File? = null
    private val workers = mutableListOf<Thread>()

    override fun onBind(intent: Intent?): IBinder? = null

    private fun note(): Notification {
        val stop = PendingIntent.getService(this, 4, Intent(this, RecorderService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, Notify.CH_PROGRESS)
            .setSmallIcon(R.drawable.ic_udm_mono)
            .setContentTitle("UDM is recording the screen")
            .setContentText("Tap Stop when the video has finished")
            .setOngoing(true).setUsesChronometer(true).setWhen(System.currentTimeMillis())
            .addAction(0, "Stop", stop)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val audioOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                var type = 0
                if (Build.VERSION.SDK_INT >= 29) {
                    type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
                    if (audioOk && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                }
                ServiceCompat.startForeground(this, NOTE_ID, note(), type)
                val code = intent.getIntExtra(EXTRA_CODE, 0)
                @Suppress("DEPRECATION")
                val data: Intent? = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                    else intent.getParcelableExtra(EXTRA_DATA)
                if (data == null) { stopSelf(); return START_NOT_STICKY }
                runCatching { begin(code, data, audioOk) }.onFailure {
                    Log.e(TAG, "recording failed to start", it)
                    Toast.makeText(this, "Couldn't start recording: ${it.message}", Toast.LENGTH_LONG).show()
                    cleanup(); stopSelf()
                }
            }
            ACTION_STOP -> finishRecording()
        }
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun begin(code: Int, data: Intent, audioOk: Boolean) {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val mp = mpm.getMediaProjection(code, data) ?: error("no permission")
        projection = mp
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { finishRecording() }   // e.g. the user stopped it from the status bar
        }, Handler(Looper.getMainLooper()))

        val dm = resources.displayMetrics
        // up to 1920 on the long side, even sizes (encoders need them)
        val scale = minOf(1f, 1920f / maxOf(dm.widthPixels, dm.heightPixels))
        val w = ((dm.widthPixels * scale).toInt() / 2) * 2
        val h = ((dm.heightPixels * scale).toInt() / 2) * 2

        val dir = File(getExternalFilesDir(null) ?: filesDir, "work/rec").apply { mkdirs() }
        val name = "Screen recording " + SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.US).format(Date()) + ".mp4"
        out = File(dir, name)
        muxer = MediaMuxer(out!!.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 8_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 30)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        val venc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        venc.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = venc.createInputSurface()
        venc.start()
        display = mp.createVirtualDisplay("UDM recording", w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, null)

        var arec: AudioRecord? = null
        var aenc: MediaCodec? = null
        if (audioOk && Build.VERSION.SDK_INT >= 29) {
            runCatching {
                val cfg = AudioPlaybackCaptureConfiguration.Builder(mp)
                    .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                    .addMatchingUsage(AudioAttributes.USAGE_GAME)
                    .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                    .build()
                val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
                val min = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                arec = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(maxOf(min, 8192) * 2)
                    .setAudioPlaybackCaptureConfig(cfg).build()
                val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 192_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
                }
                aenc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                    configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); start()
                }
                arec!!.startRecording()
            }.onFailure { Log.w(TAG, "no sound in this recording", it); arec = null; aenc = null }
        }
        expectAudio = aenc != null
        running = true
        Recording.since.value = System.currentTimeMillis()

        workers += thread(name = "udm-rec-video") { drain(venc, true) }
        val ar = arec; val ae = aenc
        if (ar != null && ae != null) workers += thread(name = "udm-rec-audio") { audioLoop(ar, ae) }
    }

    private fun addTrack(fmt: MediaFormat, video: Boolean): Int = synchronized(muxLock) {
        val m = muxer!!
        val t = m.addTrack(fmt)
        if (video) videoTrack = t else audioTrack = t
        if (videoTrack >= 0 && (!expectAudio || audioTrack >= 0)) { m.start(); muxStarted = true; muxLock.notifyAll() }
        t
    }

    private fun write(track: Int, buf: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) = synchronized(muxLock) {
        while (!muxStarted && running) muxLock.wait(100)
        if (muxStarted && info.size > 0) muxer?.writeSampleData(track, buf, info)
    }

    private fun drain(enc: MediaCodec, video: Boolean) {
        val info = MediaCodec.BufferInfo()
        var track = -1
        try {
            while (true) {
                val i = enc.dequeueOutputBuffer(info, 10_000)
                when {
                    i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> track = addTrack(enc.outputFormat, video)
                    i >= 0 -> {
                        val b = enc.getOutputBuffer(i)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (track >= 0 && info.size > 0) write(track, b, info)
                        enc.releaseOutputBuffer(i, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                    }
                    !running && video -> { runCatching { enc.signalEndOfInputStream() } }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "encoder stopped", e)
        } finally {
            runCatching { enc.stop() }; runCatching { enc.release() }
        }
    }

    private fun audioLoop(rec: AudioRecord, enc: MediaCodec) {
        val pcm = ByteArray(8192)
        // same clock as the screen frames, so picture and sound stay in sync
        var drainer: Thread? = thread(name = "udm-rec-audio-out") { drain(enc, false) }
        try {
            while (running) {
                val n = rec.read(pcm, 0, pcm.size)
                if (n <= 0) continue
                val i = enc.dequeueInputBuffer(10_000)
                if (i >= 0) {
                    enc.getInputBuffer(i)!!.apply { clear(); put(pcm, 0, n) }
                    enc.queueInputBuffer(i, 0, n, System.nanoTime() / 1000, 0)
                }
            }
            val i = enc.dequeueInputBuffer(100_000)
            if (i >= 0) enc.queueInputBuffer(i, 0, 0, System.nanoTime() / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        } catch (e: Exception) {
            Log.w(TAG, "audio stopped", e)
        } finally {
            runCatching { rec.stop() }; runCatching { rec.release() }
            drainer?.join(5000); drainer = null
        }
    }

    @Synchronized
    private fun finishRecording() {
        if (!running) { cleanup(); stopSelf(); return }
        running = false
        Recording.since.value = null
        thread(name = "udm-rec-finish") {
            workers.forEach { it.join(8000) }
            runCatching { display?.release() }
            runCatching { projection?.stop() }
            val ok = synchronized(muxLock) { muxStarted }
            synchronized(muxLock) { runCatching { if (muxStarted) muxer?.stop() }; runCatching { muxer?.release() } }
            muxer = null
            val f = out
            if (ok && f != null && f.length() > 0) {
                runCatching {
                    val saved = Saver.publish(this, f)
                    Jobs.add(Job(url = "screen-recording", title = saved.name, choiceLabel = "Screen recording",
                        format = "", kind = "recording", status = Status.DONE, progress = 1f,
                        sizeBytes = runCatching { contentResolver.openFileDescriptor(saved.uri, "r")?.use { it.statSize } }.getOrNull() ?: 0,
                        fileName = saved.name, contentUri = saved.uri.toString(), mime = saved.mime))
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(this, "Saved to Gallery: ${saved.name}", Toast.LENGTH_LONG).show()
                    }
                }.onFailure { Log.e(TAG, "couldn't save recording", it) }
            } else f?.delete()
            Handler(Looper.getMainLooper()).post {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE); stopSelf()
            }
        }
    }

    private fun cleanup() {
        runCatching { display?.release() }; runCatching { projection?.stop() }
        Recording.since.value = null
    }

    override fun onDestroy() { if (running) finishRecording(); super.onDestroy() }
}
