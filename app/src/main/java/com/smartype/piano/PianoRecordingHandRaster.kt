package com.smartype.piano

import com.pico.spatial.core.math.Vector3
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

/** Depth-composites the two small hand meshes over the pre-rendered fixed camera. */
internal class PianoRecordingHandRaster(
    private val width: Int,
    private val height: Int,
    private val projection: Array<FloatArray>,
    private val scenery: ShortArray,
) {
    data class Vertex(val x: Float, val y: Float, val inverseDepth: Float, val light: Float, val color: Int, val opacity: Float = 1f)
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

    val pixels = IntArray(width * height)
    private val inverseDepth = FloatArray(width * height)
    private var left = width
    private var top = height
    private var right = 0
    private var bottom = 0
    val bounds: Bounds? get() = if (left < right && top < bottom) Bounds(left, top, right, bottom) else null

    init { require(scenery.size == width * height) }

    fun clear() {
        for (row in top until bottom) {
            Arrays.fill(pixels, row * width + left, row * width + right, 0)
            Arrays.fill(inverseDepth, row * width + left, row * width + right, 0f)
        }
        left = width
        top = height
        right = 0
        bottom = 0
    }

    fun vertex(point: Vector3, normal: Vector3, color: Int, opacity: Float): Vertex? {
        fun transform(row: Int): Float {
            val m = projection[row]
            // Convert the app's Y-up coordinates to the Blender stage's Z-up coordinates.
            return m[0] * point.x - m[1] * point.z + m[2] * point.y + m[3]
        }
        val w = transform(3)
        if (!w.isFinite() || w <= .025f) return null
        val x = (transform(0) / w + 1f) * width * .5f
        val y = (1f - transform(1) / w) * height * .5f
        if (!x.isFinite() || !y.isFinite()) return null
        val key = normal.dot(LIGHT).coerceAtLeast(0f)
        val rim = normal.dot(FILL).coerceAtLeast(0f)
        return Vertex(x, y, 1f / w, .65f + .30f * key + .12f * rim, color, opacity)
    }

    fun triangle(a: Vertex?, b: Vertex?, c: Vertex?) {
        if (a == null || b == null || c == null) return
        val area = edge(a, b, c.x, c.y)
        if (abs(area) < .0001f) return

        val minX = floor(minOf(a.x, b.x, c.x)).toInt().coerceAtLeast(0)
        val maxX = ceil(maxOf(a.x, b.x, c.x)).toInt().coerceAtMost(width)
        val minY = floor(minOf(a.y, b.y, c.y)).toInt().coerceAtLeast(0)
        val maxY = ceil(maxOf(a.y, b.y, c.y)).toInt().coerceAtMost(height)
        if (minX >= maxX || minY >= maxY) return

        val red = (a.color shr 16) and 255
        val green = (a.color shr 8) and 255
        val blue = a.color and 255
        val stepA = (b.y - c.y) / area
        val stepB = (c.y - a.y) / area
        for (y in minY until maxY) {
            var wa = edge(b, c, minX + .5f, y + .5f) / area
            var wb = edge(c, a, minX + .5f, y + .5f) / area
            for (x in minX until maxX) {
                val wc = 1f - wa - wb
                if (wa >= 0f && wb >= 0f && wc >= 0f) {
                    val pixel = y * width + x
                    val depth = wa * a.inverseDepth + wb * b.inverseDepth + wc * c.inverseDepth
                    val sceneryMm = scenery[pixel].toInt() and 0xffff
                    // A small tolerance absorbs the quantization of the exported camera Z.
                    val opacity = wa * a.opacity + wb * b.opacity + wc * c.opacity
                    if (opacity >= .005f && depth > inverseDepth[pixel] && depth * (sceneryMm + 2) >= 1000f) {
                        val brightness = wa * a.light + wb * b.light + wc * c.light
                        pixels[pixel] = (tint(255, opacity) shl 24) or (tint(red, brightness) shl 16) or
                            (tint(green, brightness) shl 8) or tint(blue, brightness)
                        inverseDepth[pixel] = depth
                        left = minOf(left, x)
                        top = minOf(top, y)
                        right = maxOf(right, x + 1)
                        bottom = maxOf(bottom, y + 1)
                    }
                }
                wa += stepA
                wb += stepB
            }
        }
    }

    private companion object {
        val LIGHT = Vector3(-.33f, .86f, .39f)
        val FILL = Vector3(.81f, .35f, .47f)
        fun tint(channel: Int, brightness: Float) = (channel * brightness).roundToInt().coerceAtMost(255)
        fun edge(a: Vertex, b: Vertex, x: Float, y: Float) = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
    }
}
