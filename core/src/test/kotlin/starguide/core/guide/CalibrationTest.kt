package starguide.core.guide

import starguide.core.math.Angles
import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertTrue

class CalibrationTest {
    private fun near(expected: Double, actual: Double, eps: Double, msg: String = "") =
        assertTrue(abs(expected - actual) < eps, "$msg ожидалось $expected, получено $actual")

    /** Угол между поворотами (градусы) по хорде: ‖A − B‖ = 2√2·sin(θ/2) — точно и у нуля, в отличие от acos(следа). */
    private fun angleBetween(a: Mat3, b: Mat3): Double {
        var s = 0.0
        for (i in 0..8) s += (a.m[i] - b.m[i]) * (a.m[i] - b.m[i])
        return Math.toDegrees(2 * asin((sqrt(s) / (2 * sqrt(2.0))).coerceAtMost(1.0)))
    }

    /** Истинная ошибка датчиков: 7° по азимуту и 2° по высоте (наклон вокруг горизонтальной оси). */
    private val truth = Mat3.rotZ(7.0) * Mat3.axisAngle(Vec3.EAST, 2.0)

    @Test
    fun triadRecoversRotation() {
        val obs1 = Spherical.enu(35.0, 120.0)
        val obs2 = Spherical.enu(60.0, 230.0)
        // датчики «видят» звёзды повёрнутыми на обратную ошибку
        val pred1 = truth.transpose() * obs1
        val pred2 = truth.transpose() * obs2
        val c = Calibration.triad(obs1, pred1, obs2, pred2)
        assertTrue(angleBetween(c, truth) < 0.05, "ошибка ${angleBetween(c, truth)}°")
        // и переводит любое предсказанное направление в наблюдаемое
        val any = Spherical.enu(15.0, 5.0)
        assertTrue(Angles.separationDeg(c * (truth.transpose() * any), any) < 0.05)
        // ортонормирована, без отражения
        val i = c * c.transpose()
        for (r in 0..2) for (k in 0..2) near(if (r == k) 1.0 else 0.0, i[r, k], 1e-9)
        near(1.0, c.row(0).dot(c.row(1).cross(c.row(2))), 1e-9)
    }

    @Test
    fun triadWithNoisySecondStarStillPinsBothStars() {
        val obs1 = Spherical.enu(20.0, 80.0)
        val obs2 = Spherical.enu(50.0, 170.0)
        val pred1 = truth.transpose() * obs1
        // вторая звезда отмечена с ошибкой 0.3°
        val pred2 = Mat3.axisAngle(Vec3.UP, 0.3) * (truth.transpose() * obs2)
        val c = Calibration.triad(obs1, pred1, obs2, pred2)
        assertTrue(Angles.separationDeg(c * pred1, obs1) < 0.3)
        assertTrue(Angles.separationDeg(c * pred2, obs2) < 0.3)
        assertTrue(angleBetween(c, truth) < 0.3)
    }

    @Test
    fun triadDegenerateFallsBackToYaw() {
        val obs = Spherical.enu(30.0, 100.0)
        val pred = Mat3.rotZ(-7.0) * obs
        val c = Calibration.triad(obs, pred, obs, pred)
        assertTrue(c.m.all { it.isFinite() })
        assertTrue(Angles.separationDeg(c * pred, obs) < 1e-6)
        assertTrue(Angles.separationDeg(c * Vec3.UP, Vec3.UP) < 1e-9)
    }

    @Test
    fun yawOnlyRemovesAzimuthError() {
        val obs = Spherical.enu(40.0, 250.0)
        val pred = Mat3.rotZ(-7.0) * obs // датчик занижает азимут на 7°
        val c = Calibration.yawOnly(obs, pred)
        assertTrue(angleBetween(c, Mat3.rotZ(7.0)) < 1e-9)
        val fixed = Spherical.altAz(c * pred)
        near(250.0, fixed.azDeg, 1e-9)
        near(40.0, fixed.altDeg, 1e-9)
        // вертикаль не трогает, даже если высоты не совпадают
        val c2 = Calibration.yawOnly(Spherical.enu(40.0, 250.0), Spherical.enu(43.0, 243.0))
        assertTrue(Angles.separationDeg(c2 * Vec3.UP, Vec3.UP) < 1e-12)
        near(250.0, Spherical.altAz(c2 * Spherical.enu(43.0, 243.0)).azDeg, 1e-9)
    }

    @Test
    fun yawOnlyAtZenithIsIdentity() {
        val c = Calibration.yawOnly(Vec3.UP, Spherical.enu(89.99999999, 10.0))
        assertTrue(angleBetween(c, Mat3.IDENTITY) < 1e-9)
    }

    @Test
    fun calibrationFixesGuidance() {
        // датчики врут на 9° по азимуту; калибровка по одной звезде убирает ошибку
        val trueDir = Spherical.enu(25.0, 101.0)
        val sensorR = Mat3.rotZ(-9.0) * Mat3.fromFloatArray(Orientation.rotationLookingAt(25.0, 101.0))
        val raw = Orientation.axes(sensorR.toFloatArray(), 0, 0.0)
        near(92.0, raw.altAz.azDeg, 1e-6)
        val correction = Calibration.yawOnly(trueDir, raw.forward)
        val fixed = Orientation.axes(sensorR.toFloatArray(), 0, 0.0, correction)
        assertTrue(Angles.separationDeg(fixed.forward, trueDir) < 0.01)
    }

    @Test
    fun twoStarCalibrationComposesWithPrevious() {
        // ошибка датчиков: 9° по азимуту и наклон 1.5°; уже есть поправка по одной звезде
        val sensorError = Mat3.axisAngle(Vec3.NORTH, 1.5) * Mat3.rotZ(-9.0)
        val first = Mat3.rotZ(9.0)
        val s1 = Spherical.enu(25.0, 101.0)
        val s2 = Spherical.enu(55.0, 200.0)
        // куда показывает прицел (с текущей поправкой), когда в нём звезда s1 / s2
        val residual = first * sensorError
        val c = Calibration.triad(s1, residual * s1, s2, residual * s2)
        val total = c * first * sensorError // новая поправка = C · старая
        assertTrue(angleBetween(total, Mat3.IDENTITY) < 1e-6, "остаток ${angleBetween(total, Mat3.IDENTITY)}°")
    }
}
