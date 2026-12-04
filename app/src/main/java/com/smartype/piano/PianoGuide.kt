package com.smartype.piano

import android.util.Log
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.TransformComponent

internal val Entity.pose: TransformComponent
    get() = components[TransformComponent::class.java] ?: TransformComponent().also(components::set)

internal class PianoGuide(model: Entity, scores: Collection<Score>) {
    private val nodes = mutableMapOf<String, Entity>()
    private var visible = emptySet<String>()
    private var logged = emptyList<String>()

    init {
        fun find(entity: Entity) {
            val name = entity.getName().orEmpty()
            if (name.startsWith("Cue") || name.startsWith("Error_") || name.startsWith("Card") ||
                name.startsWith("Light_") || name.startsWith("Correct_")) {
                entity.enabled = false
                check(nodes.put(name, entity) == null) { "Duplicate cue node $name" }
            } else entity.getChildren().forEach(::find)
        }
        find(model)

        val required = buildSet {
            for (score in scores) for (key in score.keys.keys) add("Error_$key")
            for (score in scores) for (note in score.notes) {
                val key = note.key.id
                add("Light_$key")
                add("Correct_$key")
                add("CueArrowPreview_$key")
                for (state in listOf("Play", "Hold")) add(arrowName(state, note))
                note.cardId?.let { for (state in listOf("Play", "Hold")) add("Card${state}_$it") }
            }
        }
        check(nodes.keys.containsAll(required)) { "Missing visual markers: ${required - nodes.keys}" }
        Log.i(TAG, "Guide assets resolved: ${required.size} visual markers")
    }

    fun update(guide: GuideState, logPairs: Boolean, visibleKeys: Set<String>) {
        val targets = guide.targets.filter { it.note.key.id in visibleKeys }
        val targeted = targets.mapTo(mutableSetOf()) { it.note.key.id }
        val active = buildSet {
            for (cue in targets) {
                val note = cue.note
                val state = if (cue.holding) "Hold" else "Play"
                add(arrowName(state, note))
                note.cardId?.let { add("Card${state}_$it") }
            }
            for (key in (guide.next - targeted).intersect(visibleKeys)) add("CueArrowPreview_$key")
            for (key in (guide.lights - guide.correct).intersect(visibleKeys)) add("Light_$key")
            for (key in guide.correct.intersect(visibleKeys)) add("Correct_$key")
            guide.wrong?.takeIf(visibleKeys::contains)?.let { add("Error_$it") }
        }
        show(active)

        if (logPairs) {
            val pairs = targets.filter { it.note.finger != null }.map { (note, holding) ->
                "${note.key.code}:${note.hand.id}${note.finger}:Arrow" + (if (holding) ":hold" else "")
            }
            if (pairs != logged) {
                if (pairs.isNotEmpty()) Log.i(TAG, "Pairs: ${pairs.joinToString()}")
                logged = pairs
            }
        } else logged = emptyList()
    }

    fun hide() {
        show(emptySet())
        logged = emptyList()
    }

    private fun show(wanted: Set<String>) {
        if (wanted == visible) return
        for (name in visible - wanted) nodes.getValue(name).enabled = false
        for (name in wanted - visible) nodes.getValue(name).enabled = true
        visible = wanted
    }

    private companion object {
        const val TAG = "PianoCue"
        fun arrowName(state: String, note: ScoreNote) = "CueArrow${state}_${note.key.id}_${note.hand.id}"
    }
}
