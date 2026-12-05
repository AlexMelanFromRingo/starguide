package starguide.core.guide

import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Angles
import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import java.time.Instant
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GuideTest {
    /** Портретный экран 9:20, поле по вертикали ≈ 67°. */
    private val portrait = ScreenCamera(1080f, 2400f, 1800f)

    /** Тексты проверяются на явно заданном языке, а не на глобальном по умолчанию. */
    private fun ru(block: () -> Unit) {
        L10n.with(Lang.RU, block)
    }

    private fun near(expected: Double, actual: Double, eps: Double, msg: String = "") =
        assertTrue(abs(expected - actual) < eps, "$msg ожидалось $expected, получено $actual")

    private fun nearVec(expected: Vec3, actual: Vec3, eps: Double = 1e-6, msg: String = "") =
        assertTrue((expected - actual).norm() < eps, "$msg ожидалось $expected, получено $actual")

    private fun nearAz(expected: Double, actual: Double, eps: Double, msg: String = "") =
        near(0.0, Angles.wrap180(actual - expected), eps, "$msg азимут:")

    private fun looking(alt: Double, az: Double, roll: Double = 0.0, rot: Int = 0): CameraAxes =
        Orientation.axes(Orientation.rotationLookingAt(alt, az, roll, rot), rot, 0.0)

    private fun guide(axes: CameraAxes, altT: Double, azT: Double, cam: ScreenCamera = portrait, onTarget: Double = 1.0) =
        Guide.compute(axes, Spherical.enu(altT, azT), cam, onTarget)

    private val azimuths = listOf(0.0, 90.0, 180.0, 270.0, 333.0)
    private val altitudes = listOf(10.0, 45.0)

    @Test
    fun axesLookWhereRequested() {
        for (az in azimuths) for (alt in altitudes) for (roll in listOf(0.0, 10.0, -25.0)) {
            val a = looking(alt, az, roll)
            near(alt, a.altAz.altDeg, 0.01, "alt=$alt az=$az roll=$roll")
            nearAz(az, a.altAz.azDeg, 0.01, "alt=$alt az=$az roll=$roll")
            near(roll, a.rollDeg, 0.01, "крен")
            // правая тройка: right × up = −forward (на зрителя)
            nearVec(a.forward * -1.0, a.right.cross(a.up), 1e-9)
        }
    }

    @Test
    fun androidPortraitDeviceAxesConvention() {
        // Телефон вертикально, экраном к пользователю, задняя камера смотрит на север по горизонту:
        // X устройства → восток, Y → вверх, Z (из экрана) → юг. Столбцы R — образы осей устройства.
        val r = Mat3.fromColumns(Vec3.EAST, Vec3.UP, Vec3(0.0, -1.0, 0.0)).toFloatArray()
        val a = Orientation.axes(r, 0, 0.0)
        nearVec(Vec3.NORTH, a.forward)
        nearVec(Vec3.UP, a.up)
        nearVec(Vec3.EAST, a.right)
        near(0.0, a.rollDeg, 1e-9)
    }

    @Test
    fun accepts4x4RotationMatrix() {
        val r9 = Orientation.rotationLookingAt(33.0, 211.0, 7.0)
        val r16 = FloatArray(16)
        for (i in 0..2) for (j in 0..2) r16[i * 4 + j] = r9[i * 3 + j]
        r16[15] = 1f
        val a = Orientation.axes(r9, 0, 3.0)
        val b = Orientation.axes(r16, 0, 3.0)
        nearVec(a.forward, b.forward, 1e-7)
        nearVec(a.up, b.up, 1e-7)
    }

    @Test
    fun onTargetWhenLookingAtTarget() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt, az), alt, az)
            assertEquals(GuidanceState.ON_TARGET, g.state, "alt=$alt az=$az")
            assertEquals("В цели — зафиксируйте штатив", g.text)
            near(0.0, g.separationDeg, 1e-3)
        }
    }

    @Test
    fun turnRight20() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt, az), alt, az + 20.0)
            near(20.0, g.deltaAzDeg, 0.01, "alt=$alt az=$az")
            near(0.0, g.deltaAltDeg, 0.01)
            assertTrue(g.text.startsWith("Поверните вправо на 20°"), g.text)
            assertTrue(g.state == GuidanceState.IN_VIEW || g.state == GuidanceState.OFF_VIEW, "${g.state}")
            assertTrue(cos(g.arrowAngleRad) > 0.9, "стрелка вправо: ${g.arrowAngleRad}")
        }
    }

    @Test
    fun turnLeft20() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt, az), alt, az - 20.0)
            near(-20.0, g.deltaAzDeg, 0.01)
            assertTrue(g.text.startsWith("Поверните влево на 20°"), g.text)
            assertTrue(cos(g.arrowAngleRad) < -0.9, "стрелка влево: ${g.arrowAngleRad}")
        }
    }

    @Test
    fun targetLowerBy15() = ru {
        for (az in azimuths) for (alt in altitudes) {
            // камера на 15° выше цели
            val g = guide(looking(alt + 15.0, az), alt, az)
            near(-15.0, g.deltaAltDeg, 0.01)
            assertEquals("Опустите на 15°", g.text)
            assertTrue(sin(g.arrowAngleRad) > 0.9, "стрелка вниз (y вниз): ${g.arrowAngleRad}")
        }
    }

    @Test
    fun targetHigherBy15() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt - 15.0, az), alt, az)
            assertEquals("Поднимите на 15°", g.text)
            assertTrue(sin(g.arrowAngleRad) < -0.9, "стрелка вверх: ${g.arrowAngleRad}")
        }
    }

    @Test
    fun combinedTurnAndRaise() = ru {
        val g = guide(looking(30.0, 100.0), 42.0, 119.0)
        assertEquals("Поверните вправо на 19°, поднимите на 12°", g.text)
        // цель справа и выше: стрелка в правой верхней четверти (y экрана вниз)
        assertTrue(cos(g.arrowAngleRad) > 0 && sin(g.arrowAngleRad) < 0, "${g.arrowAngleRad}")
    }

    @Test
    fun turnLeftAndLower() = ru {
        val g = guide(looking(40.0, 10.0), 33.0, 355.0)
        assertEquals("Поверните влево на 15°, опустите на 7°", g.text)
    }

    @Test
    fun azimuthWrapAroundNorth() = ru {
        val g = guide(looking(20.0, 350.0), 20.0, 5.0)
        near(15.0, g.deltaAzDeg, 0.01)
        assertTrue(g.text.startsWith("Поверните вправо на 15°"), g.text)
    }

    @Test
    fun targetBehind() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt, az), alt, az + 180.0)
            assertEquals(GuidanceState.BEHIND, g.state, "alt=$alt az=$az")
            assertEquals("Цель за спиной — развернитесь", g.text)
            // стрелка показывает сторону разворота (по горизонтали экрана), а не «через зенит»
            assertTrue(abs(cos(g.arrowAngleRad)) > 0.9, "${g.arrowAngleRad}")
        }
        val right = guide(looking(10.0, 0.0), 10.0, 160.0)
        assertEquals(GuidanceState.BEHIND, right.state)
        assertTrue(cos(right.arrowAngleRad) > 0.9, "разворот вправо: ${right.arrowAngleRad}")
        val left = guide(looking(10.0, 0.0), 10.0, 200.0)
        assertTrue(cos(left.arrowAngleRad) < -0.9, "разворот влево: ${left.arrowAngleRad}")
    }

    @Test
    fun turnAroundArrowDoesNotFlipNear180() = ru {
        val cam = looking(10.0, 0.0)
        // без подсказки сторона следует знаку: 178° — вправо, 182° — влево
        assertEquals(true, guide(cam, 10.0, 178.0).turnRight)
        assertEquals(false, guide(cam, 10.0, 182.0).turnRight)
        // дрожание около 180° не меняет выбранную сторону
        var hint: Boolean? = null
        for (az in listOf(178.0, 183.0, 176.0, 185.0, 179.0, 181.0)) {
            val g = Guide.compute(cam, Spherical.enu(10.0, az), portrait, 1.0, turnRightHint = hint)
            if (hint == null) hint = g.turnRight
            assertEquals(true, g.turnRight, "az=$az")
            assertTrue(cos(g.arrowAngleRad) > 0.9, "стрелка вправо при az=$az")
        }
        // ушла далеко от 180° — сторона по знаку
        val far = Guide.compute(cam, Spherical.enu(10.0, 215.0), portrait, 1.0, turnRightHint = true)
        assertEquals(false, far.turnRight)
        // не «за спиной» — стороны разворота нет
        assertNull(guide(cam, 10.0, 100.0).turnRight)
    }

    @Test
    fun sideTargetIsNotBehind() = ru {
        val g = guide(looking(10.0, 0.0), 10.0, 100.0)
        assertEquals(GuidanceState.OFF_VIEW, g.state)
        assertTrue(g.text.startsWith("Поверните вправо на 100°"), g.text)
        assertTrue(cos(g.arrowAngleRad) > 0.9)
    }

    @Test
    fun belowHorizon() = ru {
        for (az in azimuths) for (alt in altitudes) {
            val g = guide(looking(alt, az), -5.0, az + 30.0)
            assertEquals(GuidanceState.BELOW_HORIZON, g.state)
            assertEquals("Цель под горизонтом", g.text)
        }
        // даже если камера смотрит прямо на неё
        assertEquals(GuidanceState.BELOW_HORIZON, guide(looking(-5.0, 40.0), -5.0, 40.0).state)
    }

    @Test
    fun nearZenithFollowArrow() = ru {
        val g = guide(looking(85.0, 200.0), 71.0, 200.0)
        assertEquals("Ведите по стрелке, ещё 14°", g.text)
        assertNull(g.level, "у зенита уровень не показывается")
        // у зенита нет «за спиной»
        val back = guide(looking(85.0, 200.0), 20.0, 20.0)
        assertTrue(back.state != GuidanceState.BEHIND)
        assertTrue(back.text.startsWith("Ведите по стрелке, ещё "), back.text)
    }

    @Test
    fun inViewWhenProjectedInsideScreen() = ru {
        val g = guide(looking(30.0, 100.0), 34.0, 103.0)
        assertEquals(GuidanceState.IN_VIEW, g.state)
        assertTrue(g.text.startsWith("Поверните вправо на 3°"), g.text)
    }

    @Test
    fun almostOnTargetStillGivesAction() = ru {
        val g = guide(looking(30.0, 100.0), 30.3, 100.2, onTarget = 0.2)
        assertTrue(g.state == GuidanceState.IN_VIEW)
        assertTrue(g.text.endsWith("на 1°"), g.text)
    }

    @Test
    fun onTargetHysteresis() {
        val axes = looking(30.0, 100.0)
        val t = Spherical.enu(30.0, 101.5) // ≈ 1.3° от центра
        assertTrue(Guide.compute(axes, t, portrait, 1.0).state != GuidanceState.ON_TARGET)
        assertEquals(GuidanceState.ON_TARGET, Guide.compute(axes, t, portrait, 1.0, wasOnTarget = true).state)
        assertTrue(Guide.compute(axes, Spherical.enu(30.0, 103.0), portrait, 1.0, wasOnTarget = true).state != GuidanceState.ON_TARGET)
    }

    @Test
    fun onTargetThreshold() {
        near(1.0, Guide.onTargetThresholdDeg(10.0), 1e-12)
        near(2.0, Guide.onTargetThresholdDeg(40.0), 1e-12)
    }

    @Test
    fun levelInstruction() = ru {
        val g = guide(looking(20.0, 50.0, roll = 10.0), 20.0, 50.0)
        assertEquals("Выровняйте: поверните по часовой на 10°", g.level)
        near(10.0, g.rollDeg, 0.01)
        assertEquals(
            "Выровняйте: поверните против часовой на 4°",
            guide(looking(20.0, 50.0, roll = -4.0), 25.0, 50.0).level,
        )
        assertNull(guide(looking(20.0, 50.0, roll = 1.0), 20.0, 50.0).level)
        assertNull(guide(looking(78.0, 50.0, roll = 10.0), 70.0, 50.0).level, "при |высоте| ≥ 75° уровень не нужен")
        assertNotNull(guide(looking(60.0, 50.0, roll = 10.0), 60.0, 50.0).level)
    }

    /**
     * Знак крена: положительный крен — телефон повёрнут против часовой стрелки (если смотреть на экран),
     * правый край выше. Поворот телефона по часовой (для смотрящего на экран — отрицательный угол вокруг +Z
     * устройства) уменьшает крен; подсказка просит именно такой поворот.
     */
    @Test
    fun levelInstruction_clockwiseRotationReducesRoll() = ru {
        for (alt in listOf(0.0, 20.0, 60.0)) {
            val level = Mat3.fromFloatArray(Orientation.rotationLookingAt(alt, 140.0))
            // поворот телефона против часовой на 6° вокруг собственной оси Z (смотрит на пользователя)
            val ccw = (level * Mat3.axisAngle(Vec3.UP, 6.0)).toFloatArray()
            val a = Orientation.axes(ccw, 0, 0.0)
            near(6.0, a.rollDeg, 1e-4, "alt=$alt")
            val g = Guide.compute(a, a.forward, portrait, 1.0)
            assertEquals("Выровняйте: поверните по часовой на 6°", g.level)
            // выполняем подсказку: по часовой на 6° → крен 0
            val fixed = (Mat3.fromFloatArray(ccw) * Mat3.axisAngle(Vec3.UP, -6.0)).toFloatArray()
            near(0.0, Orientation.axes(fixed, 0, 0.0).rollDeg, 1e-4)
            // малый поворот по часовой монотонно уменьшает крен
            val bit = (Mat3.fromFloatArray(ccw) * Mat3.axisAngle(Vec3.UP, -1.0)).toFloatArray()
            near(5.0, Orientation.axes(bit, 0, 0.0).rollDeg, 1e-4)
        }
    }

    @Test
    fun declinationShiftsTrueAzimuth() {
        val r = Orientation.rotationLookingAt(30.0, 100.0)
        nearAz(107.0, Orientation.axes(r, 0, 7.0).altAz.azDeg, 1e-6)
        nearAz(93.0, Orientation.axes(r, 0, -7.0).altAz.azDeg, 1e-6)
        near(30.0, Orientation.axes(r, 0, 7.0).altAz.altDeg, 1e-6)
        // калибровка применяется после склонения
        nearAz(110.0, Orientation.axes(r, 0, 7.0, Mat3.rotZ(3.0)).altAz.azDeg, 1e-6)
    }

    /**
     * Поворот экрана: Display.getRotation() = ROTATION_90 — телефон повёрнут на 90° против часовой
     * (смотря на экран): верх экрана — +X устройства, право экрана — −Y устройства.
     */
    @Test
    fun displayRotation90_landscapeLevel() = ru {
        val alt = 30.0
        val az = 120.0
        val lvl = looking(alt, az)
        // столбцы R — образы осей устройства: X → верх кадра, Y → влево, Z → назад
        val r = Mat3.fromColumns(lvl.up, lvl.right * -1.0, lvl.forward * -1.0).toFloatArray()
        val a = Orientation.axes(r, 90, 0.0)
        nearVec(lvl.forward, a.forward)
        nearVec(lvl.up, a.up)
        nearVec(lvl.right, a.right)
        near(0.0, a.rollDeg, 1e-6)
        // тот же телефон, если считать экран портретным: крен +90° (повёрнут против часовой)
        near(90.0, Orientation.axes(r, 0, 0.0).rollDeg, 1e-6)

        val landscape = ScreenCamera(2400f, 1080f, 1800f)
        val g = Guide.compute(a, Spherical.enu(alt, az + 10.0), landscape, 1.0)
        assertTrue(cos(g.arrowAngleRad) > 0.9, "цель справа по экрану: ${g.arrowAngleRad}")
        assertTrue(g.text.startsWith("Поверните вправо на 10°"), g.text)
        assertNull(g.level)
        val p = assertNotNull(Projection.project(a, landscape, Spherical.enu(alt, az + 10.0)))
        assertTrue(p.x > 1200f && abs(p.y - 540f) < 120f, "$p")
        val up = Guide.compute(a, Spherical.enu(alt + 8.0, az), landscape, 1.0)
        assertTrue(sin(up.arrowAngleRad) < -0.9, "цель выше: стрелка вверх ${up.arrowAngleRad}")
    }

    @Test
    fun displayRotation180And270() {
        val lvl = looking(25.0, 300.0)
        // 270: телефон повёрнут по часовой: верх экрана — −X устройства, право — +Y
        val r270 = Mat3.fromColumns(lvl.up * -1.0, lvl.right, lvl.forward * -1.0).toFloatArray()
        val a270 = Orientation.axes(r270, 270, 0.0)
        nearVec(lvl.up, a270.up)
        nearVec(lvl.right, a270.right)
        near(-90.0, Orientation.axes(r270, 0, 0.0).rollDeg, 1e-6)
        // 180: вверх ногами: верх экрана — −Y, право — −X
        val r180 = Mat3.fromColumns(lvl.right * -1.0, lvl.up * -1.0, lvl.forward * -1.0).toFloatArray()
        val a180 = Orientation.axes(r180, 180, 0.0)
        nearVec(lvl.up, a180.up)
        nearVec(lvl.right, a180.right)
        near(180.0, abs(Orientation.axes(r180, 0, 0.0).rollDeg), 1e-6)
        // обратная задача согласована для всех поворотов экрана
        for (rot in listOf(0, 90, 180, 270)) {
            val a = looking(25.0, 300.0, roll = 12.0, rot = rot)
            near(12.0, a.rollDeg, 1e-6, "rot=$rot")
            nearAz(300.0, a.altAz.azDeg, 1e-6)
        }
    }

    @Test
    fun southernHemisphere() = ru {
        // Сидней (−34°): камера на юг (az 180, alt 30), цель az 200 — справа (к западу)
        val g = guide(looking(30.0, 180.0), 30.0, 200.0)
        assertTrue(g.text.startsWith("Поверните вправо на 20°"), g.text)
        assertTrue(cos(g.arrowAngleRad) > 0.9)

        // реальная звезда: Акрукс (α Cru) из Сиднея — незаходящая
        val sky = SkyModel(GeoLocation(-33.87, 151.21))
        val enu = sky.frame(Instant.parse("2026-12-14T12:00:00Z")).enu(186.6496, -63.0991)
        val aa = Spherical.altAz(enu)
        assertTrue(aa.altDeg > 5.0, "Акрукс над горизонтом: $aa")
        assertTrue(aa.azDeg > 90.0 && aa.azDeg < 270.0, "Акрукс в южной половине неба: $aa")
        val right = Guide.compute(looking(aa.altDeg, aa.azDeg - 20.0), enu, portrait, 1.0)
        assertTrue(right.text.startsWith("Поверните вправо на 20°"), right.text)
        val up = Guide.compute(looking(aa.altDeg - 10.0, aa.azDeg), enu, portrait, 1.0)
        assertEquals("Поднимите на 10°", up.text)
        assertEquals(GuidanceState.ON_TARGET, Guide.compute(looking(aa.altDeg, aa.azDeg), enu, portrait, 1.0).state)
    }

    @Test
    fun englishTexts() = L10n.with(Lang.EN) {
        val axes = looking(30.0, 100.0)
        assertEquals("Turn right 19°, raise 12°", guide(axes, 42.0, 119.0).text)
        assertEquals("Turn left 15°, lower 7°", guide(looking(40.0, 10.0), 33.0, 355.0).text)
        assertEquals("Raise 15°", guide(looking(15.0, 10.0), 30.0, 10.0).text)
        assertEquals("On target — lock the tripod", guide(axes, 30.0, 100.0).text)
        assertEquals("Target is behind you — turn around", guide(axes, 30.0, 280.0).text)
        assertEquals("Target is below the horizon", guide(axes, -5.0, 100.0).text)
        assertEquals("Follow the arrow, 14° to go", guide(looking(85.0, 200.0), 71.0, 200.0).text)
        assertEquals("Level the phone: rotate clockwise 4°", guide(looking(20.0, 50.0, roll = 4.0), 20.0, 50.0).level)
        assertEquals("Level the phone: rotate counterclockwise 4°", guide(looking(20.0, 50.0, roll = -4.0), 20.0, 50.0).level)
    }

    @Test
    fun ukrainianTexts() = L10n.with(Lang.UK) {
        val axes = looking(30.0, 100.0)
        assertEquals("Поверніть праворуч на 19°, підніміть на 12°", guide(axes, 42.0, 119.0).text)
        assertEquals("Поверніть ліворуч на 15°, опустіть на 7°", guide(looking(40.0, 10.0), 33.0, 355.0).text)
        assertEquals("Опустіть на 15°", guide(looking(45.0, 10.0), 30.0, 10.0).text)
        assertEquals("У цілі — зафіксуйте штатив", guide(axes, 30.0, 100.0).text)
        assertEquals("Ціль позаду — розверніться", guide(axes, 30.0, 280.0).text)
        assertEquals("Ціль під горизонтом", guide(axes, -5.0, 100.0).text)
        assertEquals("Ведіть за стрілкою, ще 14°", guide(looking(85.0, 200.0), 71.0, 200.0).text)
        assertEquals("Вирівняйте: поверніть за годинниковою на 4°", guide(looking(20.0, 50.0, roll = 4.0), 20.0, 50.0).level)
        assertEquals("Вирівняйте: поверніть проти годинникової на 4°", guide(looking(20.0, 50.0, roll = -4.0), 20.0, 50.0).level)
    }

    @Test
    fun textFollowsLanguageSwitch() {
        val axes = looking(30.0, 100.0)
        val t = Spherical.enu(30.0, 120.0)
        val en = L10n.with(Lang.EN) { Guide.compute(axes, t, portrait, 1.0).text }
        val ru = L10n.with(Lang.RU) { Guide.compute(axes, t, portrait, 1.0).text }
        val uk = L10n.with(Lang.UK) { Guide.compute(axes, t, portrait, 1.0).text }
        assertEquals("Turn right 20°", en)
        assertEquals("Поверните вправо на 20°", ru)
        assertEquals("Поверніть праворуч на 20°", uk)
    }
}
