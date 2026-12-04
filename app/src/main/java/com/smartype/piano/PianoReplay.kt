package com.smartype.piano

import android.media.MediaPlayer
import android.util.Log
import android.view.Surface
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.VideoComponent
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.SurfaceRenderTexture
import com.pico.spatial.core.ecs.resource.VideoMaterial
import com.pico.spatial.core.ecs.video.VideoDimensionMode
import com.pico.spatial.core.math.Vector3
import java.io.File
import kotlinx.coroutines.delay

internal class PianoReplay(
    private val sheet: Entity,
    private val sheetWidth: Float,
    private val sheetHeight: Float,
) : AutoCloseable {
    private var player: MediaPlayer? = null
    private var picture: Entity? = null
    private var mesh: MeshResource? = null
    private var material: VideoMaterial? = null
    private var texture: SurfaceRenderTexture? = null
    private var surface: Surface? = null
    private var viewport: Rect? = null
    private var aspect = 16f / 9f
    private var completed = false
    private var foreground = false
    var duration by mutableIntStateOf(0)
        private set
    var position by mutableIntStateOf(0)
        private set
    var playing by mutableStateOf(false)
        private set
    var message by mutableStateOf("正在载入录制…")
        private set

    fun open(file: File) {
        if (!file.isFile) {
            message = "没有已保存的录制。"
            return
        }
        playSafely {
            val media = MediaPlayer().also { player = it }
            file.inputStream().use { media.setDataSource(it.fd) }

            val videoTexture = SurfaceRenderTexture().also { texture = it }
            videoTexture.toGlobal()
            val output = checkNotNull(videoTexture.acquireSurface()).also { surface = it }
            check(output.isValid)
            val videoMaterial = VideoMaterial(BlendingMode.OPAQUE, VideoDimensionMode.MONO, MaterialCullingMode.NONE)
                .also { material = it }
            videoMaterial.toGlobal()
            videoMaterial.bindSurfaceRenderTexture(videoTexture)
            val plane = MeshResource.createPlane(1f, 1f).also { mesh = it }
            plane.toGlobal()
            val entity = Entity().also { picture = it }
            entity.setName("RecordingOnSheet")
            entity.enabled = false
            entity.components.set(VideoComponent(plane, videoMaterial))
            check(sheet.addChild(entity))
            media.setSurface(output)
            media.setOnVideoSizeChangedListener { source, width, height ->
                if (player === source && width > 0 && height > 0) {
                    aspect = width.toFloat() / height
                    placePicture()
                }
            }
            media.setOnPreparedListener { source ->
                if (player === source) playSafely {
                    duration = source.duration
                    check(duration > 0)
                    if (source.videoWidth > 0 && source.videoHeight > 0) {
                        aspect = source.videoWidth.toFloat() / source.videoHeight
                    }
                    placePicture()
                    message = ""
                    if (foreground) {
                        source.start()
                        playing = true
                    }
                }
            }
            media.setOnInfoListener { source, what, _ ->
                if (player === source && what == MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) {
                    Log.i(RECORDING_TAG, "Playback rendered on score sheet duration=${duration}ms")
                }
                false
            }
            media.setOnCompletionListener { source ->
                if (player === source) {
                    playing = false
                    completed = true
                    position = duration
                }
            }
            media.setOnErrorListener { source, what, extra ->
                if (player === source) fail("MediaPlayer $what/$extra")
                true
            }
            media.prepareAsync()
        }
    }

    fun layout(bounds: Rect) {
        viewport = bounds
        placePicture()
    }

    private fun placePicture() {
        if (duration <= 0) return
        val bounds = viewport ?: return
        val entity = picture ?: return
        if (bounds.width <= 0 || bounds.height <= 0) return
        val width = minOf(bounds.width * sheetWidth, bounds.height * sheetHeight * aspect)
        entity.pose.position = Vector3((bounds.center.x - .5f) * sheetWidth, (.5f - bounds.center.y) * sheetHeight, .003f)
        entity.pose.scaleVector = Vector3(width, width / aspect, 1f)
        entity.enabled = true
    }

    fun toggle() {
        val media = player ?: return
        if (duration <= 0) return
        if (playing) pause()
        else playSafely {
            if (completed) {
                media.seekTo(0, MediaPlayer.SEEK_CLOSEST)
                completed = false
                position = 0
            }
            media.start()
            playing = true
        }
    }

    fun foreground(active: Boolean) {
        foreground = active
        if (!active) pause()
    }

    private fun pause() {
        if (!playing) return
        playSafely {
            player?.pause()
            playing = false
            tick()
        }
    }

    fun skip(offset: Int) = seek((position + offset).coerceIn(0, duration))

    private fun seek(target: Int) {
        val media = player ?: return
        if (duration <= 0) return
        playSafely {
            media.seekTo(target.toLong(), MediaPlayer.SEEK_CLOSEST)
            position = target
            completed = target == duration
        }
    }

    fun tick() {
        if (duration > 0 && !completed) playSafely {
            player?.let { position = it.currentPosition.coerceIn(0, duration) }
        }
    }

    private inline fun playSafely(block: () -> Unit) {
        try {
            block()
        } catch (error: Exception) {
            fail("Could not play on score sheet", error)
        }
    }

    private fun fail(detail: String, error: Exception? = null) {
        Log.w(RECORDING_TAG, detail, error)
        close()
        message = "无法播放这段录制。"
    }

    override fun close() {
        player?.release()
        player = null
        surface?.release()
        surface = null
        picture?.destroy()
        picture = null
        material?.close()
        material = null
        mesh?.close()
        mesh = null
        texture?.close()
        texture = null
        viewport = null
        duration = 0
        position = 0
        playing = false
        completed = false
        message = "正在载入录制…"
    }
}

@Composable
internal fun PianoReplayPanel(replay: PianoReplay, recording: PianoRecording, modifier: Modifier) {
    DisposableEffect(replay) {
        replay.open(recording.latestFile)
        onDispose(replay::close)
    }
    LaunchedEffect(replay.playing) {
        while (replay.playing) {
            replay.tick()
            delay(250)
        }
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box(Modifier.fillMaxWidth().weight(1f)
            .background(if (replay.message.isEmpty()) Color(0xFF191C1A) else Color.Transparent)
            .onGloballyPositioned { coordinates ->
                val root = coordinates.findRootCoordinates().size
                if (root.width > 0 && root.height > 0) {
                    val bounds = coordinates.boundsInRoot()
                    replay.layout(Rect(bounds.left / root.width, bounds.top / root.height,
                        bounds.right / root.width, bounds.bottom / root.height))
                }
            }, contentAlignment = Alignment.Center) {
            if (replay.message.isNotEmpty()) SheetNote(replay.message)
        }
        if (replay.duration > 0) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                SheetMenuButton(if (replay.playing) "暂停" else "播放", emphasized = true, onClick = replay::toggle)
                SheetMenuButton("−10 秒") { replay.skip(-10_000) }
                SheetMenuButton("＋10 秒") { replay.skip(10_000) }
                SheetNote("${playbackTime(replay.position)} / ${playbackTime(replay.duration)}")
            }
        }
    }
}

private fun playbackTime(millis: Int): String {
    val seconds = millis / 1000
    return "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
}
