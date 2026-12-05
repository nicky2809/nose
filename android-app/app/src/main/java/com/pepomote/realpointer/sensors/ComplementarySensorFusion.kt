package com.pepomote.realpointer.sensors

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import com.pepomote.realpointer.vision.OpticalResult
import kotlin.math.abs
import kotlin.math.atan2

enum class FusionMode {
    HYBRID_OPTICAL_IMU,
    IMU_ONLY_HOLD,
    OPTICAL_ONLY
}

data class FusedPointerState(
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val zMeters: Float = 1.2f,
    val rollDeg: Float = 0f,
    val accelX: Float = 0f,
    val accelY: Float = 0f,
    val accelZ: Float = 9.81f,
    val fusionMode: FusionMode = FusionMode.OPTICAL_ONLY,
    val opticalDetected: Boolean = false,
    val contourCount: Int = 0
)

/**
 * Filtro Complementario (Fusión IMU + Cámara OpenCV):
 * - Rama rápida (alta frecuencia, cero lag): Giroscopio integrado en cada muestra (~200 Hz)
 *   + vector de gravedad del acelerómetro para estabilizar el ángulo roll.
 * - Rama lenta (anclaje absoluto sin deriva): Cuando OpenCV detecta los 2 puntos IR/velas,
 *   corrige gradualmente la posición (x, y) y roll hacia la triangulación óptica real:
 *     fused = alpha * (fused + gyroDelta) + (1 - alpha) * opticalAnchor
 */
class ComplementarySensorFusion(context: Context) : SensorEventListener {

    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val gyroSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
    private val accelSensor: Sensor? = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)

    @Volatile
    var sensitivity: Float = 1.25f

    @Volatile
    var alpha: Float = 0.86f // 0.86 -> 86% respuesta instantánea IMU + 14% corrección óptica por frame

    private val stateLock = Any()
    private var fusedX = 0.5f
    private var fusedY = 0.5f
    private var fusedZ = 1.2f
    private var fusedRoll = 0f

    private var accelRollDeg = 0f
    private var latestAccelX = 0f
    private var latestAccelY = 0f
    private var latestAccelZ = 9.81f
    private var lastGyroTimestampNs: Long = 0L
    private var lastOpticalTimestampMs: Long = 0L
    private var lastImuTimestampMs: Long = 0L
    private var lastContourCount = 0
    private var lastOpticalDetected = false

    private var onStateUpdated: ((FusedPointerState) -> Unit)? = null

    fun start(listener: (FusedPointerState) -> Unit) {
        onStateUpdated = listener
        lastGyroTimestampNs = 0L
        gyroSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_FASTEST)
        }
        accelSensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
        onStateUpdated = null
    }

    fun recenter() {
        synchronized(stateLock) {
            fusedX = 0.5f
            fusedY = 0.5f
            fusedZ = 1.2f
            fusedRoll = 0f
            lastGyroTimestampNs = 0L
        }
        emitSnapshot()
    }

    /**
     * Ancla el estado fusionado a la triangulación óptica de OpenCV cada vez que hay luces detectadas.
     */
    fun applyOpticalCorrection(optical: OpticalResult) {
        val nowMs = System.currentTimeMillis()
        val snapshot: FusedPointerState

        synchronized(stateLock) {
            lastOpticalDetected = optical.detected
            lastContourCount = optical.contourCount

            if (optical.detected) {
                lastOpticalTimestampMs = nowMs
                val imuActive = (nowMs - lastImuTimestampMs) < 250L
                val effectiveAlpha = if (imuActive) alpha.coerceIn(0.45f, 0.96f) else 0.30f
                val optWeight = 1f - effectiveAlpha

                fusedX = (fusedX * effectiveAlpha + optical.x * optWeight).coerceIn(0.01f, 0.99f)
                fusedY = (fusedY * effectiveAlpha + optical.y * optWeight).coerceIn(0.01f, 0.99f)
                fusedZ = fusedZ * 0.70f + optical.zMeters * 0.30f

                if (optical.contourCount == 2) {
                    fusedRoll = (fusedRoll * effectiveAlpha + optical.rollDeg * optWeight).coerceIn(-60f, 60f)
                }
            }
            snapshot = buildSnapshotLocked(nowMs)
        }

        onStateUpdated?.invoke(snapshot)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val nowMs = System.currentTimeMillis()

        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val ax = event.values[0]
            val ay = event.values[1]
            val az = event.values[2]
            // Referencia absoluta de gravedad para evitar deriva del ángulo de muñeca
            val gravRoll = Math.toDegrees(atan2(ax.toDouble(), ay.toDouble())).toFloat().coerceIn(-60f, 60f)
            synchronized(stateLock) {
                latestAccelX = ax
                latestAccelY = ay
                latestAccelZ = az
                accelRollDeg = accelRollDeg * 0.85f + gravRoll * 0.15f
            }
            return
        }

        if (event.sensor.type == Sensor.TYPE_GYROSCOPE) {
            if (lastGyroTimestampNs == 0L) {
                lastGyroTimestampNs = event.timestamp
                return
            }

            val dt = ((event.timestamp - lastGyroTimestampNs) * 1e-9f).coerceIn(0f, 0.05f)
            lastGyroTimestampNs = event.timestamp

            // En teléfono vertical tipo Pepomote:
            // values[0] = pitch (arriba/abajo), values[1] = yaw (izquierda/derecha), values[2] = roll
            val pitchRadPerSec = event.values[0]
            val yawRadPerSec = event.values[1]
            val rollRadPerSec = event.values[2]

            // Zona muerta MEMS para evitar micro-temblores en reposo
            val yawDegPerSec = Math.toDegrees(yawRadPerSec.toDouble()).toFloat()
            val pitchDegPerSec = Math.toDegrees(pitchRadPerSec.toDouble()).toFloat()
            val rollDegPerSec = Math.toDegrees(rollRadPerSec.toDouble()).toFloat()

            val cleanYaw = if (abs(yawDegPerSec) > 1.0f) yawDegPerSec else 0f
            val cleanPitch = if (abs(pitchDegPerSec) > 1.0f) pitchDegPerSec else 0f
            val cleanRoll = if (abs(rollDegPerSec) > 1.0f) rollDegPerSec else 0f

            // ~55° de barrido cubren todo el ancho normalizado [0..1]
            val degToNorm = (1f / 55f) * sensitivity

            val snapshot: FusedPointerState
            synchronized(stateLock) {
                lastImuTimestampMs = nowMs
                fusedX = (fusedX - cleanYaw * dt * degToNorm).coerceIn(0.01f, 0.99f)
                fusedY = (fusedY - cleanPitch * dt * degToNorm).coerceIn(0.01f, 0.99f)
                // Fusión complementaria rápida de roll con gravedad del acelerómetro cuando no hay 2 puntos IR
                val gyroRollNext = fusedRoll - cleanRoll * dt
                fusedRoll = (gyroRollNext * 0.96f + accelRollDeg * 0.04f).coerceIn(-60f, 60f)

                snapshot = buildSnapshotLocked(nowMs)
            }
            onStateUpdated?.invoke(snapshot)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private fun emitSnapshot() {
        val snap = synchronized(stateLock) { buildSnapshotLocked(System.currentTimeMillis()) }
        onStateUpdated?.invoke(snap)
    }

    private fun buildSnapshotLocked(nowMs: Long): FusedPointerState {
        val imuFresh = (nowMs - lastImuTimestampMs) < 250L
        val optFresh = (nowMs - lastOpticalTimestampMs) < 250L
        val mode = when {
            imuFresh && optFresh -> FusionMode.HYBRID_OPTICAL_IMU
            imuFresh -> FusionMode.IMU_ONLY_HOLD
            else -> FusionMode.OPTICAL_ONLY
        }
        return FusedPointerState(
            x = fusedX,
            y = fusedY,
            zMeters = fusedZ,
            rollDeg = fusedRoll,
            accelX = latestAccelX,
            accelY = latestAccelY,
            accelZ = latestAccelZ,
            fusionMode = mode,
            opticalDetected = lastOpticalDetected,
            contourCount = lastContourCount
        )
    }
}
