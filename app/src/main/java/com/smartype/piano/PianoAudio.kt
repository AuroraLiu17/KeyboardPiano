package com.smartype.piano

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.pow

internal class PianoAudio(
    context: Context,
    private val preferences: SharedPreferences,
    private val onPlayedNote: (Int) -> Unit,
) : AutoCloseable {
    data class Voice(val stream: Int, val gain: Float)
    enum class BankStatus { LOADING, READY, FAILED }
    private class PreviewCue(val onsetMs: Long, val holdMs: Long, vararg val pitches: Int)

    private val assets = context.assets
    private val pool = SoundPool.Builder().setMaxStreams(16)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).build()
    private val loaded = ConcurrentHashMap.newKeySet<Int>()
    private val banks = ConcurrentHashMap<PianoTone, Map<Int, Int>>()
    private val pending = mutableMapOf<Int, PianoTone>()
    private val bankStatus = mutableStateMapOf<PianoTone, BankStatus>()
    private val metronome: List<Int>
    private val functionPress: Int
    private val handler = Handler(Looper.getMainLooper())
    private val previewToken = Any()
    private val previewVoices = mutableSetOf<Voice>()
    var tone by mutableStateOf(PianoTone.fromId(preferences.getString(TONE_KEY, null)))
        private set
    var previewTone by mutableStateOf<PianoTone?>(null)
        private set
    var previewingScore by mutableStateOf(false)
        private set
    private val releases = mutableMapOf<Voice, Long>()
    private val fadeReleases = object : Runnable {
        override fun run(): Unit = synchronized(releases) {
            val now = SystemClock.uptimeMillis()
            val pending = releases.iterator()
            while (pending.hasNext()) {
                val (voice, started) = pending.next()
                val remaining = 1f - (now - started).toFloat() / RELEASE_MS
                if (remaining <= 0f) {
                    pool.stop(voice.stream)
                    pending.remove()
                } else {
                    val gain = voice.gain * remaining * remaining
                    pool.setVolume(voice.stream, gain, gain)
                }
            }
            if (releases.isNotEmpty()) handler.postDelayed(this, RELEASE_STEP_MS)
        }
    }

    init {
        pool.setOnLoadCompleteListener { _, sample, status ->
            if (status == 0) loaded.add(sample)
            val bankTone = pending.remove(sample)
            if (status != 0) {
                Log.w(TAG, "Could not load sample $sample (status $status)")
                if (bankTone != null) bankStatus[bankTone] = BankStatus.FAILED
            } else if (bankTone != null && bankStatus[bankTone] == BankStatus.LOADING &&
                banks[bankTone]?.values?.all { it in loaded } == true
            ) {
                bankStatus[bankTone] = BankStatus.READY
                Log.i(TAG, "Piano bank ready tone=${bankTone.id} samples=${bankTone.roots.size}")
            }
        }
        prepareTone(tone)
        metronome = List(6) { load("sounds/metronome-$it.wav") }
        functionPress = load("sounds/function-press.wav")
        Log.i(TAG, "Restored piano tone=${tone.id}")
    }

    private fun load(path: String): Int = assets.openFd(path).use { pool.load(it, 1) }

    fun status(tone: PianoTone): BankStatus = bankStatus[tone] ?: BankStatus.LOADING

    fun prepareTone(tone: PianoTone) {
        if (bankStatus[tone] == BankStatus.READY || bankStatus[tone] == BankStatus.LOADING) return
        banks.remove(tone)?.values?.filter { it != 0 }?.forEach { sample ->
            pending.remove(sample)
            loaded.remove(sample)
            pool.unload(sample)
        }
        bankStatus[tone] = BankStatus.LOADING
        val samples = tone.roots.associateWith { root ->
            val path = tone.samplePath(root)
            val sample = try { load(path) }
            catch (error: IOException) {
                Log.w(TAG, "Could not open $path", error)
                0
            }
            if (sample != 0) pending[sample] = tone
            sample
        }
        banks[tone] = samples
        if (0 in samples.values) bankStatus[tone] = BankStatus.FAILED
    }

    fun selectTone(tone: PianoTone) {
        if (tone == this.tone || status(tone) != BankStatus.READY) return
        stopPreview()
        this.tone = tone
        preferences.edit().putString(TONE_KEY, tone.id).apply()
        Log.i(TAG, "Saved piano tone=${tone.id}")
    }

    fun preview(tone: PianoTone) {
        if (status(tone) != BankStatus.READY) return
        val stopping = previewTone == tone
        stopPreview()
        if (stopping) return
        previewTone = tone
        Log.i(TAG, "Preview piano tone=${tone.id}")
        playPreview(tone, PREVIEW_PHRASE)
    }

    fun preview(score: Score) {
        stopPreview()
        val tone = this.tone
        if (status(tone) != BankStatus.READY) return
        val barCount = if (score.bars.first().label == "弱起") 5 else 4
        val end = score.bars.take(barCount).last().let { it.beat + it.duration }
        val millisPerBeat = 60_000.0 / score.tempo
        val phrase = score.onsets.asSequence().takeWhile { it.beat < end }
            .map { onset ->
                val hold = minOf(onset.notes.minOf(ScoreNote::length), end - onset.beat)
                PreviewCue((onset.beat * millisPerBeat).toLong(), (hold * millisPerBeat).toLong().coerceAtLeast(60),
                    *onset.notes.map { it.key.midi }.toIntArray())
            }.toList()
        if (phrase.isEmpty()) return
        previewingScore = true
        Log.i(TAG, "Preview score=${score.title} groups=${phrase.size}")
        playPreview(tone, phrase)
    }

    private fun playPreview(tone: PianoTone, phrase: Iterable<PreviewCue>) {
        val start = SystemClock.uptimeMillis()
        for (cue in phrase) {
            val onset = start + cue.onsetMs
            val voices = ArrayList<Voice>(cue.pitches.size)
            handler.postAtTime({
                val gain = if (cue.pitches.size > 2) .50f else .65f
                for (midi in cue.pitches) playNote(tone, midi, gain)?.let(voices::add)
                previewVoices.addAll(voices)
            }, previewToken, onset)
            handler.postAtTime({
                voices.forEach(::release)
            }, previewToken, onset + cue.holdMs)
            handler.postAtTime({
                previewVoices.removeAll(voices.toSet())
            }, previewToken, onset + cue.holdMs + RELEASE_MS)
        }
        val duration = phrase.maxOf { it.onsetMs + it.holdMs } + RELEASE_MS
        handler.postAtTime({
            previewTone = null
            previewingScore = false
        }, previewToken, start + duration)
    }

    fun stopPreview() {
        handler.removeCallbacksAndMessages(previewToken)
        previewVoices.forEach(::stop)
        previewVoices.clear()
        previewTone = null
        previewingScore = false
    }

    fun note(key: PianoKey, gain: Float = .68f): Voice? = playNote(tone, key.midi, gain)

    private fun playNote(tone: PianoTone, midi: Int, gain: Float): Voice? {
        val root = tone.sampleRoot(midi)
        val sample = banks[tone]?.get(root) ?: return null
        val rate = 2.0.pow((midi - root) / 12.0).toFloat()
        return play(sample, gain, rate)?.also { onPlayedNote(midi) }
    }

    fun shortcut(): Boolean = play(functionPress, .90f, 1f) != null

    fun beat(ordinal: Long, accent: Boolean): Voice? =
        play(metronome[(ordinal % metronome.size).toInt()], if (accent) .976f else .80f, 1f)

    private fun play(sample: Int, gain: Float, rate: Float): Voice? {
        if (sample !in loaded) return null
        val stream = pool.play(sample, gain, gain, 1, 0, rate)
        return if (stream != 0) Voice(stream, gain) else null
    }

    fun release(voice: Voice) = synchronized(releases) {
        if (releases.isEmpty()) handler.postDelayed(fadeReleases, RELEASE_STEP_MS)
        releases[voice] = SystemClock.uptimeMillis()
        pool.setPriority(voice.stream, 0)
    }

    fun stop(voice: Voice?) {
        if (voice != null) pool.stop(voice.stream)
    }

    fun stopReleases() = synchronized(releases) {
        handler.removeCallbacks(fadeReleases)
        releases.keys.forEach(::stop)
        releases.clear()
    }

    override fun close() {
        stopPreview()
        stopReleases()
        pool.release()
    }

    private companion object {
        const val TAG = "PianoAudio"
        const val TONE_KEY = "piano-tone"
        const val RELEASE_MS = 100
        const val RELEASE_STEP_MS = 10L
        // The same phrase as the tone comparison page, with overlapping bass and melody.
        val PREVIEW_PHRASE = listOf(
            PreviewCue(0, 1050, 48),
            PreviewCue(0, 280, 64),
            PreviewCue(300, 280, 67),
            PreviewCue(600, 280, 72),
            PreviewCue(900, 280, 76),
            PreviewCue(1200, 1030, 43),
            PreviewCue(1200, 280, 74),
            PreviewCue(1500, 280, 71),
            PreviewCue(1800, 280, 67),
            PreviewCue(2100, 280, 62),
            PreviewCue(2400, 260, 64),
            PreviewCue(2680, 260, 67),
            PreviewCue(2960, 1040, 48, 60, 64, 72),
        )
    }
}
