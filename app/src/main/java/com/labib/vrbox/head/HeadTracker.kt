package com.labib.vrbox.head

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import kotlin.math.atan2

/**
 * Gyroscope head tracking from the fused rotation-vector sensor
 * (gyro + accelerometer + magnetometer). Produces a view matrix for
 * landscape VR and supports yaw recentering.
 */
class HeadTracker(context: Context) : SensorEventListener {
    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gyroSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)

    val hasRotationSensor: Boolean get() = rotationSensor != null
    val hasGyro: Boolean get() = gyroSensor != null

    private val rawMatrix = FloatArray(16)
    private val headMatrix = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    @Volatile private var yawOffsetRad: Float = 0f
    @Volatile private var currentYawRad: Float = 0f

    fun start() {
        rotationSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() = sensorManager.unregisterListener(this)

    /** Make the direction the user is currently looking the new "front". */
    fun recenter() {
        yawOffsetRad = currentYawRad
    }

    /**
     * Writes the view matrix (world -> eye, before per-eye translation) into [out].
     * Synchronised copy so the GL thread never reads a half-written matrix.
     */
    fun viewMatrix(out: FloatArray) {
        synchronized(headMatrix) {
            // view = Ry(yawOffset) * inverse(head)
            val inv = FloatArray(16)
            Matrix.invertM(inv, 0, headMatrix, 0)
            val yaw = FloatArray(16)
            Matrix.setRotateM(yaw, 0, Math.toDegrees(yawOffsetRad.toDouble()).toFloat(), 0f, 1f, 0f)
            Matrix.multiplyMM(out, 0, yaw, 0, inv, 0)
        }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values)
        // Remap for landscape: device X stays world X, device Z becomes world Y.
        val remapped = FloatArray(16)
        SensorManager.remapCoordinateSystem(
            rawMatrix, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped
        )
        synchronized(headMatrix) {
            System.arraycopy(remapped, 0, headMatrix, 0, 16)
        }
        // Forward vector is -Z column of the head matrix; yaw = atan2(-fx, -fz) style extraction.
        val fx = -remapped[8]
        val fz = -remapped[10]
        currentYawRad = atan2(-fx, -fz)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
}
