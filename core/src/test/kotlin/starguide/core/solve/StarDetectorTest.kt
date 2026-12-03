package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.image.FloatImage
import starguide.core.testing.SyntheticSky
import java.util.SplittableRandom
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.system.measureNanoTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class StarDetectorTest {
    /** Кадр с [n] гауссовыми звёздами в известных местах (не ближе 25 пикс. друг к другу и 10 пикс. к краю). */
    private fun starField(w: Int, h: Int, n: Int, seed: Long, noise: Double = 0.01): Pair<FloatImage, List<Pair<Double, Double>>> {
        val rnd = SplittableRandom(seed)
        val img = FloatImage(w, h, 1)
        for (y in 0 until h) for (x in 0 until w) img[x, y, 0] = (0.05 + 0.04 * x / w).toFloat() // градиент
        val pos = ArrayList<Pair<Double, Double>>()
        while (pos.size < n) {
            val x = 10 + rnd.nextDouble() * (w - 20)
            val y = 10 + rnd.nextDouble() * (h - 20)
            if (pos.any { hypot(it.first - x, it.second - y) < 25 }) continue
            pos.add(x to y)
            // пиковое отношение сигнал/шум ≈ 14…200 (полный шум с дробовым ≈ 1.4·noise)
            SyntheticSky.addGaussian(img, x, y, noise * (20 + rnd.nextDouble() * 280), 1.2, noise)
        }
        SyntheticSky.addNoise(img, noise, seed + 1)
        return img to pos
    }

    private fun matchCount(found: List<DetectedStar>, truth: List<Pair<Double, Double>>, tol: Double = 1.5): Pair<Int, Double> {
        var n = 0
        var maxErr = 0.0
        for ((x, y) in truth) {
            val best = found.minOfOrNull { hypot(it.x - x, it.y - y) } ?: continue
            if (best < tol) {
                n++; maxErr = maxOf(maxErr, best)
            }
        }
        return n to maxErr
    }

    @Test
    fun findsStarsWithAccurateCentroids() {
        val (img, truth) = starField(1200, 900, 40, seed = 3)
        val found = StarDetector.detect(img, maxStars = 60)
        val (n, maxErr) = matchCount(found, truth)
        assertTrue(n >= 36, "найдено $n из 40")
        assertTrue(maxErr < 0.3, "ошибка центроида $maxErr")
        assertTrue(found.size <= 45, "лишних звёзд: ${found.size}")
        // по убыванию потока
        assertTrue(found.zipWithNext().all { (a, b) -> a.flux >= b.flux })
        assertTrue(found.all { it.fwhm in 1.5..5.0 }, found.joinToString { "%.2f".format(it.fwhm) })
    }

    @Test
    fun hotPixelsAreRejected() {
        val (img, truth) = starField(1200, 900, 40, seed = 4)
        val hot = SyntheticSky.addHotPixels(img, 50, seed = 99)
        val found = StarDetector.detect(img, maxStars = 200)
        val hotHits = hot.count { (hx, hy) -> found.any { abs(it.x - hx) < 1.0 && abs(it.y - hy) < 1.0 } }
        assertEquals(0, hotHits, "горячие пиксели в списке")
        assertTrue(matchCount(found, truth).first >= 36)
    }

    @Test
    fun satelliteTrailGivesAtMostTwoStars() {
        val (img, truth) = starField(1200, 900, 40, seed = 5)
        SyntheticSky.addTrail(img, 0.0, 100.0, 1199.0, 800.0, 0.3, 1.0)
        val found = StarDetector.detect(img, maxStars = 200)
        // звёзды, не совпадающие с настоящими, но лежащие на линии следа
        val onTrail = found.filter { s ->
            truth.none { hypot(it.first - s.x, it.second - s.y) < 3 } &&
                abs((s.y - 100.0) - (s.x - 0.0) * 700.0 / 1199.0) / Math.hypot(1.0, 700.0 / 1199.0) < 4
        }
        assertTrue(onTrail.size <= 2, "от следа «звёзд»: ${onTrail.size}")
    }

    @Test
    fun nearlyHorizontalTrailDoesNotHideStars() {
        // почти горизонтальный след заполняет свой габарит на ~30 % — это не «пятно Луны», звёзды должны остаться
        val (img, truth) = starField(1200, 900, 40, seed = 8)
        SyntheticSky.addTrail(img, 0.0, 450.0, 1199.0, 458.0, 0.5, 1.5)
        val found = StarDetector.detect(img, maxStars = 100)
        assertTrue(matchCount(found, truth).first >= 34, "найдено ${matchCount(found, truth).first}")
    }

    @Test
    fun blackAndSaturatedFramesGiveNothing() {
        assertTrue(StarDetector.detect(FloatImage(800, 600, 1)).isEmpty())
        val white = FloatImage(800, 600, 1).also { it.data.fill(1f) }
        assertTrue(StarDetector.detect(white).isEmpty())
        val rgb = FloatImage(300, 200, 3).also { it.data.fill(1f) }
        assertTrue(StarDetector.detect(rgb).isEmpty())
        // крошечный кадр и NaN не роняют детектор
        assertTrue(StarDetector.detect(FloatImage(3, 3, 1)).isEmpty())
        val nan = FloatImage(100, 100, 1).also { it.data.fill(Float.NaN) }
        assertTrue(StarDetector.detect(nan).isEmpty())
    }

    @Test
    fun moonBlobIsRejectedButStarsRemain() {
        val (img, truth) = starField(1200, 900, 40, seed = 6)
        SyntheticSky.addMoon(img, 300.0, 300.0, 40.0, haloAmp = 0.3)
        val found = StarDetector.detect(img, maxStars = 100)
        assertTrue(found.none { hypot(it.x - 300, it.y - 300) < 60 }, "Луна принята за звезду")
        assertTrue(matchCount(found, truth).first >= 25)
    }

    @Test
    fun hfrOfFocusedStar() {
        // фрагмент кадра, как в помощнике фокусировки
        val img = FloatImage(64, 64, 1).also { it.data.fill(0.05f) }
        SyntheticSky.addGaussian(img, 32.3, 31.6, 0.8, 1.5)
        SyntheticSky.addNoise(img, 0.002, 1)
        val s = StarDetector.detect(img).single()
        // для гауссианы HFR ≈ 1.1774·σ (медианный радиус), оценка Σ(I·r)/ΣI ≈ 1.2533·σ
        assertEquals(1.2533 * 1.5, StarDetector.hfr(img, s), 0.1)
        val wide = FloatImage(64, 64, 1).also { it.data.fill(0.05f) }
        SyntheticSky.addGaussian(wide, 32.0, 32.0, 0.3, 3.0)
        SyntheticSky.addNoise(wide, 0.002, 2)
        assertTrue(StarDetector.hfr(wide, StarDetector.detect(wide).single()) > StarDetector.hfr(img, s) * 1.6)
    }

    @Test
    fun detectionSpeedOn2000pxPhoneFrame() {
        val (img, _) = SyntheticSky.render(
            Catalog.default, 83.8, -5.4, 23.0, 70.0, 2000, 1500, distortionK1 = -0.03, noise = 0.01, gradient = 0.05,
            hotPixels = 100, falseStars = 0.3, dropFraction = 0.3, trail = true, seed = 7,
        )
        repeat(5) { StarDetector.detect(img) } // прогрев JIT
        var stars = emptyList<DetectedStar>()
        val ms = measureNanoTime { stars = StarDetector.detect(img) } / 1e6
        println("Детекция 2000×1500: %.0f мс, звёзд %d".format(ms, stars.size))
        assertTrue(stars.size >= 25, "звёзд ${stars.size}")
        assertTrue(ms < 300, "детекция $ms мс")
    }
}
