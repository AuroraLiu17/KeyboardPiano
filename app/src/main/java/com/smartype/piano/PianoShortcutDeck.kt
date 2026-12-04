package com.smartype.piano

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import kotlin.math.ceil

internal class PianoShortcutDeck(parent: Entity, private val model: Entity) : AutoCloseable {
    private class Cap(entity: Entity) {
        private val pose = entity.pose
        val rest = pose.position.let { Vector3(it.x, it.y, it.z) }
        private var travel = 0f

        fun place(next: Float) {
            if (next == travel) return
            travel = next
            pose.position = Vector3(rest.x, rest.y - .0008f * next, rest.z)
        }
    }

    private val caps = PianoShortcut.entries.associateWith { key ->
        Cap(model.getChildren().single { it.getName() == "FunctionCap_${key.name}" })
    }
    private val mesh = MeshResource.createPlane(1f, 1f).apply { toGlobal() }
    private val material = UnlitMaterial.create().apply {
        toGlobal()
        setBlendingMode(BlendingMode.TRANSPARENT)
        setCullingMode(MaterialCullingMode.NONE)
        setDepthWrite(false)
    }
    private val card = ModelEntity(mesh, material).apply {
        setName("ShortcutFeedback")
        enabled = false
        pose.eulerAngles = EulerAngles(-37f, 0f, 0f)
    }
    private var texture: TextureResource? = null
    private var message: String? = null
    private var width = .043f
    private var opacity = 0f

    init {
        try {
            check(parent.addChild(model) && parent.addChild(card))
        } catch (error: Exception) {
            card.destroy()
            material.close()
            mesh.close()
            throw error
        }
    }

    fun update(travel: Map<String, Float>, hint: PianoShortcutHint?, now: Long) {
        for ((key, cap) in caps) cap.place(travel[key.name] ?: 0f)
        val (alpha, rise) = hint?.appearance(now) ?: (0f to 0f)
        if (hint == null || alpha <= 0f) {
            hide()
            return
        }
        if (hint.text != message) updateTexture(hint.text)
        val rest = caps.getValue(hint.key).rest
        val x = rest.x.coerceIn(-.137f + width / 2, .137f - width / 2)
        card.pose.position = Vector3(x, rest.y + .023f - .003f * (1f - rise), rest.z - .027f)
        if (alpha != opacity) {
            material.setBaseColor(Color4(1f, 1f, 1f, alpha))
            opacity = alpha
        }
        if (!card.enabled) card.enabled = true
    }

    fun clear() {
        caps.values.forEach { it.place(0f) }
        hide()
    }

    private fun hide() {
        if (card.enabled) card.enabled = false
    }

    private fun updateTexture(text: String) {
        val pixels = 12000f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            textSize = .00655f * pixels
        }
        val w = ceil(maxOf(.043f * pixels, paint.measureText(text) + .016f * pixels)).toInt()
        val h = ceil(.0161f * pixels).toInt()
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        paint.color = 0xff84988d.toInt()
        canvas.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), 36f, 36f, paint)
        paint.color = 0xff33453e.toInt()
        canvas.drawRoundRect(5f, 5f, w - 5f, h - 5f, 33f, 33f, paint)
        paint.color = 0xffcbd9c8.toInt()
        canvas.drawRoundRect(48f, h / 2f - 35f, 62f, h / 2f + 35f, 7f, 7f, paint)
        paint.color = 0xfff5f7e9.toInt()
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(text, w / 2f + 24f, h / 2f - (paint.ascent() + paint.descent()) / 2, paint)
        val next = try { TextureResource.create(bitmap).apply { toGlobal() } } finally { bitmap.recycle() }
        try { material.setBaseColorTexture(next) } catch (error: Exception) { next.close(); throw error }
        texture?.close()
        texture = next
        message = text
        width = w / pixels
        card.pose.scaleVector = Vector3(width, .0161f, 1f)
    }

    override fun close() {
        card.destroy()
        model.destroy()
        texture?.close()
        material.close()
        mesh.close()
    }
}
