package com.smartype.piano

import com.pico.spatial.core.math.Vector3
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sqrt

/** Extracts the outside of a smooth distance field. Overlapping construction volumes have no visible seams. */
internal class PianoRecordingHandSurface(private val raster: PianoRecordingHandRaster) {
    private var origin = Vector3(0f, 0f, 0f)
    private var columns = 0
    private var rows = 0
    private var slices = 0
    private var density = FloatArray(0)
    private var vertices = arrayOfNulls<PianoRecordingHandRaster.Vertex>(0)
    private val layerSize get() = columns * rows

    fun begin(points: List<Vector3>, padding: Vector3) {
        val lower = Vector3(points.minOf { it.x }, points.minOf { it.y }, points.minOf { it.z }) - padding
        val upper = Vector3(points.maxOf { it.x }, points.maxOf { it.y }, points.maxOf { it.z }) + padding
        origin = Vector3(gridFloor(lower.x), gridFloor(lower.y), gridFloor(lower.z))
        columns = ceil((upper.x - origin.x) / STEP).toInt() + 1
        rows = ceil((upper.y - origin.y) / STEP).toInt() + 1
        slices = ceil((upper.z - origin.z) / STEP).toInt() + 1

        val size = layerSize * slices
        if (density.size < size) {
            density = FloatArray(size)
            vertices = arrayOfNulls(size)
        }
        density.fill(1f, 0, size)
        vertices.fill(null, 0, size)
    }

    fun capsule(start: Vector3, end: Vector3, startRadius: Float, endRadius: Float, squash: Float, blend: Float) {
        val limit = maxOf(startRadius, endRadius) + blend + 2f * STEP
        val lower = Vector3(minOf(start.x, end.x) - limit, minOf(start.y, end.y) - limit, minOf(start.z, end.z) - limit)
        val upper = Vector3(maxOf(start.x, end.x) + limit, maxOf(start.y, end.y) + limit, maxOf(start.z, end.z) + limit)
        val vx = end.x - start.x
        val vy = (end.y - start.y) * squash
        val vz = end.z - start.z
        val inverseLength = 1f / (vx * vx + vy * vy + vz * vz).coerceAtLeast(.00000001f)
        paint(lower, upper, blend) { x, y, z ->
            val dx = x - start.x
            val dy = (y - start.y) * squash
            val dz = z - start.z
            val t = ((dx * vx + dy * vy + dz * vz) * inverseLength).coerceIn(0f, 1f)
            val nx = dx - vx * t
            val ny = dy - vy * t
            val nz = dz - vz * t
            sqrt(nx * nx + ny * ny + nz * nz) - mix(startRadius, endRadius, t)
        }
    }

    fun ellipsoid(center: Vector3, radius: Vector3, blend: Float) {
        val margin = blend + 2f * STEP
        val bounds = radius + Vector3(margin, margin, margin)
        val ix = 1f / radius.x
        val iy = 1f / radius.y
        val iz = 1f / radius.z
        paint(center - bounds, center + bounds, blend) { x, y, z ->
            val nx = (x - center.x) * ix
            val ny = (y - center.y) * iy
            val nz = (z - center.z) * iz
            val k0Squared = nx * nx + ny * ny + nz * nz
            val dx = nx * ix
            val dy = ny * iy
            val dz = nz * iz
            val k1 = sqrt(dx * dx + dy * dy + dz * dz)
            if (k1 <= .0001f) -minOf(radius.x, radius.y, radius.z)
            else (k0Squared - sqrt(k0Squared)) / k1
        }
    }

    private inline fun paint(lower: Vector3, upper: Vector3, blend: Float, distance: (Float, Float, Float) -> Float) {
        val xRange = gridRange(lower.x, upper.x, origin.x, columns)
        val yRange = gridRange(lower.y, upper.y, origin.y, rows)
        val zRange = gridRange(lower.z, upper.z, origin.z, slices)
        val stride = layerSize
        for (z in zRange) for (y in yRange) {
            val pz = origin.z + z * STEP
            val py = origin.y + y * STEP
            val row = z * stride + y * columns
            for (x in xRange) {
                val index = row + x
                val next = distance(origin.x + x * STEP, py, pz)
                val current = density[index]
                val overlap = (blend - kotlin.math.abs(next - current)).coerceAtLeast(0f)
                density[index] = minOf(next, current) - overlap * overlap / (4f * blend)
            }
        }
    }

    fun draw(wrist: Vector3, right: Vector3, up: Vector3, forward: Vector3, scale: Float) {
        val layer = layerSize
        val offsets = intArrayOf(0, 1, columns, columns + 1, layer, layer + 1, layer + columns, layer + columns + 1)
        val corners = FloatArray(8)
        for (z in 0 until slices - 1) for (y in 0 until rows - 1) {
            val start = z * layer + y * columns
            var previousFace = faceSigns(start, layer)
            for (x in 0 until columns - 1) {
                val index = start + x
                // Adjacent cells share four grid corners. Only load all eight for surface cells.
                val nextFace = faceSigns(index + 1, layer)
                val signs = previousFace or (nextFace shl 1)
                previousFace = nextFace
                if (signs == 0 || signs == 255) continue
                for (corner in offsets.indices) corners[corner] = density[index + offsets[corner]]

                val intersection = averageCrossings(signs, corners)
                val localX = origin.x + (x + intersection.x) * STEP
                val localY = origin.y + (y + intersection.y) * STEP
                val localZ = origin.z + (z + intersection.z) * STEP
                val position = wrist + right * localX + up * localY + forward * localZ
                val gradient = gradient(corners, intersection)
                val normal = right * gradient.x + up * gradient.y + forward * gradient.z
                val length = normal.length()
                val fade = ((localZ / scale + .056f) / .045f).coerceIn(0f, 1f)
                val opacity = fade * fade * (3f - 2f * fade)
                vertices[index] = raster.vertex(position, if (length > .00001f) normal * (1f / length) else up, SKIN, opacity)

                val negative = corners[0] < 0f
                if (y > 0 && z > 0 && (corners[1] < 0f) != negative) quad(index, columns, layer)
                if (x > 0 && z > 0 && (corners[2] < 0f) != negative) quad(index, 1, layer)
                if (x > 0 && y > 0 && (corners[4] < 0f) != negative) quad(index, 1, columns)
            }
        }
    }

    private fun faceSigns(index: Int, layer: Int): Int =
        (if (density[index] < 0f) 1 else 0) or
            (if (density[index + columns] < 0f) 4 else 0) or
            (if (density[index + layer] < 0f) 16 else 0) or
            (if (density[index + layer + columns] < 0f) 64 else 0)

    private fun quad(index: Int, a: Int, b: Int) {
        val top = vertices[index]
        val left = vertices[index - a]
        val right = vertices[index - b]
        val bottom = vertices[index - a - b]
        raster.triangle(top, left, bottom)
        raster.triangle(top, bottom, right)
    }

    private companion object {
        const val STEP = .0032f
        const val SKIN = 0xcfa48c
        val AXIS_BITS = intArrayOf(1, 2, 4)

        fun gridFloor(value: Float) = floor(value / STEP) * STEP
        fun gridRange(min: Float, max: Float, start: Float, count: Int) =
            floor((min - start) / STEP).toInt().coerceAtLeast(0)..
                ceil((max - start) / STEP).toInt().coerceAtMost(count - 1)

        fun averageCrossings(signs: Int, values: FloatArray): Vector3 {
            var x = 0f
            var y = 0f
            var z = 0f
            var crossings = 0
            for (axis in AXIS_BITS) for (corner in 0..7) {
                if (corner and axis != 0) continue
                val other = corner or axis
                val sameSign = (((signs shr corner) xor (signs shr other)) and 1) == 0
                if (sameSign) continue
                val amount = values[corner] / (values[corner] - values[other])
                x += if (axis == 1) amount else (corner and 1).toFloat()
                y += if (axis == 2) amount else ((corner shr 1) and 1).toFloat()
                z += if (axis == 4) amount else ((corner shr 2) and 1).toFloat()
                crossings++
            }
            return Vector3(x / crossings, y / crossings, z / crossings)
        }

        fun gradient(d: FloatArray, p: Vector3) = Vector3(
            mix(mix(d[1] - d[0], d[3] - d[2], p.y), mix(d[5] - d[4], d[7] - d[6], p.y), p.z),
            mix(mix(d[2] - d[0], d[3] - d[1], p.x), mix(d[6] - d[4], d[7] - d[5], p.x), p.z),
            mix(mix(d[4] - d[0], d[5] - d[1], p.x), mix(d[6] - d[2], d[7] - d[3], p.x), p.y),
        )

        fun mix(a: Float, b: Float, t: Float) = a + (b - a) * t
    }
}
