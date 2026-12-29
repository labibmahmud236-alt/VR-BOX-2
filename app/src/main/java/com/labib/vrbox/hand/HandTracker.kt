package com.labib.vrbox.hand

import android.content.Context
import android.util.Log
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.ImageProcessingOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import com.labib.vrbox.settings.SettingsStore
import java.util.concurrent.Executors
import kotlin.math.hypot

enum class Swipe { LEFT, RIGHT }

data class HandState(
    val detected: Boolean,
    /** Smoothed cursor in eye-local NDC (-1..1). */
    val cursorX: Float,
    val cursorY: Float,
    /** Raw fingertip in normalised camera coords (for calibration). */
    val rawTipX: Float,
    val rawTipY: Float,
    val pinching: Boolean,
    val pinchStarted: Boolean,
    val pinchEnded: Boolean,
    val palmHoldFired: Boolean,
    val recenterFired: Boolean,
    val swipe: Swipe?,
    val handednessLabel: String?
)

/**
 * Rear-camera hand tracking with MediaPipe Hand Landmarker (on-device).
 *
 * The phone sits in a VR box with an opening for the rear camera; the user
 * holds a hand in front of the box. Gestures:
 *  - index fingertip = cursor (smoothed, calibration-mapped)
 *  - thumb+index pinch = click; pinch+move = scroll/drag
 *  - open palm held 1 s = show/hide menu
 *  - fast left/right swipe (open palm) = back/forward
 *  - "V" sign (index+middle up) held 1 s = recenter view
 *
 * Runs on a background executor, capped at the configured camera fps;
 * [fpsCapOverride] lets thermal management slow it down further.
 */
class HandTracker(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val settings: SettingsStore,
    private val onState: (HandState) -> Unit
) {
    @Volatile var fpsCapOverride: Int = Int.MAX_VALUE
    @Volatile var lastResultAtMs: Long = 0L
        private set
    @Volatile var lastRawTipX: Float = 0.5f
        private set
    @Volatile var lastRawTipY: Float = 0.5f
        private set

    private val executor = Executors.newSingleThreadExecutor()
    private var landmarker: HandLandmarker? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var lastAnalyzedAtMs = 0L
    private var lastTimestampMs = 0L

    // Gesture state (result-listener thread only)
    private var smoothX = 0f
    private var smoothY = 0f
    private var hasSmooth = false
    private var pinching = false
    private var palmSinceMs = 0L
    private var palmFiredAtMs = 0L
    private var vSinceMs = 0L
    private var vFiredAtMs = 0L
    private val wristHistory = ArrayDeque<Pair<Long, Float>>()
    private var swipeFiredAtMs = 0L

    fun start() {
        if (landmarker == null) {
            try {
                val base = BaseOptions.builder()
                    .setModelAssetPath("hand_landmarker.task")
                    .build()
                val options = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.4f)
                    .setMinHandPresenceConfidence(0.4f)
                    .setMinTrackingConfidence(0.4f)
                    .setResultListener { result, _ -> handleResult(result) }
                    .setErrorListener { e -> Log.e(TAG, "HandLandmarker error", e) }
                    .build()
                landmarker = HandLandmarker.createFromOptions(context, options)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create HandLandmarker", e)
                onState(emptyState())
                return
            }
        }
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(Size(640, 480))
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy -> analyze(proxy) }
                provider.unbindAll()
                provider.bindToLifecycle(
                    lifecycleOwner,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    analysis
                )
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun stop() {
        try { cameraProvider?.unbindAll() } catch (_: Exception) {}
    }

    fun release() {
        stop()
        landmarker?.close()
        landmarker = null
        executor.shutdown()
    }

    private fun analyze(proxy: ImageProxy) {
        try {
            val now = System.currentTimeMillis()
            val fpsCap = minOf(settings.cameraFps, fpsCapOverride).coerceAtLeast(5)
            if (now - lastAnalyzedAtMs < 1000L / fpsCap) return
            lastAnalyzedAtMs = now
            val lm = landmarker ?: return
            val bitmap = proxy.toBitmap()
            val mpImage = BitmapImageBuilder(bitmap).build()
            val processing = ImageProcessingOptions.builder()
                .setRotationDegrees(proxy.imageInfo.rotationDegrees)
                .build()
            // MediaPipe LIVE_STREAM needs strictly increasing timestamps.
            var ts = android.os.SystemClock.uptimeMillis()
            if (ts <= lastTimestampMs) ts = lastTimestampMs + 1
            lastTimestampMs = ts
            lm.detectAsync(mpImage, processing, ts)
        } catch (e: Exception) {
            Log.e(TAG, "analyze failed", e)
        } finally {
            proxy.close()
        }
    }

    private fun emptyState() = HandState(
        detected = false, cursorX = smoothX, cursorY = smoothY,
        rawTipX = lastRawTipX, rawTipY = lastRawTipY,
        pinching = false, pinchStarted = false, pinchEnded = pinching,
        palmHoldFired = false, recenterFired = false, swipe = null,
        handednessLabel = null
    )

    private fun handleResult(result: HandLandmarkerResult) {
        lastResultAtMs = System.currentTimeMillis()
        val hands = result.landmarks()
        if (hands.isEmpty()) {
            val wasPinching = pinching
            pinching = false
            palmSinceMs = 0; vSinceMs = 0
            wristHistory.clear()
            onState(emptyState().copy(pinchEnded = wasPinching))
            return
        }
        val lm = hands[0]
        val label = result.handednesses().firstOrNull()?.firstOrNull()?.categoryName()
        // Default (handMode 0) accepts EITHER hand — v1.0.x filtered to one
        // hand with a guessed label flip, which could hide the cursor entirely.
        // MediaPipe handedness assumes a mirrored selfie view; the rear camera
        // is not mirrored, so the label is flipped relative to the real hand.
        val isRealLeft = label == "Right"
        val wrongHand = when (settings.handMode) {
            1 -> label != null && isRealLeft   // right hand only
            2 -> label != null && !isRealLeft  // left hand only
            else -> false
        }
        if (wrongHand) {
            onState(emptyState())
            return
        }

        val wrist = lm[0]
        val thumbTip = lm[4]
        val indexTip = lm[8]
        lastRawTipX = indexTip.x(); lastRawTipY = indexTip.y()

        // Map fingertip through calibration range + sensitivity to NDC.
        val nx = ((indexTip.x() - settings.calibMinX) /
            (settings.calibMaxX - settings.calibMinX).coerceAtLeast(0.1f)).coerceIn(0f, 1f)
        val ny = ((indexTip.y() - settings.calibMinY) /
            (settings.calibMaxY - settings.calibMinY).coerceAtLeast(0.1f)).coerceIn(0f, 1f)
        val targetX = ((nx * 2f - 1f) * settings.handSensitivity).coerceIn(-1f, 1f)
        val targetY = (-(ny * 2f - 1f) * settings.handSensitivity).coerceIn(-1f, 1f)
        if (!hasSmooth) { smoothX = targetX; smoothY = targetY; hasSmooth = true }
        val alpha = 0.35f
        smoothX += (targetX - smoothX) * alpha
        smoothY += (targetY - smoothY) * alpha

        // Pinch: thumb-index distance normalised by hand size (wrist->middle knuckle)
        val handSize = hypot(lm[9].x() - wrist.x(), lm[9].y() - wrist.y()).coerceAtLeast(0.01f)
        val pinchDist = hypot(thumbTip.x() - indexTip.x(), thumbTip.y() - indexTip.y()) / handSize
        val wasPinching = pinching
        pinching = if (pinching) pinchDist < settings.pinchThreshold * 1.3f
                   else pinchDist < settings.pinchThreshold

        fun extended(tip: Int, pip: Int): Boolean {
            val dt = hypot(lm[tip].x() - wrist.x(), lm[tip].y() - wrist.y())
            val dp = hypot(lm[pip].x() - wrist.x(), lm[pip].y() - wrist.y())
            return dt > dp * 1.12f
        }
        val indexUp = extended(8, 6)
        val middleUp = extended(12, 10)
        val ringUp = extended(16, 14)
        val pinkyUp = extended(20, 18)
        val openPalm = indexUp && middleUp && ringUp && pinkyUp && !pinching
        val vSign = indexUp && middleUp && !ringUp && !pinkyUp && !pinching

        val now = System.currentTimeMillis()
        var palmFired = false
        if (openPalm) {
            if (palmSinceMs == 0L) palmSinceMs = now
            if (now - palmSinceMs >= 1000 && now - palmFiredAtMs > 1800) {
                palmFired = true; palmFiredAtMs = now; palmSinceMs = now
            }
        } else palmSinceMs = 0

        var recenterFired = false
        if (vSign) {
            if (vSinceMs == 0L) vSinceMs = now
            if (now - vSinceMs >= 1000 && now - vFiredAtMs > 1800) {
                recenterFired = true; vFiredAtMs = now; vSinceMs = now
            }
        } else vSinceMs = 0

        // Swipe: fast horizontal wrist movement with open palm, not pinching.
        var swipe: Swipe? = null
        wristHistory.addLast(now to wrist.x())
        while (wristHistory.isNotEmpty() && now - wristHistory.first().first > 350) {
            wristHistory.removeFirst()
        }
        if (openPalm && wristHistory.size >= 3 && now - swipeFiredAtMs > 900) {
            val dx = wrist.x() - wristHistory.first().second
            if (dx > 0.30f) { swipe = Swipe.RIGHT; swipeFiredAtMs = now; wristHistory.clear() }
            else if (dx < -0.30f) { swipe = Swipe.LEFT; swipeFiredAtMs = now; wristHistory.clear() }
        }

        onState(
            HandState(
                detected = true,
                cursorX = smoothX, cursorY = smoothY,
                rawTipX = indexTip.x(), rawTipY = indexTip.y(),
                pinching = pinching,
                pinchStarted = pinching && !wasPinching,
                pinchEnded = !pinching && wasPinching,
                palmHoldFired = palmFired,
                recenterFired = recenterFired,
                swipe = swipe,
                handednessLabel = label
            )
        )
    }

    companion object { private const val TAG = "HandTracker" }
}
