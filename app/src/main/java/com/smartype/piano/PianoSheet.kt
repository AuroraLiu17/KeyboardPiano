package com.smartype.piano

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pico.spatial.ui.design.Text
import kotlin.math.abs

private val Ink = Color(0xFF292119)
private val Paper = Color(0xFFF7EDDA)
private val Active = Color(0xFF164F41)
private val ActiveLeft = Color(0xFF22598C)
private val Review = Color(0xFF8D4324)
private const val Gap = 8f

@Composable
internal fun PianoSheet(app: PianoApplication) {
    val lesson = app.lesson
    val beat by remember(lesson) { derivedStateOf { lesson.state.sheetBeat } }
    val score = lesson.score
    val range = lesson.range
    val index = score.bars.indexOfLast { it.beat <= beat }.coerceIn(range.first, range.last)
    val current = score.bars[index]
    val next = score.bars.getOrNull(index + 1)?.takeIf {
        index < range.last && current.notes.groupBy(ScoreNote::hand).values.none { notes -> notes.size > 9 } &&
            it.notes.groupBy(ScoreNote::hand).values.none { notes -> notes.size > 8 }
    }
    val label = lesson.rangeLabel(index..index) + if (lesson.slowActive) " · 慢练 50%" else ""
    val scoreVisible = lesson.mode != Mode.MEMORY || lesson.slowActive || lesson.hasResult
    val highlight = lesson.mode != Mode.KEYS || lesson.slowActive || lesson.hasResult
    val reviewing = lesson.hasResult && !lesson.demoPreviewing && lesson.issueCount > 0
    ScoreExcerpt(score, current, next, label, beat, scoreVisible, highlight,
        playheadBeat = { lesson.rhythmPlayhead },
        reviewing = reviewing, actions = {
            SheetMenuButton("曲库", onClick = app.menu::openLibrary)
            if (lesson.running || lesson.demoPreviewing) {
                SheetMenuButton("暂停", onClick = app.menu::pause)
            } else SheetMenuButton("练习选项", onClick = app.menu::openScoreMenu)
            SheetGlobalActions(app)
        },
        footer = if (lesson.practice.hasSections) ({ PracticeFooter(app) }) else null)
}

@Composable
private fun PracticeFooter(app: PianoApplication) {
    val lesson = app.lesson
    val state = lesson.state
    val bar = lesson.currentBar()
    val canPlayBar = lesson.score.bars[bar].notes.isNotEmpty()
    val reviewing = lesson.hasResult && !lesson.demoPreviewing
    val wrong = reviewing && lesson.issueCount > 0
    Column(Modifier.fillMaxWidth().height(58.dp)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color(0xFFD7C6A3)))
        Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val text = when {
                lesson.hasGuidedResult && lesson.demoPreviewing -> "正在播放示范"
                state.countIn != null -> if (state.countIn.toIntOrNull() != null) "预备 ${state.countIn}" else state.countIn
                wrong && lesson.mode == Mode.RHYTHM -> state.detail
                wrong -> "本轮错音"
                else -> state.title
            }
            Text(text, color = if (wrong) Review else Ink, fontSize = if (state.countIn == null) 16.sp else 20.sp,
                modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (reviewing && lesson.issueCount > 1) {
                SheetAction("下一处 ${lesson.reviewIndex + 1}/${lesson.issueCount}", lesson::reviewNextIssue)
            }
            if (lesson.slowActive) {
                if (!lesson.slowDemonstrating) SheetAction("再听示范", { lesson.replaySlow() })
                SheetAction("结束慢练", lesson::endSlow)
            } else if (lesson.hasGuidedResult) {
                SheetAction(if (lesson.demoPreviewing) "停止示范" else "听示范", lesson::toggleResultDemo, primary = true)
            } else if (lesson.hasResult) {
                if (canPlayBar) SheetAction("听示范并慢练", { lesson.startSlowAt(bar) }, primary = wrong)
                if (!wrong) SheetAction("再练", { lesson.startOrResume() })
            }
            app.menu.enterAction?.let { action ->
                SheetAction(action.label, { app.menu.pressEnter(app.tracked) },
                    primary = !wrong || action == PianoMenu.EnterAction.RESTART)
            }
        }
        if (state.countIn == null) {
            val detail = when {
                wrong -> lesson.issueText().orEmpty()
                state.wrong != null || lesson.hasResult || state.targets.isEmpty() -> state.detail
                else -> state.targets.filter { !it.holding }.distinctBy { it.note.key.id }.joinToString("　") { cue ->
                    val note = cue.note
                    val hand = if (note.hand == PianoHand.LEFT) "左手" else "右手"
                    val finger = note.finger?.let { listOf("拇指", "食指", "中指", "无名指", "小指").getOrNull(it - 1) }
                    note.key.pitch + if (finger == null) " $hand" else " $hand$finger"
                }
            }
            Text(detail, color = if (wrong || state.wrong != null) Review else Active,
                fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SheetAction(label: String, action: () -> Unit, primary: Boolean = false) {
    Box(Modifier.height(30.dp).background(if (primary) Active else Color(0xFFEEE2C6), RoundedCornerShape(5.dp))
        .clickable(role = Role.Button, onClick = action).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
        Text(label, color = if (primary) Paper else Ink, fontSize = 15.sp, maxLines = 1)
    }
}

@Composable
internal fun PianoScorePreview(score: Score, modifier: Modifier) {
    val first = score.bars.first()
    ScoreExcerpt(score, first, score.bars.getOrNull(1), if (first.label == "弱起") "弱起" else "节选",
        first.beat, visible = true, highlighted = false, modifier = modifier)
}

@Composable
private fun ScoreExcerpt(score: Score, current: ScoreBar, next: ScoreBar?, label: String,
                         beat: Double, visible: Boolean, highlighted: Boolean,
                         modifier: Modifier = Modifier.fillMaxSize(), actions: (@Composable () -> Unit)? = null,
                         playheadBeat: () -> Double? = { null },
                         reviewing: Boolean = false, footer: (@Composable () -> Unit)? = null) {
    val numbers = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF292119.toInt()
            textSize = 13f
            typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
        }
    }
    Column(modifier.background(Paper).padding(horizontal = 12.dp, vertical = 5.dp)) {
        if (actions != null) {
            Row(Modifier.fillMaxWidth().height(32.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(score.title, color = Ink, fontSize = 18.sp, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(label, color = Active, fontSize = 14.sp, maxLines = 1)
                actions()
            }
        }
        if (!visible) Box(Modifier.fillMaxWidth().weight(1f).padding(top = 14.dp)) {
            Text("脱稿弹 · 凭记忆弹奏", color = Ink, fontSize = 16.sp)
        } else Canvas(Modifier.fillMaxWidth().weight(1f)) {
            val scale = minOf(size.width / 560f, size.height / 148f)
            withTransform({
                translate((size.width - 560f * scale) / 2f, (size.height - 148f * scale) / 2f)
                scale(scale, scale, Offset.Zero)
            }) {
                val currentEnd = if (next == null) 542f else if (current.beat == 0.0) 260f else 333f
                val panelEnd = 542f
                val start = 94f
                val playhead = playheadBeat()
                val position = playhead ?: beat
                val playing = current.xForBeat(position - current.beat, start, currentEnd)
                if (highlighted) {
                    val shade = when {
                        playhead != null -> Active.copy(alpha = .13f)
                        reviewing -> Color(0xFFF0CBA9)
                        else -> Color(0xFFE9D9A9)
                    }
                    drawRect(shade, Offset(playing - 9f, 12f), Size(18f, 124f))
                }
                for ((hand, bottom) in listOf(PianoHand.RIGHT to 52f, PianoHand.LEFT to 113f)) {
                    for (line in 0..4) {
                        val y = bottom - line * Gap
                        drawLine(Ink, Offset(6f, y), Offset(panelEnd, y), 1f)
                    }
                    clef(hand, bottom)
                    if (score.hasFlatSignature) flatSign(46f, bottom - if (hand == PianoHand.RIGHT) 16f else 8f)
                    drawIntoCanvas {
                        it.nativeCanvas.drawText(score.beatsPerBar.toString(), 63f, bottom - 14f, numbers)
                        it.nativeCanvas.drawText(score.beatUnit.toString(), 63f, bottom, numbers)
                    }
                    measure(current, hand, bottom, start, currentEnd, position.takeIf { highlighted }, score,
                        reviewing, playing = playhead != null)
                    if (next != null) measure(next, hand, bottom, currentEnd + 14f, panelEnd, null, score)
                }
                for (x in listOf(6f, currentEnd, panelEnd).distinct()) {
                    drawLine(Ink, Offset(x, 20f), Offset(x, 113f), 1.25f)
                }
                if (playhead != null) {
                    drawLine(Active, Offset(playing, 12f), Offset(playing, 135f), 2f)
                    drawCircle(Active, 3.5f, Offset(playing, 12f))
                }
            }
        }
        footer?.invoke()
    }
}

private fun ScoreBar.xForBeat(localBeat: Double, left: Float, right: Float): Float =
    left + 13f + (right - left - 21f) * (localBeat / duration).coerceIn(0.0, 1.0).toFloat()

private fun DrawScope.measure(bar: ScoreBar, hand: PianoHand, bottom: Float, left: Float, right: Float,
                              beat: Double?, score: Score, reviewing: Boolean = false, playing: Boolean = false) {
    var filled = 0.0
    val accidentals = mutableMapOf<Int, Char>()
    val quarterBeats = 4.0 / score.beatUnit
    for (note in bar.notes.filter { it.hand == hand }) {
        val at = note.beat - bar.beat
        if (at > filled) rest(bar.xForBeat(filled, left, right), bottom - 2 * Gap, (at - filled) * quarterBeats)
        val pitch = note.writtenNote
        val step = pitch.last().digitToInt() * 7 + "CDEFGAB".indexOf(pitch.first())
        val staffStep = step - if (hand == PianoHand.RIGHT) 30 else 18
        val y = bottom - staffStep * (Gap / 2)
        val x = bar.xForBeat(at, left, right)
        val active = beat != null && if (playing) beat >= note.beat && beat < note.beat + note.length
            else abs(beat - note.beat) < .001
        val color = if (active) {
            if (reviewing) Review else if (hand == PianoHand.LEFT) ActiveLeft else Active
        } else Ink
        for (ledger in -2 downTo staffStep step 2) {
            val line = bottom - ledger * (Gap / 2)
            drawLine(color, Offset(x - 8f, line), Offset(x + 8f, line), 1f)
        }
        for (ledger in 10..staffStep step 2) {
            val line = bottom - ledger * (Gap / 2)
            drawLine(color, Offset(x - 8f, line), Offset(x + 8f, line), 1f)
        }
        val accidental = pitch.getOrNull(1)?.takeIf { it == '#' || it == 'b' } ?: ' '
        val default = if (score.hasFlatSignature && pitch.first() == 'B') 'b' else ' '
        if ((accidentals.put(step, accidental) ?: default) != accidental) {
            when (accidental) {
                '#' -> sharpSign(x - 13f, y, color)
                'b' -> flatSign(x - 13f, y, color)
                else -> naturalSign(x - 13f, y, color)
            }
        }
        val duration = note.length * quarterBeats
        val head = Offset(x - 5f, y - 3.3f)
        if (duration < 2.0) drawOval(color, head, Size(10f, 6.6f))
        else drawOval(color, head, Size(10f, 6.6f), style = Stroke(1.6f))
        val up = staffStep < 4
        val stem = x + if (up) 4.4f else -4.4f
        val direction = if (up) -1f else 1f
        val tip = y + direction * 24f
        if (duration < 4.0) drawLine(color, Offset(stem, y), Offset(stem, tip), 1.5f)
        val flags = when {
            duration <= .375 -> 2
            duration < 1.0 -> 1
            else -> 0
        }
        repeat(flags) { flag ->
            val start = tip - direction * 5f * flag
            drawPath(Path().apply {
                moveTo(stem, start)
                cubicTo(stem + 1f, start - 8f * direction, stem + 11f, start - 6f * direction,
                    stem + 8f, start - 14f * direction)
            }, color, style = Stroke(1.4f))
        }
        if (duration in listOf(.375, .75, 1.5, 3.0)) drawCircle(color, 1.4f, Offset(x + 8f, y))
        filled = maxOf(filled, at + note.length)
    }
    if (filled < bar.duration) rest(bar.xForBeat(filled, left, right), bottom - 2 * Gap, (bar.duration - filled) * quarterBeats)
}

private fun DrawScope.rest(x: Float, y: Float, duration: Double) {
    if (duration >= 2.0) {
        val offset = if (duration >= 4.0) -Gap else -3.4f
        drawRect(Ink, Offset(x - 5f, y + offset), Size(10f, 3.4f))
    } else if (duration >= 1.0) {
        drawPath(Path().apply {
            moveTo(x - 2f, y - 11f)
            lineTo(x + 4f, y - 3f)
            lineTo(x - 2f, y + 2f)
            quadraticTo(x + 8f, y + 8f, x + 2f, y + 12f)
        }, Ink, style = Stroke(1.8f))
    } else {
        drawCircle(Ink, 2.3f, Offset(x - 3f, y - 3f))
        drawLine(Ink, Offset(x - 2f, y - 2f), Offset(x + 5f, y - 6f), 1.5f)
        drawLine(Ink, Offset(x + 5f, y - 6f), Offset(x, y + 9f), 1.4f)
        if (duration < .5) {
            drawCircle(Ink, 2.2f, Offset(x - 4f, y + 3f))
            drawLine(Ink, Offset(x - 3f, y + 4f), Offset(x + 3f, y), 1.4f)
        }
    }
    if (duration in listOf(.375, .75, 1.5, 3.0)) drawCircle(Ink, 1.4f, Offset(x + 9f, y))
}

private fun DrawScope.clef(hand: PianoHand, bottom: Float) {
    val mid = bottom - 2 * Gap
    if (hand == PianoHand.LEFT) {
        drawPath(Path().apply {
            moveTo(15f, mid + 13f)
            cubicTo(37f, mid + 10f, 36f, mid - 19f, 20f, mid - 10f)
            quadraticTo(15f, mid - 6f, 20f, mid - 4f)
        }, Ink, style = Stroke(2.25f))
        drawCircle(Ink, 2f, Offset(37f, mid - 12f))
        drawCircle(Ink, 2f, Offset(37f, mid - 4f))
    } else {
        drawPath(Path().apply {
            moveTo(23f, mid + 3f)
            cubicTo(15f, mid - 7f, 35f, mid - 12f, 33f, mid + 3f)
            cubicTo(31f, mid + 19f, 11f, mid + 13f, 13f, mid + 1f)
            cubicTo(15f, mid - 10f, 30f, mid - 15f, 28f, mid - 29f)
            cubicTo(13f, mid - 31f, 23f, mid + 5f, 25f, mid + 19f)
            quadraticTo(27f, mid + 34f, 17f, mid + 27f)
        }, Ink, style = Stroke(2f))
    }
}

private fun DrawScope.flatSign(x: Float, y: Float, color: Color = Ink) {
    drawLine(color, Offset(x, y - 9f), Offset(x, y + 5f), 1.2f)
    drawPath(Path().apply {
        moveTo(x, y - 2f)
        cubicTo(x + 8f, y - 6f, x + 8f, y + 1f, x, y + 5f)
    }, color, style = Stroke(1.2f))
}

private fun DrawScope.naturalSign(x: Float, y: Float, color: Color) {
    drawLine(color, Offset(x - 2f, y - 7f), Offset(x - 2f, y + 4f), 1f)
    drawLine(color, Offset(x + 2f, y - 4f), Offset(x + 2f, y + 7f), 1f)
    drawLine(color, Offset(x - 2f, y - 1f), Offset(x + 2f, y - 4f), 1.25f)
    drawLine(color, Offset(x - 2f, y + 4f), Offset(x + 2f, y + 1f), 1.25f)
}

private fun DrawScope.sharpSign(x: Float, y: Float, color: Color) {
    drawLine(color, Offset(x - 2f, y - 7f), Offset(x - 2f, y + 6f), 1f)
    drawLine(color, Offset(x + 2f, y - 8f), Offset(x + 2f, y + 5f), 1f)
    drawLine(color, Offset(x - 5f, y - 1f), Offset(x + 5f, y - 4f), 1.5f)
    drawLine(color, Offset(x - 5f, y + 3f), Offset(x + 5f, y), 1.5f)
}
