package com.smartype.piano

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.ModelEntity
import com.pico.spatial.core.ecs.resource.MeshResource
import com.pico.spatial.core.ecs.resource.UnlitMaterial
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.tracking.hand.HandJoint
import kotlin.math.abs

/** Raw joint positions from the same SDK frame as the lesson cue. */
internal class PianoHandDiagnostics(private val root: Entity) : AutoCloseable {
    private val mesh = MeshResource.createSphere(.0018f).apply { toGlobal() }
    private val palette = PianoHand.entries.associateWith { hand ->
        UnlitMaterial.create().apply {
            toGlobal()
            setBaseColor(if (hand == PianoHand.LEFT) Color4(.81f, .55f, 1f, 1f) else Color4(1f, .80f, .43f, 1f))
            setDepthTest(false)
            setDepthWrite(false)
        }
    }
    private val points = PianoHand.entries.associateWith { hand ->
        HandJoint.Index.entries.map { joint ->
            ModelEntity(mesh, palette.getValue(hand)).apply {
                setName("Joint.${hand.id}.${joint.name}")
                enabled = false
                if (joint == HandJoint.Index.WRIST || joint == HandJoint.Index.PALM) {
                    pose.scaleVector = Vector3(1.4f, 1.4f, 1.4f)
                }
                root.addChild(this)
            }
        }
    }
    private var lastFrame = Long.MIN_VALUE
    private var loggedCounts = 0 to 0
    private var lastNearAt = 0L
    var near = false
        private set
    var status = ""
        private set

    fun update(snapshot: PianoHandSnapshot, keyboard: Entity) {
        val frame = snapshot.frame
        val sequence = frame?.received ?: 0L
        if (sequence != lastFrame) {
            val left = render(PianoHand.LEFT, frame?.left)
            val right = render(PianoHand.RIGHT, frame?.right)
            val counts = left to right
            if (counts != loggedCounts) {
                Log.i(TAG, "Raw joints left=$left/26 right=$right/26")
                loggedCounts = counts
            }
            status = "骨骼点 · 左 $left/26  右 $right/26"
            lastFrame = sequence
        }
        val height = if (near) .105f else .072f
        val margin = if (near) .020f else .0f
        val inReach = PianoHand.entries.any { hand ->
            val joints = frame?.hand(hand)?.joints ?: return@any false
            NEAR_JOINTS.any within@{ joint ->
                val point = joints[joint.ordinal] ?: return@within false
                val local = keyboard.convertPositionFrom(point, null)
                abs(local.x) <= .150f + margin && local.y in -.018f..height &&
                    local.z in (-.133f - margin)..(.008f + margin)
            }
        }
        if (inReach) lastNearAt = snapshot.now
        near = lastNearAt != 0L && snapshot.now - lastNearAt <= 230_000_000L
    }

    private fun render(hand: PianoHand, sample: PianoHandSample?): Int {
        var valid = 0
        for ((index, entity) in points.getValue(hand).withIndex()) {
            val point = sample?.joints?.get(index)
            if (point != null) {
                entity.pose.position = root.convertPositionFrom(point, null)
                valid++
            }
            val show = point != null
            if (entity.enabled != show) entity.enabled = show
        }
        return valid
    }

    fun hide() {
        if (lastFrame != Long.MIN_VALUE) {
            for (hand in PianoHand.entries) render(hand, null)
            lastFrame = Long.MIN_VALUE
        }
        near = false
        lastNearAt = 0L
        status = ""
        loggedCounts = 0 to 0
    }

    override fun close() {
        points.values.flatten().forEach { it.destroy() }
        palette.values.forEach { it.close() }
        mesh.close()
    }

    private companion object {
        const val TAG = "PianoJoints"
        val NEAR_JOINTS = listOf(
            HandJoint.Index.PALM, HandJoint.Index.WRIST, HandJoint.Index.THUMB_TIP,
            HandJoint.Index.INDEX_TIP, HandJoint.Index.MIDDLE_TIP, HandJoint.Index.RING_TIP,
            HandJoint.Index.LITTLE_TIP,
        )
    }
}
