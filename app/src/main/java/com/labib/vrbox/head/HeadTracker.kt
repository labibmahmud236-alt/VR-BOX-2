package com.labib.vrbox.head

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import com.labib.vrbox.settings.SettingsStore
import kotlin.math.atan2

/**
 * Gyroscope head tracking from the fused rotation-vector sensor.
 *
 * Correct landscape conversion (v1.0.x used remapCoordinateSystem(AXIS_X,
 * AXIS_Z), which put "up" along the camera axis — the world spun wildly
 * and inverted, as reported on device).
 *
 * Derivation:
 *  - R (rotation vector) maps device axes to world ENU (x=east, y=north, z=up).
 *    Device axes: x = portrait right, y = portrait up (toward phone top),
 *    z = out of the screen toward the user.
 *  - Phone in a VR box, landscape, content upright: the phone top points to
 *    the user's right. Camera axes in device coords:
 *      camX (right)   = +deviceY
 *      camY (up)      = -deviceX
 *      camZ (to user) = +deviceZ
 *    => M columns are those axes.
 *  - GL world is Y-up; ENU is Z-up. T maps GL world axes to ENU:
 *      glX = east, glY = up (ENU z), glZ = south (ENU -y).
 *  - Head orientation in GL world: H = T^-1 * R * M. View = Ry(yawOffset) * H^-1.
 *  - [SettingsStore.headFlip] covers a phone inserted the other way round
 *    (camX = -deviceY, camY = +deviceX).
 *
 * The first sensor reading after start() auto-recenters, so wherever the
 * user is looking when VR opens becomes "front".
 */
class HeadTracker(context: Context, private val settings: SettingsStore) :
    SensorEventListener {
    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    val hasRotationSensor: Boolean get() = rotationSensor != null

    private val headMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var yawOffsetRad: Float = 0f
    @Volatile private var currentYawRad: Float = 0f
    @Volatile private var needsAutoRecenter: Boolean = true

    fun start() {
        needsAutoRecenter = true
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() = sensorManager.unregisterListener(this)

    /** Make the direction the user is currently looking the new "front". */
    fun recenter() {
        yawOffsetRad = currentYawRad
    }

    /** View matrix (world -> eye, before per-eye translation) into [out]. */
    fun viewMatrix(out: FloatArray) {
        synchronized(headMatrix) {
            val inv = FloatArray(16)
            Matrix.invertM(inv, 0, headMatrix, 0)
            val yaw = FloatArray(16)
            Matrix.setRotateM(
                yaw, 0,
                Math.toDegrees(yawOffsetRad.toDouble()).toFloat(), 0f, 1f, 0f
            )
            Matrix.multiplyMM(out, 0, yaw, 0, inv, 0)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val r = FloatArray(16)
        SensorManager.getRotationMatrixFromVector(r, event.values)

        // M: camera axes expressed in device coordinates (column-major).
        val flip = if (settings.headFlip) -1f else 1f
        val m = floatArrayOf(
            0f, flip, 0f, 0f,      // camX = ±deviceY
            -flip, 0f, 0f, 0f,     // camY = ∓deviceX
            0f, 0f, 1f, 0f,        // camZ = deviceZ
            0f, 0f, 0f, 1f
        )
        // T^-1: ENU -> GL world (rows: glX=east, glY=up=ENUz, glZ=south=ENU-y)
        // Column-major; rows are (1,0,0) / (0,0,1) / (0,-1,0):
        // gl = (east, up, -north).
        val tInv = floatArrayOf(
            1f, 0f, 0f, 0f,
            0f, 0f, -1f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, 1f
        )
        val rm = FloatArray(16)
        Matrix.multiplyMM(rm, 0, r, 0, m, 0)
        val h = FloatArray(16)
        Matrix.multiplyMM(h, 0, tInv, 0, rm, 0)

        synchronized(headMatrix) {
            System.arraycopy(h, 0, headMatrix, 0, 16)
        }
        // Forward = -camZ column; yaw about GL Y.
        val fx = -h[8]
        val fz = -h[10]
        currentYawRad = atan2(-fx, -fz)
        if (needsAutoRecenter) {
            needsAutoRecenter = false
            yawOffsetRad = currentYawRad
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
