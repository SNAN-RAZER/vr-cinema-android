package com.vrcinema.player

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import android.os.Build
import android.view.Display
import android.view.Surface
import android.view.WindowManager
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Tracks phone orientation for smooth head-tracked cinema viewing.
 *
 * Improvements:
 * - Uses unit-quaternion NLERP smoothing instead of linear matrix blending (no skew/warping).
 * - Supports live drift calibration (stores residual yaw/pitch/roll bias rate).
 * - Supports configurable sensitivity and axis inversion for any phone/headset orientation.
 */
class HeadTracker(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val rotationSensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val lock = Any()
    private val rawMatrix = FloatArray(16)
    private val remappedMatrix = FloatArray(16)

    // Reference quaternion (inverse of the recenter pose)
    private var refQ = floatArrayOf(1f, 0f, 0f, 0f)
    private var currentQ = floatArrayOf(1f, 0f, 0f, 0f)
    private var smoothedQ = floatArrayOf(1f, 0f, 0f, 0f)

    // Calibration state (measures resting drift rate while phone is kept still)
    private var isCalibrating = false
    private var calStartNs = 0L
    private var calStartEuler = FloatArray(3)
    private var calSampleCount = 0
    private var calCallback: ((Boolean, Float, Float, Float) -> Unit)? = null

    @Volatile
    var sensitivity: Float = 1.0f

    @Volatile
    var invertYaw: Boolean = false

    @Volatile
    var invertPitch: Boolean = false

    @Volatile
    var yawBiasRadPerSec: Float = 0f

    @Volatile
    var pitchBiasRadPerSec: Float = 0f

    @Volatile
    var rollBiasRadPerSec: Float = 0f

    private var lastSampleNs = 0L
    private var sessionStartNs = 0L
    private var lastDisplayRotation = -1
    private var settlingSamples = 0

    @Volatile
    private var hasReference = false

    @Volatile
    private var hasSample = false

    @Volatile
    private var isStarted = false

    init {
        Matrix.setIdentityM(rawMatrix, 0)
        Matrix.setIdentityM(remappedMatrix, 0)
    }

    val isSensorAvailable: Boolean
        get() = rotationSensor != null

    fun start() {
        val sensor = rotationSensor ?: return
        if (isStarted) return
        isStarted = true
        hasReference = false
        hasSample = false
        lastDisplayRotation = -1
        settlingSamples = 0
        lastSampleNs = 0L
        sessionStartNs = 0L
        sensorManager.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
    }

    fun stop() {
        if (!isStarted) return
        isStarted = false
        isCalibrating = false
        calCallback = null
        sensorManager.unregisterListener(this)
    }

    fun recenter() {
        synchronized(lock) {
            if (hasSample) {
                refQ = quatConjugate(currentQ)
                smoothedQ = floatArrayOf(1f, 0f, 0f, 0f)
                sessionStartNs = lastSampleNs
                hasReference = true
            } else {
                hasReference = false
            }
        }
    }

    /**
     * Calibrates resting gyro drift over ~1.5 seconds while the phone is kept still.
     * Callback receives (success, yawBiasRadPerSec, pitchBiasRadPerSec, rollBiasRadPerSec).
     */
    fun startCalibration(onComplete: (Boolean, Float, Float, Float) -> Unit) {
        if (!isSensorAvailable) {
            onComplete(false, 0f, 0f, 0f)
            return
        }
        synchronized(lock) {
            recenter()
            isCalibrating = true
            calStartNs = 0L
            calSampleCount = 0
            calCallback = onComplete
        }
    }

    fun getRelativeViewMatrix(outMatrix: FloatArray) {
        val qCopy: FloatArray
        val elapsedSec: Float
        synchronized(lock) {
            if (!hasReference) {
                Matrix.setIdentityM(outMatrix, 0)
                return
            }
            qCopy = smoothedQ.copyOf()
            elapsedSec = if (sessionStartNs > 0L && lastSampleNs > sessionStartNs) {
                ((lastSampleNs - sessionStartNs) / 1_000_000_000.0).toFloat()
            } else {
                0f
            }
        }

        // Remove calibrated resting drift as a pure quaternion rotation (no gimbal lock)
        val driftYaw = yawBiasRadPerSec * elapsedSec
        val driftPitch = pitchBiasRadPerSec * elapsedSec
        val driftRoll = rollBiasRadPerSec * elapsedSec
        val driftQ = eulerToQuat(driftPitch, driftYaw, driftRoll)
        var headQ = quatNormalize(quatMultiply(quatConjugate(driftQ), qCopy))

        // Optional axis inversion & sensitivity (pure quaternion fast path when default)
        val sens = sensitivity.coerceIn(0.3f, 2.0f)
        if (invertPitch || invertYaw) {
            val e = quatToEuler(headQ)
            val p = if (invertPitch) -e[0] else e[0]
            val y = if (invertYaw) -e[1] else e[1]
            headQ = eulerToQuat(p, y, e[2])
        }
        if (kotlin.math.abs(sens - 1.0f) > 0.001f) {
            headQ = quatScaleAngle(headQ, sens)
        }

        // View matrix is the inverse (conjugate) of the head orientation quaternion
        val viewQ = quatConjugate(headQ)
        quatToMatrix(viewQ, outMatrix)
    }

    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(rawMatrix, event.values)

        val rotation = getDisplayRotation()
        // Android landscape remapping (new +X = screen right, new +Y = screen up):
        // ROTATION_90  (earpiece on LEFT):  screen right = -Y, screen up = +X  (cross = +Z out of screen)
        // ROTATION_270 (earpiece on RIGHT): screen right = +Y, screen up = -X  (cross = +Z out of screen)
        val (axisX, axisY) = when (rotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            Surface.ROTATION_270 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }

        SensorManager.remapCoordinateSystem(rawMatrix, axisX, axisY, remappedMatrix)
        val q = matrixToQuatRowMajor(remappedMatrix)

        var doneCalCallback: ((Boolean, Float, Float, Float) -> Unit)? = null
        var calYaw = 0f
        var calPitch = 0f
        var calRoll = 0f

        synchronized(lock) {
            // Auto-reset reference whenever display orientation changes (e.g. ROTATION_90 <-> ROTATION_270)
            if (lastDisplayRotation != rotation) {
                lastDisplayRotation = rotation
                hasReference = false
                settlingSamples = 0
            }

            val dtSec = if (lastSampleNs > 0L && event.timestamp > lastSampleNs) {
                ((event.timestamp - lastSampleNs) / 1_000_000_000.0).toFloat().coerceIn(0.001f, 0.1f)
            } else {
                0.02f
            }

            currentQ = q
            lastSampleNs = event.timestamp
            hasSample = true

            if (!hasReference) {
                settlingSamples++
                if (settlingSamples < 4 && !isCalibrating) {
                    return
                }
                refQ = quatConjugate(q)
                smoothedQ = floatArrayOf(1f, 0f, 0f, 0f)
                sessionStartNs = event.timestamp
                hasReference = true
                return
            }

            // relative = ref^-1 * current
            val targetRel = quatNormalize(quatMultiply(refQ, q))

            // Adaptive dt-normalized smoothing: suppresses micro-jitter on static gaze, instant on real turns
            val dot = kotlin.math.abs(
                smoothedQ[0] * targetRel[0] + smoothedQ[1] * targetRel[1] +
                    smoothedQ[2] * targetRel[2] + smoothedQ[3] * targetRel[3]
            ).coerceIn(0f, 1f)
            val angleDeg = Math.toDegrees(2.0 * kotlin.math.acos(dot.toDouble())).toFloat()
            val rate = when {
                angleDeg < 0.18f -> 6.0f
                angleDeg < 0.8f -> 14.0f
                else -> 24.0f
            }
            val alpha = 1.0f - kotlin.math.exp((-dtSec * rate).toDouble()).toFloat()
            smoothedQ = quatNlerp(smoothedQ, targetRel, alpha)

            if (isCalibrating) {
                val euler = quatToEuler(targetRel)
                if (calStartNs == 0L) {
                    calStartNs = event.timestamp
                    calStartEuler = euler.copyOf()
                    calSampleCount = 1
                } else {
                    calSampleCount++
                    val dtSec = (event.timestamp - calStartNs) / 1_000_000_000.0
                    if (dtSec >= 1.5 && calSampleCount >= 10) {
                        val invDt = (1.0 / dtSec).toFloat()
                        calPitch = ((euler[0] - calStartEuler[0]) * invDt).coerceIn(-0.08f, 0.08f)
                        calYaw = ((euler[1] - calStartEuler[1]) * invDt).coerceIn(-0.08f, 0.08f)
                        calRoll = ((euler[2] - calStartEuler[2]) * invDt).coerceIn(-0.08f, 0.08f)

                        pitchBiasRadPerSec = calPitch
                        yawBiasRadPerSec = calYaw
                        rollBiasRadPerSec = calRoll

                        // Recenter cleanly after calibration
                        refQ = quatConjugate(q)
                        smoothedQ = floatArrayOf(1f, 0f, 0f, 0f)
                        sessionStartNs = event.timestamp

                        isCalibrating = false
                        doneCalCallback = calCallback
                        calCallback = null
                    }
                }
            }
        }

        doneCalCallback?.invoke(true, calYaw, calPitch, calRoll)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    // SensorManager.getRotationMatrixFromVector & remapCoordinateSystem return a ROW-major 4x4 matrix!
    private fun matrixToQuatRowMajor(m: FloatArray): FloatArray {
        val m00 = m[0]; val m01 = m[1]; val m02 = m[2]
        val m10 = m[4]; val m11 = m[5]; val m12 = m[6]
        val m20 = m[8]; val m21 = m[9]; val m22 = m[10]
        val trace = m00 + m11 + m22
        val w: Float; val x: Float; val y: Float; val z: Float
        if (trace > 0f) {
            val s = sqrt(trace + 1f) * 2f
            w = 0.25f * s
            x = (m21 - m12) / s
            y = (m02 - m20) / s
            z = (m10 - m01) / s
        } else if (m00 > m11 && m00 > m22) {
            val s = sqrt(1f + m00 - m11 - m22) * 2f
            w = (m21 - m12) / s
            x = 0.25f * s
            y = (m01 + m10) / s
            z = (m02 + m20) / s
        } else if (m11 > m22) {
            val s = sqrt(1f + m11 - m00 - m22) * 2f
            w = (m02 - m20) / s
            x = (m01 + m10) / s
            y = 0.25f * s
            z = (m12 + m21) / s
        } else {
            val s = sqrt(1f + m22 - m00 - m11) * 2f
            w = (m10 - m01) / s
            x = (m02 + m20) / s
            y = (m12 + m21) / s
            z = 0.25f * s
        }
        return quatNormalize(floatArrayOf(w, x, y, z))
    }

    private fun quatNormalize(q: FloatArray): FloatArray {
        val len = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        return if (len > 1e-6f) {
            floatArrayOf(q[0] / len, q[1] / len, q[2] / len, q[3] / len)
        } else {
            floatArrayOf(1f, 0f, 0f, 0f)
        }
    }

    private fun quatConjugate(q: FloatArray): FloatArray =
        floatArrayOf(q[0], -q[1], -q[2], -q[3])

    private fun quatMultiply(a: FloatArray, b: FloatArray): FloatArray = floatArrayOf(
        a[0] * b[0] - a[1] * b[1] - a[2] * b[2] - a[3] * b[3],
        a[0] * b[1] + a[1] * b[0] + a[2] * b[3] - a[3] * b[2],
        a[0] * b[2] - a[1] * b[3] + a[2] * b[0] + a[3] * b[1],
        a[0] * b[3] + a[1] * b[2] - a[2] * b[1] + a[3] * b[0]
    )

    private fun quatNlerp(a: FloatArray, b: FloatArray, t: Float): FloatArray {
        var bx = b[1]; var by = b[2]; var bz = b[3]; var bw = b[0]
        val dot = a[0] * bw + a[1] * bx + a[2] * by + a[3] * bz
        if (dot < 0f) {
            bw = -bw; bx = -bx; by = -by; bz = -bz
        }
        return quatNormalize(
            floatArrayOf(
                a[0] + (bw - a[0]) * t,
                a[1] + (bx - a[1]) * t,
                a[2] + (by - a[2]) * t,
                a[3] + (bz - a[3]) * t
            )
        )
    }

    private fun quatScaleAngle(q: FloatArray, scale: Float): FloatArray {
        var w = q[0]; var x = q[1]; var y = q[2]; var z = q[3]
        if (w < 0f) {
            w = -w; x = -x; y = -y; z = -z
        }
        val clampedW = w.coerceIn(-1f, 1f)
        val halfAngle = kotlin.math.acos(clampedW)
        val sinHalf = sqrt((1f - clampedW * clampedW).coerceAtLeast(0f))
        if (sinHalf < 1e-5f) {
            return floatArrayOf(1f, 0f, 0f, 0f)
        }
        val newHalfAngle = halfAngle * scale
        val ratio = sin(newHalfAngle) / sinHalf
        return quatNormalize(floatArrayOf(cos(newHalfAngle), x * ratio, y * ratio, z * ratio))
    }

    private fun eulerToQuat(pitch: Float, yaw: Float, roll: Float): FloatArray {
        val cy = cos(yaw * 0.5f); val sy = sin(yaw * 0.5f)
        val cp = cos(pitch * 0.5f); val sp = sin(pitch * 0.5f)
        val cr = cos(roll * 0.5f); val sr = sin(roll * 0.5f)
        return quatNormalize(
            floatArrayOf(
                cr * cp * cy + sr * sp * sy,
                cr * sp * cy + sr * cp * sy,
                cr * cp * sy - sr * sp * cy,
                sr * cp * cy - cr * sp * sy
            )
        )
    }

    private fun quatToMatrix(q: FloatArray, out: FloatArray) {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]
        val xx = x * x; val yy = y * y; val zz = z * z
        val xy = x * y; val xz = x * z; val yz = y * z
        val wx = w * x; val wy = w * y; val wz = w * z

        out[0] = 1f - 2f * (yy + zz)
        out[1] = 2f * (xy + wz)
        out[2] = 2f * (xz - wy)
        out[3] = 0f

        out[4] = 2f * (xy - wz)
        out[5] = 1f - 2f * (xx + zz)
        out[6] = 2f * (yz + wx)
        out[7] = 0f

        out[8] = 2f * (xz + wy)
        out[9] = 2f * (yz - wx)
        out[10] = 1f - 2f * (xx + yy)
        out[11] = 0f

        out[12] = 0f
        out[13] = 0f
        out[14] = 0f
        out[15] = 1f
    }

    // Returns [pitch (X), yaw (Y), roll (Z)] in radians
    private fun quatToEuler(q: FloatArray): FloatArray {
        val w = q[0]; val x = q[1]; val y = q[2]; val z = q[3]

        val sinP = (2f * (w * x - y * z)).coerceIn(-1f, 1f)
        val pitch = kotlin.math.asin(sinP)

        val sinY = 2f * (w * y + z * x)
        val cosY = 1f - 2f * (x * x + y * y)
        val yaw = atan2(sinY, cosY)

        val sinR = 2f * (w * z + x * y)
        val cosR = 1f - 2f * (x * x + z * z)
        val roll = atan2(sinR, cosR)

        return floatArrayOf(pitch, yaw, roll)
    }

    @Suppress("DEPRECATION")
    private fun getDisplayRotation(): Int {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val display: Display? = windowManager.defaultDisplay
                display?.rotation ?: Surface.ROTATION_90
            } else {
                windowManager.defaultDisplay.rotation
            }
        } catch (_: Exception) {
            Surface.ROTATION_90
        }
    }
}
