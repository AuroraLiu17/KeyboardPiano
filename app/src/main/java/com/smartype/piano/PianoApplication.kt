package com.smartype.piano

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.os.Bundle
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.Window
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.ui.design.Button
import com.pico.spatial.ui.design.Text
import com.pico.spatial.ui.foundation.dsl.*
import com.pico.spatial.ui.platform.ability.UpperLimbRenderMode
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.platform.containers.OpenStageResult
import com.pico.spatial.ui.platform.containers.StageStyle
import com.pico.spatial.ui.platform.stub.SpatialLaunchActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private const val STAGE = "PianoRehearsalStage"
private const val SPATIAL_PERMISSION = "com.picovr.permission.SPATIAL_DATA"
private const val HAND_PERMISSION = "com.picovr.permission.HAND_TRACKING"
private const val REQUEST_HAND = "requestHand"

class PianoLaunchActivity : SpatialLaunchActivity()

class PianoPermissionActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val app = application as PianoApplication
        val missing = buildList {
            if (!app.hasPermission(SPATIAL_PERMISSION)) add(SPATIAL_PERMISSION)
            if (intent.getBooleanExtra(REQUEST_HAND, false) && !app.hasHandPermission) add(HAND_PERMISSION)
        }
        if (missing.isEmpty()) {
            app.permissionResult = app.hasPermission(SPATIAL_PERMISSION)
            finish()
        } else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, grants: IntArray) {
        super.onRequestPermissionsResult(code, permissions, grants)
        if (code == 1) {
            val app = application as PianoApplication
            if (HAND_PERMISSION in permissions) app.markHandPermissionAsked()
            app.permissionResult = app.hasPermission(SPATIAL_PERMISSION)
            finish()
        }
    }
}

class PianoApplication : Application() {
    internal val audio by lazy {
        PianoAudio(this, getSharedPreferences("piano-sound", MODE_PRIVATE), recording.recitalFrame::note)
    }
    internal val recording by lazy { PianoRecording(this) }
    internal val lesson by lazy {
        Lesson(Score.load(this), audio,
            getSharedPreferences("piano-progress", MODE_PRIVATE))
    }
    internal val menu by lazy { PianoMenu(lesson, audio, getSharedPreferences("piano-menu", MODE_PRIVATE)) }
    internal var tracked by mutableStateOf(false)
    internal var stageOpen by mutableStateOf(false)
    internal var trackingStatus by mutableStateOf("")
    internal var showHandDiagnostics by mutableStateOf(false)
    internal var handDiagnosticsStatus by mutableStateOf("")
    internal var permissionResult by mutableStateOf<Boolean?>(null)
    private val permissionSettings by lazy { getSharedPreferences("piano-permissions", MODE_PRIVATE) }
    internal fun hasPermission(permission: String) =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED
    internal val hasHandPermission get() = hasPermission(HAND_PERMISSION)
    internal val handPermissionAsked get() = permissionSettings.getBoolean("handAsked", false)
    internal fun markHandPermissionAsked() = permissionSettings.edit().putBoolean("handAsked", true).apply()

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(PianoWindows(this))
        launch { mainApp(this@PianoApplication) }
    }

    internal fun dispatch(event: KeyEvent): Boolean {
        if (!stageOpen || !event.isFromSource(InputDevice.SOURCE_KEYBOARD)) return false
        val pressed = event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && !event.isCanceled
        if (event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER) {
            val now = System.nanoTime()
            if (event.action == KeyEvent.ACTION_UP) lesson.shortcutMotion.release(ENTER_KEY_MOTION, now)
            if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
            if (pressed) {
                lesson.shortcutMotion.press(ENTER_KEY_MOTION, now)
                val sounded = audio.shortcut()
                Log.d("PianoInput", "Enter action=${menu.enterAction} sound=$sounded")
                menu.pressEnter(tracked)
            }
            return true
        }
        if (menu.page == PianoMenu.Page.LIBRARY) {
            return lesson.key(event, freePlay = true)
        }
        val shortcut = PianoShortcut.fromKey(event.keyCode)
        val inPractice = menu.page == PianoMenu.Page.PRACTICE
        val inPracticeOptions = menu.page == PianoMenu.Page.PAUSED
        if (shortcut != null && (inPractice && tracked || shortcut.controlsPractice && (inPractice || inPracticeOptions))) {
            if (event.action == KeyEvent.ACTION_UP) lesson.shortcutMotion.release(shortcut.name, System.nanoTime())
            if (event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return false
            if (pressed) {
                if (shortcut.controlsPractice) menu.pressPracticeControl(shortcut) else lesson.shortcut(shortcut)
            }
            return true
        }
        if (!tracked) return false
        if (inPracticeOptions && event.keyCode == KeyEvent.KEYCODE_F8) {
            if (pressed) menu.continuePractice(tracked)
            return true
        }
        if (!inPractice) return false
        if (event.keyCode in KeyEvent.KEYCODE_F7..KeyEvent.KEYCODE_F9) {
            if (pressed) {
                val practice = lesson.practice
                when (event.keyCode) {
                    KeyEvent.KEYCODE_F7 -> lesson.selectPractice(if (practice.comparison)
                        Practice.comparison(practice.high, !practice.shift) else Practice.LOW_SHIFT)
                    KeyEvent.KEYCODE_F8 -> lesson.toggle()
                    KeyEvent.KEYCODE_F9 -> if (practice.comparison) {
                        lesson.selectPractice(Practice.comparison(!practice.high, practice.shift))
                    }
                }
            }
            return true
        }
        return lesson.key(event)
    }
}

private fun SpatialAppScope.mainApp(app: PianoApplication) {
    DefaultWindowContainer {
        PicoTheme { PianoPanel(app) }
    }
    Stage(id = STAGE, immersion = Immersion.Default) {
        PicoTheme { PianoStage(app) }
    }
}

private class PianoWindows(private val app: PianoApplication) : Application.ActivityLifecycleCallbacks {
    private class KeyRoute(val original: Window.Callback, val app: PianoApplication) : Window.Callback by original {
        override fun dispatchKeyEvent(event: KeyEvent) = app.dispatch(event) || original.dispatchKeyEvent(event)
        override fun onWindowFocusChanged(hasFocus: Boolean) {
            if (!hasFocus && app.stageOpen) {
                app.lesson.releaseKeys()
                app.lesson.shortcutMotion.clear()
            }
            original.onWindowFocusChanged(hasFocus)
        }
    }
    override fun onActivityResumed(activity: Activity) {
        if (activity !is PianoLaunchActivity && !activity.javaClass.name.startsWith("com.pico.spatial.ui.platform.stub.")) return
        val window = activity.window
        val previous = window.callback ?: return
        if (previous !is KeyRoute) window.callback = KeyRoute(previous, app)
        Log.i("PianoInput", "Key route ready: ${activity.javaClass.simpleName}")
    }
    override fun onActivityDestroyed(activity: Activity) {
        val callback = activity.window.callback
        if (callback is KeyRoute) activity.window.callback = callback.original
    }
    override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
    override fun onActivityStarted(a: Activity) = Unit
    override fun onActivityPaused(a: Activity) = Unit
    override fun onActivityStopped(a: Activity) = Unit
    override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
}

private enum class PianoSetupStep { HOME, SPATIAL, HANDS, FUNCTION_KEYS }

@Composable
private fun PianoPanel(app: PianoApplication) {
    val context = LocalContext.current
    val navigator = LocalSpatialNavigator.current
    val coroutine = rememberCoroutineScope()
    var step by rememberSaveable { mutableStateOf(PianoSetupStep.HOME) }
    var opening by remember { mutableStateOf(false) }
    var requesting by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }

    fun request(includeHand: Boolean) {
        app.permissionResult = null
        requesting = true
        try {
            context.startActivity(Intent(context, PianoPermissionActivity::class.java)
                .putExtra(REQUEST_HAND, includeHand).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (error: Exception) {
            Log.w("PianoStage", "Could not request permissions", error)
            requesting = false
            notice = "无法打开授权，请重试。"
        }
    }

    fun open() {
        if (opening || app.stageOpen) return
        opening = true
        notice = ""
        coroutine.launch {
            try {
                when (val result = navigator.openStage(STAGE, StageStyle.Full,
                    upperLimbRenderMode = UpperLimbRenderMode.Visible)) {
                    is OpenStageResult.Allowed -> {
                        // Allowed is earlier than the actual Stage mount.
                        kotlinx.coroutines.withTimeoutOrNull(15_000) {
                            androidx.compose.runtime.snapshotFlow { app.stageOpen }.first { it }
                        }
                        if (!app.stageOpen) notice = "空间暂未打开，请重试。"
                    }
                    is OpenStageResult.Error -> notice = "空间暂未打开 · ${result.reason}"
                    is OpenStageResult.NotAllowed -> notice = "系统暂未允许进入空间。"
                }
            } finally {
                opening = false
            }
        }
    }

    fun advance() {
        notice = ""
        when {
            !app.hasPermission(SPATIAL_PERMISSION) -> step = PianoSetupStep.SPATIAL
            !app.hasHandPermission && !app.handPermissionAsked -> step = PianoSetupStep.HANDS
            else -> step = PianoSetupStep.FUNCTION_KEYS
        }
    }

    LaunchedEffect(app.permissionResult) {
        val allowed = app.permissionResult ?: return@LaunchedEffect
        app.permissionResult = null
        requesting = false
        if (allowed) advance()
        else {
            step = PianoSetupStep.SPATIAL
            notice = "请允许空间数据访问，才能定位实体键盘。"
        }
    }
    LaunchedEffect(app.stageOpen) {
        if (app.stageOpen) step = PianoSetupStep.HOME
    }

    Column(Modifier.fillMaxSize().background(Color(0xFF182721), RoundedCornerShape(20.dp))
        .verticalScroll(rememberScrollState()).padding(horizontal = 26.dp, vertical = 21.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(context.getString(R.string.app_name), color = Color(0xFFF4EAD7), fontSize = 30.sp)
        if (step == PianoSetupStep.FUNCTION_KEYS) {
            PianoFunctionKeyGuide {
                step = PianoSetupStep.HOME
                open()
            }
            return@Column
        }
        Text(when (step) {
            PianoSetupStep.SPATIAL -> "空间数据用于定位实体 Smartype，让虚拟琴键和实体按键对齐。"
            PianoSetupStep.HANDS -> "手部追踪用于读取手部位置。也可以用手柄操作菜单、用实体键盘练习。"
            else -> "请坐好，把 Smartype 平放在桌上。"
        }, color = Color(0xFFD0DED4), fontSize = 17.sp)
        if (notice.isNotEmpty()) Text(notice, color = Color(0xFFDDBB7E), fontSize = 15.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            when (step) {
                PianoSetupStep.SPATIAL -> {
                    Button(onClick = { request(false) }, enabled = !requesting) {
                        Text(if (notice.isEmpty()) "允许空间数据" else "重新授权")
                    }
                    if (notice.isNotEmpty()) Button(onClick = {
                        context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }) { Text("系统设置") }
                    Button(onClick = { step = PianoSetupStep.HOME; notice = "" }, enabled = !requesting) { Text("返回") }
                }
                PianoSetupStep.HANDS -> {
                    Button(onClick = { request(true) }, enabled = !opening && !requesting) { Text("允许手部追踪") }
                    Button(onClick = {
                        app.markHandPermissionAsked()
                        advance()
                    }, enabled = !opening && !requesting) { Text("暂不用手势") }
                    Button(onClick = { step = PianoSetupStep.HOME; notice = "" }, enabled = !opening && !requesting) { Text("返回") }
                }
                else -> Button(onClick = ::advance, enabled = !opening && !app.stageOpen) {
                    Text(if (opening) "正在打开…" else "进入沉浸练习")
                }
            }
        }
    }
}
