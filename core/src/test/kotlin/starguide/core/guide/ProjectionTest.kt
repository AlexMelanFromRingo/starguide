package starguide.core.guide

import starguide.core.math.Angles
import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ProjectionTest {
    private fun near(expected: Double, actual: Double, eps: Double, msg: String = "") =
        assertTrue(abs(expected - actual) < eps, "$msg ожидалось $expected, получено $actual")

    private fun looking(alt: Double, az: Double, roll: Double = 0.0, rot: Int = 0): CameraAxes =
        Orientation.axes(Orientation.rotationLookingAt(alt, az, roll, rot), rot, 0.0)

    /** Вертикальное поле (короткая сторона) матрицы с соотношением сторон [aspect] при длинной стороне [hFov]. */
    private fun shortFov(hFov: Double, aspect: Double) = Math.toDegrees(2 * atan(tan(Math.toRadians(hFov / 2)) / aspect))

    /** Направление, отклонённое от оси камеры на [deg] в сторону [dir] (единичный вектор в плоскости экрана). */
    private fun offAxis(axes: CameraAxes, dir: Vec3, deg: Double): Vec3 {
        val a = Math.toRadians(deg)
        return axes.forward * cos(a) + dir * sin(a)
    }

    @Test
    fun centreIsForward() {
        val axes = looking(37.0, 251.0, 8.0)
        val cam = ScreenCamera(1080f, 2400f, 1700f)
        val p = assertNotNull(Projection.project(axes, cam, axes.forward))
        near(540.0, p.x.toDouble(), 1e-3)
        near(1200.0, p.y.toDouble(), 1e-3)
        val v = Projection.unproject(axes, cam, ScreenPoint(540f, 1200f))
        assertTrue(Angles.separationDeg(v, axes.forward) < 1e-6)
    }

    @Test
    fun screenAxesDirections() {
        val axes = looking(20.0, 60.0)
        val cam = ScreenCamera(1080f, 2400f, 1700f)
        val right = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, 5.0)))
        assertTrue(right.x > 540f && abs(right.y - 1200f) < 1e-2f, "вправо: $right")
        val up = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, 5.0)))
        assertTrue(up.y < 1200f && abs(up.x - 540f) < 1e-2f, "вверх — к меньшим y: $up")
        // объект выше по высоте — выше на экране; восточнее (больше азимут) — правее
        val higher = assertNotNull(Projection.project(axes, cam, Spherical.enu(25.0, 60.0)))
        assertTrue(higher.y < 1200f)
        val east = assertNotNull(Projection.project(axes, cam, Spherical.enu(20.0, 65.0)))
        assertTrue(east.x > 540f)
    }

    @Test
    fun behindCameraIsNull() {
        val axes = looking(10.0, 0.0)
        val cam = ScreenCamera(1080f, 2400f, 1700f)
        assertNull(Projection.project(axes, cam, axes.forward * -1.0))
        assertNull(Projection.project(axes, cam, offAxis(axes, axes.right, 89.0)))
        assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, 85.0)))
        assertNull(Projection.project(axes, cam, Vec3.ZERO))
    }

    @Test
    fun roundTrip() {
        val axes = looking(52.0, 17.0, -13.0)
        val cam = ScreenCamera(1080f, 2400f, 1650f)
        for (alt in listOf(30.0, 45.0, 60.0, 75.0)) for (az in listOf(-20.0, 0.0, 17.0, 40.0)) {
            val v = Spherical.enu(alt, az)
            val p = Projection.project(axes, cam, v) ?: continue
            val back = Projection.unproject(axes, cam, p)
            assertTrue(Angles.separationDeg(v, back) < 1e-4, "alt=$alt az=$az: ${Angles.separationDeg(v, back)}")
            near(1.0, back.norm(), 1e-9)
        }
    }

    /** Экран 9:20 и матрица 4:3: FILL_CENTER заполняет высоту, длинная сторона матрицы — ровно по вертикали. */
    @Test
    fun fillCenterTallScreen() {
        val hFov = 70.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val w = 1080f
        val h = 2400f
        val f = Projection.focalPxForView(hFov, vFov, w, h)
        near(h / (2 * tan(Math.toRadians(hFov / 2))), f.toDouble(), 0.01)
        val cam = ScreenCamera(w, h, f)
        val axes = looking(0.0, 0.0)
        val top = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, hFov / 2)))
        near(0.0, top.y.toDouble(), 2.0, "верхний край")
        val bottom = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, -hFov / 2)))
        near(h.toDouble(), bottom.y.toDouble(), 2.0, "нижний край")
        // по горизонтали кадр обрезан: край короткой стороны матрицы — за экраном
        val side = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, vFov / 2)))
        assertTrue(side.x > w + 50f, "обрезка по бокам: $side")
    }

    /** Экран 3:4 (портрет) и матрица 4:3: кадр совпадает с экраном, оба края на месте. */
    @Test
    fun fillCenterMatchingAspect() {
        val hFov = 66.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val w = 1536f
        val h = 2048f
        val cam = ScreenCamera(w, h, Projection.focalPxForView(hFov, vFov, w, h))
        val axes = looking(30.0, 200.0)
        val top = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, hFov / 2)))
        near(0.0, top.y.toDouble(), 2.0)
        val right = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, vFov / 2)))
        near(w.toDouble(), right.x.toDouble(), 2.0)
    }

    /** Широкий экран 4:3 (альбомный вид): FILL_CENTER заполняет ширину короткой стороной матрицы, верх/низ обрезаны. */
    @Test
    fun fillCenterWideView() {
        val hFov = 70.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val w = 1600f
        val h = 1200f
        val f = Projection.focalPxForView(hFov, vFov, w, h)
        near(w / (2 * tan(Math.toRadians(vFov / 2))), f.toDouble(), 0.01)
        val cam = ScreenCamera(w, h, f)
        val axes = looking(10.0, 90.0)
        val right = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, vFov / 2)))
        near(w.toDouble(), right.x.toDouble(), 2.0)
        val left = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, -vFov / 2)))
        near(0.0, left.x.toDouble(), 2.0)
        val top = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, hFov / 2)))
        assertTrue(top.y < -50f, "обрезка сверху: $top")
    }

    /** Матрица 16:9 на экране 9:20: снова по высоте. Порядок полей (длинная/короткая) не важен. */
    @Test
    fun fillCenterSixteenByNine() {
        val hFov = 75.0
        val vFov = shortFov(hFov, 16.0 / 9.0)
        val a = Projection.focalPxForView(hFov, vFov, 1080f, 2400f)
        val b = Projection.focalPxForView(vFov, hFov, 1080f, 2400f)
        near(a.toDouble(), b.toDouble(), 1e-3)
        val cam = ScreenCamera(1080f, 2400f, a)
        val axes = looking(45.0, 10.0)
        val top = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, hFov / 2)))
        near(0.0, top.y.toDouble(), 2.0)
    }

    /**
     * Альбомный дисплей (Android 16 на экранах ≥ 600 dp не держит портрет): поворот 90°, вид 2400×1080, матрица 4:3.
     * PreviewView кладёт длинную сторону кадра по горизонтали: FILL_CENTER заполняет ширину длинным полем, верх и низ
     * обрезаны. Проекция и обратная проекция согласованы.
     */
    @Test
    fun displayRotation90LandscapeFillCenter() {
        val hFov = 70.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val w = 2400f
        val h = 1080f
        val f = Projection.focalPxForView(hFov, vFov, w, h, landscapeDisplay = true)
        near(w / (2 * tan(Math.toRadians(hFov / 2))), f.toDouble(), 0.01)
        val cam = ScreenCamera(w, h, f)
        val axes = looking(20.0, 150.0, rot = 90)
        val right = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.right, hFov / 2)))
        near(w.toDouble(), right.x.toDouble(), 2.0, "правый край — край длинной стороны")
        near(h / 2.0, right.y.toDouble(), 1.0)
        val top = assertNotNull(Projection.project(axes, cam, offAxis(axes, axes.up, vFov / 2)))
        assertTrue(top.y < -50f, "обрезка сверху: $top")
        for (q in listOf(ScreenPoint(0f, 0f), ScreenPoint(w, h), ScreenPoint(300f, 900f))) {
            val q2 = assertNotNull(Projection.project(axes, cam, Projection.unproject(axes, cam, q)))
            assertTrue(abs(q.x - q2.x) < 0.05f && abs(q.y - q2.y) < 0.05f, "$q → $q2")
        }
    }

    /**
     * Один и тот же телефон в одной позе: звезда на краю длинной стороны матрицы (вдоль +Y устройства) в портрете
     * видна у верхнего края экрана, а после поворота дисплея на 90° (верх экрана — +X устройства, право — −Y) — у левого.
     * Раньше в приложение шёл поворот 0 и портретная формула: в альбоме метки уезжали на 90° и мимо масштаба.
     */
    @Test
    fun samePoseSameStarPortraitTopBecomesLandscapeLeft() {
        val hFov = 66.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val r = Orientation.rotationLookingAt(35.0, 210.0, 0.0, 0)
        val portrait = Orientation.axes(r, 0, 0.0)
        val landscape = Orientation.axes(r, 90, 0.0)
        // одна и та же ось камеры
        assertTrue(Angles.separationDeg(portrait.forward, landscape.forward) < 1e-9)
        // направление: от оси камеры к +Y устройства на половину длинного поля
        val deviceY = portrait.up
        val star = offAxis(portrait, deviceY, hFov / 2)
        val pCam = ScreenCamera(1080f, 2400f, Projection.focalPxForView(hFov, vFov, 1080f, 2400f))
        val p = assertNotNull(Projection.project(portrait, pCam, star))
        near(0.0, p.y.toDouble(), 2.0, "портрет: у верхнего края")
        near(540.0, p.x.toDouble(), 1.0)
        val lCam = ScreenCamera(2400f, 1080f, Projection.focalPxForView(hFov, vFov, 2400f, 1080f, landscapeDisplay = true))
        val l = assertNotNull(Projection.project(landscape, lCam, star))
        near(0.0, l.x.toDouble(), 2.0, "альбом (90°): у левого края")
        near(540.0, l.y.toDouble(), 1.0)
        // с портретной формулой в альбоме звезда оказалась бы далеко за краем
        val wrong = ScreenCamera(2400f, 1080f, Projection.focalPxForView(hFov, vFov, 2400f, 1080f))
        val w = assertNotNull(Projection.project(landscape, wrong, star))
        assertTrue(w.x < -100f, "портретная формула в альбоме: $w")
    }

    @Test
    fun zoomAndFovScale() {
        val hFov = 70.0
        val vFov = shortFov(hFov, 4.0 / 3.0)
        val f1 = Projection.focalPxForView(hFov, vFov, 1080f, 2400f)
        val f2 = Projection.focalPxForView(hFov, vFov, 1080f, 2400f, zoom = 2.0)
        near(2.0 * f1, f2.toDouble(), 0.01)
        val fs = Projection.focalPxForView(hFov, vFov, 1080f, 2400f, fovScale = 1.1)
        near(f1 / 1.1, fs.toDouble(), 0.01)
    }

    @Test
    fun onScreenCheck() {
        val cam = ScreenCamera(1000f, 2000f, 1500f)
        assertTrue(Projection.isOnScreen(cam, ScreenPoint(0f, 0f)))
        assertTrue(Projection.isOnScreen(cam, ScreenPoint(1000f, 2000f)))
        assertTrue(!Projection.isOnScreen(cam, ScreenPoint(-1f, 10f)))
        assertTrue(!Projection.isOnScreen(cam, ScreenPoint(10f, 2001f)))
    }

    /** Случайный поворот (равномерный кватернион), row-major 9, как у Android. */
    private fun randomRotation(rnd: Random): FloatArray {
        var x: Double
        var y: Double
        var z: Double
        var w: Double
        do {
            x = rnd.nextDouble(-1.0, 1.0); y = rnd.nextDouble(-1.0, 1.0)
            z = rnd.nextDouble(-1.0, 1.0); w = rnd.nextDouble(-1.0, 1.0)
        } while (x * x + y * y + z * z + w * w !in 0.01..1.0)
        val n = sqrt(x * x + y * y + z * z + w * w)
        x /= n; y /= n; z /= n; w /= n
        return Mat3(
            doubleArrayOf(
                1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
                2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
                2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
            ),
        ).toFloatArray()
    }

    /**
     * Свойство на 200 случайных ориентациях (seed фиксирован): для случайных направлений перед камерой
     * unproject(project(v)) ≈ v, а стрелка Guide указывает из центра экрана на проекцию цели.
     */
    @Test
    fun propertyRandomOrientations() {
        val rnd = Random(20261203)
        var checkedArrows = 0
        repeat(200) { i ->
            val rot = listOf(0, 90, 180, 270)[rnd.nextInt(4)]
            val decl = rnd.nextDouble(-20.0, 20.0)
            val correction = Mat3.axisAngle(Vec3(rnd.nextDouble(-1.0, 1.0), rnd.nextDouble(-1.0, 1.0), 1.0), rnd.nextDouble(-5.0, 5.0))
            val axes = Orientation.axes(randomRotation(rnd), rot, decl, correction)
            // базис ортонормирован и правый
            near(1.0, axes.forward.norm(), 1e-9); near(1.0, axes.up.norm(), 1e-9); near(1.0, axes.right.norm(), 1e-9)
            near(0.0, axes.forward.dot(axes.up), 1e-9)
            assertTrue((axes.right.cross(axes.up) + axes.forward).norm() < 1e-9)

            val wShort = rnd.nextInt(720, 1441).toFloat()
            val hLong = wShort * rnd.nextDouble(1.3, 2.3).toFloat()
            val (w, h) = if (rot % 180 == 0) wShort to hLong else hLong to wShort
            val hFov = rnd.nextDouble(20.0, 100.0)
            val cam = ScreenCamera(w, h, Projection.focalPxForView(hFov, shortFov(hFov, 4.0 / 3.0), w, h))

            // направление перед камерой: случайное отклонение до 70° в случайную сторону
            val off = rnd.nextDouble(0.0, 70.0)
            val phi = rnd.nextDouble(0.0, 2 * Math.PI)
            val side = axes.right * cos(phi) + axes.up * sin(phi)
            val v = offAxis(axes, side, off)
            val p = assertNotNull(Projection.project(axes, cam, v), "#$i")
            val back = Projection.unproject(axes, cam, p)
            assertTrue(Angles.separationDeg(v, back) < 1e-3, "#$i: ${Angles.separationDeg(v, back)}")

            // и в обратную сторону: точка экрана → направление → та же точка
            val q = ScreenPoint(rnd.nextDouble(0.0, w.toDouble()).toFloat(), rnd.nextDouble(0.0, h.toDouble()).toFloat())
            val q2 = assertNotNull(Projection.project(axes, cam, Projection.unproject(axes, cam, q)))
            assertTrue(abs(q.x - q2.x) < 0.05f && abs(q.y - q2.y) < 0.05f, "#$i: $q → $q2")

            val g = Guide.compute(axes, v, cam, 0.5)
            val dx = p.x - w / 2.0
            val dy = p.y - h / 2.0
            if (sqrt(dx * dx + dy * dy) > 1.0) {
                val expected = atan2(dy, dx)
                val diff = abs(Angles.wrap180(Math.toDegrees(g.arrowAngleRad - expected)))
                assertTrue(diff < 0.01, "#$i: стрелка ${Math.toDegrees(g.arrowAngleRad)}°, к точке ${Math.toDegrees(expected)}°")
                checkedArrows++
            }
        }
        assertTrue(checkedArrows > 190)
    }
}
