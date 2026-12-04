package com.smartype.piano

import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint.Index as Joint

internal data class PianoRecordingHand(val side: PianoHand, val joints: List<Vector3?>) {
    operator fun get(joint: Joint): Vector3? = joints.getOrNull(joint.ordinal)
}

/** Builds a single surface from the palm, the finger webs and the tracked finger paths. */
internal class PianoRecordingHandMesh(private val raster: PianoRecordingHandRaster) {
    private data class Digit(val radius: Float, val joints: List<Joint>)
    private val surface = PianoRecordingHandSurface(raster)

    fun draw(hand: PianoRecordingHand) {
        val wrist = hand[Joint.WRIST] ?: return
        val index = hand[Joint.INDEX_PROXIMAL] ?: return
        val middle = hand[Joint.MIDDLE_PROXIMAL] ?: return
        val little = hand[Joint.LITTLE_PROXIMAL] ?: return
        val across = index - little
        val span = across.length()
        if (span !in .025f.. .095f) return
        val forward = (middle - wrist).normalizedOrNull() ?: return
        val lateral = if (hand.side == PianoHand.LEFT) across else across * -1f
        val up = cross(lateral, forward).normalizedOrNull() ?: return
        val right = cross(forward, up)
        val scale = (span / .058f).coerceIn(.68f, 1.40f)
        fun local(point: Vector3): Vector3 {
            val offset = point - wrist
            return Vector3(offset.dot(right), offset.dot(up), offset.dot(forward))
        }

        val row = (index + middle + (hand[Joint.RING_PROXIMAL] ?: little) + little) * .25f
        val knuckles = local(row)
        if (knuckles.z !in .025f.. .12f) return
        val rawPalm = hand[Joint.PALM]?.takeIf { (it - wrist).length() < .12f }
        val palm = rawPalm?.let(::local) ?: knuckles * .52f
        val fingertips = hand.joints.mapNotNull { point ->
            point?.takeIf { (it - wrist).length() < .24f }?.let(::local)
        }
        val forearm = Vector3(0f, 0f, -.055f * scale)
        surface.begin(fingertips + forearm, Vector3(.026f, .021f, .026f) * scale)
        surface.capsule(forearm, palm * .53f, .020f * scale, .023f * scale, 1.64f, .006f * scale)
        surface.ellipsoid(Vector3(palm.x, palm.y, knuckles.z * .51f),
            Vector3(span * .61f, .014f * scale, knuckles.z * .51f + .005f * scale), .007f * scale)
        surface.ellipsoid(knuckles - Vector3(0f, .002f * scale, .007f * scale),
            Vector3(span * .58f, .010f * scale, .018f * scale), .007f * scale)

        for (digit in DIGITS) {
            val points = digit.joints.mapNotNull { hand[it]?.let(::local) }
            if (points.size == digit.joints.size && points.all { it.length() < .24f }) {
                addFinger(points, digit.radius * scale, scale)
            }
        }
        surface.draw(wrist, right, up, forward, scale)
    }

    private fun addFinger(points: List<Vector3>, radius: Float, scale: Float) {
        val (base, bend, distal, tip) = points
        val length = (bend - base).length() + (distal - bend).length() + (tip - distal).length()
        if (length !in .017f.. .14f) return
        val start = (bend - base).normalizedOrNull() ?: return
        val last = (tip - distal).normalizedOrNull() ?: return
        val tipRadius = radius * .60f
        val centers = listOf(base, bend, distal, tip - last * tipRadius)
        var previous = base - start * (.009f * scale)
        var previousRadius = radius
        for (segment in 0..2) {
            val a = centers[segment]
            val b = centers[segment + 1]
            val tangentA = (b - centers[(segment - 1).coerceAtLeast(0)]) * .38f
            val tangentB = (centers[(segment + 2).coerceAtMost(3)] - a) * .38f
            for (step in 1..3) {
                val t = step / 3f
                val t2 = t * t
                val t3 = t2 * t
                val center = a + (b - a) * (3f * t2 - 2f * t3) +
                    tangentA * (t3 - 2f * t2 + t) + tangentB * (t3 - t2)
                val nextRadius = radius * (TAPER[segment] + t * (TAPER[segment + 1] - TAPER[segment]))
                // The web is blended into the palm. The outer digits keep their own silhouettes.
                val blend = (if (segment == 0 && step == 1) .006f else .0018f) * scale
                surface.capsule(previous, center, previousRadius, nextRadius, 1.11f, blend)
                previous = center
                previousRadius = nextRadius
            }
        }
    }

    private companion object {
        val TAPER = floatArrayOf(1f, .91f, .78f, .60f)
        val DIGITS = listOf(
            Digit(.0084f, listOf(Joint.THUMB_METACARPAL, Joint.THUMB_PROXIMAL, Joint.THUMB_DISTAL, Joint.THUMB_TIP)),
            Digit(.0068f, listOf(Joint.INDEX_PROXIMAL, Joint.INDEX_INTERMEDIATE, Joint.INDEX_DISTAL, Joint.INDEX_TIP)),
            Digit(.0072f, listOf(Joint.MIDDLE_PROXIMAL, Joint.MIDDLE_INTERMEDIATE, Joint.MIDDLE_DISTAL, Joint.MIDDLE_TIP)),
            Digit(.0065f, listOf(Joint.RING_PROXIMAL, Joint.RING_INTERMEDIATE, Joint.RING_DISTAL, Joint.RING_TIP)),
            Digit(.0056f, listOf(Joint.LITTLE_PROXIMAL, Joint.LITTLE_INTERMEDIATE, Joint.LITTLE_DISTAL, Joint.LITTLE_TIP)),
        )

        fun cross(a: Vector3, b: Vector3) = Vector3(
            a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x,
        )
    }
}

private fun Vector3.normalizedOrNull(): Vector3? {
    val span = length()
    return if (span.isFinite() && span > .0001f) this * (1f / span) else null
}
