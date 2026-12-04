package com.smartype.piano

import android.app.Activity
import android.Manifest
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File

internal const val RECORDING_TAG = "PianoRecording"

internal enum class PianoRecordingShot(val label: String, val asset: String?) {
    HEAD("第一视角", null), SIDE("首排侧拍", "side"), WIDE("观众席远景", "wide")
}

internal class PianoRecording(private val app: PianoApplication) {
    enum class Phase { IDLE, CONSENT, STARTING, RECORDING, SAVING }

    val directory = File(app.filesDir, "recordings")
    val latestFile = File(directory, "Smartype.mp4")
    var phase by mutableStateOf(Phase.IDLE)
        private set
    val phaseLabel get() = when (phase) {
        Phase.IDLE -> null
        Phase.CONSENT -> "等待授权"
        Phase.STARTING -> "启动录制"
        Phase.RECORDING -> "● 录制中"
        Phase.SAVING -> "保存中"
    }
    var notice by mutableStateOf("")
        private set
    var hasClip by mutableStateOf(latestFile.isFile)
        private set
    var shot by mutableStateOf(PianoRecordingShot.HEAD)
        private set
    val recitalFrame = PianoRecordingFrame()

    fun select(next: PianoRecordingShot) {
        if (phase == Phase.IDLE) shot = next
    }

    fun request(context: Context) {
        if (phase != Phase.IDLE) return
        phase = Phase.CONSENT
        notice = ""
        runCatching { open(context, PianoRecordingConsentActivity::class.java) }.onFailure {
            Log.w(RECORDING_TAG, "Could not open recording consent", it)
            idle("无法打开录制授权。")
        }
    }

    fun cancelled() {
        if (phase == Phase.CONSENT) idle("录制授权未通过。")
    }

    fun authorized(activity: Activity, resultCode: Int, data: Intent) {
        if (phase != Phase.CONSENT) return
        phase = Phase.STARTING
        val start = PianoRecordingService.startIntent(activity, resultCode, data, shot)
        runCatching { activity.startForegroundService(start) }.onFailure {
            Log.w(RECORDING_TAG, "Could not start capture service", it)
            idle("系统未能启动录制。")
        }
    }

    fun stop(context: Context) {
        if (phase != Phase.RECORDING) return
        phase = Phase.SAVING
        runCatching { context.startService(PianoRecordingService.stopIntent(context)) }.onFailure {
            Log.w(RECORDING_TAG, "Could not send stop to capture service", it)
            phase = Phase.RECORDING
            notice = "无法停止录制，请从系统的录制通知停止。"
        }
    }

    fun recording() {
        if (phase == Phase.STARTING) phase = Phase.RECORDING
    }

    fun saving() {
        phase = Phase.SAVING
        notice = ""
    }

    fun idle(message: String) {
        phase = Phase.IDLE
        notice = message
        hasClip = latestFile.isFile
    }

    fun share(context: Context) {
        if (!latestFile.isFile) return
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${app.packageName}.recordings", latestFile)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "video/mp4"
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newUri(context.contentResolver, latestFile.name, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, "分享录制").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            Log.w(RECORDING_TAG, "Could not open share sheet", it)
            notice = "无法打开文件分享。"
        }
    }

    private fun open(context: Context, activity: Class<out Activity>) {
        val intent = Intent(context, activity)
        if (context !is Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }
}

@Composable
internal fun PianoRecordingControls(recording: PianoRecording, replay: () -> Unit) {
    val context = LocalContext.current
    val phase = recording.phase
    SheetSection("录制视角") {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (shot in PianoRecordingShot.entries) {
                SheetMenuButton(shot.label, emphasized = recording.shot == shot,
                    enabled = phase == PianoRecording.Phase.IDLE && recording.shot != shot) { recording.select(shot) }
            }
        }
        if (phase != PianoRecording.Phase.IDLE) SheetNote("结束录制后可更换视角。")
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val active = phase == PianoRecording.Phase.RECORDING
        SheetMenuButton(if (active) "结束录制" else recording.phaseLabel ?: "开始录制",
            emphasized = true, recording = active, enabled = phase == PianoRecording.Phase.IDLE || active) {
            if (active) recording.stop(context) else recording.request(context)
        }
        if (recording.hasClip) {
            SheetMenuButton("查看回放", onClick = replay)
            SheetMenuButton("分享 MP4") { recording.share(context) }
        }
    }
    SheetNote(recording.notice.ifEmpty {
        if (phase == PianoRecording.Phase.RECORDING) "● 录制中 · ${recording.shot.label} · 应用声音"
        else "录制包含应用声音"
    })
}

class PianoRecordingConsentActivity : Activity() {
    private val recording get() = (application as PianoApplication).recording

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestProjection()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), AUDIO_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code != AUDIO_REQUEST) return
        if (grants.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestProjection()
        else {
            recording.idle("请允许音频权限，才能录下应用琴声。")
            finish()
        }
    }

    private fun requestProjection() {
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val config = MediaProjectionConfig.createConfigForDefaultDisplay()
            @Suppress("DEPRECATION")
            startActivityForResult(manager.createScreenCaptureIntent(config), CONSENT_REQUEST)
        } catch (error: Exception) {
            Log.w(RECORDING_TAG, "Screen capture prompt unavailable", error)
            recording.idle("此设备暂时无法打开录屏授权。")
            finish()
        }
    }

    @Deprecated("Receives the result of the system MediaProjection prompt")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != CONSENT_REQUEST) return
        if (resultCode == RESULT_OK && data != null) {
            recording.authorized(this, resultCode, data)
        } else {
            recording.cancelled()
        }
        finish()
    }

    override fun onDestroy() {
        if (isFinishing) recording.cancelled()
        super.onDestroy()
    }

    private companion object {
        const val CONSENT_REQUEST = 1
        const val AUDIO_REQUEST = 2
    }
}

