package starguide.core.guide

import starguide.core.math.Angles
import starguide.core.math.Mat3
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class OrientationSmootherTest {
    private fun near(expected: Double, actual: Double, eps: Double, msg: String = "") =
        assertTrue(abs(expected - actual) < eps, "$msg ожидалось $expected, получено $actual")

    /** Угол между поворотами (градусы) по хорде: ‖A − B‖ = 2√2·sin(θ/2) — точно и у нуля, в отличие от acos(следа). */
    private fun angleBetween(a: FloatArray, b: FloatArray): Double {
        var s = 0.0
        for (i in 0..8) s += (a[i].toDouble() - b[i]) * (a[i].toDouble() - b[i])
        return Math.toDegrees(2 * asin((sqrt(s) / (2 * sqrt(2.0))).coerceAtMost(1.0)))
    }

    private fun az(r: FloatArray) = Orientation.axes(r, 0, 0.0).altAz.azDeg

    private fun assertOrthonormal(r: FloatArray) {
        val m = Mat3.fromFloatArray(r)
        val i = m * m.transpose()
        for (a in 0..2) for (b in 0..2) near(if (a == b) 1.0 else 0.0, i[a, b], 1e-5)
        near(1.0, m.row(0).dot(m.row(1).cross(m.row(2))), 1e-5)
    }

    @Test
    fun firstSamplePassesThrough() {
        val s = OrientationSmoother()
        val r = Orientation.rotationLookingAt(30.0, 120.0, 5.0)
        val out = s.update(r)
        assertEquals(9, out.size)
        assertTrue(angleBetween(out, r) < 1e-4)
    }

    @Test
    fun constantInputIsStable() {
        val s = OrientationSmoother(0.2)
        val r = Orientation.rotationLookingAt(-10.0, 300.0, -20.0)
        repeat(50) { assertTrue(angleBetween(s.update(r), r) < 1e-4) }
    }

    @Test
    fun stepConvergesMonotonically() {
        val s = OrientationSmoother(0.2)
        s.update(Orientation.rotationLookingAt(20.0, 100.0))
        val target = Orientation.rotationLookingAt(20.0, 130.0)
        var prev = 30.0
        repeat(60) {
            val out = s.update(target)
            assertOrthonormal(out)
            val d = angleBetween(out, target)
            assertTrue(d <= prev + 1e-4, "шаг $it: $d > $prev") // запас — шум float на выходе
            prev = d
        }
        assertTrue(prev < 0.01, "сошлось: $prev")
        // первый шаг — на alpha пути (slerp)
        val s2 = OrientationSmoother(0.2)
        s2.update(Orientation.rotationLookingAt(20.0, 100.0))
        near(106.0, az(s2.update(target)), 1e-3)
    }

    @Test
    fun noJumpAcrossNorth() {
        val s = OrientationSmoother(0.3)
        val a = Orientation.rotationLookingAt(10.0, 359.5)
        val b = Orientation.rotationLookingAt(10.0, 0.5)
        s.update(a)
        repeat(40) { i ->
            val out = s.update(if (i % 2 == 0) b else a)
            val d = abs(Angles.wrap180(az(out)))
            assertTrue(d < 0.6, "азимут около севера, а не около юга: ${az(out)}")
        }
    }

    @Test
    fun quaternionSignFlipDoesNotJump() {
        // поворот на ~180°: кватернионы q и −q близки по смыслу, но противоположны по знаку
        val s = OrientationSmoother(0.5)
        val a = Orientation.rotationLookingAt(0.0, 0.0, 179.9)
        val b = Orientation.rotationLookingAt(0.0, 0.0, -179.9)
        s.update(a)
        val out = s.update(b)
        assertTrue(angleBetween(out, a) < 0.25 && angleBetween(out, b) < 0.25, "середина между близкими: ${angleBetween(out, a)}")
    }

    @Test
    fun resetForgetsHistory() {
        val s = OrientationSmoother(0.1)
        s.update(Orientation.rotationLookingAt(20.0, 10.0))
        s.reset()
        val r = Orientation.rotationLookingAt(60.0, 250.0)
        assertTrue(angleBetween(s.update(r), r) < 1e-4)
    }

    @Test
    fun deterministic() {
        val inputs = (0 until 30).map { Orientation.rotationLookingAt(10.0 + it, 3.0 * it, it * 0.5) }
        val a = OrientationSmoother(0.25)
        val b = OrientationSmoother(0.25)
        val outA = inputs.map { a.update(it) }
        val outB = inputs.map { b.update(it) }
        for (i in inputs.indices) assertContentEquals(outA[i], outB[i])
    }

    @Test
    fun accepts4x4AndIgnoresInvalidSamples() {
        val s = OrientationSmoother(0.5)
        val r9 = Orientation.rotationLookingAt(30.0, 45.0)
        val r16 = FloatArray(16)
        for (i in 0..2) for (j in 0..2) r16[i * 4 + j] = r9[i * 3 + j]
        r16[15] = 1f
        assertTrue(angleBetween(s.update(r16), r9) < 1e-4)
        val bad = FloatArray(9) { Float.NaN }
        assertTrue(angleBetween(s.update(bad), r9) < 1e-4, "NaN-образец игнорируется")
        assertTrue(angleBetween(s.update(FloatArray(9)), r9) < 1e-4, "нулевая матрица игнорируется")
    }

    @Test
    fun invalidAlpha() {
        assertFailsWith<IllegalArgumentException> { OrientationSmoother(0.0) }
        assertFailsWith<IllegalArgumentException> { OrientationSmoother(1.5) }
    }
}
