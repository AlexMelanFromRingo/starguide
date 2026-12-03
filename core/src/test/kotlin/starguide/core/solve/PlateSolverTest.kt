package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.image.FloatImage
import starguide.core.testing.SyntheticSky
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.asin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PlateSolverTest {
    private val catalog = Catalog.default
    private val solver = PlateSolver(catalog)

    /** Кадр 1x телефона по плану: 70°, дисторсия −3 %, шум, засветка, 30 % ложных и пропущенных, горячие пиксели, след. */
    private fun phoneFrame(
        ra: Double,
        dec: Double,
        rot: Double,
        fov: Double = 70.0,
        k1: Double = -0.03,
        seed: Long = 1,
        mirrored: Boolean = false,
        snrMag: Double = 4.5,
        w: Int = 2000,
        h: Int = 1500,
        channels: Int = 1,
    ) = SyntheticSky.render(
        catalog, ra, dec, rot, fov, w, h, distortionK1 = k1, noise = 0.01, gradient = 0.05, hotPixels = 100,
        falseStars = 0.3, dropFraction = 0.3, trail = true, seed = seed, mirrored = mirrored, snrMag = snrMag, channels = channels,
    )

    private fun solvedOrFail(o: SolveOutcome): SolveResult {
        if (o is SolveOutcome.Failed) throw AssertionError("не решено: ${o.reason} (звёзд ${o.detectedStars})")
        return (o as SolveOutcome.Solved).result
    }

    private fun assertAccurate(r: SolveResult, truth: Wcs, label: String) {
        val sep = SyntheticSky.separation(r.wcs.centerRaDeg, r.wcs.centerDecDeg, truth.centerRaDeg, truth.centerDecDeg)
        val scaleErr = abs(r.wcs.scaleArcsecPerPx / truth.scaleArcsecPerPx - 1)
        println(
            "$label: %d мс, ошибка центра %.4f°, масштаба %.3f %%, СКО %.2f пикс., звёзд %d, поворот %.2f° (истина %.2f°)".format(
                r.elapsedMs, sep, scaleErr * 100, r.rmsPx, r.matches.size, r.wcs.rotationDeg, truth.rotationDeg,
            ),
        )
        assertTrue(sep < 0.1, "$label: ошибка центра $sep°")
        assertTrue(scaleErr < 0.01, "$label: ошибка масштаба ${scaleErr * 100} %")
        assertTrue(r.matches.size >= 8)
    }

    @Test
    fun orionPhoneFrame() {
        val (img, truth) = phoneFrame(83.8, -5.4, 23.0)
        val r = solvedOrFail(solver.solve(img, SolveHints(fovLongSideDeg = 70.0)))
        assertAccurate(r, truth, "Орион 70°")
        assertTrue(r.rmsPx < 1.5, "СКО ${r.rmsPx}")
        assertEquals(0.0, starguide.core.math.Angles.wrap180(r.wcs.rotationDeg - 23.0), 0.2)
        assertTrue(!r.wcs.mirrored)
        // опознанные звёзды действительно там, где их видит истинный WCS
        for (m in r.matches) {
            val p = truth.skyToPixel(m.star.raDeg, m.star.decDeg)!!
            assertTrue(kotlin.math.hypot(p.first - m.detected.x, p.second - m.detected.y) < 3.0, "${m.star.hip}")
        }
        assertTrue(r.matches.any { it.star.hip == 27989 }, "Бетельгейзе не опознана")
        assertTrue(r.elapsedMs < 3000, "время ${r.elapsedMs} мс")
    }

    @Test
    fun orionWithCandidateFovsOnly() {
        val (img, truth) = phoneFrame(83.8, -5.4, 23.0, seed = 2)
        val r = solvedOrFail(solver.solve(img, SolveHints(fovLongSideDeg = null, candidateFovsDeg = listOf(120.0, 70.0, 25.0, 14.0))))
        assertAccurate(r, truth, "Орион, перебор полей")
        assertTrue(r.elapsedMs < 3000)
    }

    @Test
    fun pleiadesTelephoto5x() {
        val (img, truth) = SyntheticSky.render(
            catalog, 56.75, 24.12, 37.0, 14.0, 2000, 1500, noise = 0.01, gradient = 0.03, hotPixels = 60,
            falseStars = 0.3, dropFraction = 0.3, trail = true, seed = 3, snrMag = 6.5,
        )
        val r = solvedOrFail(solver.solve(img, SolveHints(fovLongSideDeg = 14.0)))
        assertAccurate(r, truth, "Плеяды 14°")
        assertTrue(r.rmsPx < 1.5)
    }

    @Test
    fun mirroredFrame() {
        val (img, truth) = phoneFrame(83.8, -5.4, 23.0, seed = 4, mirrored = true)
        val r = solvedOrFail(solver.solve(img, SolveHints(fovLongSideDeg = 70.0)))
        assertAccurate(r, truth, "зеркальный")
        assertTrue(r.wcs.mirrored)
    }

    @Test
    fun randomDirections() {
        val rnd = SplittableRandom(2026)
        var solved = 0
        val times = ArrayList<Long>()
        for (i in 0 until 10) {
            val ra = rnd.nextDouble() * 360
            val dec = Math.toDegrees(asin(rnd.nextDouble() * 2 - 1))
            val rot = rnd.nextDouble() * 360
            val (img, truth) = phoneFrame(ra, dec, rot, seed = 100L + i)
            val t0 = System.nanoTime()
            val o = solver.solve(img, SolveHints(fovLongSideDeg = 70.0))
            val ms = (System.nanoTime() - t0) / 1_000_000
            times.add(ms)
            if (o is SolveOutcome.Solved) {
                // решение не должно быть ошибочным
                assertAccurate(o.result, truth, "случайное #$i (%.1f, %.1f)".format(ra, dec))
                solved++
            } else {
                println("случайное #$i (%.1f, %.1f): не решено — ${(o as SolveOutcome.Failed).reason}".format(ra, dec))
            }
            assertTrue(ms < 3000, "#$i: $ms мс")
        }
        println("Случайные направления: решено $solved из 10, время ${times.sorted()} мс")
        assertTrue(solved >= 9, "решено $solved из 10")
    }

    @Test
    fun portraitRgbAndLargeImage() {
        // портрет, RGB
        val (rgb, t1) = phoneFrame(279.2, 38.8, 280.0, seed = 5, w = 1500, h = 2000, channels = 3)
        assertAccurate(solvedOrFail(solver.solve(rgb, SolveHints(70.0))), t1, "портрет RGB (Вега)")
        // 4000×3000 — решается на уменьшенном, WCS возвращается для исходного размера
        val (big, t2) = phoneFrame(10.7, 41.3, 140.0, seed = 6, w = 4000, h = 3000)
        val r = solvedOrFail(solver.solve(big, SolveHints(70.0)))
        assertEquals(4000, r.wcs.width)
        assertAccurate(r, t2, "4000×3000 (Андромеда)")
        val p = r.wcs.skyToPixel(10.6847, 41.2687)!!
        val q = t2.skyToPixel(10.6847, 41.2687)!!
        assertTrue(kotlin.math.hypot(p.first - q.first, p.second - q.second) < 4.0, "M31: $p vs $q")
    }

    @Test
    fun brightMoonInFrameStillSolves() {
        val (img, truth) = phoneFrame(83.8, -5.4, 23.0, seed = 7)
        SyntheticSky.addMoon(img, 1500.0, 400.0, 18.0, haloAmp = 0.4)
        assertAccurate(solvedOrFail(solver.solve(img, SolveHints(70.0))), truth, "Орион с Луной")
    }

    @Test
    fun noiseWithoutStarsFailsFast() = L10n.with(Lang.RU) {
        val img = FloatImage(2000, 1500, 1).also { it.data.fill(0.1f) }
        SyntheticSky.addNoise(img, 0.01, 9)
        val t0 = System.nanoTime()
        val o = solver.solve(img, SolveHints(null, candidateFovsDeg = listOf(120.0, 70.0, 25.0, 14.0)))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val f = assertIs<SolveOutcome.Failed>(o)
        println("Шум: ${f.reason}, $ms мс")
        assertTrue(ms < 3000)
        assertTrue(f.reason.startsWith("Мало звёзд") || f.reason.startsWith("Кадр пустой"), f.reason)
    }

    @Test
    fun garbageInputsGiveClearFailures() = L10n.with(Lang.RU) {
        // чёрный кадр
        val black = assertIs<SolveOutcome.Failed>(solver.solve(FloatImage(1200, 900, 1), SolveHints(70.0)))
        assertEquals(SolveFailure.EMPTY, black.kind)
        assertEquals("Кадр пустой: звёзды не найдены", black.reason)
        // Луна на весь кадр
        val moon = FloatImage(1200, 900, 1).also { it.data.fill(0.05f) }
        SyntheticSky.addMoon(moon, 600.0, 450.0, 500.0, haloAmp = 0.9)
        val m = assertIs<SolveOutcome.Failed>(solver.solve(moon, SolveHints(70.0)))
        assertEquals(SolveFailure.OVEREXPOSED, m.kind)
        assertTrue(m.reason.startsWith("Кадр пересвечен"), m.reason)
        // одна звезда
        val one = FloatImage(1200, 900, 1).also { it.data.fill(0.05f) }
        SyntheticSky.addGaussian(one, 600.0, 450.0, 0.8, 1.3)
        SyntheticSky.addNoise(one, 0.005, 1)
        val s = assertIs<SolveOutcome.Failed>(solver.solve(one, SolveHints(70.0)))
        assertEquals(SolveFailure.TOO_FEW_STARS, s.kind)
        assertEquals(1, s.detectedStars)
        assertEquals("Мало звёзд: найдено 1, нужно хотя бы 8", s.reason)
        // крошечный кадр и NaN
        assertIs<SolveOutcome.Failed>(solver.solve(FloatImage(8, 8, 1), SolveHints(70.0)))
        val nan = FloatImage(500, 400, 1).also { it.data.fill(Float.NaN) }
        assertIs<SolveOutcome.Failed>(solver.solve(nan, SolveHints(70.0)))
        // бессмысленные подсказки
        val (img, _) = phoneFrame(83.8, -5.4, 23.0, seed = 8, w = 1000, h = 750)
        val bad = assertIs<SolveOutcome.Failed>(solver.solve(img, SolveHints(-5.0, candidateFovsDeg = listOf(Double.NaN, 400.0))))
        assertEquals(SolveFailure.BAD_INPUT, bad.kind)
    }

    @Test
    fun englishAndUkrainianReasons() {
        val one = FloatImage(300, 200, 1)
        L10n.with(Lang.EN) {
            assertEquals("The frame is empty: no stars found", (solver.solve(one, SolveHints(70.0)) as SolveOutcome.Failed).reason)
        }
        L10n.with(Lang.UK) {
            assertEquals("Кадр порожній: зірок не знайдено", (solver.solve(one, SolveHints(70.0)) as SolveOutcome.Failed).reason)
        }
    }

    @Test
    fun unknownPatternTimesOutOrFailsWithoutWrongAnswer() = L10n.with(Lang.RU) {
        // 80 случайных «звёзд» — рисунок, которого нет на небе
        val rnd = SplittableRandom(77)
        val img = FloatImage(2000, 1500, 1).also { it.data.fill(0.05f) }
        repeat(80) {
            SyntheticSky.addGaussian(img, 20 + rnd.nextDouble() * 1960, 20 + rnd.nextDouble() * 1460, 0.05 + rnd.nextDouble() * 0.6, 1.2)
        }
        SyntheticSky.addNoise(img, 0.01, 3)
        val t0 = System.nanoTime()
        val o = solver.solve(img, SolveHints(null, timeoutMs = 1500))
        val ms = (System.nanoTime() - t0) / 1_000_000
        val f = assertIs<SolveOutcome.Failed>(o, "случайный рисунок «опознан»")
        println("Случайный рисунок: ${f.reason}, $ms мс")
        assertTrue(f.kind == SolveFailure.TIMEOUT || f.kind == SolveFailure.NO_MATCH)
        assertTrue(ms < 2500, "лимит времени не соблюдён: $ms мс")
        if (f.kind == SolveFailure.TIMEOUT) assertEquals("Не удалось сопоставить звёзды с атласом за отведённое время", f.reason)
    }

    @Test
    fun cancelStopsQuickly() {
        val (img, _) = phoneFrame(83.8, -5.4, 23.0, seed = 10, w = 1000, h = 750)
        val t0 = System.nanoTime()
        val o = solver.solve(img, SolveHints(70.0)) { true }
        assertEquals(SolveFailure.CANCELLED, assertIs<SolveOutcome.Failed>(o).kind)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1000)
    }

    @Test
    fun centerHintRestrictsSearch() {
        val (img, truth) = phoneFrame(83.8, -5.4, 23.0, seed = 11)
        val ok = solvedOrFail(solver.solve(img, SolveHints(70.0, centerRaDeg = 90.0, centerDecDeg = 0.0, centerRadiusDeg = 15.0)))
        assertAccurate(ok, truth, "с подсказкой направления")
        // подсказка в другой части неба — решения быть не должно
        val o = solver.solve(img, SolveHints(70.0, centerRaDeg = 270.0, centerDecDeg = 0.0, centerRadiusDeg = 10.0, timeoutMs = 3000))
        assertIs<SolveOutcome.Failed>(o)
    }
}
