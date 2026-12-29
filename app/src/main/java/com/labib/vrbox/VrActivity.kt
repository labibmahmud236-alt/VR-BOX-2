package com.labib.vrbox

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioManager
import android.media.ToneGenerator
import android.opengl.GLSurfaceView
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.labib.vrbox.browser.BrowserController
import com.labib.vrbox.gl.ContentMode
import com.labib.vrbox.gl.SecondContent
import com.labib.vrbox.gl.VrRenderer
import com.labib.vrbox.hand.HandState
import com.labib.vrbox.hand.HandTracker
import com.labib.vrbox.hand.Swipe
import com.labib.vrbox.media.PlayerController
import com.labib.vrbox.media.VideoItem
import com.labib.vrbox.media.VideoRepository
import com.labib.vrbox.media.VideoSort
import com.labib.vrbox.settings.SettingsStore
import com.labib.vrbox.ui.KeyboardTarget
import com.labib.vrbox.ui.Screen
import com.labib.vrbox.ui.VrUi
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * VR mode: immersive landscape, stereo GL view, hand-gesture control.
 * Everything is driven from here: renderer, head/hand tracking, player,
 * browser, and the canvas UI. No touch input is required (or expected).
 */
class VrActivity : AppCompatActivity() {

    private enum class AppMode { MENU, VIDEO, BROWSER }

    private lateinit var settings: SettingsStore
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: VrRenderer
    private lateinit var headTracker: com.labib.vrbox.head.HeadTracker
    private lateinit var handTracker: HandTracker
    private lateinit var ui: VrUi
    private lateinit var repository: VideoRepository
    private lateinit var player: PlayerController
    private lateinit var browser: BrowserController

    private val io = Executors.newFixedThreadPool(2)
    private val handler = Handler(Looper.getMainLooper())
    private var tone: ToneGenerator? = null

    private var mode: AppMode = AppMode.MENU
    private var barVisible: Boolean = true
    private var sort: VideoSort = VideoSort.DATE_NEW
    private var rawVideoAspect: Float = 16f / 9f
    private var videoModeIndex: Int = 0
    private var returnMode: AppMode = AppMode.MENU
    private var savedScreenWidth: Float? = null
    private var savedScreenDistance: Float? = null

    // cursor / gesture interaction state
    private var cursorX = 0f
    private var cursorY = 0f
    private var handDetected = false
    private var lastHandAtMs = 0L
    private var pinchTarget: PinchTarget = PinchTarget.NONE
    private var pinchStartX = 0f
    private var pinchStartY = 0f
    private var lastCursorX = 0f
    private var lastCursorY = 0f
    private var pinchDragged = false
    private var pinchRegion: String? = null
    private var gazeRegion: String? = null
    private var gazeSinceMs = 0L

    private enum class PinchTarget {
        NONE, MAIN_UI, BAR, BROWSER_CONTENT, VIDEO_CONTENT,
        SECOND_UI, SECOND_BROWSER, SECOND_VIDEO, PANEL_MOVE, PANEL_RESIZE
    }

    // Bluetooth/USB mouse state
    private var mouseConnected = false
    private var lastMouseAtMs = 0L
    private var mouseDown = false
    private var panelDragSecond = false

    private val videoModes = listOf(
        Triple("2D", ContentMode.VIDEO, false),
        Triple("3D SBS", ContentMode.VIDEO, true),
        Triple("180°", ContentMode.VIDEO_180, false),
        Triple("180° 3D", ContentMode.VIDEO_180, true),
        Triple("360°", ContentMode.VIDEO_360, false),
        Triple("360° 3D", ContentMode.VIDEO_360, true)
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemUi()

        settings = SettingsStore(this)
        ui = VrUi(settings)
        ui.scenes = Scenes.ALL
        repository = VideoRepository(this)
        player = PlayerController(this)
        browser = BrowserController(this)
        headTracker = com.labib.vrbox.head.HeadTracker(this, settings)
        renderer = VrRenderer(settings, headTracker)
        tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 60) } catch (_: Exception) { null }

        renderer.onVideoSurfaceReady = { st ->
            runOnUiThread { player.attachSurfaceTexture(st) }
        }
        renderer.onBrowserSurfaceReady = { st ->
            runOnUiThread { browser.attachSurfaceTexture(st) }
        }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        setContentView(glView)
        setupMouse()

        handTracker = HandTracker(this, this, settings) { state ->
            runOnUiThread { onHandState(state) }
        }

        wirePlayer()
        wireBrowser()
        loadScene(settings.sceneIndex)
        loadSceneThumbs()
        loadVideos()
        applyMode()
        redrawMain()
        handler.post(tickRunnable)
        registerThermal()
    }

    // ------------------------------------------------------------ lifecycle
    override fun onResume() {
        super.onResume()
        hideSystemUi()
        glView.onResume()
        headTracker.start()
        handTracker.start()
        // GL context may have been recreated: re-upload scene + UI textures.
        loadScene(settings.sceneIndex)
        redrawMain()
        if (mode != AppMode.MENU && barVisible) redrawBar()
    }

    override fun onPause() {
        player.saveResume()
        handTracker.stop()
        headTracker.stop()
        glView.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(tickRunnable)
        handTracker.release()
        player.release()
        browser.release()
        tone?.release()
        io.shutdown()
        super.onDestroy()
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    private fun registerThermal() {
        if (Build.VERSION.SDK_INT >= 29) {
            val pm = getSystemService(POWER_SERVICE) as PowerManager
            pm.addThermalStatusListener { status ->
                runOnUiThread {
                    when {
                        status >= PowerManager.THERMAL_STATUS_SEVERE -> {
                            renderer.renderScale = 0.6f
                            handTracker.fpsCapOverride = 10
                            setStatus("🌡 ফোন গরম — quality কমানো হয়েছে")
                        }
                        status >= PowerManager.THERMAL_STATUS_MODERATE -> {
                            renderer.renderScale = 0.75f
                            handTracker.fpsCapOverride = 15
                        }
                        else -> {
                            renderer.renderScale = 1.0f
                            handTracker.fpsCapOverride = Int.MAX_VALUE
                        }
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ data loading
    private fun loadScene(index: Int) {
        val scene = Scenes.ALL.getOrNull(index) ?: return
        settings.sceneIndex = index
        io.execute {
            try {
                assets.open("scenes/${scene.file}").use { input ->
                    val bmp = BitmapFactory.decodeStream(input)
                    if (bmp != null) renderer.setSceneBitmap(bmp)
                }
            } catch (e: Exception) {
                runOnUiThread { setStatus("Scene load হয়নি: ${scene.file}") }
            }
        }
    }

    private fun loadSceneThumbs() {
        io.execute {
            val thumbs = HashMap<String, Bitmap>()
            for (scene in Scenes.ALL) {
                try {
                    assets.open("scenes/${scene.file}").use { input ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = 8 }
                        val bmp = BitmapFactory.decodeStream(input, null, opts)
                        if (bmp != null) {
                            // Centre crop to 368x236-ish aspect
                            val targetRatio = 368f / 236f
                            val cropW = (bmp.height * targetRatio).toInt().coerceAtMost(bmp.width)
                            val x = (bmp.width - cropW) / 2
                            thumbs[scene.file] =
                                Bitmap.createBitmap(bmp, x, 0, cropW, bmp.height)
                        }
                    }
                } catch (_: Exception) {}
            }
            runOnUiThread {
                ui.sceneThumbs = thumbs
                if (ui.screen == Screen.SCENES) redrawMain()
            }
        }
    }

    private fun loadVideos() {
        io.execute {
            val videos = VideoRepository.sort(repository.allVideos(), sort)
            val folders = repository.folders(videos)
            runOnUiThread {
                ui.videos = videos
                ui.folders = folders
                if (ui.screen == Screen.VIDEOS || ui.screen == Screen.HOME) redrawMain()
            }
            // Thumbnails in background
            val thumbs = HashMap<Long, Bitmap>()
            for (v in videos.take(80)) {
                repository.thumbnail(v)?.let { thumbs[v.id] = it }
            }
            runOnUiThread {
                ui.thumbnails = thumbs
                if (ui.screen == Screen.VIDEOS) redrawMain()
            }
        }
    }

    // ------------------------------------------------------------ wiring
    private fun wirePlayer() {
        player.onVideoSize = { w, h ->
            rawVideoAspect = w.toFloat() / h.toFloat()
            updateRendererVideoAspect()
        }
        player.onCues = { text ->
            runOnUiThread {
                if (ui.subtitleText != text) {
                    ui.subtitleText = text
                    if (mode == AppMode.VIDEO && barVisible) redrawBar()
                }
            }
        }
        player.onStateChanged = { runOnUiThread { syncPlayerUi(); redrawBar() } }
    }

    private fun wireBrowser() {
        browser.onStateChanged = {
            runOnUiThread {
                syncBrowserUi()
                if (mode == AppMode.BROWSER && barVisible) redrawBar()
                if (ui.screen == Screen.LISTS) redrawMain()
            }
        }
        browser.onFullscreen = { full ->
            runOnUiThread {
                if (full) {
                    savedScreenWidth = settings.screenWidthM
                    savedScreenDistance = settings.screenDistanceM
                    settings.screenWidthM = 4.8f
                    settings.screenDistanceM = 3.2f
                    barVisible = false
                } else {
                    savedScreenWidth?.let { settings.screenWidthM = it }
                    savedScreenDistance?.let { settings.screenDistanceM = it }
                    barVisible = true
                }
                applyMode()
                setStatus(if (full) "Fullscreen — খোলা হাত ১ সেকেন্ডে menu" else "")
            }
        }
        browser.onTextFieldFocus = { focused ->
            runOnUiThread {
                if (focused && mode == AppMode.BROWSER && ui.screen != Screen.KEYBOARD) {
                    openKeyboard(KeyboardTarget.BROWSER_TEXT, "")
                }
            }
        }
        browser.onPrompt = { msg -> runOnUiThread { setStatus(msg) } }
    }

    private fun syncPlayerUi() {
        ui.playerTitle = player.current?.name ?: ""
        ui.playerPlaying = player.player.isPlaying
        ui.playerPosMs = player.player.currentPosition.coerceAtLeast(0)
        ui.playerDurMs = player.player.duration.coerceAtLeast(0)
        ui.playerModeLabel = videoModes[videoModeIndex].first
        ui.volume = player.volume()
        ui.speed = player.speed()
    }

    private fun syncBrowserUi() {
        val tab = browser.activeTab
        ui.browserUrl = tab?.url ?: ""
        ui.browserTitle = tab?.title ?: ""
        ui.browserLoading = tab?.loading ?: false
        ui.browserProgress = tab?.progress ?: 0
        ui.browserCanBack = tab?.canGoBack ?: false
        ui.browserCanForward = tab?.canGoForward ?: false
        ui.browserBookmarked = tab?.let { browser.isBookmarked(it.url) } ?: false
        ui.tabTitles = browser.tabs.map { it.title.ifBlank { it.url } }
        ui.activeTabIndex = browser.activeIndex
        ui.bookmarks = browser.bookmarks()
        ui.history = browser.history()
    }

    private fun updateRendererVideoAspect() {
        val sbs = videoModes[videoModeIndex].third
        renderer.videoAspect = if (sbs) rawVideoAspect / 2f else rawVideoAspect
    }

    private fun applyMode() {
        renderer.contentMode = when (mode) {
            AppMode.MENU -> ContentMode.MENU
            AppMode.BROWSER -> ContentMode.BROWSER
            AppMode.VIDEO -> videoModes[videoModeIndex].second
        }
        renderer.sbs3d = mode == AppMode.VIDEO && videoModes[videoModeIndex].third
        renderer.barVisible = mode != AppMode.MENU && barVisible
        renderer.secondContent = when {
            !settings.dualScreen -> SecondContent.NONE
            mode == AppMode.VIDEO ->
                if (browser.tabs.isNotEmpty()) SecondContent.BROWSER else SecondContent.MENU
            mode == AppMode.BROWSER ->
                if (player.current != null) SecondContent.VIDEO else SecondContent.MENU
            else -> when {
                browser.tabs.isNotEmpty() -> SecondContent.BROWSER
                player.current != null -> SecondContent.VIDEO
                else -> SecondContent.NONE
            }
        }
        updateRendererVideoAspect()
    }

    private fun redrawMain() {
        ui.handDetected = handDetected
        ui.mouseConnected = mouseConnected
        ui.fps = renderer.fps
        renderer.setUiBitmap(ui.drawMain())
    }

    private fun redrawBar() {
        if (mode == AppMode.MENU) return
        syncPlayerUi(); syncBrowserUi()
        val barMode = if (mode == AppMode.VIDEO) VrUi.BarMode.VIDEO else VrUi.BarMode.BROWSER
        renderer.setBarBitmap(ui.drawBar(barMode))
    }

    private fun setStatus(msg: String) {
        ui.statusMessage = msg
        if (mode == AppMode.MENU) redrawMain()
        if (msg.isNotBlank()) {
            handler.postDelayed({
                if (ui.statusMessage == msg) {
                    ui.statusMessage = ""
                    if (mode == AppMode.MENU) redrawMain()
                }
            }, 5000)
        }
    }

    private fun feedback(click: Boolean = true) {
        try {
            tone?.startTone(
                if (click) ToneGenerator.TONE_PROP_BEEP else ToneGenerator.TONE_PROP_ACK, 70)
        } catch (_: Exception) {}
        try {
            val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator.vibrate(VibrationEffect.createOneShot(25, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        } catch (_: Exception) {}
    }

    // ------------------------------------------------------------ periodic tick
    private val tickRunnable = object : Runnable {
        override fun run() {
            val now = System.currentTimeMillis()
            val detected = now - lastHandAtMs < 1500 && handDetected
            val mouseRecent = now - lastMouseAtMs < 4000
            val mouseNow = isMouseConnected()
            if (mouseNow != mouseConnected) {
                mouseConnected = mouseNow
                ui.mouseConnected = mouseNow
                if (mouseNow) setStatus("🖱 Mouse পাওয়া গেছে — mouse দিয়েও চালাতে পারবেন")
                if (mode == AppMode.MENU) redrawMain()
            }
            if (detected != ui.handDetected) {
                ui.handDetected = detected
                if (mode == AppMode.MENU) redrawMain()
            }
            renderer.handMissing = !detected && !mouseRecent
            if (!detected && !mouseRecent && settings.gazeFallback) updateGaze(now)
            else renderer.gazeProgress = -1f
            ui.rawTipX = handTracker.lastRawTipX
            ui.rawTipY = handTracker.lastRawTipY
            if (mode == AppMode.VIDEO && barVisible) redrawBar()
            if (mode == AppMode.MENU && ui.screen == Screen.CALIBRATION) redrawMain()
            if (mode == AppMode.MENU && ui.screen == Screen.HOME &&
                ui.fps != renderer.fps) {
                ui.fps = renderer.fps
                redrawMain()
            }
            handler.postDelayed(this, 300)
        }
    }


    // ------------------------------------------------------------ mouse input
    /**
     * Bluetooth/USB mouse control. Pointer capture gives relative movement
     * (like a PC mouse); the same arrow cursor + click/drag/scroll logic as
     * hand pinch is reused. Left click = pinch, wheel = scroll,
     * right click = back/home, middle click = recenter.
     * Pair the mouse in Android Bluetooth settings first.
     */
    private fun isMouseConnected(): Boolean {
        return try {
            InputDevice.getDeviceIds().any { id ->
                val dev = InputDevice.getDevice(id) ?: return@any false
                dev.sources and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE &&
                    !dev.isVirtual
            }
        } catch (_: Exception) { false }
    }

    private fun setupMouse() {
        glView.isFocusable = true
        glView.isFocusableInTouchMode = true
        glView.requestFocus()
        if (Build.VERSION.SDK_INT >= 26) {
            glView.setOnCapturedPointerListener { _, event ->
                handleMouseEvent(event, captured = true)
                true
            }
            glView.post {
                try { glView.requestPointerCapture() } catch (_: Exception) {}
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUi()
            if (Build.VERSION.SDK_INT >= 26 && mouseConnected) {
                glView.post {
                    try { glView.requestPointerCapture() } catch (_: Exception) {}
                }
            }
        }
    }

    /** Hover/wheel events when pointer capture is not active. */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE) {
            handleMouseEvent(event, captured = false)
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    /** Mouse clicks arrive as touch events with SOURCE_MOUSE if not captured. */
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.source and InputDevice.SOURCE_MOUSE == InputDevice.SOURCE_MOUSE) {
            handleMouseEvent(event, captured = false)
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private fun handleMouseEvent(event: MotionEvent, captured: Boolean) {
        lastMouseAtMs = System.currentTimeMillis()
        mouseConnected = true
        ui.mouseConnected = true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_HOVER_MOVE -> {
                if (captured) {
                    val gain = 0.0016f * settings.mouseSensitivity
                    cursorX = (cursorX + event.x * gain).coerceIn(-1f, 1f)
                    cursorY = (cursorY - event.y * gain).coerceIn(-1f, 1f)
                } else if (glView.width > 0 && glView.height > 0) {
                    // Absolute position across the whole display -> eye NDC.
                    // Use the half the pointer is in so both eyes agree.
                    val halfW = glView.width / 2f
                    val localX = if (event.x > halfW) event.x - halfW else event.x
                    cursorX = (localX / halfW * 2f - 1f).coerceIn(-1f, 1f)
                    cursorY = (1f - event.y / glView.height * 2f).coerceIn(-1f, 1f)
                }
                renderer.cursorX = cursorX
                renderer.cursorY = cursorY
                renderer.cursorVisible = true
                renderer.handMissing = false
                if (mouseDown && pinchTarget != PinchTarget.NONE) onPinchMove()
                updateHover()
                lastCursorX = cursorX
                lastCursorY = cursorY
            }
            MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.ACTION_DOWN -> {
                when {
                    event.buttonState and MotionEvent.BUTTON_SECONDARY != 0 ||
                        event.actionButton == MotionEvent.BUTTON_SECONDARY -> {
                        feedback(false)
                        when (mode) {
                            AppMode.BROWSER -> browser.goBack()
                            AppMode.VIDEO -> {
                                mode = AppMode.MENU; ui.screen = Screen.HOME
                                applyMode(); redrawMain()
                            }
                            AppMode.MENU -> if (ui.screen != Screen.HOME) {
                                ui.screen = Screen.HOME; redrawMain()
                            }
                        }
                    }
                    event.buttonState and MotionEvent.BUTTON_TERTIARY != 0 ||
                        event.actionButton == MotionEvent.BUTTON_TERTIARY -> {
                        headTracker.recenter()
                        feedback(false)
                        setStatus("◎ View recenter হয়েছে")
                    }
                    else -> {
                        mouseDown = true
                        renderer.cursorDown = true
                        onPinchStart()
                    }
                }
            }
            MotionEvent.ACTION_BUTTON_RELEASE, MotionEvent.ACTION_UP -> {
                if (mouseDown) {
                    mouseDown = false
                    renderer.cursorDown = false
                    onPinchEnd()
                }
            }
            MotionEvent.ACTION_SCROLL -> {
                val wheel = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                if (wheel != 0f) onMouseWheel(wheel)
            }
        }
    }

    private fun onMouseWheel(wheel: Float) {
        // Wheel up (positive) scrolls content down, like a PC browser.
        val amount = wheel * 90f
        val secondUv = uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid,
            cursorX, cursorY)
        when {
            mode == AppMode.BROWSER ||
                (secondUv != null && renderer.secondContent == SecondContent.BROWSER) -> {
                val uv = if (mode == AppMode.BROWSER)
                    uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)
                else secondUv
                uv?.let { (u, v) ->
                    val x = u * BrowserController.VIEWPORT_W
                    val y = v * BrowserController.VIEWPORT_H
                    browser.touchDown(x, y)
                    browser.touchMove(x, y + amount * 2f)
                    browser.touchUp(x, y + amount * 2f)
                }
            }
            mode == AppMode.MENU -> {
                ui.dragScroll(-amount)
                redrawMain()
            }
            mode == AppMode.VIDEO -> {
                player.setVolume(player.volume() + wheel * 0.05f)
                redrawBar()
            }
        }
        feedback(false)
    }

    // ------------------------------------------------------------ hand input
    private fun onHandState(state: HandState) {
        if (state.detected) {
            lastHandAtMs = System.currentTimeMillis()
            handDetected = true
            cursorX = state.cursorX
            cursorY = state.cursorY
            renderer.cursorX = cursorX
            renderer.cursorY = cursorY
            renderer.cursorVisible = true
            renderer.cursorDown = state.pinching
            renderer.handMissing = false
            gazeRegion = null
            renderer.gazeProgress = -1f
        } else {
            handDetected = false
            if (System.currentTimeMillis() - lastMouseAtMs > 4000) {
                renderer.cursorVisible = false
                renderer.handMissing = true
            }
        }
        ui.handDetected = handDetected

        if (state.recenterFired) {
            headTracker.recenter()
            feedback(false)
            setStatus("◎ View recenter হয়েছে")
        }
        if (state.palmHoldFired) {
            feedback(false)
            when (mode) {
                AppMode.MENU -> if (ui.screen != Screen.HOME) {
                    ui.screen = Screen.HOME; redrawMain()
                }
                else -> {
                    barVisible = !barVisible
                    applyMode()
                    if (barVisible) redrawBar()
                }
            }
        }
        state.swipe?.let { swipe ->
            feedback(false)
            when (mode) {
                AppMode.BROWSER ->
                    if (swipe == Swipe.LEFT) browser.goBack() else browser.goForward()
                AppMode.VIDEO ->
                    player.seekBy(if (swipe == Swipe.LEFT) -30_000 else 30_000)
                AppMode.MENU -> if (ui.screen != Screen.HOME) {
                    ui.screen = Screen.HOME; redrawMain()
                }
            }
        }

        if (state.pinchStarted) onPinchStart()
        if (state.pinching && pinchTarget != PinchTarget.NONE) onPinchMove()
        if (state.pinchEnded) onPinchEnd()

        updateHover()
        lastCursorX = cursorX
        lastCursorY = cursorY
    }

    /** Map cursor NDC into a projected quad's UV, or null if outside. */
    private fun uvInQuad(quad: FloatArray, valid: Boolean, x: Float, y: Float): Pair<Float, Float>? {
        if (!valid) return null
        val tlx = quad[0]; val tly = quad[1]
        val exx = quad[2] - tlx; val exy = quad[3] - tly
        val eyx = quad[6] - tlx; val eyy = quad[7] - tly
        val px = x - tlx; val py = y - tly
        val denom = exx * eyy - exy * eyx
        if (abs(denom) < 1e-6f) return null
        val u = (px * eyy - py * eyx) / denom
        val v = (exx * py - exy * px) / denom
        return if (u in -0.02f..1.02f && v in -0.02f..1.02f)
            u.coerceIn(0f, 1f) to v.coerceIn(0f, 1f) else null
    }

    private fun hoverRegion(): Pair<String?, Boolean> {
        // Returns (regionId, isBar)
        if (mode != AppMode.MENU && barVisible) {
            uvInQuad(renderer.barQuadNdc, renderer.barQuadValid, cursorX, cursorY)?.let { (u, v) ->
                return ui.hitBar(u, v) to true
            }
        }
        if (mode == AppMode.MENU) {
            uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                return ui.hitMain(u, v) to false
            }
        }
        return null to false
    }

    private fun updateHover() {
        val (region, isBar) = hoverRegion()
        if (region != ui.hoverId) {
            ui.setHover(region)
            if (mode == AppMode.MENU) redrawMain() else if (barVisible) redrawBar()
        }
        // Second-screen hover (menu buttons / browser page cursor)
        if (pinchTarget == PinchTarget.NONE) {
            uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid, cursorX, cursorY)
                ?.let { (u, v) ->
                    when (renderer.secondContent) {
                        SecondContent.MENU -> {
                            val region = ui.hitMain(u, v)
                            if (region != ui.hoverId) {
                                ui.setHover(region); redrawMain()
                            }
                        }
                        SecondContent.BROWSER -> browser.hover(
                            u * BrowserController.VIEWPORT_W,
                            v * BrowserController.VIEWPORT_H)
                        else -> Unit
                    }
                }
        }
        // Browser hover so pages see the cursor
        if (mode == AppMode.BROWSER && pinchTarget == PinchTarget.NONE) {
            uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                browser.hover(u * BrowserController.VIEWPORT_W, v * BrowserController.VIEWPORT_H)
            }
        }
    }

    private fun updateGaze(now: Long) {
        cursorX = 0f; cursorY = 0f
        renderer.cursorX = 0f; renderer.cursorY = 0f
        renderer.cursorVisible = true
        renderer.cursorDown = false
        val (region, _) = hoverRegion()
        if (region != ui.hoverId) {
            ui.setHover(region)
            if (mode == AppMode.MENU) redrawMain() else if (barVisible) redrawBar()
        }
        if (region == null) {
            gazeRegion = null
            renderer.gazeProgress = -1f
            return
        }
        if (region != gazeRegion) {
            gazeRegion = region
            gazeSinceMs = now
        }
        val progress = (now - gazeSinceMs) / 2000f
        renderer.gazeProgress = progress.coerceIn(0f, 1f)
        if (progress >= 1f) {
            gazeRegion = null
            gazeSinceMs = now + 1000 // cooldown
            feedback()
            dispatch(region)
        }
    }

    private fun onPinchStart() {
        pinchStartX = cursorX; pinchStartY = cursorY
        pinchDragged = false
        pinchRegion = null
        // Bar first
        if (mode != AppMode.MENU && barVisible) {
            uvInQuad(renderer.barQuadNdc, renderer.barQuadValid, cursorX, cursorY)?.let { (u, v) ->
                pinchTarget = PinchTarget.BAR
                pinchRegion = ui.hitBar(u, v)
                if (pinchRegion == "player:seek") player.seekToFraction(u)
                return
            }
        }
        // Panel move/resize handles: top-centre strip = move,
        // bottom-right corner = resize (works for both screens).
        uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid, cursorX, cursorY)
            ?.let { (u, v) ->
                if (v < 0.07f && u in 0.3f..0.7f) {
                    pinchTarget = PinchTarget.PANEL_MOVE; panelDragSecond = true; return
                }
                if (u > 0.93f && v > 0.92f) {
                    pinchTarget = PinchTarget.PANEL_RESIZE; panelDragSecond = true; return
                }
            }
        uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)
            ?.let { (u, v) ->
                if (v < 0.06f && u in 0.35f..0.65f && mode != AppMode.MENU) {
                    pinchTarget = PinchTarget.PANEL_MOVE; panelDragSecond = false; return
                }
                if (u > 0.94f && v > 0.93f) {
                    pinchTarget = PinchTarget.PANEL_RESIZE; panelDragSecond = false; return
                }
            }
        // Second screen content
        uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid, cursorX, cursorY)
            ?.let { (u, v) ->
                when (renderer.secondContent) {
                    SecondContent.BROWSER -> {
                        pinchTarget = PinchTarget.SECOND_BROWSER
                        browser.touchDown(
                            u * BrowserController.VIEWPORT_W,
                            v * BrowserController.VIEWPORT_H)
                        return
                    }
                    SecondContent.VIDEO -> {
                        pinchTarget = PinchTarget.SECOND_VIDEO; return
                    }
                    SecondContent.MENU -> {
                        pinchTarget = PinchTarget.SECOND_UI
                        pinchRegion = ui.hitMain(u, v); return
                    }
                    SecondContent.NONE -> Unit
                }
            }
        when (mode) {
            AppMode.MENU -> {
                uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                    pinchTarget = PinchTarget.MAIN_UI
                    pinchRegion = ui.hitMain(u, v)
                    return
                }
                pinchTarget = PinchTarget.NONE
            }
            AppMode.BROWSER -> {
                uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                    pinchTarget = PinchTarget.BROWSER_CONTENT
                    browser.touchDown(
                        u * BrowserController.VIEWPORT_W, v * BrowserController.VIEWPORT_H)
                    return
                }
                pinchTarget = PinchTarget.NONE
            }
            AppMode.VIDEO -> {
                pinchTarget = if (uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid,
                        cursorX, cursorY) != null) PinchTarget.VIDEO_CONTENT
                else PinchTarget.NONE
            }
        }
    }

    private fun onPinchMove() {
        val dx = cursorX - lastCursorX
        val dy = cursorY - lastCursorY
        if (abs(cursorX - pinchStartX) > 0.03f || abs(cursorY - pinchStartY) > 0.03f) {
            pinchDragged = true
        }
        when (pinchTarget) {
            PinchTarget.BROWSER_CONTENT -> {
                uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                    browser.touchMove(
                        u * BrowserController.VIEWPORT_W, v * BrowserController.VIEWPORT_H)
                }
            }
            PinchTarget.MAIN_UI -> {
                if (pinchDragged) {
                    ui.dragScroll(dy * VrUi.MAIN_H * 0.9f)
                    redrawMain()
                }
            }
            PinchTarget.BAR -> {
                if (pinchRegion == "player:seek") {
                    uvInQuad(renderer.barQuadNdc, renderer.barQuadValid, cursorX, cursorY)
                        ?.let { (u, _) -> player.seekToFraction(u) }
                }
            }
            PinchTarget.VIDEO_CONTENT -> {
                if (pinchDragged) {
                    // Drag left/right = screen size, up/down = screen height
                    settings.screenWidthM =
                        (settings.screenWidthM + dx * 2.2f).coerceIn(1.6f, 6.0f)
                    settings.screenHeightOffsetM =
                        (settings.screenHeightOffsetM + dy * 1.2f).coerceIn(-1.2f, 1.2f)
                }
            }
            PinchTarget.SECOND_BROWSER -> {
                uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid, cursorX, cursorY)
                    ?.let { (u, v) ->
                        browser.touchMove(
                            u * BrowserController.VIEWPORT_W,
                            v * BrowserController.VIEWPORT_H)
                    }
            }
            PinchTarget.SECOND_UI -> {
                if (pinchDragged) {
                    ui.dragScroll(dy * VrUi.MAIN_H * 0.9f)
                    redrawMain()
                }
            }
            PinchTarget.PANEL_MOVE -> {
                // Dragging moves the panel around the user (yaw/pitch).
                if (panelDragSecond) {
                    settings.secondYawDeg =
                        (settings.secondYawDeg + dx * 45f).coerceIn(-45f, 45f)
                    settings.secondPitchDeg =
                        (settings.secondPitchDeg + dy * 35f).coerceIn(-35f, 35f)
                } else {
                    settings.mainYawDeg =
                        (settings.mainYawDeg + dx * 45f).coerceIn(-60f, 60f)
                    settings.mainPitchDeg =
                        (settings.mainPitchDeg + dy * 35f).coerceIn(-35f, 35f)
                }
            }
            PinchTarget.PANEL_RESIZE -> {
                if (panelDragSecond) {
                    settings.secondPanelWidthM =
                        (settings.secondPanelWidthM + dx * 2.4f).coerceIn(1.2f, 5.0f)
                } else {
                    settings.screenWidthM =
                        (settings.screenWidthM + dx * 2.4f).coerceIn(1.6f, 6.0f)
                }
            }
            PinchTarget.SECOND_VIDEO, PinchTarget.NONE -> Unit
        }
    }

    private fun onPinchEnd() {
        when (pinchTarget) {
            PinchTarget.BROWSER_CONTENT -> {
                uvInQuad(renderer.mainQuadNdc, renderer.mainQuadValid, cursorX, cursorY)?.let { (u, v) ->
                    browser.touchUp(
                        u * BrowserController.VIEWPORT_W, v * BrowserController.VIEWPORT_H)
                }
                feedback()
            }
            PinchTarget.MAIN_UI, PinchTarget.BAR -> {
                if (!pinchDragged) {
                    // Re-hit at release point; fall back to press region
                    val (region, _) = hoverRegion()
                    val target = region ?: pinchRegion
                    if (target != null && target != "player:seek") {
                        feedback()
                        dispatch(target)
                    }
                }
            }
            PinchTarget.VIDEO_CONTENT, PinchTarget.SECOND_VIDEO -> {
                if (!pinchDragged) {
                    player.togglePlayPause()
                    feedback()
                    redrawBar()
                }
            }
            PinchTarget.SECOND_BROWSER -> {
                uvInQuad(renderer.secondQuadNdc, renderer.secondQuadValid, cursorX, cursorY)
                    ?.let { (u, v) ->
                        browser.touchUp(
                            u * BrowserController.VIEWPORT_W,
                            v * BrowserController.VIEWPORT_H)
                    }
                feedback()
            }
            PinchTarget.SECOND_UI -> {
                if (!pinchDragged && pinchRegion != null) {
                    feedback()
                    dispatch(pinchRegion!!)
                }
            }
            PinchTarget.PANEL_MOVE, PinchTarget.PANEL_RESIZE -> {
                feedback(false)
                setStatus("Screen অবস্থান/আকার সেট হয়েছে ✓")
            }
            PinchTarget.NONE -> Unit
        }
        pinchTarget = PinchTarget.NONE
        pinchRegion = null
    }

    // ------------------------------------------------------------ actions
    private fun openKeyboard(target: KeyboardTarget, initial: String) {
        returnMode = mode
        ui.keyboardReturnScreen = ui.screen
        ui.keyboardTarget = target
        ui.keyboardText = initial
        mode = AppMode.MENU
        ui.screen = Screen.KEYBOARD
        applyMode()
        redrawMain()
    }

    private fun closeKeyboard(apply: Boolean) {
        val text = ui.keyboardText
        val target = ui.keyboardTarget
        mode = returnMode
        ui.screen = ui.keyboardReturnScreen
        if (apply) {
            when (target) {
                KeyboardTarget.ADDRESS -> {
                    mode = AppMode.BROWSER
                    browser.ensureTab()
                    browser.load(text)
                }
                KeyboardTarget.VIDEO_SEARCH -> {
                    ui.videoSearch = text
                    ui.resetScrolls()
                    ui.screen = Screen.VIDEOS
                }
                KeyboardTarget.EXTENSION_URL -> {
                    ui.screen = Screen.EXTENSIONS
                    if (text.isNotBlank()) installExtension(text)
                }
                KeyboardTarget.BROWSER_TEXT -> {
                    mode = AppMode.BROWSER
                    browser.enter()
                }
            }
        }
        applyMode()
        redrawMain()
        if (mode != AppMode.MENU && barVisible) redrawBar()
    }

    private fun installExtension(url: String) {
        setStatus("Extension install হচ্ছে…")
        browser.installExtension(url) { ok, msg ->
            runOnUiThread {
                setStatus(msg)
                refreshExtensions()
                if (ui.screen == Screen.EXTENSIONS) redrawMain()
            }
        }
    }

    private fun refreshExtensions() {
        browser.listExtensions { list ->
            runOnUiThread {
                ui.extensions = list
                if (ui.screen == Screen.EXTENSIONS) redrawMain()
            }
        }
    }

    private fun playVideo(item: VideoItem) {
        val list = ui.filteredVideos()
        val index = list.indexOfFirst { it.id == item.id }.coerceAtLeast(0)
        player.playList(list, index)
        mode = AppMode.VIDEO
        barVisible = true
        applyMode()
        syncPlayerUi()
        redrawBar()
        setStatus("")
    }

    private fun dispatch(id: String) {
        when {
            id == "nav:home" -> {
                mode = AppMode.MENU
                ui.screen = Screen.HOME
                applyMode(); redrawMain()
            }
            id == "nav:videos" -> {
                mode = AppMode.MENU; ui.screen = Screen.VIDEOS
                applyMode(); loadVideos(); redrawMain()
            }
            id == "nav:youtube" -> {
                mode = AppMode.BROWSER; barVisible = true
                browser.ensureTab()
                browser.openYouTube()
                applyMode(); syncBrowserUi(); redrawBar()
            }
            id == "nav:browser" -> {
                mode = AppMode.BROWSER; barVisible = true
                browser.ensureTab()
                applyMode(); syncBrowserUi(); redrawBar()
            }
            id == "nav:scenes" -> {
                mode = AppMode.MENU; ui.screen = Screen.SCENES
                applyMode(); redrawMain()
            }
            id == "nav:settings" -> {
                mode = AppMode.MENU; ui.screen = Screen.SETTINGS
                applyMode(); redrawMain()
            }
            id == "nav:calibration" -> {
                mode = AppMode.MENU; ui.screen = Screen.CALIBRATION
                applyMode(); redrawMain()
            }
            id == "nav:recenter" -> {
                headTracker.recenter(); setStatus("◎ View recenter হয়েছে")
            }
            id == "nav:back-to-video" -> {
                mode = AppMode.VIDEO; applyMode(); redrawBar()
            }
            id == "nav:back-to-browser" -> {
                mode = AppMode.BROWSER; applyMode(); syncBrowserUi(); redrawBar()
            }
            id == "bar:hide" -> { barVisible = false; applyMode() }
            id == "scene:next" || id == "scene:prev" -> {
                val delta = if (id == "scene:next") 1 else -1
                val next = (settings.sceneIndex + delta + Scenes.ALL.size) % Scenes.ALL.size
                loadScene(next)
                setStatus("🏝 Scene: ${Scenes.ALL[next].nameBn}")
                if (mode == AppMode.MENU) redrawMain()
            }
            id == "screen:+" || id == "screen:-" -> {
                val delta = if (id == "screen:+") 0.3f else -0.3f
                settings.screenWidthM =
                    (settings.screenWidthM + delta).coerceIn(1.6f, 6.0f)
                setStatus("🖥 Screen আকার: ${"%.1f".format(settings.screenWidthM)} m")
                if (mode == AppMode.MENU) redrawMain()
            }
            id == "dual:toggle" -> {
                settings.dualScreen = !settings.dualScreen
                if (settings.dualScreen) browser.ensureTab()
                applyMode()
                setStatus(
                    if (settings.dualScreen)
                        "🖥🖥 Dual screen চালু — পাশের screen-এ তাকান"
                    else "🖥 Dual screen বন্ধ")
                if (mode == AppMode.MENU) redrawMain()
                if (mode != AppMode.MENU && barVisible) redrawBar()
            }
            id == "panels:reset" -> {
                settings.mainYawDeg = 0f; settings.mainPitchDeg = 0f
                settings.secondYawDeg = 0f; settings.secondPitchDeg = 0f
                settings.screenWidthM = 3.4f; settings.secondPanelWidthM = 2.4f
                setStatus("↺ Screen অবস্থান reset হয়েছে")
                redrawMain()
            }

            id == "videos:search" -> openKeyboard(KeyboardTarget.VIDEO_SEARCH, ui.videoSearch)
            id == "videos:sort" -> {
                sort = VideoSort.values()[(sort.ordinal + 1) % VideoSort.values().size]
                ui.sortLabel = when (sort) {
                    VideoSort.NAME -> "নাম"
                    VideoSort.DATE_NEW -> "নতুন আগে"
                    VideoSort.DATE_OLD -> "পুরনো আগে"
                    VideoSort.DURATION -> "দৈর্ঘ্য"
                    VideoSort.SIZE -> "আকার"
                }
                ui.videos = VideoRepository.sort(ui.videos, sort)
                redrawMain()
            }
            id == "folder:all" -> { ui.currentFolder = null; ui.resetScrolls(); redrawMain() }
            id.startsWith("folder:") -> {
                ui.currentFolder = id.removePrefix("folder:")
                ui.resetScrolls(); redrawMain()
            }
            id.startsWith("video:") -> {
                val vid = id.removePrefix("video:").toLongOrNull()
                ui.videos.firstOrNull { it.id == vid }?.let { playVideo(it) }
            }
            id.startsWith("delete:") && id != "delete:confirm" && id != "delete:cancel" -> {
                val vid = id.removePrefix("delete:").toLongOrNull()
                ui.pendingDelete = ui.videos.firstOrNull { it.id == vid }
                ui.screen = Screen.CONFIRM_DELETE
                redrawMain()
            }
            id == "delete:cancel" -> { ui.screen = Screen.VIDEOS; redrawMain() }
            id == "delete:confirm" -> confirmDelete()

            id.startsWith("scene:") -> {
                val index = id.removePrefix("scene:").toIntOrNull() ?: return
                loadScene(index)
                redrawMain()
                setStatus("Scene: ${Scenes.ALL[index].nameBn}")
            }

            id.startsWith("set:") -> adjustSetting(id)
            id.startsWith("cal:") -> calibrate(id)

            id == "player:playpause" -> { player.togglePlayPause(); redrawBar() }
            id == "player:back10" -> player.seekBy(-10_000)
            id == "player:fwd10" -> player.seekBy(10_000)
            id == "player:prev" -> player.previous()
            id == "player:next" -> player.next()
            id == "player:vol-" -> { player.setVolume(player.volume() - 0.1f); redrawBar() }
            id == "player:vol+" -> { player.setVolume(player.volume() + 0.1f); redrawBar() }
            id == "player:mode" -> {
                videoModeIndex = (videoModeIndex + 1) % videoModes.size
                applyMode(); syncPlayerUi(); redrawBar()
                setStatus("Mode: ${videoModes[videoModeIndex].first}")
            }
            id == "player:speed" -> {
                val speeds = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
                val next = speeds.firstOrNull { it > player.speed() + 0.01f } ?: speeds.first()
                player.setSpeed(next); redrawBar()
            }
            id == "player:subs" -> {
                ui.subtitleTracks = player.subtitleTracks().map { it.label }
                returnMode = AppMode.VIDEO
                mode = AppMode.MENU
                ui.screen = Screen.SUBTITLES
                applyMode(); redrawMain()
            }
            id == "sub:off" -> {
                player.selectSubtitle(null)
                mode = AppMode.VIDEO; applyMode(); redrawBar()
            }
            id.startsWith("sub:") -> {
                val i = id.removePrefix("sub:").toIntOrNull() ?: return
                player.subtitleTracks().getOrNull(i)?.let { player.selectSubtitle(it) }
                mode = AppMode.VIDEO; applyMode(); redrawBar()
            }

            id == "browser:back" -> browser.goBack()
            id == "browser:forward" -> browser.goForward()
            id == "browser:reload" ->
                if (ui.browserLoading) browser.stopLoading() else browser.reload()
            id == "browser:address" ->
                openKeyboard(KeyboardTarget.ADDRESS, ui.browserUrl)
            id == "browser:youtube" -> browser.openYouTube()
            id == "browser:tabs" -> {
                returnMode = AppMode.BROWSER
                mode = AppMode.MENU; ui.screen = Screen.LISTS
                ui.resetScrolls(); syncBrowserUi(); applyMode(); redrawMain()
            }
            id == "browser:bookmark" -> { browser.toggleBookmark(); syncBrowserUi(); redrawBar() }
            id == "browser:extensions" -> {
                returnMode = AppMode.BROWSER
                mode = AppMode.MENU; ui.screen = Screen.EXTENSIONS
                ui.resetScrolls(); applyMode(); refreshExtensions(); redrawMain()
            }
            id == "browser:keyboard" -> openKeyboard(KeyboardTarget.BROWSER_TEXT, "")

            id == "tab:new" -> {
                browser.newTab()
                mode = AppMode.BROWSER; applyMode(); syncBrowserUi(); redrawBar()
            }
            id.startsWith("tab:close:") -> {
                id.removePrefix("tab:close:").toIntOrNull()?.let { browser.closeTab(it) }
                syncBrowserUi(); redrawMain()
            }
            id.startsWith("tab:") -> {
                id.removePrefix("tab:").toIntOrNull()?.let { browser.switchTo(it) }
                mode = AppMode.BROWSER; applyMode(); syncBrowserUi(); redrawBar()
            }
            id.startsWith("open:") -> {
                browser.load(id.removePrefix("open:"))
                mode = AppMode.BROWSER; applyMode(); redrawBar()
            }
            id == "history:clear" -> { browser.clearHistory(); syncBrowserUi(); redrawMain() }

            id == "ext:install-url" -> openKeyboard(KeyboardTarget.EXTENSION_URL, "")
            id.startsWith("ext:suggest:") -> {
                val slug = id.removePrefix("ext:suggest:")
                installExtension(
                    "https://addons.mozilla.org/firefox/downloads/latest/$slug/latest.xpi")
            }
            id.startsWith("ext:toggle:") -> {
                val extId = id.removePrefix("ext:toggle:")
                val ext = ui.extensions.firstOrNull { it.id == extId }
                browser.setExtensionEnabled(extId, !(ext?.enabled ?: false)) {
                    runOnUiThread { refreshExtensions() }
                }
            }
            id.startsWith("ext:remove:") -> {
                browser.uninstallExtension(id.removePrefix("ext:remove:")) {
                    runOnUiThread { refreshExtensions() }
                }
            }

            id.startsWith("key:") -> onKey(id.removePrefix("key:"))
        }
    }

    private fun confirmDelete() {
        val item = ui.pendingDelete ?: return
        io.execute {
            val deleted = repository.delete(item)
            runOnUiThread {
                if (deleted) {
                    setStatus("মুছে ফেলা হয়েছে: ${item.name}")
                    ui.screen = Screen.VIDEOS
                    loadVideos(); redrawMain()
                } else if (Build.VERSION.SDK_INT >= 30 && item.id > 0) {
                    // Needs system confirmation (no all-files access)
                    try {
                        val pending = MediaStore.createDeleteRequest(
                            contentResolver, listOf(item.uri))
                        startIntentSenderForResult(
                            pending.intentSender, REQ_DELETE, null, 0, 0, 0)
                    } catch (e: Exception) {
                        setStatus("Delete হয়নি — 2D setup থেকে সব ফাইলের access দিন")
                        ui.screen = Screen.VIDEOS; redrawMain()
                    }
                } else {
                    setStatus("Delete হয়নি — permission নেই")
                    ui.screen = Screen.VIDEOS; redrawMain()
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_DELETE) {
            ui.screen = Screen.VIDEOS
            loadVideos(); redrawMain()
            if (resultCode == Activity.RESULT_OK) setStatus("মুছে ফেলা হয়েছে")
        }
    }

    private fun adjustSetting(id: String) {
        val parts = id.split(":")
        if (parts.size < 3) return
        val key = parts[1]; val dir = parts[2]
        val up = dir == "+"
        when (key) {
            "dist" -> settings.distortionK1 =
                (settings.distortionK1 + if (up) 0.03f else -0.03f).coerceIn(-0.3f, 0.7f)
            "ipd" -> settings.eyeHalfDistance =
                (settings.eyeHalfDistance + if (up) 0.001f else -0.001f).coerceIn(0.024f, 0.040f)
            "screenw" -> settings.screenWidthM =
                (settings.screenWidthM + if (up) 0.2f else -0.2f).coerceIn(1.6f, 6.0f)
            "screend" -> settings.screenDistanceM =
                (settings.screenDistanceM + if (up) 0.2f else -0.2f).coerceIn(2.0f, 6.0f)
            "curve" -> settings.screenCurve =
                (settings.screenCurve + if (up) 0.1f else -0.1f).coerceIn(0f, 1f)
            "bright" -> settings.brightness =
                (settings.brightness + if (up) 0.1f else -0.1f).coerceIn(0.3f, 1.3f)
            "dim" -> settings.sceneDim =
                (settings.sceneDim + if (up) 0.1f else -0.1f).coerceIn(0f, 1f)
            "sens" -> settings.handSensitivity =
                (settings.handSensitivity + if (up) 0.1f else -0.1f).coerceIn(0.5f, 2.5f)
            "fps" -> settings.cameraFps =
                (settings.cameraFps + if (up) 4 else -4).coerceIn(10, 30)
            "secondw" -> settings.secondPanelWidthM =
                (settings.secondPanelWidthM + if (up) 0.2f else -0.2f).coerceIn(1.2f, 5.0f)
            "mousesens" -> settings.mouseSensitivity =
                (settings.mouseSensitivity + if (up) 0.15f else -0.15f).coerceIn(0.3f, 3.0f)
            "hand" -> settings.handMode = (settings.handMode + 1) % 3
            "gaze" -> settings.gazeFallback = !settings.gazeFallback
            "dual" -> {
                settings.dualScreen = !settings.dualScreen
                if (settings.dualScreen) browser.ensureTab()
                applyMode()
            }
            "secondside" -> settings.secondPanelSide = -settings.secondPanelSide
            "headflip" -> settings.headFlip = !settings.headFlip
        }
        redrawMain()
    }

    private fun calibrate(id: String) {
        val x = handTracker.lastRawTipX
        val y = handTracker.lastRawTipY
        when (id) {
            "cal:minx" -> settings.calibMinX = (x - 0.04f).coerceIn(0f, 0.6f)
            "cal:maxx" -> settings.calibMaxX = (x + 0.04f).coerceIn(0.4f, 1f)
            "cal:miny" -> settings.calibMinY = (y - 0.04f).coerceIn(0f, 0.6f)
            "cal:maxy" -> settings.calibMaxY = (y + 0.04f).coerceIn(0.4f, 1f)
            "cal:reset" -> {
                settings.calibMinX = 0.15f; settings.calibMaxX = 0.85f
                settings.calibMinY = 0.10f; settings.calibMaxY = 0.80f
            }
        }
        setStatus("Calibration সেট হয়েছে ✓")
        redrawMain()
    }

    // ------------------------------------------------------------ keyboard/voice
    private fun onKey(key: String) {
        when (key) {
            "lang" -> { ui.keyboardBangla = !ui.keyboardBangla; redrawMain() }
            "space" -> typeText(" ")
            "backspace" -> {
                if (ui.keyboardTarget == KeyboardTarget.BROWSER_TEXT) browser.backspace()
                ui.keyboardText = ui.keyboardText.dropLast(1)
                redrawMain()
            }
            "voice" -> startVoiceInput()
            "done" -> closeKeyboard(apply = true)
            else -> typeText(key)
        }
    }

    private fun typeText(text: String) {
        ui.keyboardText += text
        if (ui.keyboardTarget == KeyboardTarget.BROWSER_TEXT) {
            browser.commitText(text)
        }
        redrawMain()
    }

    private fun startVoiceInput() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            setStatus("এই ফোনে voice recognition নেই")
            return
        }
        val recognizer = SpeechRecognizer.createSpeechRecognizer(this)
        ui.voiceListening = true
        redrawMain()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle?) {
                ui.voiceListening = false
                val text = results
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                if (!text.isNullOrBlank()) {
                    val addition = if (ui.keyboardText.isEmpty() ||
                        ui.keyboardText.endsWith(" ")) text else " $text"
                    typeText(addition)
                } else redrawMain()
                recognizer.destroy()
            }

            override fun onError(error: Int) {
                ui.voiceListening = false
                setStatus("Voice শোনা যায়নি (error $error)")
                redrawMain()
                recognizer.destroy()
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE,
                if (ui.keyboardBangla) "bn-BD" else "en-US")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        try {
            recognizer.startListening(intent)
        } catch (e: Exception) {
            ui.voiceListening = false
            setStatus("Voice শুরু হয়নি: ${e.message}")
            redrawMain()
        }
    }

    companion object { private const val REQ_DELETE = 2001 }
}
