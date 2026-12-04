package com.smartype.piano

import android.util.Log
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.pico.spatial.core.container.SpatialViewContent
import com.pico.spatial.core.ecs.AttachmentPanelComponent
import com.pico.spatial.core.ecs.Component
import com.pico.spatial.core.ecs.DirectionalLightComponent
import com.pico.spatial.core.ecs.Entity
import com.pico.spatial.core.ecs.EntityQueryCondition
import com.pico.spatial.core.ecs.SceneUpdateContext
import com.pico.spatial.core.ecs.System as EcsSystem
import com.pico.spatial.core.lifecycle.Cancellable
import com.pico.spatial.core.math.Color4
import com.pico.spatial.core.math.EulerAngles
import com.pico.spatial.core.math.Quat
import com.pico.spatial.core.math.Vector3
import com.pico.spatial.sense.base.AnchorUpdate
import com.pico.spatial.sense.base.AnchorUpdateSubscriber
import com.pico.spatial.sense.base.TrackingState
import com.pico.spatial.sense.keyboard.PICOKeyboardAnchor
import com.pico.spatial.sense.keyboard.PICOKeyboardCategory
import com.pico.spatial.sense.keyboard.PICOKeyboardTrackingManager
import com.pico.spatial.ui.foundation.content.SpatialView
import com.pico.spatial.ui.foundation.content.attachmentPanelComponent
import com.pico.spatial.ui.foundation.content.panelSize
import com.pico.spatial.ui.foundation.dsl.registerSystem
import com.pico.spatial.ui.foundation.dsl.unregisterSystem
import com.pico.spatial.ui.platform.containers.LocalSpatialNavigator
import com.pico.spatial.ui.design.PicoTheme
import com.pico.spatial.tracking.DataProvider
import com.pico.spatial.tracking.hmd.HMDTrackingData
import com.pico.spatial.tracking.hmd.HMDTrackingProvider
import java.util.UUID
import kotlin.math.abs
import kotlin.math.atan2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val MAX_SAMPLE_AGE = 2_500_000_000L
private const val SHEET_WIDTH = .380f
private const val SHEET_HEIGHT = .234f
private const val UNREGISTERED_SHEET_DISTANCE = .66f
// The page grows upward from the old lower edge, with 8 mm clearance along the stand normal.
private val SHEET_CENTER = Vector3(0f, .2395f, -.1742f)
private val SHEET_ROTATION = Quat(-.095846f, 0f, 0f, .995396f)
private const val TAG = "PianoStage"

private data class Anchor(val id: UUID, val pos: Vector3, val rotation: Quat, val at: Long) {
    fun fresh(now: Long) = now - at in 0L..MAX_SAMPLE_AGE
}

private class KeyboardTracking(private val scope: CoroutineScope) {
    private val manager = PICOKeyboardTrackingManager
    private val samples = mutableMapOf<UUID, Pair<PICOKeyboardCategory, Anchor>>()
    private var changes: Cancellable? = null
    private var discovery: Job? = null
    @Volatile private var generation = 0

    fun start() {
        if (changes != null) return
        val active = ++generation
        changes = manager.subscribeAnchorUpdate(object : AnchorUpdateSubscriber<PICOKeyboardAnchor> {
            override fun onUpdate(update: AnchorUpdate<PICOKeyboardAnchor>) {
                if (generation != active) return
                when (update.event) {
                    AnchorUpdate.Event.REMOVED -> synchronized(samples) { samples.remove(update.anchor.anchorUUID) }
                    AnchorUpdate.Event.ADDED, AnchorUpdate.Event.UPDATED, AnchorUpdate.Event.LOADED ->
                        remember(update.anchor, active)
                    else -> Unit
                }
            }
        })
        try {
            manager.start()
        } catch (error: Exception) {
            stop()
            throw error
        }
        Log.i(TAG, "Keyboard manager started: ${manager.state}")
        discovery = scope.launch {
            while (isActive) {
                val now = System.nanoTime()
                val latest = current(now).first
                if (manager.state == TrackingState.RUNNING && (latest == null || now - latest.at >= 900_000_000L)) {
                    try {
                        withTimeoutOrNull(1300) { manager.loadAllAnchors() }?.forEach { remember(it, active) }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(TAG, "Keyboard discovery unavailable", error)
                    }
                }
                delay(1000)
            }
        }
    }

    private fun remember(anchor: PICOKeyboardAnchor, active: Int) {
        val category = anchor.category
        if (category != PICOKeyboardCategory.KEYBOARD && category != PICOKeyboardCategory.TOUCHPAD) return
        val id = anchor.anchorUUID
        val pose = if (anchor.isReady && anchor.isTracking) anchor.transform else null
        val pos = pose?.position
        val rot = pose?.quaternion
        val sample = if (pos != null && rot != null && pos.isFinite() && rot.isFinite() && rot.length() > .01f) {
            Anchor(id, Vector3(pos.x, pos.y, pos.z), Quat(rot.x, rot.y, rot.z, rot.w).normalize(), System.nanoTime())
        } else null
        synchronized(samples) {
            if (generation != active) return
            if (sample == null) samples.remove(id)
            else samples[id] = category to sample
        }
    }

    fun current(now: Long): Pair<Anchor?, Anchor?> = synchronized(samples) {
        if (changes == null || manager.state != TrackingState.RUNNING) return@synchronized null to null
        val keyboard = samples.values.asSequence().filter { it.first == PICOKeyboardCategory.KEYBOARD }
            .map { it.second }.filter { it.fresh(now) }.maxByOrNull { it.at }
        val touchpad = keyboard?.let { deck ->
            samples.values.asSequence().filter { it.first == PICOKeyboardCategory.TOUCHPAD }
                .map { it.second }.filter { it.fresh(now) && (it.pos - deck.pos).length() in .035f.. .19f }
                .minByOrNull { (it.pos - deck.pos).length() }
        }
        keyboard to touchpad
    }

    fun stop() {
        if (changes == null) return
        generation++
        discovery?.cancel()
        discovery = null
        changes?.cancel()
        changes = null
        synchronized(samples) { samples.clear() }
        manager.stop()
    }
}

internal class PianoStageComponent(val deck: PianoDeck) : Component()
class PianoStageSystem : EcsSystem() {
    private val query = EntityQueryCondition.hasComponent(PianoStageComponent::class.java)
    override fun update(context: SceneUpdateContext) {
        context.scene.queryEntity(query).forEach {
            it.components[PianoStageComponent::class.java]?.deck?.frame()
        }
    }
}

internal class PianoDeck(private val app: PianoApplication, scope: CoroutineScope) {
    private val tracking = KeyboardTracking(scope)
    private val hands = PianoHands()
    private val root = Entity().apply { setName("PianoScene") }
    private val keyboardRoot = Entity().apply { setName("RegisteredKeyboard"); enabled = false }
    private val scorePanel = Entity().apply {
        setName("SheetMusic")
        pose.position = Vector3(0f, 1.34f, -UNREGISTERED_SHEET_DISTANCE)
    }
    val replay = PianoReplay(scorePanel, SHEET_WIDTH, SHEET_HEIGHT)
    private val headProvider = HMDTrackingProvider()
    private data class MenuPose(val position: Vector3, val yaw: Float)
    @Volatile private var headPose: MenuPose? = null
    private var sheetPositioned = false
    private val headListener = object : DataProvider.DataListener<HMDTrackingData> {
        override fun onProvideData(data: HMDTrackingData) {
            val position = data.hmdPose.position
            val forward = data.hmdPose.rotation.rotateVector(Vector3(0f, 0f, -1f))
            if (!position.isFinite() || !forward.isFinite() || abs(forward.x) + abs(forward.z) < .01f) return
            headPose = MenuPose(position, atan2(-forward.x, -forward.z))
        }
    }
    private var registered = false
    private var model: Entity? = null
    private var rehearsalRoom: Entity? = null
    private var roomPlaced = false
    private var roomHeading: Int? = null
    private var guide: PianoGuide? = null
    private var keybedMotion: PianoKeybedMotion? = null
    private var sustainPedal: PianoSustainPedal? = null
    private var enterKey: PianoEnterKey? = null
    private var shortcuts: PianoShortcutDeck? = null
    private var comparison: PianoComparisonDeck? = null
    private var handDiagnostics: PianoHandDiagnostics? = null
    private var stable: Anchor? = null
    private var deckId: UUID? = null
    private var heading: Int? = null
    private var posed = false
    private var running = false
    private var closed = false

    fun mount(content: SpatialViewContent, sheet: AttachmentPanelComponent) {
        scorePanel.components.set(sheet)
        check(root.addChild(scorePanel)) { "Could not attach the rehearsal score" }
        content.addEntity(root)
        registered = true
        root.components.set(PianoStageComponent(this))
        Log.i(TAG, "Score surface mounted songs=${app.lesson.library.size}")
    }

    suspend fun load() {
        Log.i(TAG, "Loading original keyboard and room")
        val asset = Entity.loadSuspend("asset://piano.glb")
        if (closed) {
            asset.destroy()
            throw CancellationException("Piano stage closed during load")
        }
        asset.enabled = false
        try {
            val keyLayers = buildList {
                add("piano-extensions.glb")
                if (app.lesson.standardScores.any(Score::upperKeyboard)) add("piano-upper.glb")
            }
            for (name in keyLayers) {
                Log.i(TAG, "Loading keyboard layer $name")
                val layer = Entity.loadSuspend("asset://$name")
                if (closed || !asset.addChild(layer)) {
                    layer.destroy()
                    if (closed) throw CancellationException("Piano stage closed during keyboard layer load")
                    error("Could not attach keyboard layer $name")
                }
            }
            val functionKeys = Entity.loadSuspend("asset://function-keys.glb")
            try {
                if (closed) throw CancellationException("Piano stage closed during function-key load")
                shortcuts = PianoShortcutDeck(keyboardRoot, functionKeys)
            } catch (error: Exception) {
                functionKeys.destroy()
                throw error
            }
            try {
                comparison = PianoComparisonDeck(app, keyboardRoot, app.lesson)
                Log.i(TAG, "Four registered comparison overlays ready")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Log.w(TAG, "Comparison overlays unavailable; original lesson remains available", error)
            }
            guide = PianoGuide(asset, app.lesson.standardScores)
            keybedMotion = PianoKeybedMotion(asset, app.lesson.standardKeys)
            sustainPedal = PianoSustainPedal(asset)
            enterKey = PianoEnterKey(asset, keyboardRoot)
            if (!app.lesson.practice.comparison) keybedMotion?.show(app.lesson.visibleKeys)
            val room = asset.getChildren().single { it.getName() == "RehearsalRoom" }
            check(room.setParent(root)) { "Could not attach the rehearsal room" }
            room.pose.position = Vector3(0f, .710f, -.50f)
            rehearsalRoom = room
            check(keyboardRoot.addChild(asset) && root.addChild(keyboardRoot)) {
                "Could not attach the registered keyboard"
            }
        } catch (error: Exception) {
            asset.destroy()
            shortcuts?.close()
            shortcuts = null
            comparison?.close()
            comparison = null
            throw error
        }
        model = asset
        handDiagnostics = runCatching { PianoHandDiagnostics(root) }.onFailure {
            Log.e(TAG, "Could not create raw hand joint markers", it)
        }.getOrNull()
        fun light(name: String, tilt: Float, yaw: Float, color: Color4, intensity: Float) {
            root.addChild(Entity().apply {
                setName(name)
                pose.eulerAngles = EulerAngles(tilt, yaw, 0f)
                components.set(DirectionalLightComponent(color, intensity, false))
            })
        }
        light("Piano.KeyLight", -48f, -35f, Color4(1f, .94f, .86f, 1f), 720f)
        light("Piano.Fill", -29f, 143f, Color4(.84f, .93f, 1f, 1f), 320f)
        Log.i(TAG, "Spatial stage ready with anchored key arrows and fingering cards")
    }

    fun resume() {
        if (closed || running) return
        running = true
        replay.foreground(true)
        headProvider.addListener(headListener)
        runCatching { headProvider.start() }.onFailure { Log.w(TAG, "Head pose unavailable for menu placement", it) }
        try {
            tracking.start()
            if (app.hasHandPermission) hands.start()
            else Log.i(TAG, "Hand access unavailable; using key lights and fixed cards")
        } catch (error: Exception) {
            Log.w(TAG, "Keyboard tracking could not start", error)
            app.trackingStatus = "无法启动空间定位。请检查权限后重新进入。"
        }
    }

    fun retryTracking() {
        if (!running) return
        tracking.stop()
        stable = null
        deckId = null
        heading = null
        hide()
        runCatching { tracking.start() }.onFailure {
            app.trackingStatus = "无法启动空间定位。请检查权限后重新进入。"
        }
    }

    fun pause() {
        if (!running) return
        running = false
        replay.foreground(false)
        headProvider.removeListener(headListener)
        headProvider.stop()
        headPose = null
        hands.stop()
        tracking.stop()
        hide()
        stable = null
        deckId = null
        heading = null
    }

    fun close() {
        closed = true
        pause()
        replay.close()
        handDiagnostics?.close()
        handDiagnostics = null
        shortcuts?.close()
        shortcuts = null
        comparison?.close()
        comparison = null
        if (registered) root.components.remove(PianoStageComponent::class.java)
        root.destroy()
    }

    fun frame() {
        if (!running) return
        placeSheetBeforeRegistration()
        val asset = model ?: return
        val now = System.nanoTime()
        val (keyboard, touchpad) = tracking.current(now)
        if (keyboard == null) {
            if (posed) Log.i(TAG, "Keyboard anchor lost; model hidden and timing paused")
            hide()
            stable = null
            return
        }
        if (deckId != keyboard.id) {
            hide()
            stable = null
            heading = null
            deckId = keyboard.id
            Log.i(TAG, "Found real keyboard anchor ${keyboard.id}")
        }
        val q = keyboard.rotation
        val up = q.rotateVector(Vector3(0f, 1f, 0f))
        if (up.y < .90f) {
            stable = null
            hide()
            app.trackingStatus = "请把 Smartype 放平。"
            return
        }
        if (heading == null && touchpad != null) {
            val local = Quat(-q.x, -q.y, -q.z, q.w).rotateVector(touchpad.pos - keyboard.pos)
            if (abs(local.x) < .035f && abs(local.z) in .075f.. .165f) heading = if (local.z < 0f) -1 else 1
        }
        if (!posed) {
            val first = stable
            if (first == null || (keyboard.pos - first.pos).length() > .004f ||
                abs(q.x * first.rotation.x + q.y * first.rotation.y + q.z * first.rotation.z +
                    q.w * first.rotation.w) < .998f) {
                stable = keyboard
                return
            }
            if (keyboard.at - first.at < 180_000_000L) return
        }

        val rotation = if (heading == -1) Quat(-q.z, q.w, q.x, -q.y) else q
        // The Blender export uses the same original GLB coordinates: X, height, negative depth.
        val origin = keyboard.pos + rotation.rotateVector(Vector3(0f, -.0033f, .06615f))
        val position = root.convertPositionFrom(origin, null)
        val stageRotation = root.convertRotationFrom(rotation, null)
        keyboardRoot.pose.position = position
        keyboardRoot.pose.quaternion = stageRotation
        scorePanel.pose.position = root.convertPositionFrom(SHEET_CENTER, keyboardRoot)
        scorePanel.pose.quaternion = root.convertRotationFrom(SHEET_ROTATION, keyboardRoot)
        sheetPositioned = true
        if (!roomPlaced || (heading != null && heading != roomHeading)) {
            val forward = stageRotation.rotateVector(Vector3(0f, 0f, 1f))
            val yaw = Math.toDegrees(atan2(forward.x, forward.z).toDouble()).toFloat()
            rehearsalRoom?.pose?.apply {
                this.position = position
                eulerAngles = EulerAngles(0f, yaw, 0f)
            }
            roomPlaced = true
            roomHeading = heading
        }
        val lesson = app.lesson
        val page = app.menu.page
        val freePlay = page == PianoMenu.Page.LIBRARY
        val comparisonUnavailable = !freePlay && lesson.practice.comparison && comparison == null
        if (comparisonUnavailable) lesson.selectPractice(Practice.ELISE)
        if (page == PianoMenu.Page.PRACTICE) {
            lesson.frame(now)
            if (lesson.hasResult && !lesson.practice.hasSections) app.menu.go(PianoMenu.Page.PAUSED)
        }
        val shortcutTravel = lesson.shortcutMotion.sample(now)
        shortcuts?.update(shortcutTravel, lesson.shortcutHint, now)
        enterKey?.update(app.menu.enterAction, shortcutTravel[ENTER_KEY_MOTION] ?: 0f)
        val travel = lesson.keyMotion.sample(now)
        val original = freePlay || !lesson.practice.comparison
        if (asset.enabled != original) {
            asset.enabled = original
            if (!original) {
                guide?.hide()
                keybedMotion?.update(emptyMap())
                sustainPedal?.clear()
            }
        }
        comparison?.update(if (freePlay) Practice.ELISE else lesson.practice, lesson.state, travel)
        if (original) {
            keybedMotion?.show(if (freePlay) lesson.freeKeys else lesson.visibleKeys)
            keybedMotion?.update(travel)
            sustainPedal?.update(lesson.pedalDown, now)
            if (app.menu.page == PianoMenu.Page.PRACTICE && !lesson.hasResult) {
                guide?.update(lesson.state, lesson.mode == Mode.WAIT && !lesson.demoPreviewing && !lesson.slowActive,
                    lesson.visibleKeys)
            } else guide?.hide()
        }
        if (!posed) {
            keyboardRoot.enabled = true
            posed = true
            app.tracked = true
            app.trackingStatus = "Smartype 已定位 · 蓝色左手 · 绿色右手"
            Log.i(TAG, "Keyboard registered heading=$heading")
            app.menu.keyboardReady()
        }
        if (comparisonUnavailable) app.trackingStatus = "换指对比暂未加载，已回到《致爱丽丝》。"

        val frame = app.recording.recitalFrame
        if (frame.active) frame.updateHands(hands.snapshot(), keyboardRoot)

        val diagnostics = handDiagnostics
        if (keyboardRoot.enabled && app.showHandDiagnostics && diagnostics != null) {
            diagnostics.update(hands.snapshot(), keyboardRoot)
            app.handDiagnosticsStatus = diagnostics.status
        } else {
            diagnostics?.hide()
            app.handDiagnosticsStatus = ""
        }
    }

    private fun placeSheetBeforeRegistration() {
        if (sheetPositioned) return
        val head = headPose ?: return
        val yaw = Quat(0f, kotlin.math.sin(head.yaw / 2f), 0f, kotlin.math.cos(head.yaw / 2f))
        scorePanel.pose.position = root.convertPositionFrom(
            head.position + yaw.rotateVector(Vector3(0f, .02f, -UNREGISTERED_SHEET_DISTANCE)), null)
        scorePanel.pose.quaternion = root.convertRotationFrom(yaw, null)
        sheetPositioned = true
    }

    private fun hide() {
        if (posed) {
            guide?.hide()
            keybedMotion?.update(emptyMap())
            sustainPedal?.clear()
            shortcuts?.clear()
            comparison?.clear()
            handDiagnostics?.hide()
            app.handDiagnosticsStatus = ""
            keyboardRoot.enabled = false
            if (app.menu.page == PianoMenu.Page.PRACTICE) app.menu.pause()
            app.lesson.trackingLost()
            posed = false
        }
        app.tracked = false
        if (running) app.trackingStatus = "正在查找 Smartype。请开机、连接，并让实体键区完整露出。"
    }
}

@Composable
private fun PianoPanelKeyboardInput(app: PianoApplication, content: @Composable () -> Unit) {
    val view = LocalView.current
    DisposableEffect(view, app) {
        // An attachment window can keep keyboard focus after its panel is hidden in 3D.
        val listener = View.OnUnhandledKeyEventListener { _, event -> app.dispatch(event) }
        view.addOnUnhandledKeyEventListener(listener)
        onDispose { view.removeOnUnhandledKeyEventListener(listener) }
    }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { app.dispatch(it.nativeKeyEvent) }) {
        content()
    }
}

@Composable
internal fun PianoStage(app: PianoApplication) {
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val navigator = LocalSpatialNavigator.current
    val deck = remember(scope) { PianoDeck(app, scope) }
    val sheet = attachmentPanelComponent(size = panelSize(SHEET_WIDTH, SHEET_HEIGHT)) {
        PianoPanelKeyboardInput(app) {
            PicoTheme {
                RehearsalSheet(app, deck.replay, exit = {
                    app.menu.stopAudition()
                    app.lesson.pausePractice()
                    scope.launch { navigator.closeStage() }
                }, retry = deck::retryTracking)
            }
        }
    }
    DisposableEffect(deck, lifecycle, navigator) {
        registerSystem<PianoStageSystem>()
        app.menu.enter()
        app.stageOpen = true
        app.trackingStatus = "正在查找 Smartype。请将键盘平放在视野中。"
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> deck.resume()
                Lifecycle.Event.ON_STOP -> {
                    app.menu.stopAudition()
                    deck.pause()
                }
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            unregisterSystem<PianoStageSystem>()
            deck.close()
            app.menu.stopAudition()
            app.lesson.clearShortcutFeedback(resetMetronome = true)
            app.lesson.reset()
            app.tracked = false
            app.stageOpen = false
            app.handDiagnosticsStatus = ""
            navigator.restoreWindowContainer("PianoHome")
        }
    }
    SpatialView(Modifier.fillMaxSize(), initial = { content, _ ->
        try {
            deck.mount(content, sheet)
            navigator.minimizeWindowContainer("PianoHome")
            deck.load()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.e(TAG, "Could not load piano model", error)
            app.trackingStatus = "琴键模型暂未加载，请退出空间后重试。"
        }
    })
}
