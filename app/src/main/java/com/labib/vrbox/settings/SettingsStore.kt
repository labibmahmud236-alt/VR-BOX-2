package com.labib.vrbox.settings

import android.content.Context
import android.content.SharedPreferences

/**
 * All user-adjustable VR / hand / display settings, persisted in SharedPreferences.
 * Values are read by the renderer and hand tracker every frame (cheap field reads
 * after [reload]); the settings screen writes through the setters.
 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("vrbox_settings", Context.MODE_PRIVATE)

    // Lens / optics
    var distortionK1: Float = prefs.getFloat("dist_k1", 0.25f)
        set(v) { field = v; prefs.edit().putFloat("dist_k1", v).apply() }
    var distortionK2: Float = prefs.getFloat("dist_k2", 0.10f)
        set(v) { field = v; prefs.edit().putFloat("dist_k2", v).apply() }
    /** Half eye separation in metres (0.032 = 64 mm IPD). */
    var eyeHalfDistance: Float = prefs.getFloat("eye_half", 0.032f)
        set(v) { field = v; prefs.edit().putFloat("eye_half", v).apply() }

    // Floating screen
    var screenWidthM: Float = prefs.getFloat("screen_w", 3.4f)
        set(v) { field = v; prefs.edit().putFloat("screen_w", v).apply() }
    var screenDistanceM: Float = prefs.getFloat("screen_d", 3.6f)
        set(v) { field = v; prefs.edit().putFloat("screen_d", v).apply() }
    /** 0 = flat, 1 = strongly curved. */
    var screenCurve: Float = prefs.getFloat("screen_curve", 0.35f)
        set(v) { field = v; prefs.edit().putFloat("screen_curve", v).apply() }
    var screenHeightOffsetM: Float = prefs.getFloat("screen_y", 0.0f)
        set(v) { field = v; prefs.edit().putFloat("screen_y", v).apply() }

    // Display
    var brightness: Float = prefs.getFloat("brightness", 1.0f)
        set(v) { field = v; prefs.edit().putFloat("brightness", v).apply() }
    /** 0 = scene fully bright, 1 = scene black. */
    var sceneDim: Float = prefs.getFloat("scene_dim", 0.25f)
        set(v) { field = v; prefs.edit().putFloat("scene_dim", v).apply() }
    var sceneIndex: Int = prefs.getInt("scene_index", 0)
        set(v) { field = v; prefs.edit().putInt("scene_index", v).apply() }

    // Hand tracking
    /** Cursor gain: how far the fingertip must move across the camera view. */
    var handSensitivity: Float = prefs.getFloat("hand_sens", 1.15f)
        set(v) { field = v; prefs.edit().putFloat("hand_sens", v).apply() }
    /** Pinch distance threshold, normalised to hand size. Smaller = tighter pinch. */
    var pinchThreshold: Float = prefs.getFloat("pinch_thr", 0.42f)
        set(v) { field = v; prefs.edit().putFloat("pinch_thr", v).apply() }
    var preferLeftHand: Boolean = prefs.getBoolean("left_hand", false)
        set(v) { field = v; prefs.edit().putBoolean("left_hand", v).apply() }
    /** Camera analysis rate cap for hand tracking (fps). */
    var cameraFps: Int = prefs.getInt("camera_fps", 24)
        set(v) { field = v; prefs.edit().putInt("camera_fps", v).apply() }
    /** Calibration: usable fingertip range in normalised camera coords. */
    var calibMinX: Float = prefs.getFloat("cal_min_x", 0.15f)
        set(v) { field = v; prefs.edit().putFloat("cal_min_x", v).apply() }
    var calibMaxX: Float = prefs.getFloat("cal_max_x", 0.85f)
        set(v) { field = v; prefs.edit().putFloat("cal_max_x", v).apply() }
    var calibMinY: Float = prefs.getFloat("cal_min_y", 0.10f)
        set(v) { field = v; prefs.edit().putFloat("cal_min_y", v).apply() }
    var calibMaxY: Float = prefs.getFloat("cal_max_y", 0.80f)
        set(v) { field = v; prefs.edit().putFloat("cal_max_y", v).apply() }

    var gazeFallback: Boolean = prefs.getBoolean("gaze", true)
        set(v) { field = v; prefs.edit().putBoolean("gaze", v).apply() }
    var menuVisibleDefault: Boolean = prefs.getBoolean("menu_default", true)
        set(v) { field = v; prefs.edit().putBoolean("menu_default", v).apply() }

    // ---- v1.1: customization / multi-screen / mouse ----
    /** 0 = any hand, 1 = right hand only, 2 = left hand only. */
    var handMode: Int = prefs.getInt("hand_mode", 0)
        set(v) { field = v; prefs.edit().putInt("hand_mode", v).apply() }
    /** Phone inserted flipped in the box (head tracking mirror fix). */
    var headFlip: Boolean = prefs.getBoolean("head_flip", false)
        set(v) { field = v; prefs.edit().putBoolean("head_flip", v).apply() }
    /** Show a second floating screen beside the main one. */
    var dualScreen: Boolean = prefs.getBoolean("dual_screen", false)
        set(v) { field = v; prefs.edit().putBoolean("dual_screen", v).apply() }
    /** -1 = second screen on the left, +1 = on the right. */
    var secondPanelSide: Int = prefs.getInt("second_side", 1)
        set(v) { field = v; prefs.edit().putInt("second_side", v).apply() }
    /** Second screen width in metres. */
    var secondPanelWidthM: Float = prefs.getFloat("second_w", 2.4f)
        set(v) { field = v; prefs.edit().putFloat("second_w", v).apply() }
    /** Panel placement offsets (degrees), set by pinch-dragging a panel's top edge. */
    var mainYawDeg: Float = prefs.getFloat("main_yaw", 0f)
        set(v) { field = v; prefs.edit().putFloat("main_yaw", v).apply() }
    var mainPitchDeg: Float = prefs.getFloat("main_pitch", 0f)
        set(v) { field = v; prefs.edit().putFloat("main_pitch", v).apply() }
    var secondYawDeg: Float = prefs.getFloat("second_yaw", 0f)
        set(v) { field = v; prefs.edit().putFloat("second_yaw", v).apply() }
    var secondPitchDeg: Float = prefs.getFloat("second_pitch", 0f)
        set(v) { field = v; prefs.edit().putFloat("second_pitch", v).apply() }
    /** Bluetooth/USB mouse cursor speed multiplier. */
    var mouseSensitivity: Float = prefs.getFloat("mouse_sens", 1.0f)
        set(v) { field = v; prefs.edit().putFloat("mouse_sens", v).apply() }
}
