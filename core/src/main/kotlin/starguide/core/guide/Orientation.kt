package starguide.core.guide

import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Ориентация телефона → оси камеры.
 *
 * Система устройства Android: +X — вправо по экрану в естественной (портретной) ориентации, +Y — вверх по экрану,
 * +Z — из экрана к пользователю; задняя камера смотрит вдоль −Z. Матрица `SensorManager.getRotationMatrixFromVector`
 * переводит векторы устройства в мир (X ≈ магнитный восток, Y ≈ магнитный север, Z — вверх): w = R·d.
 *
 * Поворот дисплея (`Display.getRotation()` в градусах): 90 — телефон повёрнут на 90° против часовой стрелки
 * (если смотреть на экран), тогда верх экрана — +X устройства, право — −Y; 180 — верх −Y, право −X;
 * 270 — верх −X, право +Y.
 */
object Orientation {
    private val BACK_DEVICE = Vec3(0.0, 0.0, 1.0)

    /** Номер четверти поворота дисплея 0..3 (допускаются любые кратные 90°, в т.ч. отрицательные). */
    private fun quarter(displayRotationDeg: Int): Int = ((displayRotationDeg / 90.0).roundToInt() % 4 + 4) % 4

    /** Верх экрана в координатах устройства. */
    fun screenUpInDevice(displayRotationDeg: Int): Vec3 = when (quarter(displayRotationDeg)) {
        0 -> Vec3(0.0, 1.0, 0.0)
        1 -> Vec3(1.0, 0.0, 0.0)
        2 -> Vec3(0.0, -1.0, 0.0)
        else -> Vec3(-1.0, 0.0, 0.0)
    }

    /** Право экрана в координатах устройства. */
    fun screenRightInDevice(displayRotationDeg: Int): Vec3 = when (quarter(displayRotationDeg)) {
        0 -> Vec3(1.0, 0.0, 0.0)
        1 -> Vec3(0.0, -1.0, 0.0)
        2 -> Vec3(-1.0, 0.0, 0.0)
        else -> Vec3(0.0, 1.0, 0.0)
    }

    /**
     * Оси камеры в истинной ENU: w = correction · rotZ(declination) · R · d.
     * @param r матрица `getRotationMatrixFromVector` построчно: 9 элементов (3×3) или 16 (4×4)
     * @param declinationDeg магнитное склонение (восток положителен): истинный азимут = магнитный + склонение
     * @param correction поправка калибровки (см. [Calibration]), применяется последней
     * @throws IllegalArgumentException если матрица вырождена или содержит NaN
     */
    fun axes(r: FloatArray, displayRotationDeg: Int, declinationDeg: Double, correction: Mat3 = Mat3.IDENTITY): CameraAxes =
        axes(rotation3(r), displayRotationDeg, declinationDeg, correction)

    /** То же для матрицы device→магнитная ENU в виде [Mat3]. */
    fun axes(r: Mat3, displayRotationDeg: Int, declinationDeg: Double, correction: Mat3 = Mat3.IDENTITY): CameraAxes {
        val w = correction * Mat3.rotZ(declinationDeg) * r
        val back = w * BACK_DEVICE
        val upRaw = w * screenUpInDevice(displayRotationDeg)
        require(back.x.isFinite() && back.y.isFinite() && back.z.isFinite() && back.norm() > 1e-6 && upRaw.norm() > 1e-6) {
            "некорректная матрица ориентации"
        }
        val forward = (back * -1.0).normalized()
        // Грам — Шмидт: датчик даёт почти ортонормированную матрицу, но float и калибровка добавляют шум
        val upOrtho = upRaw - forward * upRaw.dot(forward)
        require(upOrtho.norm() > 1e-6) { "некорректная матрица ориентации" }
        val up = upOrtho.normalized()
        val right = forward.cross(up)
        return CameraAxes(forward, up, right)
    }

    /**
     * Обратная задача: матрица R (device→ENU, построчно 9), при которой `axes(R, displayRotationDeg, 0.0)`
     * смотрит на (alt, az) с креном [rollDeg] (знак — как у [CameraAxes.rollDeg]). Для тестов и режима «Карта».
     */
    fun rotationLookingAt(altDeg: Double, azDeg: Double, rollDeg: Double = 0.0, displayRotationDeg: Int = 0): FloatArray {
        val forward = Spherical.enu(altDeg, azDeg)
        val right0 = Spherical.enu(0.0, azDeg + 90.0)
        val up0 = right0.cross(forward)
        val a = Math.toRadians(rollDeg)
        val right = right0 * cos(a) + up0 * sin(a)
        val up = up0 * cos(a) - right0 * sin(a)
        val back = forward * -1.0
        val world = Mat3.fromColumns(right, up, back)
        val device = Mat3.fromColumns(screenRightInDevice(displayRotationDeg), screenUpInDevice(displayRotationDeg), BACK_DEVICE)
        return (world * device.transpose()).toFloatArray()
    }

    /** Матрица 3×3 из массива Android длиной 9 (3×3) или 16 (4×4, построчно). */
    internal fun rotation3(r: FloatArray): Mat3 = when {
        r.size >= 16 -> Mat3(doubleArrayOf(r[0].toDouble(), r[1].toDouble(), r[2].toDouble(), r[4].toDouble(), r[5].toDouble(), r[6].toDouble(), r[8].toDouble(), r[9].toDouble(), r[10].toDouble()))
        r.size >= 9 -> Mat3.fromFloatArray(r)
        else -> throw IllegalArgumentException("матрица ориентации должна содержать 9 или 16 элементов, получено ${r.size}")
    }
}
