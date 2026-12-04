package com.smartype.piano

import android.content.res.AssetManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.tracking.hand.HandJoint
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLongArray

/** Performance inputs shared with the fixed recording renderer, in keyboard-local coordinates. */
internal class PianoRecordingFrame {
    data class Hands(val at: Long, val poses: List<PianoRecordingHand>)

    private val notes = AtomicLongArray(128)
    @Volatile private var hands: Hands? = null
    @Volatile var active = false
        private set

    fun start() {
        for (index in 0 until notes.length()) notes.set(index, 0)
        hands = null
        active = true
    }

    fun stop() {
        active = false
        hands = null
    }

    fun note(midi: Int) {
        if (active && midi in 0 until notes.length()) notes.set(midi, System.nanoTime())
    }

    fun noteAge(midi: Int, now: Long) = now - notes.get(midi)

    fun updateHands(snapshot: PianoHandSnapshot, keyboard: Entity) {
        val native = snapshot.frame ?: return
        val last = hands?.at ?: 0
        if (native.received - last < 30_000_000L) return
        val joints = PianoHand.entries.mapNotNull { hand ->
            val sample = native.hand(hand) ?: return@mapNotNull null
            val wrist = sample.joints[HandJoint.Index.WRIST.ordinal] ?: return@mapNotNull null
            val local = keyboard.convertPositionFrom(wrist, null)
            if (local.x !in -.24f.. .24f || local.y !in -.04f.. .22f || local.z !in -.19f.. .22f) return@mapNotNull null
            PianoRecordingHand(hand, sample.joints.map { it?.let { point -> keyboard.convertPositionFrom(point, null) } })
        }
        hands = Hands(native.received, joints)
    }

    fun hands(now: Long): List<PianoRecordingHand> = hands?.takeIf { now - it.at in 0..135_000_000L }?.poses.orEmpty()
}

/** The authored recital view is composited to the encoder Surface independently of head pose. */
internal class PianoRecordingView(
    assets: AssetManager,
    asset: String,
    private val surface: Surface,
    private val frame: PianoRecordingFrame,
    private val handler: Handler,
    private val onError: (Exception) -> Unit,
) : AutoCloseable {
    private val image = assets.open("recording/$asset.jpg").use { checkNotNull(BitmapFactory.decodeStream(it)) }
    private val view = assets.open("recording/$asset.json").bufferedReader().use { JSONObject(it.readText()) }
    private val projection = view.getJSONArray("projection").let { rows ->
        Array(4) { row -> FloatArray(4) { column -> rows.getJSONArray(row).getDouble(column).toFloat() } }
    }
    private val raster = PianoRecordingHandRaster(WIDTH, HEIGHT, projection, loadRecordingDepth(assets, asset))
    private val handMesh = PianoRecordingHandMesh(raster)
    private val handLayer = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
    private val handBounds = Rect()
    private val keyCenters = view.getJSONObject("notes").let { notes ->
        notes.keys().asSequence().associate { key ->
            val point = notes.getJSONArray(key)
            key.toInt() to PointF(point.getDouble(0).toFloat(), point.getDouble(1).toFloat())
        }
    }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bounds = Rect(0, 0, WIDTH, HEIGHT)
    private val near = asset == "side"
    private var nextFrame = 0L
    private val draw = object : Runnable {
        override fun run() {
            try {
                val canvas = surface.lockHardwareCanvas()
                try {
                    render(canvas, System.nanoTime())
                } finally {
                    surface.unlockCanvasAndPost(canvas)
                }
                nextFrame = maxOf(nextFrame + 33, SystemClock.uptimeMillis())
                handler.postAtTime(this, nextFrame)
            } catch (error: Exception) {
                onError(error)
            }
        }
    }

    fun start() {
        frame.start()
        nextFrame = SystemClock.uptimeMillis()
        handler.post(draw)
    }

    override fun close() {
        handler.removeCallbacks(draw)
        frame.stop()
    }

    private fun render(canvas: Canvas, now: Long) {
        canvas.scale(canvas.width.toFloat() / WIDTH, canvas.height.toFloat() / HEIGHT)
        paint.alpha = 255
        canvas.drawBitmap(image, null, bounds, paint)
        for ((note, point) in keyCenters) {
            val age = frame.noteAge(note, now)
            if (age !in 0..220_000_000L) continue
            val intensity = 1f - age / 220_000_000f
            paint.color = Color.argb((intensity * 120).toInt(), 255, 184, 92)
            canvas.drawCircle(point.x, point.y, if (near) 10f else 5f, paint)
            paint.color = Color.argb((intensity * 255).toInt(), 255, 221, 165)
            canvas.drawCircle(point.x, point.y, if (near) 3.3f else 1.6f, paint)
        }
        raster.clear()
        frame.hands(now).forEach(handMesh::draw)
        val visible = raster.bounds ?: return
        handBounds.set(visible.left, visible.top, visible.right, visible.bottom)
        handLayer.setPixels(raster.pixels, visible.top * WIDTH + visible.left, WIDTH, visible.left, visible.top,
            handBounds.width(), handBounds.height())
        paint.alpha = 255
        canvas.drawBitmap(handLayer, handBounds, handBounds, paint)
    }

    companion object {
        const val WIDTH = 960
        const val HEIGHT = 540

        private fun loadRecordingDepth(assets: AssetManager, shot: String): ShortArray {
            val bytes = assets.open("recording/$shot.depth").use { it.readBytes() }
            check(bytes.size == WIDTH * HEIGHT * 2) { "Invalid depth map for recording camera $shot" }
            val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
            return ShortArray(WIDTH * HEIGHT).also { buffer.get(it) }
        }
    }
}
