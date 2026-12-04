package com.smartype.piano

import android.view.KeyEvent
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToLong

internal enum class PianoShortcut(val keyCode: Int, val holdMillis: Long = 1200L) {
    F1(KeyEvent.KEYCODE_F1),
    F2(KeyEvent.KEYCODE_F2, 1400L),
    F3(KeyEvent.KEYCODE_F3, 1400L),
    F4(KeyEvent.KEYCODE_F4),
    F5(KeyEvent.KEYCODE_F5),
    F6(KeyEvent.KEYCODE_F6),
    F10(KeyEvent.KEYCODE_F10),
    F11(KeyEvent.KEYCODE_F11, 1800L),
    F12(KeyEvent.KEYCODE_F12, 1800L);

    val adjustsTempo get() = this == F2 || this == F3
    val controlsPractice get() = this == F6 || this == F10

    companion object {
        private val byCode = entries.associateBy(PianoShortcut::keyCode)
        fun fromKey(code: Int) = byCode[code]
    }
}

internal data class PianoShortcutHint(
    val key: PianoShortcut, val text: String, val at: Long, val enteredAt: Long = at,
) {
    fun appearance(now: Long): Pair<Float, Float> {
        val rise = ((now - enteredAt) / 120_000_000f).coerceIn(0f, 1f)
        val holdAt = maxOf(at, enteredAt + 120_000_000L)
        val elapsed = (now - holdAt) / 1_000_000f
        val fade = (1f - (elapsed - key.holdMillis) / 200f).coerceIn(0f, 1f)
        return (rise * rise * (3f - 2f * rise) * fade) to rise
    }

    fun updateTempo(key: PianoShortcut, text: String, now: Long): PianoShortcutHint =
        PianoShortcutHint(key, text, now, if (appearance(now).first > 0f) enteredAt else now)
}

internal fun defaultPracticeTempo(bpm: Int): Int = ((bpm + 5) / 10 * 10).coerceIn(30, 240)

internal data class PianoPulse(val ordinal: Long, val beat: Double, val at: Long)

/** Notes and clicks use the same score position, including when the tempo changes. */
internal class PianoBeatClock(startAt: Long, private val firstBeat: Double, bpm: Int) {
    private var anchorAt = startAt
    private var anchorBeat = firstBeat
    private var next = 0L
    var bpm = bpm
        private set
    private val beatNanos get() = 60_000_000_000.0 / bpm

    fun beatAt(now: Long): Double = anchorBeat + (now - anchorAt) / beatNanos
    private fun timeAt(beat: Double): Long = anchorAt + ((beat - anchorBeat) * beatNanos).roundToLong()
    fun reached(beat: Double, now: Long): Boolean = timeAt(beat) <= now

    fun nextPulseAt(now: Long): Long {
        val ordinal = maxOf(next, ceil(beatAt(now) - firstBeat - BEAT_EPSILON).toLong())
        val at = timeAt(firstBeat + ordinal)
        return if (at >= now) at else timeAt(firstBeat + ordinal + 1)
    }

    fun takePulse(now: Long): PianoPulse? {
        val ordinal = floor(beatAt(now) - firstBeat + BEAT_EPSILON).toLong()
        val beat = firstBeat + ordinal
        val at = timeAt(beat)
        if (ordinal < next || at > now) return null
        // Consume only the most recent pulse if the scene stalled across several beats.
        next = ordinal + 1
        return PianoPulse(ordinal, beat, at)
    }

    fun changeTempo(now: Long, bpm: Int) {
        if (bpm == this.bpm) return
        if (now >= anchorAt) {
            anchorBeat = beatAt(now)
            anchorAt = now
        }
        this.bpm = bpm
    }

    fun shift(nanos: Long) { anchorAt += nanos }
}

internal const val BEAT_EPSILON = 1e-6

/** The metronome follows the active score clock, or a free clock between playbacks. */
internal class PianoMetronome {
    enum class Setting { FOLLOW_SCORE, ON, OFF }

    var setting = Setting.FOLLOW_SCORE
        private set
    private var enabledAt = 0L
    private var freeClock: PianoBeatClock? = null
    private var firstClick = false

    fun toggle(now: Long, bpm: Int): Boolean {
        if (setting == Setting.ON) {
            stop()
            return false
        }
        setting = Setting.ON
        enabledAt = now + 1_000_000_000L
        freeClock = PianoBeatClock(enabledAt, 0.0, bpm)
        firstClick = true
        return true
    }

    fun stop() {
        if (setting == Setting.ON) setting = Setting.OFF
        freeClock = null
    }

    fun reset() {
        stop()
        setting = Setting.FOLLOW_SCORE
    }

    fun startPlayback(now: Long, beat: Double, bpm: Int, active: PianoBeatClock? = null): PianoBeatClock {
        val start = if (setting == Setting.ON) {
            (active ?: checkNotNull(freeClock)).nextPulseAt(maxOf(now, enabledAt))
        } else now
        return PianoBeatClock(start, beat, bpm)
    }

    fun continueFreeFrom(clock: PianoBeatClock, now: Long, bpm: Int) {
        if (setting == Setting.ON) {
            freeClock = PianoBeatClock(clock.nextPulseAt(maxOf(now, enabledAt)), 0.0, bpm)
        }
    }

    fun changeFreeTempo(now: Long, bpm: Int) { freeClock?.changeTempo(now, bpm) }
    fun takeFreePulse(now: Long): PianoPulse? = freeClock?.takePulse(now)
    fun canClick(pulse: PianoPulse): Boolean = setting == Setting.ON && pulse.at >= enabledAt

    fun markClick(): Boolean {
        val first = firstClick
        firstClick = false
        return first
    }
}
