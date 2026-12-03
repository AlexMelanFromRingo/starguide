package starguide.core.stack

import starguide.core.solve.DetectedStar
import java.util.SplittableRandom
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AlignerTest {
    private fun randomStars(n: Int, seed: Long, w: Double = 800.0, h: Double = 600.0): List<DetectedStar> {
        val r = SplittableRandom(seed)
        return List(n) { DetectedStar(r.nextDouble() * w, r.nextDouble() * h, 10.0 + r.nextDouble() * 1000, 0.5, 2.5, 9) }
    }

    /** Кадр = опорные звёзды под преобразованием [t] (опорный → кадр) + доля ложных. */
    private fun transformed(ref: List<DetectedStar>, t: Transform2D, falseFrac: Double, seed: Long): List<DetectedStar> {
        val r = SplittableRandom(seed)
        val moved = ref.map { s -> t.apply(s.x, s.y).let { (x, y) -> s.copy(x = x, y = y) } }
            .filter { it.x in 0.0..800.0 && it.y in 0.0..600.0 }
        val fake = List((moved.size * falseFrac).toInt()) {
            DetectedStar(r.nextDouble() * 800, r.nextDouble() * 600, 10.0 + r.nextDouble() * 1000, 0.5, 2.5, 9)
        }
        return (moved + fake).shuffled(java.util.Random(seed))
    }

    private fun rotationAbout(cx: Double, cy: Double, deg: Double, dx: Double, dy: Double): Transform2D {
        val toOrigin = Transform2D(1.0, 0.0, 0.0, 1.0, -cx, -cy)
        val rot = Transform2D.similarity(1.0, deg, 0.0, 0.0)
        val back = Transform2D(1.0, 0.0, 0.0, 1.0, cx + dx, cy + dy)
        return toOrigin.then(rot).then(back)
    }

    private fun maxResidual(ref: List<DetectedStar>, refToFrame: Transform2D, frameToRef: Transform2D): Double =
        ref.filter { s -> refToFrame.apply(s.x, s.y).let { it.first in 0.0..800.0 && it.second in 0.0..600.0 } }.maxOf { s ->
            val (fx, fy) = refToFrame.apply(s.x, s.y)
            val (bx, by) = frameToRef.apply(fx, fy)
            hypot(bx - s.x, by - s.y)
        }

    @Test
    fun recoversSmallRotationAndShift() {
        val ref = randomStars(60, 1)
        val t = rotationAbout(400.0, 300.0, 0.8, 12.3, -7.9)
        val frame = transformed(ref, t, 0.2, 2)
        val r = assertNotNull(FrameAligner.align(ref, frame))
        val res = maxResidual(ref, t, r.transform)
        assertTrue(res < 0.05, "остаток $res")
        assertTrue(r.matches >= 45, "совпадений ${r.matches}")
        assertTrue(r.rmsPx < 0.01)
        assertEquals(-0.8, r.transform.rotationDeg, 1e-6)
    }

    @Test
    fun recoversLargeRotationShiftAndAffine() {
        val ref = randomStars(80, 3)
        // поворот поля за час съёмки без гида + большой сдвиг
        val big = rotationAbout(400.0, 300.0, 25.0, 60.0, -40.0)
        val r1 = assertNotNull(FrameAligner.align(ref, transformed(ref, big, 0.3, 4)))
        assertTrue(maxResidual(ref, big, r1.transform) < 0.05)
        // лёгкая анизотропия (дисторсия по краям) — нужна аффинная модель
        val aff = Transform2D(1.004, 0.002, -0.001, 0.997, 5.0, 3.0)
        val frame = transformed(ref, aff, 0.2, 5)
        val sim = assertNotNull(FrameAligner.align(ref, frame, allowAffine = false))
        val af = assertNotNull(FrameAligner.align(ref, frame, allowAffine = true))
        assertTrue(af.rmsPx < sim.rmsPx)
        assertTrue(maxResidual(ref, aff, af.transform) < 0.05)
    }

    @Test
    fun noCommonStarsGivesNull() {
        for (seed in 10L..20L) {
            assertNull(FrameAligner.align(randomStars(50, seed), randomStars(50, seed + 100)), "случайное совмещение, seed $seed")
        }
        assertNull(FrameAligner.align(emptyList(), randomStars(10, 1)))
        assertNull(FrameAligner.align(randomStars(2, 1), randomStars(10, 1)))
    }

    @Test
    fun fewStarsDoNotCrash() {
        val ref = randomStars(5, 7)
        val t = Transform2D.similarity(1.0, 0.3, 4.0, 2.0)
        // может не найтись (слишком мало звёзд), но без исключений и без ошибочного ответа
        val r = FrameAligner.align(ref, ref.map { s -> t.apply(s.x, s.y).let { (x, y) -> s.copy(x = x, y = y) } })
        if (r != null) assertTrue(maxResidual(ref, t, r.transform) < 0.05)
    }

    @Test
    fun transformAlgebra() {
        val t = Transform2D.similarity(1.2, 33.0, 5.0, -7.0)
        val inv = t.inverse()
        val (x, y) = t.apply(10.0, 20.0)
        val (bx, by) = inv.apply(x, y)
        assertEquals(10.0, bx, 1e-9)
        assertEquals(20.0, by, 1e-9)
        assertEquals(1.2, t.scale, 1e-12)
        assertEquals(33.0, t.rotationDeg, 1e-9)
        val id = t.then(inv)
        assertEquals(1.0, id.a, 1e-12)
        assertEquals(0.0, id.tx, 1e-9)
        assertEquals(Transform2D.IDENTITY.apply(3.0, 4.0), 3.0 to 4.0)
    }
}
