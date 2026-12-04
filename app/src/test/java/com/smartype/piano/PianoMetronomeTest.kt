package com.smartype.piano

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PianoMetronomeTest {
    private val start = 8_000_000_000L
    private val firstBeat = start + 1_000_000_000L

    @Test fun startWaitsOneSecondAndStopCancelsPendingOrRunningBeats() {
        val metronome = PianoMetronome()
        assertNull(metronome.takeFreePulse(start))
        assertTrue(metronome.toggle(start, 80))
        assertNull(metronome.takeFreePulse(firstBeat - 1))
        assertFalse(metronome.toggle(firstBeat - 1, 80))
        assertNull(metronome.takeFreePulse(firstBeat))

        assertTrue(metronome.toggle(start, 80))
        assertEquals(0L, metronome.takeFreePulse(firstBeat)?.ordinal)
        assertNull(metronome.takeFreePulse(firstBeat))
        assertEquals(1L, metronome.takeFreePulse(firstBeat + 750_000_000L)?.ordinal)
        assertFalse(metronome.toggle(firstBeat + 900_000_000L, 80))
        assertNull(metronome.takeFreePulse(firstBeat + 20_000_000_000L))
    }

    @Test fun demonstrationWaitsForTheMetronomesNextUnplayedPulse() {
        val metronome = PianoMetronome()
        metronome.toggle(start, 80)
        metronome.changeFreeTempo(start + 500_000_000L, 60)
        val waiting = metronome.startPlayback(start + 700_000_000L, 2.0, 60)
        assertNull(waiting.takePulse(firstBeat - 1))
        assertFalse(waiting.reached(2.0, firstBeat - 1))
        assertTrue(waiting.reached(2.0, firstBeat))
        assertTrue(metronome.canClick(checkNotNull(waiting.takePulse(firstBeat))))

        metronome.takeFreePulse(firstBeat)
        val playing = metronome.startPlayback(firstBeat + 400_000_000L, 7.0, 60)
        assertEquals(firstBeat + 1_000_000_000L, playing.nextPulseAt(firstBeat))
        assertFalse(playing.reached(7.0, firstBeat + 999_999_999L))
        assertEquals(7.0, playing.takePulse(firstBeat + 1_000_000_000L)!!.beat, 0.0)
    }

    @Test fun notesAndClicksSpeedUpAndSlowDownOnTheSameBeatGrid() {
        val metronome = PianoMetronome()
        metronome.toggle(start, 80)
        val clock = metronome.startPlayback(firstBeat, 0.0, 80)
        assertEquals(0L, clock.takePulse(firstBeat)?.ordinal)
        val change = firstBeat + 375_000_000L
        clock.changeTempo(change, 100)
        assertEquals(.5, clock.beatAt(change), 1e-9)
        val second = change + 300_000_000L
        assertNull(clock.takePulse(second - 1))
        assertFalse(clock.reached(1.0, second - 1))
        assertTrue(clock.reached(1.0, second))
        assertTrue(metronome.canClick(checkNotNull(clock.takePulse(second))))

        clock.changeTempo(second + 150_000_000L, 75)
        val third = second + 750_000_000L
        assertNull(clock.takePulse(third - 1))
        assertTrue(clock.reached(2.0, third))
        assertEquals(2L, clock.takePulse(third)?.ordinal)
    }

    @Test fun switchingTheMetronomeOnMidDemoRespectsDelayAndExistingBeatGrid() {
        val metronome = PianoMetronome()
        val demo = metronome.startPlayback(start, 12.0, 80)
        demo.takePulse(start)
        metronome.toggle(start + 200_000_000L, 80)
        assertFalse(metronome.canClick(checkNotNull(demo.takePulse(start + 750_000_000L))))
        val firstClick = checkNotNull(demo.takePulse(start + 1_500_000_000L))
        assertEquals(14.0, firstClick.beat, 0.0)
        assertTrue(metronome.canClick(firstClick))
        assertTrue(demo.reached(14.0, firstClick.at))
        metronome.continueFreeFrom(demo, firstClick.at, 80)
        assertNull(metronome.takeFreePulse(firstClick.at))
        assertEquals(firstClick.at + 750_000_000L, metronome.takeFreePulse(firstClick.at + 750_000_000L)?.at)
        metronome.toggle(firstClick.at + 800_000_000L, 80)
        val nextOnset = start + 3_000_000_000L
        assertTrue(demo.reached(16.0, nextOnset))
        assertFalse(metronome.canClick(checkNotNull(demo.takePulse(nextOnset))))
    }

    @Test fun aFrameStallDoesNotReplayMissedBeats() {
        val clock = PianoBeatClock(firstBeat, 0.0, 120)
        assertEquals(0L, clock.takePulse(firstBeat)?.ordinal)
        val delayed = firstBeat + 2_200_000_000L
        assertEquals(4L, clock.takePulse(delayed)?.ordinal)
        assertNull(clock.takePulse(delayed))
        assertEquals(5L, clock.takePulse(firstBeat + 2_500_000_000L)?.ordinal)
    }

    @Test fun scoreDefaultsLandOnAnEvenTenBpm() {
        assertEquals(80, defaultPracticeTempo(84))
        assertEquals(90, defaultPracticeTempo(86))
        assertEquals(90, defaultPracticeTempo(90))
    }

    @Test fun aNewHintRefreshesItsOwnHoldAndFadesAfterward() {
        val hint = PianoShortcutHint(PianoShortcut.F2, "当前速度 79 BPM", start)
        assertEquals(0f, hint.appearance(start).first, 0f)
        assertEquals(1f, hint.appearance(start + 120_000_000L).first, 0f)
        assertEquals(1f, hint.appearance(start + 1_520_000_000L).first, .0001f)
        assertEquals(.5f, hint.appearance(start + 1_620_000_000L).first, .0001f)
        assertEquals(0f, hint.appearance(start + 1_721_000_000L).first, 0f)

        val repeated = start + 400_000_000L
        val refreshed = hint.updateTempo(PianoShortcut.F3, "当前速度 84 BPM", repeated)
        assertEquals(1f, refreshed.appearance(repeated).first, 0f)
        assertEquals(1f, refreshed.appearance(repeated + 1_400_000_000L).first, 0f)
        assertEquals(.5f, refreshed.appearance(repeated + 1_500_000_000L).first, .0001f)
    }
}
