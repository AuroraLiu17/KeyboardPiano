package com.smartype.piano

import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.sin

internal const val ENTER_KEY_MOTION = "Enter"

internal class PianoPressMotion {
    private class Stroke(val start: Long, val from: Float) {
        var releaseAt: Long? = null

        private fun attack(now: Long): Float {
            val remaining = 1f - ((now - start) / 22_000_000f).coerceIn(0f, 1f)
            return 1f - (1f - from) * remaining * remaining
        }

        fun travel(now: Long): Float {
            val release = releaseAt ?: return attack(now)
            if (now <= release) return attack(now)
            val remaining = (1f - (now - release) / 62_000_000f).coerceAtLeast(0f)
            return attack(release) * remaining * remaining
        }
    }

    private val strokes = mutableMapOf<String, Stroke>()

    @Synchronized
    fun press(code: String, now: Long) {
        strokes[code] = Stroke(now, strokes[code]?.travel(now) ?: 0f)
    }

    @Synchronized
    fun release(code: String, now: Long) {
        val stroke = strokes[code] ?: return
        if (stroke.releaseAt == null) stroke.releaseAt = maxOf(now, stroke.start + 32_000_000L)
    }

    @Synchronized
    fun sample(now: Long): Map<String, Float> {
        if (strokes.isEmpty()) return emptyMap()
        return buildMap {
            val entries = strokes.iterator()
            while (entries.hasNext()) {
                val (code, stroke) = entries.next()
                val travel = stroke.travel(now)
                if (stroke.releaseAt?.let { now > it } == true && travel == 0f) entries.remove()
                else put(code, travel)
            }
        }
    }

    @Synchronized
    fun clear() = strokes.clear()
}

internal class PianoKeybedMotion(model: Entity, scoreKeys: Map<String, PianoKey>) {
    private class Cap(val entity: Entity, key: PianoKey) {
        private val pose = entity.pose
        private val rest = pose.position.let { Vector3(it.x, it.y, it.z) }
        private val pivot = key.pivotOffsetMeters
        private val maxAngle = asin(key.travelMeters / key.leverMeters)
        private var travel = 0f

        fun place(next: Float) {
            if (next == travel) return
            travel = next
            val angle = maxAngle * travel
            // +Z points toward the player. The pivot is behind the complete key.
            pose.position = Vector3(rest.x, rest.y - pivot * sin(angle),
                rest.z + pivot * (cos(angle) - 1f))
            pose.quaternion = Quat(sin(angle / 2f), 0f, 0f, cos(angle / 2f))
        }
    }

    private val caps = buildMap {
        fun visit(entity: Entity) {
            val name = entity.getName().orEmpty()
            if (name.startsWith("Cap_")) {
                val code = name.removePrefix("Cap_")
                check(put(code, Cap(entity, scoreKeys.getValue(code))) == null)
            } else entity.getChildren().forEach(::visit)
        }
        visit(model)
        check(keys == scoreKeys.keys) { "Missing moving keys: ${scoreKeys.keys - keys}" }
    }
    private var visible = caps.keys.toSet()

    fun show(keys: Set<String>) {
        if (keys == visible) return
        for (id in visible - keys) {
            val cap = caps.getValue(id)
            cap.entity.enabled = false
            cap.place(0f)
        }
        for (id in keys - visible) caps.getValue(id).entity.enabled = true
        visible = keys
    }

    fun update(travel: Map<String, Float>) {
        for (id in visible) caps.getValue(id).place(travel[id] ?: 0f)
    }
}

internal class PianoEnterKey(model: Entity, keyboard: Entity) {
    private val cap = model.getChildren().single { it.getName() == "EnterKey" }
    private val rest = cap.pose.position.let { Vector3(it.x, it.y, it.z) }
    private val children = cap.getChildren().associateBy { it.getName() }
    private val labels = PianoMenu.EnterAction.entries.associateWith { children.getValue("Enter_${it.name}") }
    private var shown: PianoMenu.EnterAction? = null
    private var depth = 0f

    init {
        cap.enabled = false
        labels.values.forEach { it.enabled = false }
        check(cap.setParent(keyboard)) { "Could not attach the Enter key" }
        cap.pose.position = rest
    }

    fun update(action: PianoMenu.EnterAction?, travel: Float) {
        if (action != shown) {
            shown?.let { labels.getValue(it).enabled = false }
            action?.let { labels.getValue(it).enabled = true }
            cap.enabled = action != null
            shown = action
        }
        if (depth != travel) {
            depth = travel
            cap.pose.position = Vector3(rest.x, rest.y - .0008f * travel, rest.z)
        }
    }
}

internal class PianoSustainPedal(model: Entity) {
    private val pedal = model.getChildren().single { it.getName() == "SustainPedal" }
    private val rest = pedal.pose.position.let { Vector3(it.x, it.y, it.z) }
    private val motion = PianoPressMotion()
    private var down = false
    private var lastDepth = 0f

    fun update(next: Boolean, now: Long) {
        if (down != next) {
            down = next
            if (next) motion.press("pedal", now) else motion.release("pedal", now)
        }
        place((motion.sample(now)["pedal"] ?: 0f) * .0016f)
    }

    fun clear() {
        down = false
        motion.clear()
        place(0f)
    }

    private fun place(depth: Float) {
        if (depth == lastDepth) return
        lastDepth = depth
        pedal.pose.position = Vector3(rest.x, rest.y - depth, rest.z)
    }
}
