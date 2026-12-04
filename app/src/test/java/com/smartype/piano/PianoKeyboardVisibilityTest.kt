package com.smartype.piano

import org.junit.Assert.assertEquals
import org.junit.Test

class PianoKeyboardVisibilityTest {
    private val base = pianoKey("KeyU", 60)
    private val low = pianoKey("KeyB", 45, "low_KeyB")
    private val high = pianoKey("KeyB", 72, "high_KeyB")
    private val lowEnd = pianoKey("ShiftLeft", 36, "low_ShiftLeft")
    private val highEnd = pianoKey("ShiftRight", 83, "high_ShiftRight")
    private val keys = listOf(base, low, high, lowEnd, highEnd)

    @Test fun noExtensionDisplaysOnlyBaseNotes() {
        assertEquals(listOf(base), visibleKeyboard(keys, emptySet(), emptyList()))
    }

    @Test fun upperKeyboardKeepsBothOctavesOnTheBaseRow() {
        val c4 = pianoKey("Tab", 60, "upper_Tab").copy(band = KeyBand.BASE)
        val c5 = pianoKey("KeyU", 72, "upper_KeyU").copy(band = KeyBand.BASE)
        val schedule = PianoExtensionSchedule(listOf(note(c4, 0.0), note(c5, 1.0)))
        assertEquals(emptySet<KeyBand>(), schedule.bandsAt(1.0))
        assertEquals(listOf(c4, c5), visibleKeyboard(listOf(c4, c5), schedule.bandsAt(1.0), emptyList()))
    }

    @Test fun eachExtensionCanBeSelectedIndependently() {
        assertEquals(listOf(base, low, lowEnd), visibleKeyboard(keys, setOf(KeyBand.LOW), emptyList()))
        assertEquals(listOf(base, high, highEnd), visibleKeyboard(keys, setOf(KeyBand.HIGH), emptyList()))
    }

    @Test fun activeNoteOwnsSharedPhysicalSwitchWhenBothExtensionsAreNeeded() {
        val bands = setOf(KeyBand.LOW, KeyBand.HIGH)
        assertEquals(setOf(base, high, lowEnd, highEnd),
            visibleKeyboard(keys, bands, listOf(high, lowEnd)).toSet())
        assertEquals(setOf(base, low, lowEnd, highEnd),
            visibleKeyboard(keys, bands, listOf(low, highEnd)).toSet())
    }

    @Test fun aSingleExtensionStaysOpenAcrossOtherNotesAndRests() {
        val plan = PianoExtensionSchedule(listOf(note(base, 0.0), note(high, 4.0), note(base, 8.0)))
        for (beat in listOf(-3.0, 0.0, 4.0, 5.0, 9.0)) {
            assertEquals(setOf(KeyBand.HIGH), plan.bandsAt(beat))
        }
        assertEquals(emptySet<KeyBand>(), PianoExtensionSchedule(listOf(note(base, 0.0))).bandsAt(0.0))
    }

    @Test fun previewSwitchesOnceOneBeatBeforeTheNewExtension() {
        val plan = PianoExtensionSchedule(listOf(note(lowEnd, 0.0), note(low, 3.0), note(base, 4.0),
            note(base, 5.0), note(highEnd, 6.0), note(high, 7.0), note(highEnd, 11.0)))
        for (beat in listOf(-3.0, 1.5, 3.0, 4.0, 4.99)) assertEquals(setOf(KeyBand.LOW), plan.bandsAt(beat))
        for (beat in listOf(5.0, 5.5, 6.0, 8.0, 11.0, 12.0)) assertEquals(setOf(KeyBand.HIGH), plan.bandsAt(beat))
    }

    @Test fun heldNotesKeepTheirExtensionUntilTheirScoredRelease() {
        val plan = PianoExtensionSchedule(listOf(note(lowEnd, 3.0, 3.5), note(highEnd, 6.0)))
        assertEquals(setOf(KeyBand.LOW), plan.bandsAt(5.9))
        assertEquals(setOf(KeyBand.LOW, KeyBand.HIGH), plan.bandsAt(6.0))
        assertEquals(setOf(KeyBand.HIGH), plan.bandsAt(6.5))
    }

    private fun note(key: PianoKey, at: Double, duration: Double = 1.0) =
        ScoreNote(key, at, duration, PianoHand.LEFT, 1)

    private fun pianoKey(code: String, midi: Int, id: String = code) =
        PianoKey(code, "C4", midi, .022f, .030f, .0033f, id)
}
