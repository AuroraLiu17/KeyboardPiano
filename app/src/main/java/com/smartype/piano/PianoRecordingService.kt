package com.smartype.piano

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.MediaMetadataRetriever
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.WindowManager
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.math.roundToInt

class PianoRecordingService : Service() {
    private val recording get() = (application as PianoApplication).recording
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var captureThread: HandlerThread
    private lateinit var captureHandler: Handler
    private lateinit var pendingFile: File
    private lateinit var audioFile: File
    private lateinit var muxedFile: File
    private var startHandled = false

    // The worker owns the entire projection and recorder lifecycle, including system callbacks.
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var audio: PianoRecordingAudio? = null
    private var fixedView: PianoRecordingView? = null
    private var started = false
    private var finished = false
    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            finishCapture(save = started)
        }
    }

    override fun onCreate() {
        super.onCreate()
        captureThread = HandlerThread("SmartypeScreenCapture").apply { start() }
        captureHandler = Handler(captureThread.looper)
        pendingFile = File(recording.directory, "pending.mp4")
        audioFile = File(recording.directory, "pending-audio.m4a")
        muxedFile = File(recording.directory, "pending-mux.mp4")
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (!startHandled) {
                startHandled = true
                try {
                    val data = checkNotNull(intent.getParcelableExtra(EXTRA_CONSENT, Intent::class.java))
                    startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
                    val resultCode = intent.getIntExtra(EXTRA_RESULT, 0)
                    val shot = PianoRecordingShot.valueOf(checkNotNull(intent.getStringExtra(EXTRA_SHOT)))
                    captureHandler.post { startCapture(resultCode, data, shot) }
                } catch (error: Exception) {
                    Log.w(RECORDING_TAG, "Foreground recording unavailable", error)
                    recording.idle("系统未能启动录制。")
                    stopSelf()
                }
            }
            ACTION_STOP -> if (startHandled) captureHandler.post { finishCapture(save = started) } else stopSelf()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(resultCode: Int, data: Intent, shot: PianoRecordingShot) {
        try {
            check(recording.directory.isDirectory || recording.directory.mkdirs())
            for (file in listOf(pendingFile, audioFile, muxedFile)) Files.deleteIfExists(file.toPath())
            val manager = getSystemService(MediaProjectionManager::class.java)
            val active = checkNotNull(manager.getMediaProjection(resultCode, data))
            projection = active
            active.registerCallback(projectionCallback, captureHandler)

            val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
            val scale = minOf(1.0, 1280.0 / maxOf(bounds.width(), bounds.height()))
            val width = if (shot.asset == null) ((bounds.width() * scale / 2).roundToInt() * 2).coerceAtLeast(2)
                else PianoRecordingView.WIDTH
            val height = if (shot.asset == null) ((bounds.height() * scale / 2).roundToInt() * 2).coerceAtLeast(2)
                else PianoRecordingView.HEIGHT
            val density = resources.displayMetrics.densityDpi
            val prepared = MediaRecorder(this).also { recorder = it }
            prepared.setVideoSource(MediaRecorder.VideoSource.SURFACE)
            prepared.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            prepared.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            prepared.setVideoSize(width, height)
            prepared.setVideoEncodingBitRate(4_000_000)
            prepared.setVideoFrameRate(30)
            prepared.setOutputFile(pendingFile.absolutePath)
            prepared.setOnErrorListener { _, what, extra ->
                Log.w(RECORDING_TAG, "Screen encoder error: $what/$extra")
                finishCapture(save = false)
            }
            prepared.prepare()
            val surface = prepared.surface
            if (shot.asset == null) {
                display = checkNotNull(active.createVirtualDisplay("Smartype recording", width, height, density,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, captureHandler))
            } else {
                fixedView = PianoRecordingView(assets, shot.asset, surface, recording.recitalFrame, captureHandler) { error ->
                    Log.w(RECORDING_TAG, "Fixed camera rendering failed", error)
                    finishCapture(save = false, failure = "无法生成该机位的画面。")
                }
            }
            val appAudio = PianoRecordingAudio(active, applicationInfo.uid, audioFile).also { audio = it }
            val start = System.nanoTime()
            prepared.start()
            started = true
            appAudio.start(start)
            fixedView?.start()
            Log.i(RECORDING_TAG, "Capture started: ${shot.name} ${width}x$height")
            mainHandler.post { recording.recording() }
        } catch (error: Exception) {
            Log.w(RECORDING_TAG, "Could not begin screen capture", error)
            finishCapture(save = false, failure = "此设备暂时无法录制当前画面。")
        }
    }

    private fun finishCapture(save: Boolean, failure: String = "录制已中断，未生成新文件。") {
        if (finished) return
        finished = true
        mainHandler.post { recording.saving() }
        fixedView?.close()
        fixedView = null
        val stopped = if (started) runCatching { recorder?.stop() }.onFailure {
            Log.w(RECORDING_TAG, "Screen capture did not finalize", it)
        }.isSuccess else false
        val audioOffset = audio?.let { input -> runCatching { input.finish() } }
        audio = null
        releaseCapture()

        var message = failure
        if (save && stopped) {
            message = runCatching {
                val duration = verifyVideo(pendingFile)
                muxPianoRecording(pendingFile, audioFile, muxedFile, checkNotNull(audioOffset).getOrThrow(), duration)
                verifyVideo(muxedFile, withSound = true)
                Files.move(muxedFile.toPath(), recording.latestFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                Log.i(RECORDING_TAG, "Saved ${recording.latestFile.name}: ${duration}ms, ${recording.latestFile.length()} bytes")
                "已保存 ${recording.latestFile.name} · ${((duration + 500) / 1000).coerceAtLeast(1)} 秒"
            }.getOrElse {
                Log.w(RECORDING_TAG, "Capture did not produce a playable MP4", it)
                "未生成可播放文件。请录制几秒后再停止。"
            }
        } else if (save) {
            message = "录制未保存。请录制几秒后再停止。"
        }
        for (file in listOf(pendingFile, audioFile, muxedFile)) runCatching { Files.deleteIfExists(file.toPath()) }
        mainHandler.post {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            recording.idle(message)
        }
    }

    private fun releaseCapture() {
        runCatching { display?.release() }
        display = null
        runCatching { recorder?.release() }
        recorder = null
        projection?.let { active ->
            runCatching { active.unregisterCallback(projectionCallback) }
            runCatching { active.stop() }
        }
        projection = null
    }

    private fun verifyVideo(file: File, withSound: Boolean = false): Long = MediaMetadataRetriever().use { media ->
        media.setDataSource(file.absolutePath)
        val duration = media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
        check(duration > 0)
        if (withSound) check(media.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes")
        val frame = checkNotNull(media.getScaledFrameAtTime(duration * 500,
            MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 160))
        frame.recycle()
        duration
    }

    private fun notification(): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Smartype 录制", NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(this, 0, stopIntent(this), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("Smartype 正在录制")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "停止录制", stop).build())
            .build()
    }

    override fun onDestroy() {
        captureHandler.post {
            if (projection != null || recorder != null) finishCapture(save = false)
            captureThread.quitSafely()
        }
        super.onDestroy()
    }

    companion object {
        private const val ACTION_START = "com.smartype.piano.capture.START"
        private const val ACTION_STOP = "com.smartype.piano.capture.STOP"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_CONSENT = "consent"
        private const val EXTRA_SHOT = "shot"
        private const val CHANNEL = "screen-recording"
        private const val NOTIFICATION_ID = 41

        internal fun startIntent(context: Context, result: Int, consent: Intent, shot: PianoRecordingShot) =
            Intent(context, PianoRecordingService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_RESULT, result).putExtra(EXTRA_CONSENT, consent).putExtra(EXTRA_SHOT, shot.name)

        internal fun stopIntent(context: Context) = Intent(context, PianoRecordingService::class.java).setAction(ACTION_STOP)
    }
}
