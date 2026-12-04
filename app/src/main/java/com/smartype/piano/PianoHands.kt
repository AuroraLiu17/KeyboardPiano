package com.smartype.piano

import android.util.Log
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hand.HandJoint
import com.pico.spatial.tracking.hand.HandPose
import com.pico.spatial.tracking.hand.HandTrackingData
import com.pico.spatial.tracking.hand.HandTrackingProvider
import kotlin.math.abs

private typealias Joint = HandJoint.Index
private const val HAND_SAMPLE_MAX_AGE = 115_000_000L
private const val HAND_DROPOUT_GRACE = 135_000_000L
private const val TAG = "PianoHands"

internal class PianoHands {
    private val provider by lazy { HandTrackingProvider() }
    private val lock = Any()
    private var listener: DataProvider.DataListener<HandTrackingData>? = null
    private var lastData: HandTrackingData? = null
    private var frame: PianoHandFrame? = null
    private val filters = PianoHand.entries.associateWith { FingerFilter() }

    fun start() {
        val candidate = object : DataProvider.DataListener<HandTrackingData> {
            override fun onProvideData(data: HandTrackingData) {
                val received = System.nanoTime()
                synchronized(lock) {
                    if (listener !== this || data == lastData) return
                    lastData = data
                    frame = PianoHandFrame(received, sample(data.left), sample(data.right))
                }
            }
        }
        synchronized(lock) {
            if (listener != null) return
            listener = candidate
        }
        try {
            provider.addListener(candidate)
            provider.start()
            Log.i(TAG, "Finger tracking started")
        } catch (error: Exception) {
            stop()
            Log.w(TAG, "Finger tracking unavailable; keyboard guidance stays active", error)
        }
    }

    fun stop() {
        val previous = synchronized(lock) {
            val old = listener
            listener = null
            lastData = null
            frame = null
            old
        }
        filters.values.forEach(FingerFilter::clear)
        if (previous != null) {
            runCatching { provider.removeListener(previous) }
            runCatching { provider.stop() }.onFailure { Log.w(TAG, "Finger tracking stop failed", it) }
        }
    }

    fun snapshot(): PianoHandSnapshot {
        val snapshot = synchronized(lock) { frame }
        // A tracking callback can publish after the scene frame started. Read the clock
        // after taking the snapshot so a newly arrived sample never appears future-dated.
        val now = System.nanoTime()
        return PianoHandSnapshot(now, snapshot?.takeIf { now - it.received in 0L..HAND_SAMPLE_MAX_AGE })
    }

    fun positions(snapshot: PianoHandSnapshot, cues: List<NoteCue>, keyboard: Vector3, up: Vector3): Map<PianoHand, Vector3> {
        val recent = snapshot.frame
        return buildMap {
            for (hand in PianoHand.entries) {
                val filter = filters.getValue(hand)
                val finger = cues.firstOrNull { it.note.hand == hand && it.note.finger != null }?.note?.finger
                val sample = recent?.hand(hand)
                val normal = sample?.normal
                if (finger == null) {
                    if (recent != null && normal != null && abs(normal.dot(up)) >= .20f) {
                        filter.observe(recent.received)
                    }
                    filter.clearPoint()
                    continue
                }
                val segment = sample?.segments?.get(finger - 1)
                if (recent != null && normal != null && segment != null &&
                    abs(normal.dot(up)) >= .20f && (segment.center - keyboard).length() <= .45f) {
                    filter.observe(recent.received)
                    filter.update(finger, segment.lightPosition(up), recent.received)
                }
                filter.point(finger, snapshot.now)?.let { put(hand, it) }
            }
        }
    }

    fun clearPositions() = filters.values.forEach(FingerFilter::clear)

    private fun sample(pose: HandPose?): PianoHandSample? {
        if (pose == null) return null
        val joints = MutableList<Vector3?>(Joint.entries.size) { null }
        for (value in pose.handJoints) {
            val point = value.position
            if (point.isFinite()) joints[value.index.ordinal] = Vector3(point.x, point.y, point.z)
        }
        fun joint(index: Joint) = joints[index.ordinal]
        val wrist = joint(Joint.WRIST)
        val index = joint(Joint.INDEX_PROXIMAL)
        val middle = joint(Joint.MIDDLE_PROXIMAL)
        val little = joint(Joint.LITTLE_PROXIMAL)
        val normal = if (wrist != null && index != null && middle != null && little != null) {
            val plane = cross(middle - wrist, little - index)
            val area = plane.length()
            if (area >= .00035f) plane * (1f / area) else null
        } else null
        val segments = FINGER_SEGMENTS.map { (first, second) ->
            val root = joint(first)
            val end = joint(second)
            if (root == null || end == null) null else PianoFingerSegment.from(root, end)
        }
        return PianoHandSample(joints, segments, normal)
    }

    // Confirm fresh tracking independently on each hand. Switching fingers snaps to the
    // new joint on the same frame as the corresponding key rather than sliding across digits.
    private class FingerFilter {
        private var previous: Vector3? = null
        private var finger = 0
        private var timestamp = 0L
        private var samples = 0
        private var lastPositionAt = 0L

        fun observe(received: Long) {
            if (received != timestamp) {
                if (received - timestamp > HAND_DROPOUT_GRACE) samples = 0
                samples = (samples + 1).coerceAtMost(2)
                timestamp = received
            }
        }

        fun update(target: Int, point: Vector3, received: Long) {
            if (samples < 2 || received == lastPositionAt && finger == target) return
            val old = previous
            previous = if (finger == target && old != null && (point - old).length() < .045f) {
                old + (point - old) * .84f
            } else point
            finger = target
            lastPositionAt = received
        }

        fun point(target: Int, now: Long): Vector3? {
            if (now - lastPositionAt > HAND_DROPOUT_GRACE) clearPoint()
            return previous.takeIf { finger == target }
        }

        fun clearPoint() {
            previous = null
            finger = 0
            lastPositionAt = 0L
        }

        fun clear() {
            clearPoint()
            timestamp = 0L
            samples = 0
        }
    }

    private companion object {
        val FINGER_SEGMENTS = listOf(
            Joint.THUMB_PROXIMAL to Joint.THUMB_DISTAL,
            Joint.INDEX_PROXIMAL to Joint.INDEX_INTERMEDIATE,
            Joint.MIDDLE_PROXIMAL to Joint.MIDDLE_INTERMEDIATE,
            Joint.RING_PROXIMAL to Joint.RING_INTERMEDIATE,
            Joint.LITTLE_PROXIMAL to Joint.LITTLE_INTERMEDIATE,
        )
        fun cross(a: Vector3, b: Vector3) = Vector3(
            a.y * b.z - a.z * b.y, a.z * b.x - a.x * b.z, a.x * b.y - a.y * b.x,
        )
    }
}

internal data class PianoHandSample(
    val joints: List<Vector3?>, val segments: List<PianoFingerSegment?>, val normal: Vector3?,
)
internal data class PianoHandFrame(val received: Long, val left: PianoHandSample?, val right: PianoHandSample?) {
    fun hand(side: PianoHand) = if (side == PianoHand.LEFT) left else right
}
internal data class PianoHandSnapshot(val now: Long, val frame: PianoHandFrame?)

internal class PianoFingerSegment private constructor(val center: Vector3, private val axis: Vector3) {
    fun lightPosition(keyboardUp: Vector3): Vector3 {
        // A small lift perpendicular to this finger preserves the location along its bone.
        // Leaving the projection unnormalized prevents sideways jumps when the finger is nearly vertical.
        val upAcrossFinger = keyboardUp - axis * keyboardUp.dot(axis)
        return center + upAcrossFinger * .0025f
    }

    companion object {
        fun from(base: Vector3, tip: Vector3): PianoFingerSegment? {
            val delta = tip - base
            val length = delta.length()
            if (length !in .006f.. .055f) return null
            return PianoFingerSegment(base + delta * .5f, delta * (1f / length))
        }
    }
}

internal fun Vector3.dot(other: Vector3) = x * other.x + y * other.y + z * other.z
