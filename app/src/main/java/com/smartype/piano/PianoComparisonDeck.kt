package com.smartype.piano

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.BlendingMode
import com.pico.spatial.core.ecs.resource.MaterialCullingMode
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.Resource
import com.pico.spatial.core.ecs.resource.TextureResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Vector3
import org.json.JSONObject
import kotlin.math.ceil

/** Registered note surfaces. Wide switches carry a standard-width surface and guide. */
internal class PianoComparisonDeck(context: Context, private val parent: Entity, lesson: Lesson) : AutoCloseable {
    private data class Point(val x: Float, val z: Float)
    private class Footprint(val points: List<Point>) {
        val left = points.minOf(Point::x)
        val right = points.maxOf(Point::x)
        val front = points.maxOf(Point::z)
        val back = points.minOf(Point::z)
        val width get() = right - left
        val depth get() = front - back
        val x get() = (left + right) / 2f
        val z get() = (front + back) / 2f
    }

    private val resources = mutableListOf<Resource>()
    private val entities = mutableListOf<ModelEntity>()
    private val footprints = context.assets.open("comparison-geometry.json").bufferedReader().use {
        val data = JSONObject(it.readText())
        data.keys().asSequence().associateWith { code ->
            val polygon = data.getJSONArray(code)
            Footprint(List(polygon.length()) { i ->
                val point = polygon.getJSONArray(i)
                Point(point.getDouble(0).toFloat(), point.getDouble(1).toFloat())
            })
        }
    }
    private val bounds = Footprint(footprints.values.flatMap(Footprint::points))
    private val overlays: Map<Practice, ModelEntity>
    private val target: ModelEntity
    private val wrong: ModelEntity
    private val pressed: ModelEntity
    private var active: Practice? = null

    init {
        try {
            val mesh = keep(MeshResource.createPlane(bounds.width, bounds.depth))
            overlays = Practice.comparisons.associateWith { practice ->
                val artwork = artwork(lesson.scoreFor(practice))
                plate("Layout.${practice.assetId}", mesh, coating(artwork, Color4(1f, 1f, 1f, 1f))).also {
                    it.pose.position = Vector3(bounds.x, .0071f, bounds.z)
                }
            }
            val markerMesh = keep(MeshResource.createPlane(1f, 1f))
            target = marker("Target", markerMesh, Color4(.38f, .85f, 1f, 1f))
            wrong = marker("WrongKey", markerMesh, Color4(1f, .46f, .21f, 1f))
            pressed = marker("PressedKey", markerMesh, Color4(.60f, 1f, .76f, .88f))
        } catch (error: Exception) {
            close()
            throw error
        }
    }

    private fun <T : Resource> keep(resource: T): T {
        resources.add(resource)
        resource.toGlobal()
        return resource
    }

    private fun coating(bitmap: Bitmap, color: Color4): UnlitMaterial {
        val texture = try { keep(TextureResource.create(bitmap)) } finally { bitmap.recycle() }
        return keep(UnlitMaterial.create()).apply {
            setBlendingMode(BlendingMode.TRANSPARENT)
            setBaseColor(color)
            setBaseColorTexture(texture)
            setDepthWrite(false)
            setCullingMode(MaterialCullingMode.NONE)
        }
    }

    private fun plate(name: String, mesh: MeshResource, material: UnlitMaterial): ModelEntity =
        ModelEntity(mesh, material).apply {
            entities.add(this)
            setName(name)
            enabled = false
            pose.eulerAngles = EulerAngles(-90f, 0f, 0f)
            check(parent.addChild(this))
        }

    private fun artwork(score: Score): Bitmap {
        val pixelsPerMeter = 4800f
        val bitmap = Bitmap.createBitmap(ceil(bounds.width * pixelsPerMeter).toInt(),
            ceil(bounds.depth * pixelsPerMeter).toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val sx = bitmap.width / bounds.width
        val sy = bitmap.height / bounds.depth
        for (code in score.keys.keys + "Space") {
            val key = score.keys[code]
            val cap = footprints.getValue(code)
            val path = Path()
            for ((index, point) in cap.points.withIndex()) {
                val x = (point.x - bounds.left) * sx
                val y = (point.z - bounds.back) * sy
                if (index == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            val dark = key == null || '#' in key.note || 'b' in key.note
            paint.color = when {
                key == null -> 0xff584526.toInt()
                key.midi < 48 -> if (dark) 0xff274b54.toInt() else 0xffcee5e6.toInt()
                key.midi >= 72 -> if (dark) 0xff493f61.toInt() else 0xffe2deee.toInt()
                dark -> 0xff243d53.toInt()
                else -> 0xffd9e4e9.toInt()
            }
            canvas.drawPath(path, paint)
            val x = (cap.x - bounds.left) * sx
            val y = (cap.z - bounds.back) * sy
            paint.color = if (dark) 0xfff6f7fc.toInt() else 0xff17263b.toInt()
            paint.textAlign = Paint.Align.CENTER
            paint.typeface = Typeface.DEFAULT_BOLD
            paint.textSize = .0048f * sy
            canvas.drawText(key?.pitch ?: "延音踏板", x, y + if (key == null) paint.textSize * .33f else 0f, paint)
            if (key != null) {
                paint.typeface = Typeface.DEFAULT
                paint.textSize = .0027f * sy
                canvas.drawText(key.physicalLabel, x, y + .004f * sy, paint)
            }
        }
        return bitmap
    }

    private fun marker(name: String, mesh: MeshResource, color: Color4): ModelEntity {
        val bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawRoundRect(5f, 5f, 91f, 91f, 14f, 14f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = -1
            style = Paint.Style.STROKE
            strokeWidth = 8f
        })
        return plate(name, mesh, coating(bitmap, color))
    }

    private fun show(marker: ModelEntity, code: String?, height: Float) {
        val cap = code?.let(footprints::get)
        val visible = cap != null
        if (marker.enabled != visible) marker.enabled = visible
        if (cap != null) {
            marker.pose.position = Vector3(cap.x, height, cap.z)
            marker.pose.scaleVector = Vector3(cap.width, cap.depth, 1f)
        }
    }

    fun update(practice: Practice, state: GuideState, travel: Map<String, Float>) {
        val next = practice.takeIf(Practice::comparison)
        if (active != next) {
            active?.let { overlays.getValue(it).enabled = false }
            active = next
            next?.let { overlays.getValue(it).enabled = true }
            if (next == null) clear()
        }
        if (next == null) return
        show(target, state.targets.firstOrNull()?.note?.key?.code, .0076f)
        show(wrong, state.wrong, .0078f)
        show(pressed, travel.entries.maxByOrNull { it.value }?.key, .0080f)
    }

    fun clear() {
        target.enabled = false
        wrong.enabled = false
        pressed.enabled = false
    }

    override fun close() {
        entities.asReversed().forEach(ModelEntity::destroy)
        entities.clear()
        resources.asReversed().forEach(Resource::close)
        resources.clear()
    }
}
