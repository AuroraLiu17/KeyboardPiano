package com.smartype.piano

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

private val Ink = Color(0xFF292119)
private val Subtle = Color(0xFF4C5950)
private val Accent = Color(0xFF205445)
private val Surface = Color(0xFFF7EDDA)
private val Tile = Color(0xFFEFE2CD)
private val Edge = Color(0xFFADA387)
private val Selected = Color(0xFFD9E6D8)
private val Shape = RoundedCornerShape(8.dp)

@Composable
internal fun RehearsalSheet(app: PianoApplication, replay: PianoReplay, exit: () -> Unit, retry: () -> Unit) {
    val menu = app.menu
    val lesson = app.lesson
    val libraryScroll = rememberLazyListState()
    val audition = if (menu.page == PianoMenu.Page.LIBRARY) menu.audition else null
    LaunchedEffect(audition) {
        if (audition == null) return@LaunchedEffect
        delay(1000)
        withTimeoutOrNull(2000) {
            snapshotFlow { app.audio.status(app.audio.tone) }.first { it != PianoAudio.BankStatus.LOADING }
        }
        menu.playAudition(audition)
    }
    if (menu.page == PianoMenu.Page.PRACTICE && app.tracked) {
        PianoSheet(app)
        return
    }
    Column(Modifier.fillMaxSize().background(Surface).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        val page = menu.page
        val title = when (page) {
            PianoMenu.Page.LIBRARY -> if (menu.switching) "曲库" else "沉浸练习室"
            PianoMenu.Page.PAUSED -> "练习选项"
            PianoMenu.Page.PRACTICE -> lesson.score.title
            PianoMenu.Page.RANGE -> "练习选项"
            PianoMenu.Page.MODES -> "练习方式"
            PianoMenu.Page.SETTINGS -> "全局设置"
            PianoMenu.Page.SOUND -> "琴音"
            PianoMenu.Page.PREFERENCES -> "练习偏好"
            PianoMenu.Page.SPECIALTY -> "专项练习"
            PianoMenu.Page.RECORDING -> "录制与回放"
            PianoMenu.Page.REPLAY -> "录制回放"
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Ink, fontSize = 21.sp, modifier = Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            when (page) {
                PianoMenu.Page.LIBRARY -> {
                    if (menu.switching) {
                        SheetMenuButton("练习选项",
                            enabled = !menu.awaitingKeyboard, onClick = menu::openScoreMenu)
                        SheetMenuButton("继续练习", emphasized = true, enabled = !menu.awaitingKeyboard) {
                            menu.continuePractice(app.tracked)
                        }
                    } else SheetMenuButton("退出", onClick = exit)
                }
                PianoMenu.Page.RANGE -> {
                    SheetMenuButton("曲库", enabled = !menu.awaitingKeyboard, onClick = menu::openLibrary)
                    SheetMenuButton("返回继续", emphasized = true, enabled = !menu.awaitingKeyboard) {
                        menu.continuePractice(app.tracked)
                    }
                }
                PianoMenu.Page.PRACTICE -> if (!app.tracked) {
                    SheetMenuButton("曲库", onClick = menu::openLibrary)
                    SheetMenuButton("退出", onClick = exit)
                }
                PianoMenu.Page.PAUSED -> {
                    SheetMenuButton("曲库", onClick = menu::openLibrary)
                    SheetMenuButton(when {
                        lesson.hasResult -> "再练一次"
                        lesson.resumeAvailable -> "继续练习"
                        else -> "开始练习"
                    },
                        emphasized = true, enabled = !menu.awaitingKeyboard) {
                        menu.continuePractice(app.tracked)
                    }
                    SheetMenuButton("退出", onClick = exit)
                }
                else -> SheetMenuButton("返回") { menu.back(app.tracked) }
            }
            SheetGlobalActions(app)
        }
        if (menu.awaitingKeyboard || !app.tracked &&
            page in listOf(PianoMenu.Page.LIBRARY, PianoMenu.Page.PRACTICE, PianoMenu.Page.PAUSED)) {
            Row(Modifier.fillMaxWidth().background(Tile, Shape).padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val status = app.trackingStatus.ifBlank { "正在查找 Smartype" }
                Text(if (menu.awaitingKeyboard) "定位后开始 · $status" else status,
                    color = Subtle, fontSize = 14.sp, modifier = Modifier.weight(1f), maxLines = 2)
                if (!app.tracked) SheetMenuButton("重新定位", onClick = retry)
                if (menu.awaitingKeyboard) SheetMenuButton("取消", onClick = menu::cancelBegin)
            }
        }
        when (page) {
            PianoMenu.Page.LIBRARY -> {
                val entries = remember(lesson) {
                    lesson.library.entries.sortedWith(compareBy({ it.value.difficulty }, { it.key != Practice.ELISE }))
                }
                if (menu.switching) {
                    Text("当前练习 · ${lesson.score.title} · ${lesson.rangeLabel(lesson.range)}",
                        color = Accent, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else RecentPracticeCard(app)
                Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Column(Modifier.weight(1.05f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("所有曲谱", color = Accent, fontSize = 14.sp)
                        LazyColumn(state = libraryScroll, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(entries, key = { it.key.assetId }) { (song, score) ->
                                val selected = menu.selected == song
                                Column(Modifier.fillMaxWidth().background(if (selected) Selected else Tile, Shape)
                                    .border(1.dp, if (selected) Accent else Edge, Shape)
                                    .semantics { this.selected = selected }
                                    .clickable(enabled = !menu.awaitingKeyboard, role = Role.Button) { menu.choose(song) }
                                    .padding(horizontal = 8.dp, vertical = 5.dp)) {
                                    Text(score.title, color = Ink, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOfNotNull(score.difficultyLabel, lesson.proficiency(song)).joinToString("　"),
                                        color = Subtle, fontSize = 13.sp, maxLines = 1)
                                }
                            }
                        }
                    }
                    ScoreDetails(app, Modifier.weight(1f))
                }
            }
            PianoMenu.Page.PRACTICE -> if (!app.tracked) {
                Text("定位恢复后可继续练习。", color = Subtle, fontSize = 16.sp)
            }
            PianoMenu.Page.PAUSED -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(lesson.rangeLabel(lesson.range) + " · " + lesson.mode.title, color = Accent, fontSize = 18.sp)
                if (lesson.hasResult) {
                    Text(lesson.state.title, color = Ink, fontSize = 23.sp)
                    if (lesson.state.detail.isNotBlank()) Text(lesson.state.detail, color = Subtle, fontSize = 15.sp)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SheetMenuButton("重练本段", enabled = !menu.awaitingKeyboard) { menu.restart(app.tracked) }
                    if (lesson.practice.hasSections) SheetMenuButton("换小节", onClick = menu::openScoreMenu)
                    SheetMenuButton("练习方式", onClick = menu::openPracticeModes)
                }
                if (lesson.hasResult && lesson.nextRange != null) {
                    SheetMenuButton(menu.nextAction.label, enabled = !menu.awaitingKeyboard) {
                        menu.advancePractice(app.tracked)
                    }
                }
                if (lesson.practice.comparison) ComparisonOptions(lesson)
                if (lesson.practice == Practice.RANGE_STUDY) {
                    val bands = lesson.extensionBands.map { if (it == KeyBand.LOW) "低音" else "高音" }
                    Text(if (bands.isEmpty()) "当前键位 · 基础两排" else "当前键位 · ${bands.joinToString("＋")}扩展",
                        color = Subtle, fontSize = 15.sp)
                }
                PianoMetronomeControls(lesson, app.tracked)
            }
            PianoMenu.Page.RANGE -> RangePicker(lesson, enabled = !menu.awaitingKeyboard,
                options = { menu.go(PianoMenu.Page.PAUSED) },
                apply = { range, unit -> menu.changeRange(range, unit, app.tracked) })
            PianoMenu.Page.MODES -> {
                val modes = if (lesson.practice.comparison) listOf(Mode.WAIT, Mode.RHYTHM, Mode.DEMO) else Mode.entries
                ModeChoices(modes, lesson.mode, menu::choosePracticeMode)
            }
            PianoMenu.Page.SETTINGS -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                SettingsItem("琴音", app.audio.tone.title) {
                    PianoTone.entries.forEach(app.audio::prepareTone)
                    menu.go(PianoMenu.Page.SOUND)
                }
                SettingsItem("练习偏好", menu.preferredMode.title) { menu.go(PianoMenu.Page.PREFERENCES) }
                SettingsItem("录制与回放", app.recording.phaseLabel ?: app.recording.shot.label, menu::openRecording)
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 5.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("键盘模型", color = Ink, fontSize = 15.sp)
                    Text("木质琴台", color = Subtle, fontSize = 14.sp)
                }
            }
            PianoMenu.Page.SOUND -> PianoSoundSettings(app.audio)
            PianoMenu.Page.PREFERENCES -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("已练片段的默认练习方式", color = Subtle, fontSize = 16.sp)
                ModeChoices(Mode.entries.filterNot { it == Mode.DEMO }, menu.preferredMode, menu::setPreference)
                PianoMetronomeControls(lesson, app.tracked)
                SheetMenuButton("专项练习") { menu.go(PianoMenu.Page.SPECIALTY) }
            }
            PianoMenu.Page.SPECIALTY -> {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SheetMenuButton("换指对比", enabled = !menu.awaitingKeyboard) { menu.begin(Practice.LOW_SHIFT, app.tracked) }
                    SheetMenuButton("音区切换练习", enabled = !menu.awaitingKeyboard) {
                        menu.begin(Practice.RANGE_STUDY, app.tracked)
                    }
                    SheetMenuButton(if (app.showHandDiagnostics) "关闭手部诊断" else "手部诊断") {
                        app.showHandDiagnostics = !app.showHandDiagnostics
                    }
                }
            }
            PianoMenu.Page.RECORDING -> Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PianoRecordingControls(app.recording) { menu.go(PianoMenu.Page.REPLAY) }
            }
            PianoMenu.Page.REPLAY -> PianoReplayPanel(replay, app.recording, Modifier.weight(1f))
        }
    }
}

@Composable
private fun RecentPracticeCard(app: PianoApplication) {
    val lesson = app.lesson
    val recent = lesson.recent
    Row(Modifier.fillMaxWidth().background(Tile, Shape).padding(horizontal = 8.dp, vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("上次练习", color = Accent, fontSize = 16.sp)
        val label = recent?.let {
            val score = lesson.scoreFor(it.song)
            "${score.title} · ${lesson.rangeLabel(it.range, score)} · ${it.mode.title}"
        } ?: "还没有练习记录"
        Text(label, color = Ink, fontSize = 15.sp, modifier = Modifier.weight(1f), maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        app.menu.enterAction?.let { action ->
            SheetMenuButton("回车 · ${action.label}", emphasized = true) {
                app.menu.pressEnter(app.tracked)
            }
        }
    }
}

@Composable
private fun ScoreDetails(app: PianoApplication, modifier: Modifier) {
    val menu = app.menu
    val song = menu.selected
    Column(modifier.fillMaxSize().background(Tile, Shape).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        if (song == null) {
            Text("选择一首曲谱", color = Ink, fontSize = 18.sp)
            Text("点选后自动试听", color = Subtle, fontSize = 14.sp)
            return
        }
        val score = app.lesson.scoreFor(song)
        Text(score.title, color = Ink, fontSize = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(score.difficultyLabel, app.lesson.proficiency(song)).joinToString("　"),
            color = Accent, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (score.subtitle.isNotBlank()) Text(score.subtitle, color = Subtle, fontSize = 13.sp, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text("${score.bars.size} 小节 · ${score.beatsPerBar}/${score.beatUnit} · ${score.tempo} BPM",
            color = Subtle, fontSize = 12.sp, maxLines = 1)
        PianoScorePreview(score, Modifier.fillMaxWidth().weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            SheetMenuButton(if (app.audio.previewingScore) "停止试听" else "试听",
                enabled = !menu.awaitingKeyboard && app.audio.status(app.audio.tone) == PianoAudio.BankStatus.READY,
                onClick = menu::toggleAudition)
            SheetMenuButton(if (menu.switching) "开始新曲" else "开始练习", emphasized = true, enabled = !menu.awaitingKeyboard) {
                menu.begin(song, app.tracked)
            }
        }
    }
}

@Composable
internal fun SheetGlobalActions(app: PianoApplication) {
    val page = app.menu.page
    val recording = app.recording
    if (page != PianoMenu.Page.RECORDING) {
        recording.phaseLabel?.let { label ->
            SheetMenuButton(label, recording = recording.phase == PianoRecording.Phase.RECORDING,
                onClick = app.menu::openRecording)
        }
    }
    if (page != PianoMenu.Page.SETTINGS) SheetMenuButton("设置", onClick = app.menu::openSettings)
}

@Composable
internal fun SheetSection(label: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(Tile, Shape).border(1.dp, Edge, Shape).padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, color = Ink, fontSize = 16.sp)
        content()
    }
}

@Composable
internal fun SheetNote(label: String, modifier: Modifier = Modifier) {
    Text(label, color = Subtle, fontSize = 14.sp, modifier = modifier)
}

@Composable
private fun SettingsItem(label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 34.dp).background(Tile, Shape).border(1.dp, Edge, Shape)
        .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 10.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, color = Ink, fontSize = 16.sp, modifier = Modifier.weight(1f))
        Text(value, color = Subtle, fontSize = 14.sp)
        Text("›", color = Accent, fontSize = 18.sp)
    }
}

@Composable
internal fun SheetMenuButton(label: String, modifier: Modifier = Modifier, emphasized: Boolean = false,
                             enabled: Boolean = true, recording: Boolean = false, onClick: () -> Unit) {
    val color = when {
        recording -> Color(0xFF892D28)
        emphasized -> Accent
        else -> Ink
    }
    Box(modifier.heightIn(min = 31.dp).background(when {
        recording -> Color(0xFFF0D2C5)
        emphasized -> Selected
        else -> Tile
    }, Shape).border(1.dp, if (recording || emphasized) color else Edge, Shape)
        .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (enabled || emphasized) color else Subtle, fontSize = 14.sp, maxLines = 1)
    }
}

@Composable
private fun ModeChoices(modes: List<Mode>, selected: Mode, choose: (Mode) -> Unit) {
    modes.chunked(3).forEach { row ->
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { mode ->
                SheetMenuButton(mode.title, emphasized = mode == selected, enabled = mode != selected) { choose(mode) }
            }
        }
    }
}

@Composable
private fun ComparisonOptions(lesson: Lesson) {
    val practice = lesson.practice
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SheetMenuButton(if (practice.high) "切换低音段" else "切换高音段") {
            lesson.selectPractice(Practice.comparison(!practice.high, practice.shift))
        }
        SheetMenuButton(if (practice.shift) "改用 Z／斜杠" else "改用左右 Shift") {
            lesson.selectPractice(Practice.comparison(practice.high, !practice.shift))
        }
    }
}

@Composable
private fun PianoMetronomeControls(lesson: Lesson, enabled: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        SheetMenuButton(if (lesson.metronomeEnabled) "关闭节拍器" else "打开节拍器", enabled = enabled) {
            lesson.tapShortcut(PianoShortcut.F1)
        }
        SheetMenuButton("−5", enabled = enabled) { lesson.tapShortcut(PianoShortcut.F2) }
        Text("${lesson.tempoBpm} BPM", color = Ink, fontSize = 15.sp)
        SheetMenuButton("＋5", enabled = enabled) { lesson.tapShortcut(PianoShortcut.F3) }
        SheetMenuButton(lesson.meterLabel, enabled = enabled, onClick = lesson::cycleMeter)
    }
}

@Composable
private fun PianoSoundSettings(audio: PianoAudio) {
    DisposableEffect(audio) { onDispose(audio::stopPreview) }
    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for (tone in PianoTone.entries) {
            val status = audio.status(tone)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(tone.title, color = Ink, fontSize = 18.sp, modifier = Modifier.weight(1f))
                if (status == PianoAudio.BankStatus.FAILED) {
                    SheetMenuButton("重试") { audio.prepareTone(tone) }
                } else {
                    SheetMenuButton(when {
                        status == PianoAudio.BankStatus.LOADING -> "加载中"
                        audio.previewTone == tone -> "停止试听"
                        else -> "试听短句"
                    }, enabled = status == PianoAudio.BankStatus.READY) { audio.preview(tone) }
                    SheetMenuButton(if (audio.tone == tone) "当前使用" else "使用", emphasized = audio.tone == tone,
                        enabled = audio.tone != tone && status == PianoAudio.BankStatus.READY) { audio.selectTone(tone) }
                }
            }
        }
    }
}

@Composable
private fun RangePicker(lesson: Lesson, enabled: Boolean, options: () -> Unit, apply: (IntRange, PracticeUnit) -> Unit) {
    val practice = lesson.practice
    var unit by remember(practice) { mutableStateOf(lesson.unit) }
    val choices = if (unit == PracticeUnit.BAR) lesson.score.bars.indices.map { it..it } else lesson.phraseChoices
    val pages = choices.chunked(12)
    var page by remember(practice, unit) {
        mutableStateOf(pages.indexOfFirst { group -> group.any { lesson.range.first in it } }.coerceAtLeast(0))
    }
    var joining by remember(practice) { mutableStateOf(false) }
    var first by remember(practice) { mutableStateOf<IntRange?>(null) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text("${lesson.score.title} · ${lesson.rangeLabel(lesson.range)}", color = Accent, fontSize = 15.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
            for (choice in PracticeUnit.entries) {
                SheetMenuButton(choice.title, emphasized = unit == choice, enabled = enabled) {
                    if (unit != choice) {
                        unit = choice
                        first = null
                    }
                }
            }
            SheetMenuButton(if (joining) "取消串练" else "串练", emphasized = joining, enabled = enabled) {
                joining = !joining
                first = null
            }
            SheetMenuButton("全段", enabled = enabled) { apply(lesson.score.bars.indices, unit) }
            Spacer(Modifier.weight(1f))
            SheetMenuButton("更多设置", enabled = enabled, onClick = options)
        }
        if (pages.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            pages.forEachIndexed { index, group ->
                val low = lesson.score.bars[group.first().first].label
                val high = lesson.score.bars[group.last().last].label
                SheetMenuButton("$low–$high", emphasized = index == page, enabled = enabled) { page = index }
            }
        }
        if (joining) Text(if (first == null) "选起点，再选终点" else "已选 ${lesson.rangeLabel(checkNotNull(first))}，请选择终点",
            color = Accent, fontSize = 14.sp)
        pages[page].chunked(4).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                for (choice in row) {
                    val start = lesson.score.bars[choice.first].label
                    val end = lesson.score.bars[choice.last].label
                    val number = if (start == end) start else "$start–$end"
                    val label = number + if (lesson.practiced(choice)) " ✓" else ""
                    SheetMenuButton(label, Modifier.weight(1f), emphasized = first == choice || lesson.range == choice,
                        enabled = enabled) {
                        val anchor = first
                        if (joining && anchor == null) first = choice
                        else {
                            val range = if (anchor == null) choice else
                                minOf(anchor.first, choice.first)..maxOf(anchor.last, choice.last)
                            first = null
                            joining = false
                            apply(range, unit)
                        }
                    }
                }
                repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}
