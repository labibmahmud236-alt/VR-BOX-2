package com.labib.vrbox.gl

import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import com.labib.vrbox.head.HeadTracker
import com.labib.vrbox.settings.SettingsStore
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

enum class ContentMode { MENU, VIDEO, BROWSER, VIDEO_180, VIDEO_360 }

/** What the optional second floating screen shows (dual-screen mode). */
enum class SecondContent { NONE, VIDEO, BROWSER, MENU }

/**
 * Stereo VR renderer.
 *
 * Pipeline: render the world (360 scene + floating screen + control bar)
 * twice into a side-by-side FBO (one half per eye, offset by half-IPD),
 * then a distortion pass warps each half with the Cardboard polynomial
 * and draws the hand cursor / gaze ring / hand-missing dot in view space.
 *
 * The floating screen texture is either a Canvas bitmap (menus), an
 * external OES texture fed by ExoPlayer, or one fed by GeckoView.
 */
class VrRenderer(
    private val settings: SettingsStore,
    private val headTracker: HeadTracker
) : GLSurfaceView.Renderer {

    // ---- state written from the UI thread ----
    @Volatile var contentMode: ContentMode = ContentMode.MENU
    @Volatile var sbs3d: Boolean = false
    @Volatile var videoAspect: Float = 16f / 9f
    @Volatile var barVisible: Boolean = false
    @Volatile var cursorX: Float = 0f
    @Volatile var cursorY: Float = 0f
    @Volatile var cursorVisible: Boolean = false
    @Volatile var cursorDown: Boolean = false
    @Volatile var handMissing: Boolean = true
    @Volatile var gazeProgress: Float = -1f
    @Volatile var renderScale: Float = 1.0f
    @Volatile var secondContent: SecondContent = SecondContent.NONE

    /** Projected main-screen corners in eye-local NDC: TL,TR,BR,BL as x,y pairs. */
    val mainQuadNdc = FloatArray(8)
    /** Projected control-bar corners in eye-local NDC. */
    val barQuadNdc = FloatArray(8)
    /** Projected second-screen corners in eye-local NDC. */
    val secondQuadNdc = FloatArray(8)
    @Volatile var mainQuadValid: Boolean = false
    @Volatile var barQuadValid: Boolean = false
    @Volatile var secondQuadValid: Boolean = false
    @Volatile var fps: Int = 0

    var onVideoSurfaceReady: ((SurfaceTexture) -> Unit)? = null
    var onBrowserSurfaceReady: ((SurfaceTexture) -> Unit)? = null

    // Bitmaps pending upload (set from UI thread, consumed on GL thread)
    @Volatile private var pendingScene: Bitmap? = null
    @Volatile private var pendingUi: Bitmap? = null
    @Volatile private var pendingBar: Bitmap? = null
    fun setSceneBitmap(b: Bitmap) { pendingScene = b }
    fun setUiBitmap(b: Bitmap) { pendingUi = b }
    fun setBarBitmap(b: Bitmap) { pendingBar = b }

    // ---- GL-thread state ----
    private var prog2d = 0
    private var progOes = 0
    private var progDistort = 0
    private var sceneTex = 0
    private var uiTex = 0
    private var barTex = 0
    private var videoTex = 0
    private var browserTex = 0
    private var videoSurfaceTexture: SurfaceTexture? = null
    private var browserSurfaceTexture: SurfaceTexture? = null
    @Volatile private var videoFrameReady = false
    @Volatile private var browserFrameReady = false

    private var fbo = 0
    private var fboTex = 0
    private var fboDepth = 0
    private var surfaceW = 0
    private var surfaceH = 0
    private var fboW = 0
    private var fboH = 0

    private val sphereMesh by lazy { Mesh.sphere(30f) }
    private val sphere180Mesh by lazy {
        Mesh.sphere(29f, -PI.toFloat() / 2f, PI.toFloat() / 2f, 0f, 1f)
    }
    private val sphere360VideoMesh by lazy { Mesh.sphere(29f) }
    private val fsQuad by lazy { Mesh.fullscreenQuad() }
    private var screenMesh: Mesh? = null
    private var screenMeshKey: String = ""
    private var barMesh: Mesh? = null
    private var barMeshKey: String = ""
    private var secondMesh: Mesh? = null
    private var secondMeshKey: String = ""

    private var frameCount = 0
    private var fpsWindowStart = System.nanoTime()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        prog2d = Gl.program(Shaders.VERT, Shaders.FRAG_2D)
        progOes = Gl.program(Shaders.VERT, Shaders.FRAG_OES)
        progDistort = Gl.program(Shaders.VERT_FS, Shaders.FRAG_DISTORT)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glDisable(GLES20.GL_CULL_FACE)

        videoTex = Gl.createExternalTexture()
        videoSurfaceTexture = SurfaceTexture(videoTex).apply {
            setOnFrameAvailableListener { videoFrameReady = true }
        }
        onVideoSurfaceReady?.invoke(videoSurfaceTexture!!)

        browserTex = Gl.createExternalTexture()
        browserSurfaceTexture = SurfaceTexture(browserTex).apply {
            setDefaultBufferSize(BROWSER_W, BROWSER_H)
            setOnFrameAvailableListener { browserFrameReady = true }
        }
        onBrowserSurfaceReady?.invoke(browserSurfaceTexture!!)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        surfaceW = width; surfaceH = height
        createFbo()
    }

    private fun createFbo() {
        if (surfaceW == 0) return
        val scale = renderScale.coerceIn(0.5f, 1.0f)
        val w = (surfaceW * scale).toInt().coerceAtMost(2560)
        val h = (surfaceH * scale).toInt().coerceAtMost(1440)
        if (w == fboW && h == fboH && fbo != 0) return
        if (fbo != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(fbo), 0)
            GLES20.glDeleteTextures(1, intArrayOf(fboTex), 0)
            GLES20.glDeleteRenderbuffers(1, intArrayOf(fboDepth), 0)
        }
        fboW = w; fboH = h
        val tex = IntArray(1); GLES20.glGenTextures(1, tex, 0); fboTex = tex[0]
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, fboW, fboH, 0,
            GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)

        val depth = IntArray(1); GLES20.glGenRenderbuffers(1, depth, 0); fboDepth = depth[0]
        GLES20.glBindRenderbuffer(GLES20.GL_RENDERBUFFER, fboDepth)
        GLES20.glRenderbufferStorage(GLES20.GL_RENDERBUFFER, GLES20.GL_DEPTH_COMPONENT16, fboW, fboH)

        val fb = IntArray(1); GLES20.glGenFramebuffers(1, fb, 0); fbo = fb[0]
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
            GLES20.GL_TEXTURE_2D, fboTex, 0)
        GLES20.glFramebufferRenderbuffer(GLES20.GL_FRAMEBUFFER, GLES20.GL_DEPTH_ATTACHMENT,
            GLES20.GL_RENDERBUFFER, fboDepth)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
    }

    override fun onDrawFrame(gl: GL10?) {
        createFbo() // picks up renderScale changes (thermal throttling)
        uploadPending()
        if (videoFrameReady) { videoFrameReady = false; videoSurfaceTexture?.updateTexImage() }
        if (browserFrameReady) { browserFrameReady = false; browserSurfaceTexture?.updateTexImage() }

        val headView = FloatArray(16)
        headTracker.viewMatrix(headView)
        val eyeAspect = if (surfaceH > 0) (surfaceW / 2f) / surfaceH else 1f
        val proj = FloatArray(16)
        Matrix.perspectiveM(proj, 0, FOV_Y, eyeAspect, 0.1f, 60f)

        // ---- pass 1: world into side-by-side FBO ----
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fbo)
        GLES20.glViewport(0, 0, fboW, fboH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        for (eye in 0..1) {
            GLES20.glViewport(eye * fboW / 2, 0, fboW / 2, fboH)
            val eyeX = if (eye == 0) -settings.eyeHalfDistance else settings.eyeHalfDistance
            val trans = FloatArray(16); Matrix.setIdentityM(trans, 0)
            Matrix.translateM(trans, 0, -eyeX, 0f, 0f)
            val view = FloatArray(16)
            Matrix.multiplyMM(view, 0, trans, 0, headView, 0)
            drawWorld(view, proj, eye)
        }
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)

        // ---- pass 2: distortion + cursor to screen ----
        GLES20.glViewport(0, 0, surfaceW, surfaceH)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glUseProgram(progDistort)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, fboTex)
        GLES20.glUniform1i(GLES20.glGetUniformLocation(progDistort, "uTex"), 0)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uK1"), settings.distortionK1)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uK2"), settings.distortionK2)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uBrightness"), settings.brightness)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uAspect"), eyeAspect)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(progDistort, "uCursor"),
            if (cursorVisible) cursorX else 10f, cursorY)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uCursorDown"),
            if (cursorDown) 1f else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uHandMissing"),
            if (handMissing) 1f else 0f)
        GLES20.glUniform1f(GLES20.glGetUniformLocation(progDistort, "uGaze"), gazeProgress)
        for (eye in 0..1) {
            GLES20.glViewport(eye * surfaceW / 2, 0, surfaceW / 2, surfaceH)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(progDistort, "uEyeRect"),
                eye * 0.5f, 0f, 0.5f, 1f)
            fsQuad.draw(progDistort)
        }

        updateProjectedQuads(headView, proj)
        countFps()
    }

    private fun uploadPending() {
        pendingScene?.let { bmp ->
            pendingScene = null
            sceneTex = Gl.uploadBitmap(bmp, sceneTex)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, sceneTex)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_REPEAT)
        }
        pendingUi?.let { bmp -> pendingUi = null; uiTex = Gl.uploadBitmap(bmp, uiTex) }
        pendingBar?.let { bmp -> pendingBar = null; barTex = Gl.uploadBitmap(bmp, barTex) }
    }

    private fun screenHeight(): Float {
        val w = settings.screenWidthM
        return when (contentMode) {
            ContentMode.VIDEO -> (w / videoAspect.coerceIn(0.4f, 3.5f)).coerceAtMost(w * 0.85f)
            else -> w * 9f / 16f
        }
    }

    private fun drawWorld(view: FloatArray, proj: FloatArray, eye: Int) {
        val identity = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

        // 360 environment (not needed when a 360 video covers everything)
        if (sceneTex != 0 && contentMode != ContentMode.VIDEO_360) {
            drawTextured(sphereMesh, identity, view, proj, prog2d, sceneTex,
                floatArrayOf(0f, 0f, 1f, 1f), 1f - settings.sceneDim, null)
        }

        when (contentMode) {
            ContentMode.MENU -> if (uiTex != 0) drawScreen(view, proj, prog2d, uiTex,
                floatArrayOf(0f, 0f, 1f, 1f), null)
            ContentMode.BROWSER -> drawScreen(view, proj, progOes, browserTex,
                oesRect(eye, false), browserSurfaceTexture)
            ContentMode.VIDEO -> drawScreen(view, proj, progOes, videoTex,
                oesRect(eye, sbs3d), videoSurfaceTexture)
            ContentMode.VIDEO_180 -> drawTextured(sphere180Mesh, identity, view, proj,
                progOes, videoTex, oesRect(eye, sbs3d), 1f, videoSurfaceTexture)
            ContentMode.VIDEO_360 -> drawTextured(sphere360VideoMesh, identity, view, proj,
                progOes, videoTex, oesRect(eye, sbs3d), 1f, videoSurfaceTexture)
        }

        // Second floating screen (dual-screen mode), angled to the side
        if (secondContent != SecondContent.NONE &&
            contentMode != ContentMode.VIDEO_180 &&
            contentMode != ContentMode.VIDEO_360) {
            drawSecondScreen(view, proj, eye)
        }

        if (barVisible && barTex != 0) {
            val (model, mesh) = barModelAndMesh()
            drawTextured(mesh, model, view, proj, prog2d, barTex,
                floatArrayOf(0f, 0f, 1f, 1f), 1f, null)
        }
    }

    /**
     * UV rect for external textures. Our quad UVs are top-left origin;
     * SurfaceTexture producers are bottom-left origin, hence the Y flip
     * (offset 1, scale -1) before the ST matrix is applied in the shader.
     */
    private fun oesRect(eye: Int, sbs: Boolean): FloatArray =
        if (sbs) floatArrayOf(eye * 0.5f, 1f, 0.5f, -1f)
        else floatArrayOf(0f, 1f, 1f, -1f)

    /** Panel placement: yaw/pitch around the user, then out to its distance. */
    private fun panelModel(yawDeg: Float, pitchDeg: Float, heightM: Float,
                           distanceM: Float): FloatArray {
        val m = FloatArray(16); Matrix.setIdentityM(m, 0)
        Matrix.rotateM(m, 0, yawDeg, 0f, 1f, 0f)
        Matrix.rotateM(m, 0, pitchDeg, 1f, 0f, 0f)
        Matrix.translateM(m, 0, 0f, heightM, -distanceM)
        return m
    }

    private fun screenModel(): FloatArray = panelModel(
        settings.mainYawDeg, settings.mainPitchDeg,
        settings.screenHeightOffsetM, settings.screenDistanceM
    )

    private fun secondHeight(): Float {
        val w = settings.secondPanelWidthM
        return if (secondContent == SecondContent.VIDEO)
            (w / videoAspect.coerceIn(0.4f, 3.5f)).coerceAtMost(w * 0.85f)
        else w * 9f / 16f
    }

    private fun secondModel(): FloatArray = panelModel(
        settings.secondPanelSide * SECOND_YAW_DEG + settings.secondYawDeg,
        settings.secondPitchDeg,
        settings.screenHeightOffsetM, settings.screenDistanceM
    )

    private fun drawSecondScreen(view: FloatArray, proj: FloatArray, eye: Int) {
        val w = settings.secondPanelWidthM
        val h = secondHeight()
        val key = "$w|$h|${settings.screenCurve}"
        if (key != secondMeshKey) {
            secondMeshKey = key
            secondMesh = Mesh.screen(w, h, settings.screenCurve)
        }
        val model = secondModel()
        when (secondContent) {
            SecondContent.VIDEO -> drawTextured(secondMesh!!, model, view, proj,
                progOes, videoTex, oesRect(eye, sbs3d), 1f, videoSurfaceTexture)
            SecondContent.BROWSER -> drawTextured(secondMesh!!, model, view, proj,
                progOes, browserTex, oesRect(eye, false), 1f, browserSurfaceTexture)
            SecondContent.MENU -> if (uiTex != 0) drawTextured(secondMesh!!, model,
                view, proj, prog2d, uiTex, floatArrayOf(0f, 0f, 1f, 1f), 1f, null)
            SecondContent.NONE -> Unit
        }
    }

    private fun drawScreen(view: FloatArray, proj: FloatArray, prog: Int, tex: Int,
                           uvRect: FloatArray, st: SurfaceTexture?) {
        val w = settings.screenWidthM
        val h = screenHeight()
        val key = "$w|$h|${settings.screenCurve}"
        if (key != screenMeshKey) {
            screenMeshKey = key
            screenMesh = Mesh.screen(w, h, settings.screenCurve)
        }
        drawTextured(screenMesh!!, screenModel(), view, proj, prog, tex, uvRect, 1f, st)
    }

    private fun barModelAndMesh(): Pair<FloatArray, Mesh> {
        val w = settings.screenWidthM * 0.96f
        val h = w * BAR_H.toFloat() / BAR_W.toFloat()
        val key = "$w|$h"
        if (key != barMeshKey) { barMeshKey = key; barMesh = Mesh.quad(w, h) }
        val y = settings.screenHeightOffsetM - screenHeight() / 2f - h / 2f - 0.14f
        val m = panelModel(settings.mainYawDeg, settings.mainPitchDeg, y,
            settings.screenDistanceM - 0.15f)
        Matrix.rotateM(m, 0, -14f, 1f, 0f, 0f)
        return m to barMesh!!
    }

    private fun drawTextured(mesh: Mesh, model: FloatArray, view: FloatArray, proj: FloatArray,
                             prog: Int, tex: Int, uvRect: FloatArray, dim: Float,
                             st: SurfaceTexture?) {
        GLES20.glUseProgram(prog)
        val mv = FloatArray(16); Matrix.multiplyMM(mv, 0, view, 0, model, 0)
        val mvp = FloatArray(16); Matrix.multiplyMM(mvp, 0, proj, 0, mv, 0)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMvp"), 1, false, mvp, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        if (prog == progOes) {
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
            val stMatrix = FloatArray(16)
            st?.getTransformMatrix(stMatrix) ?: Matrix.setIdentityM(stMatrix, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uStMatrix"), 1, false, stMatrix, 0)
        } else {
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
        }
        GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
        GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uUvRect"),
            uvRect[0], uvRect[1], uvRect[2], uvRect[3])
        GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uDim"), dim)
        mesh.draw(prog)
    }

    /** Project screen/bar corners to NDC (centre eye) for cursor hit-testing. */
    private fun updateProjectedQuads(headView: FloatArray, proj: FloatArray) {
        val vp = FloatArray(16); Matrix.multiplyMM(vp, 0, proj, 0, headView, 0)

        val w = settings.screenWidthM; val h = screenHeight()
        val halfAngle = settings.screenCurve * 0.55f
        val edgeX: Float; val edgeZ: Float
        if (halfAngle < 0.001f) { edgeX = w / 2f; edgeZ = 0f } else {
            val radius = (w / 2f) / sin(halfAngle)
            edgeX = (radius * sin(halfAngle)).toFloat()
            edgeZ = 0f // edges sit on the z=0 plane of the screen model by construction
        }
        val model = screenModel()
        val corners = arrayOf(
            floatArrayOf(-edgeX, h / 2f, edgeZ), floatArrayOf(edgeX, h / 2f, edgeZ),
            floatArrayOf(edgeX, -h / 2f, edgeZ), floatArrayOf(-edgeX, -h / 2f, edgeZ)
        )
        mainQuadValid = projectCorners(vp, model, corners, mainQuadNdc)

        if (barVisible) {
            val (barModel, _) = barModelAndMesh()
            val bw = settings.screenWidthM * 0.96f
            val bh = bw * BAR_H.toFloat() / BAR_W.toFloat()
            val bc = arrayOf(
                floatArrayOf(-bw / 2f, bh / 2f, 0f), floatArrayOf(bw / 2f, bh / 2f, 0f),
                floatArrayOf(bw / 2f, -bh / 2f, 0f), floatArrayOf(-bw / 2f, -bh / 2f, 0f)
            )
            barQuadValid = projectCorners(vp, barModel, bc, barQuadNdc)
        } else barQuadValid = false

        if (secondContent != SecondContent.NONE &&
            contentMode != ContentMode.VIDEO_180 &&
            contentMode != ContentMode.VIDEO_360) {
            val sw = settings.secondPanelWidthM
            val sh = secondHeight()
            val sc = arrayOf(
                floatArrayOf(-sw / 2f, sh / 2f, 0f), floatArrayOf(sw / 2f, sh / 2f, 0f),
                floatArrayOf(sw / 2f, -sh / 2f, 0f), floatArrayOf(-sw / 2f, -sh / 2f, 0f)
            )
            secondQuadValid = projectCorners(vp, secondModel(), sc, secondQuadNdc)
        } else secondQuadValid = false
    }

    private fun projectCorners(vp: FloatArray, model: FloatArray,
                               corners: Array<FloatArray>, out: FloatArray): Boolean {
        val mvp = FloatArray(16); Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
        for (i in corners.indices) {
            val v = floatArrayOf(corners[i][0], corners[i][1], corners[i][2], 1f)
            val r = FloatArray(4)
            Matrix.multiplyMV(r, 0, mvp, 0, v, 0)
            if (r[3] <= 0.01f) return false
            out[i * 2] = r[0] / r[3]
            out[i * 2 + 1] = r[1] / r[3]
        }
        return true
    }

    private fun countFps() {
        frameCount++
        val now = System.nanoTime()
        if (now - fpsWindowStart >= 1_000_000_000L) {
            fps = frameCount
            frameCount = 0
            fpsWindowStart = now
        }
    }

    companion object {
        const val FOV_Y = 82f
        const val BROWSER_W = 1280
        const val BROWSER_H = 720
        const val BAR_W = 1600
        const val BAR_H = 380
        /** Second screen sits this many degrees to the side. */
        const val SECOND_YAW_DEG = 42f
        /** tan(fovY/2), for cursor ray maths if needed. */
        val TAN_HALF_FOV = tan(Math.toRadians(FOV_Y / 2.0)).toFloat()
    }
}
