package starguide.app.data

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/**
 * Отсчёт ориентации: [rotation] — матрица 3×3 (построчно) устройство → мир (ENU, север магнитный или произвольный без компаса).
 * [headingAccuracyDeg] — оценка точности азимута от датчика (null — неизвестна). [accuracy] — SensorManager.SENSOR_STATUS_*.
 */
class OrientationSample(val rotation: FloatArray, val accuracy: Int, val headingAccuracyDeg: Float?, val timestampNs: Long)

interface OrientationSource {
    /** Есть ли хоть какой-то датчик ориентации. */
    val available: Boolean

    /** Есть ли компас (абсолютный азимут). Без него нужна калибровка по звезде. */
    val hasCompass: Boolean

    /** Холодный поток: подписка включает датчик, отписка — выключает. */
    fun samples(): Flow<OrientationSample>
}

class SensorOrientationSource(context: Context) : OrientationSource {
    private val sm = context.getSystemService(SensorManager::class.java)
    private val rotationVector: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
    private val gameRotation: Sensor? = sm?.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
    private val sensor: Sensor? = rotationVector ?: gameRotation

    override val available: Boolean get() = sensor != null
    override val hasCompass: Boolean get() = rotationVector != null

    override fun samples(): Flow<OrientationSample> = callbackFlow {
        val s = sensor
        if (sm == null || s == null) {
            close()
            return@callbackFlow
        }
        var accuracy = SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                val r = FloatArray(9)
                val v = if (e.values.size > 4) e.values.copyOfRange(0, 4) else e.values
                runCatching { SensorManager.getRotationMatrixFromVector(r, v) }.onFailure { return }
                val heading = if (s.type == Sensor.TYPE_ROTATION_VECTOR && e.values.size > 4 && e.values[4] >= 0f) Math.toDegrees(e.values[4].toDouble()).toFloat() else null
                trySend(OrientationSample(r, accuracy, heading, e.timestamp))
            }

            override fun onAccuracyChanged(sensor: Sensor, acc: Int) {
                accuracy = acc
            }
        }
        // события датчика — в отдельном потоке, не в главном
        val thread = HandlerThread("orientation").apply { start() }
        sm.registerListener(listener, s, SensorManager.SENSOR_DELAY_GAME, Handler(thread.looper))
        awaitClose {
            sm.unregisterListener(listener)
            thread.quitSafely()
        }
    }.conflate()
}
