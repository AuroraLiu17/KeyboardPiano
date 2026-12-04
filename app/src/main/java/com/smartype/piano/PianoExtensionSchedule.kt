package com.smartype.piano

/** The next range opens on the score clock, independent of focus or cue rendering. */
internal class PianoExtensionSchedule(notes: List<ScoreNote>, previewBeats: Double = 1.0) {
    private data class Phrase(val band: KeyBand, val first: Double, val last: Double)
    private val phrases = buildList<Phrase> {
        for (note in notes.filter { it.key.band != KeyBand.BASE }.sortedBy(ScoreNote::beat)) {
            val end = note.beat + note.length
            val previous = lastOrNull()
            if (previous?.band == note.key.band) {
                set(lastIndex, previous.copy(last = maxOf(previous.last, end)))
            } else add(Phrase(note.key.band, note.beat, end))
        }
    }
    private val switches = phrases.mapIndexed { index, next ->
        if (index == 0) Double.NEGATIVE_INFINITY else {
            val previous = phrases[index - 1]
            minOf(next.first, maxOf(next.first - previewBeats, previous.last))
        }
    }
    val usesBoth = phrases.any { it.band == KeyBand.LOW } && phrases.any { it.band == KeyBand.HIGH }

    fun bandsAt(beat: Double): Set<KeyBand> {
        if (phrases.isEmpty()) return emptySet()
        val selected = switches.indexOfLast { it <= beat }.coerceAtLeast(0)
        return buildSet {
            add(phrases[selected].band)
            for (i in 0 until selected) {
                val earlier = phrases[i]
                if (beat in earlier.first..<earlier.last) add(earlier.band)
            }
        }
    }
}
