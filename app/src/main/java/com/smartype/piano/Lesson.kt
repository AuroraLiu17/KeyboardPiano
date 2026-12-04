package com.smartype.piano

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.floor

internal data class PianoKey(
    val code: String, val note: String, val midi: Int,
    val pivotOffsetMeters: Float, val leverMeters: Float, val travelMeters: Float,
    val id: String = code,
    val band: KeyBand = KeyBand.forMidi(midi),
) {
    val androidCode: Int get() = when (code) {
        "Tab" -> KeyEvent.KEYCODE_TAB
        "Comma" -> KeyEvent.KEYCODE_COMMA
        "BracketLeft" -> KeyEvent.KEYCODE_LEFT_BRACKET
        "BracketRight" -> KeyEvent.KEYCODE_RIGHT_BRACKET
        "Backslash" -> KeyEvent.KEYCODE_BACKSLASH
        "Minus" -> KeyEvent.KEYCODE_MINUS
        "Equal" -> KeyEvent.KEYCODE_EQUALS
        "Period" -> KeyEvent.KEYCODE_PERIOD
        "Slash" -> KeyEvent.KEYCODE_SLASH
        "Semicolon" -> KeyEvent.KEYCODE_SEMICOLON
        "Quote" -> KeyEvent.KEYCODE_APOSTROPHE
        "Backspace" -> KeyEvent.KEYCODE_DEL
        "ShiftLeft" -> KeyEvent.KEYCODE_SHIFT_LEFT
        "ShiftRight" -> KeyEvent.KEYCODE_SHIFT_RIGHT
        else -> KeyEvent.keyCodeFromString("KEYCODE_" + code.removePrefix("Key").removePrefix("Digit"))
    }
    val pitch: String get() = note.replace('#', '♯').replace('b', '♭')
    val physicalLabel: String get() = when (code) {
        "ShiftLeft" -> "左 Shift"
        "ShiftRight" -> "右 Shift"
        "Slash" -> "/"
        "Quote" -> "'"
        "Semicolon" -> ";"
        "Comma" -> ","
        "Period" -> "."
        "Tab" -> "Tab"
        "Backspace" -> "退格"
        "BracketLeft" -> "["
        "BracketRight" -> "]"
        "Backslash" -> "\\"
        "Minus" -> "-"
        "Equal" -> "="
        else -> code.removePrefix("Key").removePrefix("Digit")
    }
}

internal enum class KeyBand {
    BASE, LOW, HIGH;

    companion object {
        fun forMidi(midi: Int) = when (midi) {
            in 36..47 -> LOW
            in 72..83 -> HIGH
            else -> BASE
        }
    }
}

/** All normal keys stay available. Required notes take priority on shared switches. */
internal fun visibleKeyboard(keys: Collection<PianoKey>, bands: Set<KeyBand>, required: List<PianoKey>): List<PianoKey> =
    (required + keys).filter { it.band == KeyBand.BASE || it.band in bands }.distinctBy(PianoKey::code)

internal enum class PianoHand(val id: String) { LEFT("left"), RIGHT("right") }
internal data class ScoreNote(
    val key: PianoKey, val beat: Double, val length: Double, val hand: PianoHand, val finger: Int?,
    val writtenNote: String = key.note,
) {
    val cardId get() = finger?.let { "${key.id}_${hand.id}_$it" }
}
internal data class Onset(val beat: Double, val notes: List<ScoreNote>, val sustained: List<ScoreNote>)
internal data class ScoreBar(val label: String, val beat: Double, val duration: Double, val notes: List<ScoreNote>)
@ConsistentCopyVisibility
internal data class Practice private constructor(
    val name: String, val assetId: String,
    val comparison: Boolean = false, val high: Boolean = false, val shift: Boolean = false,
    val inLibrary: Boolean = false,
) {
    val hasSections get() = this == ELISE || inLibrary
    companion object {
        val ELISE = Practice("ELISE", "score.json")
        val RANGE_STUDY = Practice("RANGE_STUDY", "range-study-score.json")
        val LOW_SHIFT = Practice("LOW_SHIFT", "low_shift", comparison = true, shift = true)
        val comparisons = listOf(
            Practice("LOW", "low", comparison = true), Practice("HIGH", "high", comparison = true, high = true),
            LOW_SHIFT, Practice("HIGH_SHIFT", "high_shift", comparison = true, high = true, shift = true),
        )
        fun comparison(high: Boolean, shift: Boolean) = comparisons.first {
            it.high == high && it.shift == shift
        }
        fun song(id: String) = Practice(id, id, inLibrary = true)
    }
}

internal class Score private constructor(source: JSONObject, val keys: Map<String, PianoKey>, practice: Practice) {
    val countIn = source.getInt("countInBeats")
    val tempo = defaultPracticeTempo(source.getInt("defaultBpm"))
    val preview = source.getDouble("previewBeats")
    val title = source.getString("title")
    val subtitle = source.optString("subtitle")
    val category = source.optString("category")
    val difficulty = source.optInt("difficulty")
    val difficultyLabel get() = difficultyNames.getOrNull(difficulty - 1)?.let { "L$difficulty · $it" }
    val beatsPerBar = source.optInt("beatsPerBar", 3)
    val beatUnit = source.optInt("beatUnit", 8)
    val upperKeyboard = source.optBoolean("upperKeyboard")
    val hasFlatSignature = practice == Practice.ELISE
    val bars: List<ScoreBar>
    val notes: List<ScoreNote>
    val onsets: List<Onset>
    val totalBeats: Double

    init {
        check(keys.size == when {
            practice.comparison -> 36
            upperKeyboard -> 24
            else -> 48
        })
        for (band in keys.values.groupBy(PianoKey::band).values) {
            val codes = band.map(PianoKey::androidCode)
            check(KeyEvent.KEYCODE_UNKNOWN !in codes && codes.toSet().size == band.size)
        }
        val barArray = source.getJSONArray("bars")
        val mapping = source.getJSONObject("fingering")
        var position = 0.0
        bars = List(barArray.length()) { i ->
            val bar = barArray.getJSONObject(i)
            val duration = bar.getDouble("beats")
            val events = buildList {
                for (hand in PianoHand.entries) {
                    val voice = bar.getJSONArray(hand.id)
                    for (j in 0 until voice.length()) {
                        val event = voice.getJSONArray(j)
                        val pitch = event.getString(1)
                        val key = keys.getValue(mapping.getJSONObject(hand.id).getString(pitch))
                        val finger = if (event.isNull(3)) null else event.getInt(3).also { check(it in 1..5) }
                        add(ScoreNote(key, position + event.getDouble(0), event.getDouble(2), hand, finger, pitch))
                    }
                }
            }
            ScoreBar(bar.getString("label"), position, duration, events).also { position += duration }
        }
        notes = bars.flatMap(ScoreBar::notes)
        totalBeats = position
        onsets = notes.groupBy(ScoreNote::beat).entries.sortedBy { it.key }.map { (beat, attacks) ->
            Onset(beat, attacks, notes.filter { it.beat < beat && it.beat + it.length > beat })
        }
    }

    companion object {
        private val difficultyNames = listOf("入门", "基础", "中级", "进阶", "挑战")

        fun load(context: Context): Map<Practice, Score> = buildMap {
            fun json(name: String) = context.assets.open(name).bufferedReader().use { it.readText() }
            fun keys(name: String, band: KeyBand? = null): Map<String, PianoKey> {
                val array = JSONArray(json(name))
                return List(array.length()) { i ->
                    val record = array.getJSONObject(i)
                    val midi = record.getInt("midi")
                    PianoKey(record.getString("code"), record.getString("note"), midi,
                        record.getDouble("pivotOffsetMeters").toFloat(), record.getDouble("leverMeters").toFloat(),
                        record.getDouble("travelMeters").toFloat(), record.optString("id", record.getString("code")),
                        band ?: KeyBand.forMidi(midi))
                }.associateBy(PianoKey::id)
            }
            val standardKeys = keys("keys.json")
            val upperKeys = keys("upper-keys.json", KeyBand.BASE)
            fun normalScore(source: JSONObject, practice: Practice) =
                Score(source, if (source.optBoolean("upperKeyboard")) upperKeys else standardKeys, practice)
            for (practice in listOf(Practice.ELISE, Practice.RANGE_STUDY)) {
                put(practice, normalScore(JSONObject(json(practice.assetId)), practice))
            }
            for (practice in Practice.comparisons) {
                val prefix = "compare-${practice.assetId}-"
                put(practice, Score(JSONObject(json("${prefix}score.json")), keys("${prefix}keys.json"), practice))
            }
            val library = JSONArray(json("song-library.json"))
            for (i in 0 until library.length()) {
                val source = library.getJSONObject(i)
                val practice = Practice.song(source.getString("id"))
                check(put(practice, normalScore(source, practice)) == null) { "Duplicate song ${practice.name}" }
            }
        }
    }
}

internal enum class Mode(val title: String) {
    WAIT("逐音跟弹"), KEYS("亮键弹"), MEMORY("脱稿弹"), RHYTHM("按拍跟弹"), DEMO("听示范");

    val selfPaced get() = this == WAIT || this == KEYS || this == MEMORY
}
internal enum class PracticeUnit(val title: String) { PHRASE("小段"), BAR("小节") }
internal data class RecentPractice(val song: Practice, val range: IntRange, val mode: Mode)
internal data class NoteCue(val note: ScoreNote, val holding: Boolean)
internal data class GuideState(
    val title: String,
    val detail: String = "",
    val targets: List<NoteCue> = emptyList(),
    val next: Set<String> = emptySet(),
    val wrong: String? = null,
    val sheetBeat: Double = 0.0,
    val lights: Set<String> = emptySet(),
    val correct: Set<String> = emptySet(),
    val countIn: String? = null,
)

internal class Lesson(
    private val scores: Map<Practice, Score>,
    private val audio: PianoAudio,
    private val progress: SharedPreferences,
) : AutoCloseable {
    var practice by mutableStateOf(Practice.ELISE)
        private set
    val score get() = scores.getValue(practice)
    fun scoreFor(practice: Practice) = scores.getValue(practice)
    val library = scores.filterKeys { it == Practice.ELISE || it.inLibrary }
    var recent by mutableStateOf(restoreRecent())
        private set
    val standardScores = scores.filterKeys { !it.comparison }.values
    val standardKeys = buildMap {
        for (score in standardScores) putAll(score.keys)
    }
    var mode by mutableStateOf(Mode.WAIT)
        private set
    var unit by mutableStateOf(PracticeUnit.PHRASE)
        private set
    private val elisePhrases = listOf(0..1, 2..3, 4..5, 6..8)
    private val ranges = mutableStateMapOf<Practice, IntRange>()
    val range get() = ranges[practice] ?: defaultRange(practice)
    val choices get() = if (unit == PracticeUnit.BAR) score.bars.indices.map { it..it } else phraseChoices
    val phraseChoices get() = when {
        practice == Practice.ELISE -> elisePhrases
        else -> score.bars.indices.chunked(4).map { it.first()..it.last() }
    }
    val previousRange get() = if (practice.hasSections) choices.lastOrNull { it.last < range.first } else null
    val nextRange get() = if (practice.hasSections) choices.firstOrNull { it.first > range.last } else null
    private fun progressKey(song: Practice) = if (song == Practice.ELISE) "elise-bars" else "song-${song.assetId}-bars"
    private val progressKey get() = progressKey(practice)
    private var completedBars by mutableStateOf(progress.getStringSet(progressKey, emptySet()).orEmpty().toSet())
    private var startedSongs by mutableStateOf(progress.getStringSet("started-songs", emptySet()).orEmpty().toSet())
    val unplayedSongs by derivedStateOf {
        library.keys.filter { song ->
            song.assetId !in startedSongs && song != recent?.song && completedBars(song).isEmpty()
        }
    }
    private fun completedBars(song: Practice) = if (song == practice) completedBars
        else progress.getStringSet(progressKey(song), emptySet()).orEmpty()

    fun practiced(selection: IntRange) = selection.all { it.toString() in completedBars }
    fun proficiency(song: Practice): String {
        val bars = scoreFor(song).bars.indices
        val completed = completedBars(song)
        val count = bars.count { it.toString() in completed }
        val stable = if (song == practice) stableBars else
            progress.getStringSet("stable-${progressKey(song)}", emptySet()).orEmpty()
        return if (count == 0) "未练" else "已练 $count/${bars.count()}" +
            if (stable.isEmpty()) " 小节" else " · 慢练达标 ${stable.size} 节"
    }

    fun defaultRange(song: Practice) = scoreFor(song).bars.indices
    private fun restoreRecent(): RecentPractice? {
        val song = library.keys.firstOrNull { it.assetId == progress.getString("recent-song", null) } ?: return null
        val range = progress.getInt("recent-first", -1)..progress.getInt("recent-last", -1)
        if (range.isEmpty() || range.first !in scoreFor(song).bars.indices || range.last !in scoreFor(song).bars.indices) return null
        val mode = Mode.entries.firstOrNull { it.name == progress.getString("recent-mode", null) } ?: Mode.WAIT
        return RecentPractice(song, range, mode)
    }

    fun rangeLabel(selection: IntRange, score: Score = this.score): String {
        val first = score.bars[selection.first].label
        val last = score.bars[selection.last].label
        return when {
            selection == score.bars.indices -> "全段"
            selection.first == selection.last -> if (first == "弱起") first else "第 $first 小节"
            first == "弱起" -> "弱起至第 $last 小节"
            else -> "第 $first–$last 小节"
        }
    }

    private val firstBeat get() = score.bars[range.first].beat
    private val endBeat get() = score.bars[range.last].let { it.beat + it.duration }
    private var onsets = sectionOnsets()
    private var lights = sectionLights()
    private var extensionSchedule = sectionExtensionSchedule()
    var extensionBands by mutableStateOf(emptySet<KeyBand>())
        private set
    private data class KeyboardRequest(val practice: Practice, val bands: Set<KeyBand>, val priority: List<String>)
    private var keyboardRequest: KeyboardRequest? = null
    private var inputs = emptyMap<Int, PianoKey>()
    private val freeInputs by lazy {
        visibleKeyboard(scoreFor(Practice.ELISE).keys.values, emptySet(), emptyList()).associateBy(PianoKey::androidCode)
    }
    val freeKeys by lazy { freeInputs.values.mapTo(mutableSetOf(), PianoKey::id) }
    var visibleKeys = emptySet<String>()
        private set
    var state by mutableStateOf(idle())
        private set
    private var rhythmBeat by mutableStateOf<Double?>(null)
    val rhythmPlayhead get() = rhythmBeat.takeIf {
        running && mode == Mode.RHYTHM && !slowActive && !demoPreviewing
    }
    var running by mutableStateOf(false)
        private set
    val keyMotion = PianoPressMotion()
    val shortcutMotion = PianoPressMotion()
    var shortcutHint by mutableStateOf<PianoShortcutHint?>(null)
        private set
    var tempoBpm by mutableStateOf(score.tempo)
        private set
    private var roundBpm = tempoBpm
    private val metronome = PianoMetronome()
    var metronomeEnabled by mutableStateOf(false)
        private set
    private var beatsOverride by mutableStateOf<Int?>(null)
    val meterLabel get() = beatsOverride?.let { "每小节 $it 拍" } ?: "随谱 ${score.beatsPerBar}/${score.beatUnit}"
    private var beatVoice: PianoAudio.Voice? = null
    private class ShortcutDemo(val started: Long, val previous: GuideState, val clock: PianoBeatClock) {
        var next = 0
    }
    private var shortcutDemo by mutableStateOf<ShortcutDemo?>(null)
    val demoPreviewing get() = shortcutDemo != null
    private val held = mutableMapOf<String, PianoAudio.Voice?>()
    private val heldSwitches = mutableMapOf<Int, PianoKey>()
    private val sustainedStreams = ArrayDeque<PianoAudio.Voice>(10)
    var pedalDown = false
        private set
    private val accepted = mutableMapOf<String, Long>()
    private data class RecordedOnset(val at: Long, val codes: MutableSet<String>)
    private val recorded = mutableListOf<RecordedOnset>()
    private val timedHits = mutableMapOf<Int, MutableSet<String>>()
    private val slowFirstHits = mutableMapOf<Int, Long>()
    private val mistakes = sortedMapOf<Int, PianoKey?>()
    var reviewIndex by mutableStateOf(0)
        private set
    val issueOnset get() = mistakes.keys.elementAtOrNull(reviewIndex)?.let(onsets::get)
    val issueCount get() = mistakes.size
    private var stableBars by mutableStateOf(progress.getStringSet("stable-$progressKey", emptySet()).orEmpty().toSet())
    private class SlowPractice(var clock: PianoBeatClock, val bpm: Int) {
        var demonstration = true
        var streak = 0
        var lastRound = ""
    }
    private var slow by mutableStateOf<SlowPractice?>(null)
    val slowActive get() = slow != null
    val slowDemonstrating get() = slow?.demonstration == true
    private val timedSounds = mutableListOf<Pair<Double, PianoAudio.Voice>>()
    private var index = 0
    private var roundClock: PianoBeatClock? = null
    private var nextPlay = 0
    private var wrong: String? = null
    private var wrongUntil = 0L
    private var correct = emptySet<String>()
    private var correctUntil = 0L
    private var pausedAt = 0L
    private var pausedBeat: Double? = null
    private var countdownBeat = 0.0
    private val countdownPulse get() = firstBeat + floor(countdownBeat - firstBeat + BEAT_EPSILON)
    private var countdownBeats = 0
    private enum class Result { GUIDED, OTHER }
    private var result by mutableStateOf<Result?>(null)
    private val clockBpm get() = if (shortcutDemo == null && mode == Mode.RHYTHM && (running || pausedAt != 0L)) {
        roundBpm
    } else tempoBpm

    init { showOnset(0) }

    fun selectPractice(selected: Practice) {
        if (practice == selected) return
        stop()
        practice = selected
        tempoBpm = score.tempo
        metronome.changeFreeTempo(System.nanoTime(), tempoBpm)
        completedBars = progress.getStringSet(progressKey, emptySet()).orEmpty().toSet()
        stableBars = progress.getStringSet("stable-$progressKey", emptySet()).orEmpty().toSet()
        if (practice.comparison && mode in listOf(Mode.KEYS, Mode.MEMORY)) mode = Mode.WAIT
        if (practice.hasSections && !practiced(range)) mode = Mode.WAIT
        updateSection()
        state = idle()
        Log.i(TAG, "practice=${practice.name} groups=${score.onsets.size}")
    }

    fun select(selected: Mode) {
        if (mode == selected) return
        stop()
        mode = selected
        state = idle()
    }

    fun selectRange(selection: IntRange, keepMode: Boolean = false) {
        if (!practice.hasSections || selection == range && (practiced(selection) || mode == Mode.WAIT)) return
        check(!selection.isEmpty() && selection.first in score.bars.indices && selection.last in score.bars.indices)
        stop()
        ranges[practice] = selection
        if (!keepMode && !practiced(selection)) mode = Mode.WAIT
        updateSection()
        state = idle()
        Log.i(TAG, "range=$selection mode=$mode groups=${onsets.size}")
    }

    fun toggleUnit() {
        selectUnit(if (unit == PracticeUnit.PHRASE) PracticeUnit.BAR else PracticeUnit.PHRASE)
        selectRange(choices.first { range.first in it })
    }

    fun selectUnit(unit: PracticeUnit) {
        this.unit = unit
    }

    private fun sectionOnsets() = score.onsets.filter { it.beat >= firstBeat && it.beat < endBeat }
    private fun sectionLights() = onsets.flatMap(Onset::notes).codes()
    private fun sectionExtensionSchedule() = PianoExtensionSchedule(onsets.flatMap { it.notes + it.sustained }.distinct())
    private fun updateSection() {
        onsets = sectionOnsets()
        lights = sectionLights()
        extensionSchedule = sectionExtensionSchedule()
        showOnset(0)
    }

    private fun showOnset(index: Int) {
        val onset = onsets.getOrNull(index.coerceIn(0, onsets.lastIndex.coerceAtLeast(0))) ?: return
        showKeyboard(onset.beat, onset.notes + onset.sustained)
    }

    private fun showKeyboard(beat: Double, current: List<ScoreNote>) {
        if (practice.comparison && keyboardRequest?.practice == practice) return
        val bands = if (practice.comparison) setOf(if (practice.high) KeyBand.HIGH else KeyBand.LOW)
            else extensionSchedule.bandsAt(beat)
        val priority = if (bands.size > 1) current.map(ScoreNote::key)
            .filter { it.band in bands }.distinctBy(PianoKey::code) else emptyList()
        val request = KeyboardRequest(practice, bands, priority.map(PianoKey::id))
        if (request == keyboardRequest) return
        keyboardRequest = request
        val keys = visibleKeyboard(score.keys.values, bands, priority)
        inputs = keys.associateBy(PianoKey::androidCode)
        visibleKeys = keys.mapTo(mutableSetOf(), PianoKey::id)
        if (!practice.comparison && (extensionBands != bands || request.priority.isEmpty())) {
            Log.i(TAG, "Keyboard bands=$bands notes=${keys.size} beat=$beat practice=$practice")
        }
        extensionBands = bands
    }

    private fun showTimedKeyboard(beat: Double, active: List<ScoreNote>, upcoming: Onset?) {
        showKeyboard(beat, active + upcoming?.notes.orEmpty())
    }

    private fun previewOnset(beat: Double) =
        onsets.firstOrNull { it.beat > beat && it.beat - beat <= score.preview }

    fun reset(now: Long = System.nanoTime()) {
        stop(now)
        state = idle()
    }
    fun toggle(now: Long = System.nanoTime()) {
        if (slowActive) {
            if (running) endSlow() else startOrResume(now)
            return
        }
        if (stopShortcutDemo(now)) return
        if (running) {
            when (mode) {
                Mode.MEMORY -> finishMemory()
                Mode.WAIT, Mode.KEYS -> reset()
                else -> pause(now)
            }
            return
        }
        begin(now)
    }

    fun startOrResume(now: Long = System.nanoTime()) {
        if (running) return
        val practice = slow
        if (practice != null) startSlowRound(practice, now) else begin(now)
    }

    private fun begin(now: Long) {
        if (onsets.isEmpty()) {
            result = Result.OTHER
            state = GuideState("这一段是休止", sheetBeat = firstBeat)
            return
        }
        if (pausedAt != 0L) {
            val beat = pausedBeat
            if (beat != null) {
                countdownBeat = beat
                countdownBeats = 3
                roundClock = metronome.startPlayback(now, countdownPulse - countdownBeats, clockBpm)
                nextPlay = onsets.indexOfFirst { it.beat >= beat }.coerceAtLeast(0)
            } else roundClock?.shift(now - pausedAt)
            pausedBeat = null
            pausedAt = 0L
        } else {
            val wasPedaling = pedalDown
            stop()
            pedalDown = wasPedaling
            roundBpm = tempoBpm
            countdownBeat = firstBeat
            countdownBeats = score.countIn
            if (!mode.selfPaced) roundClock = metronome.startPlayback(now, firstBeat - countdownBeats, roundBpm)
            state = idle()
        }
        running = true
        result = null
        if (practice in library) {
            recent = RecentPractice(practice, range, mode)
            startedSongs = startedSongs + practice.assetId
            progress.edit().putString("recent-song", practice.assetId).putInt("recent-first", range.first)
                .putInt("recent-last", range.last).putString("recent-mode", mode.name)
                .putStringSet("started-songs", startedSongs).apply()
        }
        Log.i(TAG, "practice=${practice.name} range=$range mode=$mode started groups=${onsets.size}")
        frame(now)
    }

    fun shortcut(key: PianoShortcut, now: Long = System.nanoTime()) {
        audio.shortcut()
        val message = when (key) {
            PianoShortcut.F1 -> {
                stopBeatAudio()
                metronomeEnabled = metronome.toggle(now, clockBpm)
                if (metronomeEnabled) "节拍器已打开" else "节拍器已关闭"
            }
            PianoShortcut.F2 -> adjustTempo(-5, now)
            PianoShortcut.F3 -> adjustTempo(5, now)
            PianoShortcut.F4 -> {
                reset(now)
                startOrResume(now)
                "重练本段"
            }
            PianoShortcut.F5 -> if (slowActive) {
                replaySlow(now)
                "再听示范"
            } else if (toggleShortcutDemo(now)) "播放本段示范" else "已停止示范"
            PianoShortcut.F6 -> {
                pausePractice(now)
                "已暂停"
            }
            PianoShortcut.F10 -> {
                reset(now)
                "已停止 · 回到本段开头"
            }
            PianoShortcut.F11 -> moveSection(previous = true)
            PianoShortcut.F12 -> moveSection(previous = false)
        }
        val previous = shortcutHint
        shortcutHint = if (key.adjustsTempo && previous?.key?.adjustsTempo == true) {
            previous.updateTempo(key, message, now)
        } else PianoShortcutHint(key, message, now)
        shortcutMotion.press(key.name, now)
        Log.i(TAG, "shortcut=${key.name} feedback=$message")
    }

    fun tapShortcut(key: PianoShortcut) {
        val now = System.nanoTime()
        shortcut(key, now)
        shortcutMotion.release(key.name, now)
    }

    private fun adjustTempo(change: Int, now: Long): String {
        tempoBpm = (tempoBpm + change).coerceIn(30, 240)
        val demo = shortcutDemo
        if (demo != null) demo.clock.changeTempo(now, tempoBpm)
        else if (mode == Mode.DEMO) roundClock?.changeTempo(pausedAt.takeIf { it != 0L } ?: now, tempoBpm)
        metronome.changeFreeTempo(now, clockBpm)
        return if (clockBpm != tempoBpm) "下轮速度 $tempoBpm BPM" else "当前速度 $tempoBpm BPM"
    }

    fun cycleMeter() {
        val meters = listOf(null, 2, 3, 4, 6)
        beatsOverride = meters[(meters.indexOf(beatsOverride) + 1) % meters.size]
    }

    private fun moveSection(previous: Boolean): String {
        val selection = if (previous) previousRange else nextRange
        if (selection == null) return when {
            !practice.hasSections -> "当前练习无分段"
            range == score.bars.indices -> "当前为全段"
            previous -> "已是第一段"
            else -> "已是最后一段"
        }
        if (slowActive) startSlowAt(selection.first) else selectRange(selection)
        val unitLabel = if (unit == PracticeUnit.BAR) "节" else "段"
        return "${if (previous) "上一" else "下一"}$unitLabel · ${rangeLabel(selection)}"
    }

    private fun toggleShortcutDemo(now: Long): Boolean {
        if (stopShortcutDemo(now)) return false
        if (running && mode == Mode.DEMO) {
            pause(now)
            return false
        }
        stopTimedAudio()
        releaseKeys()
        val active = roundClock?.takeIf { running && !mode.selfPaced }
        shortcutDemo = ShortcutDemo(now, state, metronome.startPlayback(now, firstBeat, tempoBpm, active))
        frame(now)
        return true
    }

    fun toggleResultDemo() {
        if (hasGuidedResult) toggleShortcutDemo(System.nanoTime())
    }

    private fun stopShortcutDemo(now: Long): Boolean {
        val demo = shortcutDemo ?: return false
        stopTimedAudio()
        shortcutDemo = null
        metronome.continueFreeFrom(demo.clock, now, clockBpm)
        if (running && !mode.selfPaced) roundClock?.shift(now - demo.started)
        state = demo.previous
        if (mode.selfPaced) showOnset(index)
        else {
            val beat = state.sheetBeat
            showTimedKeyboard(beat, score.notes.filter { beat >= it.beat && beat < it.beat + it.length },
                if (mode == Mode.RHYTHM) previewOnset(beat) else null)
        }
        return true
    }

    fun key(event: KeyEvent, freePlay: Boolean = false): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_SPACE) {
            when (event.action) {
                KeyEvent.ACTION_DOWN -> if (!event.isCanceled && !pedalDown) {
                    pedalDown = true
                    Log.i(TAG, "Sustain down device=${event.device?.name ?: "unknown"}")
                }
                KeyEvent.ACTION_UP -> {
                    if (pedalDown) Log.i(TAG, "Sustain up voices=${sustainedStreams.size}")
                    releasePedal(fade = !event.isCanceled)
                }
            }
            return true
        }
        if (event.action == KeyEvent.ACTION_UP) {
            val key = heldSwitches.remove(event.keyCode) ?: return event.keyCode in (if (freePlay) freeInputs else inputs)
            val now = System.nanoTime()
            keyMotion.release(key.id, now)
            held.remove(key.id)?.let { voice ->
                when {
                    event.isCanceled -> audio.stop(voice)
                    pedalDown -> {
                        if (sustainedStreams.size == 10) audio.release(sustainedStreams.removeFirst())
                        sustainedStreams.addLast(voice)
                    }
                    else -> audio.release(voice)
                }
            }
            accepted.remove(key.id)
            if (!freePlay && running && mode.selfPaced) frame(now)
            return true
        }
        if (event.action != KeyEvent.ACTION_DOWN || event.isCanceled) return false
        val now = System.nanoTime()
        if (!freePlay && !slowActive && !demoPreviewing && running && mode == Mode.RHYTHM && extensionSchedule.usesBoth) {
            val beat = checkNotNull(roundClock).beatAt(now)
            showTimedKeyboard(beat, score.notes.filter { beat >= it.beat && beat < it.beat + it.length },
                onsets.firstOrNull { it.beat > beat && it.beat - beat <= score.preview })
        }
        val key = (if (freePlay) freeInputs else inputs)[event.keyCode] ?: return false
        if (event.repeatCount > 0 || event.keyCode in heldSwitches) return true
        if (!freePlay && !slowActive && !demoPreviewing && !practice.comparison && !running &&
            !hasResult && mode.selfPaced && pausedAt == 0L) begin(now)
        keyMotion.press(key.id, now)
        held[key.id] = audio.note(key)
        heldSwitches[event.keyCode] = key
        val device = event.device?.name ?: "unknown"
        if (freePlay) {
            Log.i(TAG, "key=${key.code} free play device=$device")
            return true
        }
        slow?.let { practice ->
            if (running && !practice.demonstration) {
                recordTimedHit(key, now, practice.clock, firstBeat, slowRound = true)
                frame(now)
            }
            return true
        }
        if (demoPreviewing || !running || mode == Mode.DEMO || onsets.isEmpty()) {
            Log.i(TAG, "key=${key.code} down device=$device")
            return true
        }
        when (mode) {
            Mode.WAIT, Mode.KEYS -> accept(key, now, device)
            Mode.MEMORY -> {
                val previous = recorded.lastOrNull()
                if (previous != null && now - previous.at <= CHORD_WINDOW && key.id !in previous.codes &&
                    previous.codes.all { it in held }) previous.codes.add(key.id)
                else recorded.add(RecordedOnset(now, mutableSetOf(key.id)))
                val current = recorded.lastIndex.coerceAtMost(onsets.lastIndex)
                showOnset(if (recorded.last().codes.size >= onsets[current].notes.size) current + 1 else current)
            }
            Mode.RHYTHM -> recordTimedHit(key, now, checkNotNull(roundClock), countdownBeat)
            Mode.DEMO -> Unit
        }
        frame(now)
        return true
    }

    private fun accept(key: PianoKey, now: Long, device: String) {
        val group = onsets[index]
        val newNote = group.notes.any { it.key == key }
        val guided = mode == Mode.WAIT
        if (!newNote && (!guided || group.sustained.none { it.key == key })) {
            if (!guided) accepted.clear()
            mistakes[index] = key
            fail(key, now)
            return
        }
        if (!guided) accepted.entries.removeAll { now - it.value > CHORD_WINDOW }
        if (newNote) accepted[key.id] = now
        wrong = null
        if (accepted.size != group.notes.size || (guided && group.sustained.any { it.key.id !in held })) return
        index++
        accepted.clear()
        correct = group.notes.codes()
        correctUntil = now + 170_000_000
        Log.i(TAG, "accepted=$index notes=${group.notes.joinToString { it.key.code }} device=$device")
        if (index == onsets.size) done()
    }

    private fun fail(key: PianoKey, now: Long) {
        wrong = key.id
        wrongUntil = now + 200_000_000
    }
    private fun idle() = GuideState(mode.title, when (mode) {
        Mode.WAIT -> "沿亮线找到目标键。蓝色左手，绿色右手。"
        Mode.KEYS -> "琴键微亮。按自己的速度弹，弹对整段就会确认。"
        Mode.MEMORY -> "凭记忆弹完，按回车或选择「弹完了」。"
        Mode.RHYTHM -> "听三拍预备。小提示预告下一键，到拍时变亮。"
        Mode.DEMO -> "三拍预备后，自动演奏双手旋律。"
    }, targets = if (!practice.comparison && mode == Mode.WAIT) onsets.firstOrNull()?.notes.orEmpty().map { NoteCue(it, false) }
        else emptyList(), sheetBeat = firstBeat, lights = if (mode == Mode.KEYS) lights else emptySet())

    fun frame(now: Long) {
        slow?.let {
            if (running) frameSlow(it, now)
            return
        }
        shortcutDemo?.let { demo ->
            val clock = demo.clock
            val beat = clock.beatAt(now)
            if (beat >= endBeat) stopShortcutDemo(now)
            else if (clock.reached(firstBeat, now)) {
                clock.takePulse(now)?.let { playScorePulse(it, firstBeat, automatic = false) }
                releaseTimedNotes(beat)
                demo.next = playDemo(demo.next, beat, now, clock)
                showTimedState(beat, beat - firstBeat, demo = true)
            }
            return
        }
        if (pausedAt == 0L && (!running || mode.selfPaced)) metronome.takeFreePulse(now)?.let { pulse ->
            if (metronome.canClick(pulse)) playManualPulse(pulse, pulse.ordinal % (beatsOverride ?: score.beatsPerBar) == 0L)
        }
        if (correct.isNotEmpty() && correctUntil <= now) {
            correct = emptySet()
            if (!running) state = state.copy(correct = correct)
        }
        if (!running) return
        if (wrongUntil <= now) wrong = null
        if (mode == Mode.MEMORY) return
        if (mode.selfPaced) showOnset(index)
        if (mode == Mode.KEYS) {
            state = GuideState(mode.title, if (wrong == null) "沿着曲谱按自己的速度弹。" else "这一组再试一次。",
                wrong = wrong, sheetBeat = onsets[index].beat, lights = lights, correct = correct)
            return
        }
        if (mode == Mode.WAIT) {
            val group = onsets[index]
            val remaining = group.notes.filterNot { it.key.id in accepted }
            val restore = group.sustained.filterNot { it.key.id in held }
            val name = (restore.ifEmpty { remaining }).joinToString(" + ") { it.key.pitch }
            val action = when {
                restore.isNotEmpty() -> "重新按住"
                remaining.size > 1 -> "同按"
                else -> "按下"
            }
            val waiting = group.notes.map { NoteCue(it, it.key.id in accepted) }
            val sustained = group.sustained.map { NoteCue(it, it.key.id in held) }
            val targets = if (restore.isEmpty()) sustained + waiting else sustained
            state = GuideState("$action $name",
                if (sustained.any(NoteCue::holding) || accepted.isNotEmpty()) "保持已按下的键"
                else wrong?.let { id -> score.keys.values.firstOrNull { it.id == id }?.let { "误按 ${it.pitch}，再试这一音" } }.orEmpty(),
                targets, if (restore.isEmpty()) emptySet() else remaining.codes(), wrong, group.beat, correct = correct)
            return
        }
        val clock = checkNotNull(roundClock)
        val beat = clock.beatAt(now)
        val elapsed = beat - countdownBeat
        if (beat >= endBeat) {
            done(now)
            return
        }
        if (mode == Mode.RHYTHM) rhythmBeat = beat.takeIf { elapsed >= 0 }
        clock.takePulse(now)?.let { pulse ->
            playScorePulse(pulse, countdownPulse, automatic = pulse.ordinal < countdownBeats || mode == Mode.RHYTHM)
        }
        releaseTimedNotes(beat)
        if (mode == Mode.DEMO) nextPlay = playDemo(nextPlay, beat, now, clock)
        showTimedState(beat, elapsed, mode == Mode.DEMO)
    }

    private fun playScorePulse(pulse: PianoPulse, scoreStart: Double, automatic: Boolean) {
        val accent = beatsOverride?.let { pulse.ordinal % it == 0L }
            ?: (pulse.beat < scoreStart && pulse.ordinal == 0L || score.bars.any {
                it.label != "弱起" && abs(it.beat - pulse.beat) < .001
            })
        if (metronome.canClick(pulse)) playManualPulse(pulse, accent)
        else if (automatic && metronome.setting == PianoMetronome.Setting.FOLLOW_SCORE) playBeat(pulse.ordinal, accent)
    }

    private fun playManualPulse(pulse: PianoPulse, accent: Boolean) {
        playBeat(pulse.ordinal, accent)
        if (metronome.markClick()) Log.i(TAG, "manual metronome first beat bpm=$clockBpm beat=${pulse.beat}")
    }

    private fun releaseTimedNotes(beat: Double) {
        val streams = timedSounds.iterator()
        while (streams.hasNext()) {
            val (end, voice) = streams.next()
            if (end <= beat) {
                audio.release(voice)
                streams.remove()
            }
        }
    }

    private fun playDemo(from: Int, beat: Double, now: Long, clock: PianoBeatClock): Int {
        var next = from
        while (next < onsets.size && clock.reached(onsets[next].beat, now)) {
            val group = onsets[next++]
            if (beat - group.beat >= .22) continue
            if (next == 1) Log.i(TAG, "demo first onset bpm=${clock.bpm} beat=${group.beat}")
            for (note in group.notes) {
                val end = group.beat + note.length * .92
                if (end > beat) audio.note(note.key, .53f)?.let { timedSounds.add(end to it) }
            }
        }
        return next
    }

    private fun showTimedState(beat: Double, elapsed: Double, demo: Boolean) {
        val upcoming = if (demo) null else previewOnset(beat)
        val active = if (elapsed < 0) emptyList() else score.notes.filter { beat >= it.beat && beat < it.beat + it.length }
        showTimedKeyboard(beat, active, upcoming)
        val attacks = active.filter { beat - it.beat <= .25 }
        val name = (attacks.ifEmpty { active }).joinToString(" + ") { it.key.pitch }
        state = GuideState(
            if (elapsed < 0) ""
            else if (name.isEmpty()) "休止"
            else if (demo) name
            else (if (attacks.size > 1) "同按 " else if (attacks.isEmpty()) "保持 " else "按下 ") + name,
            upcoming?.let { "下一组 " + it.notes.joinToString(" + ") { note -> note.key.pitch } } ?: "",
            active.map { NoteCue(it, it.length > .5 && beat - it.beat > .25) },
            upcoming?.notes?.codes().orEmpty(), if (demo) null else wrong,
            floor(beat.coerceAtLeast(firstBeat) * 4) / 4,
            countIn = if (elapsed < 0) countdownText(beat, countdownPulse, countdownBeats)
                else if (!demo && elapsed < .25) "你开始" else null)
    }

    private fun countdownText(beat: Double, start: Double, count: Int) =
        (kotlin.math.ceil(start - beat - BEAT_EPSILON).toInt()).coerceIn(1, count.coerceAtLeast(1)).toString()

    private fun recordTimedHit(key: PianoKey, now: Long, clock: PianoBeatClock, start: Double, slowRound: Boolean = false) {
        val beat = clock.beatAt(now)
        val window = if (slowRound) minOf(.24, 0.25 * clock.bpm / 60.0) else .21
        if (beat < start - window || beat >= endBeat) return
        val target = onsets.indexOfFirst {
            it.beat >= start && abs(it.beat - beat) <= window && it.notes.any { note -> note.key == key }
        }
        if (target >= 0 && timedHits.getOrPut(target) { mutableSetOf() }.add(key.id)) {
            if (slowRound) {
                val onset = onsets[target]
                val firstHit = slowFirstHits.getOrPut(target) { now }
                val unheld = onset.sustained.any { it.beat >= firstBeat && it.key.id !in held }
                val splitChord = timedHits.getValue(target).size == onset.notes.size &&
                    (now - firstHit > SLOW_CHORD_WINDOW || onset.notes.any { it.key.id !in held })
                if (unheld || splitChord) mistakes[target] = null
            }
            return
        }
        val nearest = onsets.indices.filter { onsets[it].beat >= start }.minByOrNull { abs(onsets[it].beat - beat) }
        if (nearest != null) mistakes[nearest] = key
        fail(key, now)
    }

    fun startSlowAt(bar: Int, now: Long = System.nanoTime()) {
        if (!practice.hasSections || score.bars[bar].notes.isEmpty()) return
        val bpm = slow?.bpm ?: (tempoBpm / 2).coerceAtLeast(15)
        selectUnit(PracticeUnit.BAR)
        selectRange(bar..bar, keepMode = true)
        stop()
        val practice = SlowPractice(PianoBeatClock(now, firstBeat, bpm), bpm)
        slow = practice
        startSlowRound(practice, now)
    }

    fun replaySlow(now: Long = System.nanoTime()) {
        val practice = slow ?: return
        practice.demonstration = true
        startSlowRound(practice, now)
    }

    private fun startSlowRound(practice: SlowPractice, now: Long, delay: Long = 0L) {
        stopTimedAudio()
        stopBeatAudio()
        releaseKeys()
        pausedAt = 0L
        pausedBeat = null
        nextPlay = 0
        timedHits.clear()
        slowFirstHits.clear()
        mistakes.clear()
        wrong = null
        running = true
        result = null
        practice.clock = PianoBeatClock(now + delay, firstBeat - if (practice.demonstration) 0 else 3, practice.bpm)
        showOnset(0)
        frameSlow(practice, now)
    }

    fun endSlow() {
        stop()
        state = idle()
    }

    private fun frameSlow(practice: SlowPractice, now: Long) {
        val clock = practice.clock
        val beat = clock.beatAt(now)
        if (wrongUntil <= now) wrong = null
        if (beat >= endBeat) {
            val delay = if (practice.demonstration) {
                practice.demonstration = false
                200_000_000L
            } else {
                val missed = onsets.indices.count { timedHits[it]?.size != onsets[it].notes.size }
                practice.streak = if (missed == 0 && mistakes.isEmpty()) practice.streak + 1 else 0
                practice.lastRound = when {
                    missed > 0 -> "上一轮有音没对上拍"
                    mistakes.values.any { it != null } -> "上一轮有误按"
                    mistakes.isNotEmpty() -> "上一轮有音没同时按住"
                    else -> "再弹对一轮即可达标"
                }
                if (practice.streak == 2) {
                    val bar = range.first.toString()
                    stableBars = stableBars + bar
                    completedBars = completedBars + bar
                    progress.edit().putStringSet(progressKey, completedBars)
                        .putStringSet("stable-$progressKey", stableBars).apply()
                    stop()
                    result = Result.OTHER
                    state = GuideState("慢练达标", "已更新小节熟练度", sheetBeat = firstBeat)
                    return
                }
                650_000_000L
            }
            startSlowRound(practice, now, delay)
            return
        }
        if (practice.demonstration) {
            clock.takePulse(now)?.let { playScorePulse(it, firstBeat, automatic = true) }
            releaseTimedNotes(beat)
            nextPlay = playDemo(nextPlay, beat, now, clock)
            showTimedState(beat, beat - firstBeat, demo = true)
            state = state.copy(title = "听慢速示范", detail = "")
            return
        }
        clock.takePulse(now)?.let { pulse ->
            if (pulse.beat <= firstBeat) playBeat(pulse.ordinal, pulse.beat >= firstBeat || pulse.ordinal == 0L)
            else playScorePulse(pulse, firstBeat, automatic = true)
        }
        if (beat < firstBeat) {
            state = GuideState("", detail = if (beat < firstBeat - 3) practice.lastRound else "", sheetBeat = firstBeat,
                countIn = if (beat < firstBeat - 3) null else countdownText(beat, firstBeat, 3))
            return
        }
        showTimedState(beat, beat - firstBeat, demo = false)
        state = state.copy(detail = if (wrong != null) "误按，跟下一拍" else "")
    }

    private fun List<ScoreNote>.codes() = mapTo(mutableSetOf()) { it.key.id }

    fun reviewNextIssue() {
        if (!hasResult || demoPreviewing || mistakes.isEmpty()) return
        reviewIndex = (reviewIndex + 1) % mistakes.size
        state = state.copy(sheetBeat = checkNotNull(issueOnset).beat)
    }

    fun currentBar(): Int =
        score.bars.indexOfLast { it.beat <= state.sheetBeat }.coerceIn(range.first, range.last)

    fun issueText(): String? {
        val group = issueOnset ?: return null
        val expected = group.notes.joinToString("＋") { it.key.pitch }
        val played = mistakes.values.elementAtOrNull(reviewIndex)?.pitch
        return if (played == null) "$expected 没对上拍" else "误按 $played · 应弹 $expected"
    }

    fun finishMemory() {
        if (stopShortcutDemo(System.nanoTime())) return
        if (mode != Mode.MEMORY || !running) return
        val mismatch = onsets.indices.firstOrNull { i -> recorded.getOrNull(i)?.codes != onsets[i].notes.codes() }
        if (mismatch == null && recorded.size == onsets.size) {
            done()
            return
        }
        val beat = onsets[mismatch ?: onsets.lastIndex].beat
        if (mismatch != null) mistakes[mismatch] = null
        val bar = score.bars.indexOfLast { it.beat <= beat }
        val detail = when {
            recorded.isEmpty() -> "这一轮还没弹。"
            mismatch == null -> "末尾多弹了音。"
            else -> "${rangeLabel(bar..bar)}有错漏，可以切回逐音跟弹。"
        }
        running = false
        result = Result.OTHER
        state = GuideState("再试一遍", detail, sheetBeat = beat)
        Log.i(TAG, "completed mode=$mode range=$range matched=false mismatch=$mismatch")
    }

    private fun done(now: Long = System.nanoTime()) {
        continueFreeFromRound(now)
        running = false
        result = if (mode == Mode.WAIT) Result.GUIDED else Result.OTHER
        stopTimedAudio(fade = true)
        val hits = onsets.indices.count { timedHits[it]?.size == onsets[it].notes.size }
        if (mode == Mode.RHYTHM) onsets.indices.filter { timedHits[it]?.size != onsets[it].notes.size }
            .forEach { if (it !in mistakes) mistakes[it] = null }
        if (practice.hasSections && (mode.selfPaced || mode == Mode.RHYTHM && mistakes.isEmpty())) {
            completedBars = completedBars + range.map(Int::toString)
            progress.edit().putStringSet(progressKey, completedBars).apply()
        }
        val title = when (mode) {
            Mode.DEMO -> "示范结束"
            Mode.MEMORY -> "脱稿成功"
            Mode.WAIT, Mode.KEYS -> "弹对了"
            Mode.RHYTHM -> "练习完成"
        }
        val detail = when {
            hasGuidedResult -> "按回车重练本段。"
            mode == Mode.RHYTHM -> "按拍命中 $hits / ${onsets.size} 组"
            !practice.comparison && nextRange != null -> "可以再弹一遍，或按回车练下一${if (unit == PracticeUnit.BAR) "节" else "段"}。"
            else -> "可以再弹一遍。"
        }
        state = GuideState(title, detail, sheetBeat = issueOnset?.beat ?: onsets.last().beat, correct = correct)
        Log.i(TAG, "completed mode=$mode range=$range correctGroups=${if (mode.selfPaced) onsets.size else hits}")
    }

    private fun pause(now: Long) {
        if (!running || mode.selfPaced) return
        pausedAt = now
        running = false
        stopTimedAudio()
        stopBeatAudio()
        audio.stopReleases()
        state = GuideState("已暂停", "选继续后回到当前节拍。", sheetBeat = state.sheetBeat)
    }

    fun trackingLost() {
        clearShortcutFeedback()
        releaseKeys()
        if (running && slowActive) pausePractice()
        else if (running && !mode.selfPaced) pause(System.nanoTime())
    }

    fun pausePractice(now: Long = System.nanoTime()) {
        stopShortcutDemo(now)
        if (running) {
            if (!slowActive && !mode.selfPaced) {
                val beat = maxOf(countdownBeat, checkNotNull(roundClock).beatAt(now))
                pausedBeat = (onsets.firstOrNull { it.beat >= beat - .21 } ?: onsets.last()).beat
            }
            pausedAt = now
            running = false
            stopTimedAudio()
            state = GuideState("已暂停", sheetBeat = pausedBeat ?: state.sheetBeat)
        }
        stopBeatAudio()
        rhythmBeat = null
        shortcutHint = null
        shortcutMotion.clear()
        releaseKeys()
    }

    fun clearShortcutFeedback(resetMetronome: Boolean = false) {
        stopShortcutDemo(System.nanoTime())
        if (resetMetronome) metronome.reset() else metronome.stop()
        metronomeEnabled = false
        stopBeatAudio()
        shortcutHint = null
        shortcutMotion.clear()
    }

    fun releaseKeys() {
        keyMotion.clear()
        releasePedal(fade = false)
        held.values.forEach(audio::stop)
        audio.stopReleases()
        held.clear()
        heldSwitches.clear()
        accepted.clear()
    }
    private fun releasePedal(fade: Boolean) {
        pedalDown = false
        if (fade) sustainedStreams.forEach(audio::release)
        else sustainedStreams.forEach(audio::stop)
        sustainedStreams.clear()
    }
    private fun stopTimedAudio(fade: Boolean = false) {
        if (metronome.setting == PianoMetronome.Setting.FOLLOW_SCORE) stopBeatAudio()
        timedSounds.forEach { (_, voice) ->
            if (fade) audio.release(voice) else audio.stop(voice)
        }
        timedSounds.clear()
    }
    private fun stopBeatAudio() {
        audio.stop(beatVoice)
        beatVoice = null
    }

    private fun playBeat(ordinal: Long, accent: Boolean) {
        stopBeatAudio()
        beatVoice = audio.beat(ordinal, accent)
    }

    private fun continueFreeFromRound(now: Long) {
        if (!running) return
        val clock = slow?.clock ?: roundClock?.takeIf { !mode.selfPaced }
        clock?.let { metronome.continueFreeFrom(it, now, tempoBpm) }
    }

    private fun stop(now: Long = System.nanoTime()) {
        stopShortcutDemo(now)
        continueFreeFromRound(now)
        stopBeatAudio()
        slow = null
        running = false
        result = null
        stopTimedAudio()
        releaseKeys()
        index = 0
        rhythmBeat = null
        roundClock = null
        nextPlay = 0
        pausedAt = 0
        pausedBeat = null
        timedHits.clear()
        slowFirstHits.clear()
        mistakes.clear()
        reviewIndex = 0
        recorded.clear()
        wrong = null
        correct = emptySet()
        showOnset(0)
    }
    val resumeAvailable get() = !hasResult && pausedAt != 0L
    val hasResult get() = result != null
    val hasGuidedResult get() = result == Result.GUIDED && practice.hasSections
    override fun close() { clearShortcutFeedback(resetMetronome = true); stop() }

    companion object {
        private const val TAG = "PianoLesson"
        private const val CHORD_WINDOW = 160_000_000L
        private const val SLOW_CHORD_WINDOW = 220_000_000L
    }
}
