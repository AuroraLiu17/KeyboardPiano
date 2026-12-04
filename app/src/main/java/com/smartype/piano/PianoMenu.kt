package com.smartype.piano

import android.content.SharedPreferences
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

internal class PianoMenu(
    private val lesson: Lesson,
    private val audio: PianoAudio,
    private val settings: SharedPreferences,
) {
    enum class Page { LIBRARY, PRACTICE, PAUSED, RANGE, MODES, SETTINGS, SOUND, PREFERENCES, SPECIALTY, RECORDING, REPLAY }
    enum class EnterAction(val label: String) {
        CONTINUE("继续练习"), RANDOM("随机曲目"), SUBMIT("弹完了"), RESTART("重练"),
        NEXT_BAR("练下一节"), NEXT_PHRASE("练下一段"),
    }
    class Audition(val song: Practice)
    private data class Start(
        val song: Practice, val range: IntRange, val mode: Mode?,
        val resume: Boolean = false, val unit: PracticeUnit? = null,
    )

    var page by mutableStateOf(Page.LIBRARY)
        private set
    var selected by mutableStateOf<Practice?>(null)
        private set
    var audition by mutableStateOf<Audition?>(null)
        private set
    var switching by mutableStateOf(false)
        private set
    private var pending by mutableStateOf<Start?>(null)
    val awaitingKeyboard get() = pending != null
    val enterAction: EnterAction?
        get() {
            if (awaitingKeyboard) return null
            return when (page) {
                Page.LIBRARY -> when {
                    switching -> EnterAction.CONTINUE.takeUnless { lesson.hasResult }
                    lesson.recent != null -> EnterAction.CONTINUE
                    lesson.unplayedSongs.isNotEmpty() -> EnterAction.RANDOM
                    else -> null
                }
                Page.PRACTICE, Page.PAUSED -> when {
                    lesson.hasGuidedResult -> EnterAction.RESTART
                    lesson.demoPreviewing -> null
                    lesson.hasResult -> if (lesson.nextRange == null) null else nextAction
                    !lesson.running -> EnterAction.CONTINUE
                    lesson.mode == Mode.MEMORY && !lesson.slowActive -> EnterAction.SUBMIT
                    else -> null
                }
                else -> null
            }
        }
    val nextAction get() = if (lesson.unit == PracticeUnit.BAR) EnterAction.NEXT_BAR else EnterAction.NEXT_PHRASE
    private var settingsOrigin: Page? = null
    private var resumeAfterSettings = false
    private var recordingBack = Page.SETTINGS
    var preferredMode by mutableStateOf(Mode.entries.firstOrNull { it.name == settings.getString("preferred-mode", null) } ?: Mode.WAIT)
        private set

    fun enter() {
        settingsOrigin = null
        resumeAfterSettings = false
        switching = false
        selected = lesson.recent?.song
        go(Page.LIBRARY)
    }

    fun go(destination: Page) {
        stopAudition()
        if (page == Page.LIBRARY && destination != page) lesson.releaseKeys()
        pending = null
        page = destination
    }

    fun pressEnter(tracked: Boolean) {
        when (enterAction) {
            EnterAction.CONTINUE -> if (page == Page.LIBRARY && !switching) {
                lesson.recent?.let { begin(it.song, tracked, it) }
            } else continuePractice(tracked)
            EnterAction.RANDOM -> lesson.unplayedSongs.randomOrNull()?.let { begin(it, tracked) }
            EnterAction.SUBMIT -> if (tracked) lesson.finishMemory()
            EnterAction.RESTART -> restart(tracked)
            EnterAction.NEXT_BAR, EnterAction.NEXT_PHRASE -> advancePractice(tracked)
            null -> Unit
        }
    }

    fun openSettings() = openSettingsPage(Page.SETTINGS)

    fun openRecording() {
        if (page == Page.RECORDING) return
        if (page == Page.REPLAY) {
            go(Page.RECORDING)
            return
        }
        recordingBack = if (settingsOrigin == null) page else Page.SETTINGS
        openSettingsPage(Page.RECORDING)
    }

    private fun openSettingsPage(destination: Page) {
        if (settingsOrigin == null) {
            settingsOrigin = page
            resumeAfterSettings = page == Page.PRACTICE && lesson.running
            if (page == Page.PRACTICE) lesson.pausePractice()
        }
        go(destination)
    }

    fun back(tracked: Boolean) {
        when (page) {
            Page.MODES -> go(Page.PAUSED)
            Page.SOUND, Page.PREFERENCES -> go(Page.SETTINGS)
            Page.SPECIALTY -> go(Page.PREFERENCES)
            Page.REPLAY -> go(Page.RECORDING)
            Page.RECORDING -> if (recordingBack == Page.SETTINGS) go(Page.SETTINGS) else leaveSettings(tracked)
            Page.SETTINGS -> leaveSettings(tracked)
            else -> Unit
        }
    }

    private fun leaveSettings(tracked: Boolean) {
        val previous = settingsOrigin ?: Page.LIBRARY
        val resume = resumeAfterSettings
        settingsOrigin = null
        resumeAfterSettings = false
        go(if (previous == Page.PRACTICE && !tracked) Page.PAUSED else previous)
        if (page == Page.PRACTICE && resume) continuePractice(tracked)
    }

    fun choose(song: Practice) {
        stopAudition()
        selected = song
        audition = Audition(song)
    }

    fun playAudition(request: Audition) {
        if (page == Page.LIBRARY && audition === request) {
            audio.preview(lesson.scoreFor(request.song))
        }
    }

    fun toggleAudition() {
        val song = selected ?: return
        val wasPlaying = audio.previewingScore
        stopAudition()
        if (!wasPlaying) audio.preview(lesson.scoreFor(song))
    }

    fun stopAudition() {
        audition = null
        audio.stopPreview()
    }

    fun begin(song: Practice, tracked: Boolean, previous: RecentPractice? = null) {
        schedule(Start(song, previous?.range ?: lesson.defaultRange(song), previous?.mode), tracked)
    }

    private fun schedule(start: Start, tracked: Boolean) {
        stopAudition()
        pending = start
        if (tracked) keyboardReady()
    }

    fun cancelBegin() { pending = null }

    fun keyboardReady() {
        val start = pending ?: return
        pending = null
        if (page == Page.LIBRARY) lesson.releaseKeys()
        start.unit?.let(lesson::selectUnit)
        if (!start.resume) {
            lesson.selectPractice(start.song)
            lesson.selectRange(start.range, keepMode = start.unit != null)
            val default = if (lesson.practiced(lesson.range)) preferredMode else Mode.WAIT
            lesson.select(start.mode ?: default)
            lesson.reset()
        }
        lesson.startOrResume()
        settingsOrigin = null
        resumeAfterSettings = false
        switching = false
        page = Page.PRACTICE
        Log.i("PianoMenu", "Practice active song=${start.song.assetId} resume=${start.resume}")
    }

    fun pause() {
        lesson.pausePractice()
        go(Page.PAUSED)
    }

    fun pressPracticeControl(key: PianoShortcut) {
        if (key == PianoShortcut.F6 && page == Page.PAUSED && !awaitingKeyboard) return
        lesson.shortcut(key)
        go(Page.PAUSED)
    }

    fun openPracticeModes() {
        lesson.pausePractice()
        go(Page.MODES)
    }

    fun choosePracticeMode(mode: Mode) {
        lesson.select(mode)
        go(Page.PAUSED)
    }

    fun continuePractice(tracked: Boolean) {
        schedule(Start(lesson.practice, lesson.range, lesson.mode, resume = true), tracked)
    }

    fun advancePractice(tracked: Boolean) {
        if (awaitingKeyboard) return
        val next = lesson.nextRange ?: return
        val mode = if (lesson.mode == Mode.RHYTHM || lesson.practiced(next)) lesson.mode else Mode.WAIT
        schedule(Start(lesson.practice, next, mode), tracked)
    }

    fun changeRange(range: IntRange, unit: PracticeUnit, tracked: Boolean) {
        val sameRange = lesson.range == range
        if (tracked && !sameRange && lesson.slowActive && range.first == range.last &&
            lesson.score.bars[range.first].notes.isNotEmpty()) {
            lesson.selectUnit(unit)
            lesson.startSlowAt(range.first)
            continuePractice(true)
            return
        }
        schedule(Start(lesson.practice, range, lesson.mode, resume = sameRange, unit = unit), tracked)
    }

    fun openScoreMenu() {
        browseFromPractice(if (lesson.practice.hasSections) Page.RANGE else Page.PAUSED)
    }

    fun openLibrary() = browseFromPractice(Page.LIBRARY)

    private fun browseFromPractice(destination: Page) {
        if (!switching) {
            lesson.pausePractice()
            selected = lesson.practice.takeIf { it in lesson.library }
            switching = true
            Log.i("PianoMenu", "Browsing while suspended song=${lesson.practice.assetId}")
        }
        go(destination)
    }

    fun restart(tracked: Boolean) {
        lesson.reset()
        go(Page.PAUSED)
        continuePractice(tracked)
    }

    fun setPreference(mode: Mode) {
        preferredMode = mode
        settings.edit().putString("preferred-mode", mode.name).apply()
    }
}
