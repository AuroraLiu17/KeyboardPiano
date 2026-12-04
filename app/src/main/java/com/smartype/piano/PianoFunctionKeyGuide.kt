package com.smartype.piano

import android.content.Context
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal enum class FunctionKeyGuideStep { CHECKING, OPEN_SETTINGS, PRESS_F2, STANDARD_READY, F2_READY, ENTER }

internal fun functionKeyGuideStep(mode: SmartypeFunctionMode, verifiedF2: Boolean, prompted: Boolean) =
    when (mode) {
        SmartypeFunctionMode.SYSTEM_SHORTCUTS -> FunctionKeyGuideStep.OPEN_SETTINGS
        SmartypeFunctionMode.STANDARD -> if (prompted) FunctionKeyGuideStep.STANDARD_READY else FunctionKeyGuideStep.ENTER
        SmartypeFunctionMode.UNKNOWN -> when {
            !verifiedF2 -> FunctionKeyGuideStep.PRESS_F2
            prompted -> FunctionKeyGuideStep.F2_READY
            else -> FunctionKeyGuideStep.ENTER
        }
    }

@Composable
internal fun PianoFunctionKeyGuide(onContinue: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember(context) { context.getSharedPreferences("piano-keyboard", Context.MODE_PRIVATE) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val focused = LocalWindowInfo.current.isWindowFocused
    val focus = remember { FocusRequester() }
    val enter by rememberUpdatedState(onContinue)
    var step by remember { mutableStateOf(FunctionKeyGuideStep.CHECKING) }
    var prompted by rememberSaveable { mutableStateOf(false) }
    var settingsUnavailable by remember { mutableStateOf(false) }

    LaunchedEffect(lifecycle, focused) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            do {
                val mode = withContext(Dispatchers.IO) { readSmartypeFunctionMode() }
                val verified = prefs.getBoolean("smartype-f2-received", false)
                if (verified && mode == SmartypeFunctionMode.SYSTEM_SHORTCUTS) {
                    prefs.edit().remove("smartype-f2-received").apply()
                }
                step = functionKeyGuideStep(mode, verified, prompted)
                if (step == FunctionKeyGuideStep.ENTER) {
                    enter()
                    break
                }
                prompted = true
                if (!focused || mode != SmartypeFunctionMode.SYSTEM_SHORTCUTS) break
                delay(1_000)
            } while (true)
        }
    }

    LaunchedEffect(step, focused) {
        if (focused && step == FunctionKeyGuideStep.PRESS_F2) focus.requestFocus()
    }
    val textColor = Color(0xFFD0DED4)
    val keyboard = if (step == FunctionKeyGuideStep.PRESS_F2) Modifier.onPreviewKeyEvent { key ->
        if (isSmartypeF2Down(key.nativeKeyEvent)) {
            prefs.edit().putBoolean("smartype-f2-received", true).apply()
            step = FunctionKeyGuideStep.F2_READY
            true
        } else false
    }.focusRequester(focus).focusable() else Modifier

    Column(keyboard, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(when (step) {
            FunctionKeyGuideStep.CHECKING, FunctionKeyGuideStep.ENTER -> "正在检查 Smartype 功能键…"
            FunctionKeyGuideStep.OPEN_SETTINGS -> "标准功能键已关闭。开启后，F1 可开关节拍器，F2、F3 可调节速度。"
            FunctionKeyGuideStep.PRESS_F2 -> "请直接按一下 Smartype 的 F2（无需按 Fn）。若没有反应，可到系统设置开启标准功能键。"
            FunctionKeyGuideStep.STANDARD_READY -> "标准功能键已开启。"
            FunctionKeyGuideStep.F2_READY -> "已收到 Smartype 的 F2。"
        }, color = textColor, fontSize = 17.sp)
        when (step) {
            FunctionKeyGuideStep.OPEN_SETTINGS, FunctionKeyGuideStep.PRESS_F2 -> {
                Text("系统设置 › 键盘与鼠标 › 键盘 › 自定义功能键", color = textColor, fontSize = 16.sp)
                Text("在 PICO Smartype 下开启「将 F1、F2 等键用作标准功能键」，然后回到${context.getString(R.string.app_name)}。",
                    color = textColor, fontSize = 16.sp)
                if (settingsUnavailable) Text("请手动打开系统设置，按上方路径找到开关。", color = textColor, fontSize = 15.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { settingsUnavailable = !openSmartypeKeyboardSettings(context) }) {
                        Text("打开键盘与鼠标设置")
                    }
                    Button(onClick = onContinue) { Text("本次跳过") }
                }
            }
            FunctionKeyGuideStep.STANDARD_READY, FunctionKeyGuideStep.F2_READY ->
                Button(onClick = onContinue) { Text("进入沉浸练习") }
            else -> Unit
        }
    }
}
