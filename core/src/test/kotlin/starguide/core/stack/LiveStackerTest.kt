package starguide.core.stack

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.image.FloatImage
import starguide.core.image.Stats
import starguide.core.solve.StarDetector
import starguide.core.solve.Wcs
import starguide.core.testing.SyntheticSky
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LiveStackerTest {
    private val catalog = Catalog.default

    /** Кадр серии [i]: медленный дрейф (0.37, −0.21) пикс./кадр и поворот поля 0.015°/кадр, свой шум. */
    private fun driftFrame(i: Int, w: Int, h: Int, channels: Int = 3, noise: Double = 0.05, psfSigma: Double = 1.2): Pair<FloatImage, Wcs> {
        val base = SyntheticSky.truthWcs(83.8, -5.4, 0.0, 30.0, w, h)
        val (ra, dec) = base.pixelToSky(base.crpixX + 0.37 * i, base.crpixY - 0.21 * i)
        return SyntheticSky.render(
            catalog, ra, dec, 0.015 * i, 30.0, w, h, noise = noise, seed = 500L + i, snrMag = 5.5, channels = channels, psfSigma = psfSigma,
        )
    }

    @Test
    fun accumulatesFortyFramesRejectsTrailsKeepsStarPositions() {
        val w = 1020
        val h = 765
        val n = 40
        val live = LiveStacker(w, h, 3)
        var wcs0: Wcs? = null
        val trailFrames = mapOf(15 to doubleArrayOf(0.0, 100.0, 1019.0, 650.0), 28 to doubleArrayOf(0.0, 700.0, 1019.0, 60.0))
        val trailTransforms = HashMap<Int, Transform2D>()
        for (i in 0 until n) {
            val (img, wcs) = driftFrame(i, w, h)
            if (i == 0) wcs0 = wcs
            trailFrames[i]?.let { t -> SyntheticSky.addTrail(img, t[0], t[1], t[2], t[3], 0.6, 1.2) }
            val r = assertIs<LiveFrameResult.Accepted>(live.add(img), "кадр $i")
            if (i in trailFrames) trailTransforms[i] = r.transform
        }
        assertEquals(n, live.acceptedCount)
        assertEquals(0, live.rejectedCount)
        val snap = live.snapshot()

        // шум фона ≈ σ/√N (σ кадра в канале G — с дробовой частью фона). Билинейный перенос сглаживает шум
        // соседних пикселей (попиксельный шум ниже σ/√N, зато он коррелирован), поэтому сравниваем средние блоков 4×4:
        // перенос сохраняет среднее, и для блока ожидание — σ/(√N·4).
        val sigmaFrame = sqrt(0.05 * 0.05 + 0.002 * 0.08) * 0.95
        val crop = snap.channel(1).crop(60, 60, w - 120, h - 120)
        val (bg, sigma) = Stats.medianSigma(crop.data, 0, crop.data.size)
        val expected = sigmaFrame / sqrt(n.toDouble())
        val bw = crop.width / 4
        val bh = crop.height / 4
        val blocks = FloatArray(bw * bh) { b ->
            val bx = b % bw * 4
            val by = b / bw * 4
            var acc = 0f
            for (y in by until by + 4) for (x in bx until bx + 4) acc += crop[x, y]
            acc / 16
        }
        val blockSigma = Stats.medianSigma(blocks, 0, blocks.size).second
        println(
            "Живое сложение 40 кадров: шум блоков 4×4 %.5f при ожидании %.5f (отношение %.2f); попиксельный %.5f (%.2f σ/√N); отброшено отсчётов ${live.rejectedSamples}"
                .format(blockSigma, expected / 4, blockSigma / (expected / 4), sigma, sigma / expected),
        )
        assertTrue(blockSigma in expected / 4 * 0.7..expected / 4 * 1.3, "шум блоков $blockSigma, ожидание ${expected / 4}")
        assertTrue(sigma <= expected * 1.3, "попиксельный шум $sigma")

        // положения звёзд в снимке совпадают с опорным кадром (кадр 0)
        val truth = wcs0!!
        val lum = snap.luminance()
        val found = StarDetector.detect(lum, maxStars = 40)
        val proj = catalog.stars.filter { it.mag <= 7.0 }.mapNotNull { s -> truth.skyToPixel(s.raDeg, s.decDeg) }
            .filter { it.first in 20.0..(w - 21.0) && it.second in 20.0..(h - 21.0) }
        val errs = found.mapNotNull { st ->
            val near = proj.filter { hypot(it.first - st.x, it.second - st.y) < 8.0 }
            // одиночные звёзды (без соседей в 8 пикс.)
            if (near.size != 1) null else hypot(near[0].first - st.x, near[0].second - st.y)
        }.sorted()
        println("Положения звёзд: ${errs.size} звёзд, медиана %.3f, максимум %.3f пикс.".format(errs[errs.size / 2], errs.last()))
        assertTrue(errs.size >= 15)
        assertTrue(errs.last() < 0.3, "ошибка ${errs.last()}")

        // следов спутников нет: максимум вдоль линии (вне звёзд) < фон + 5σ
        val starsInSnap = StarDetector.detect(lum, maxStars = 300)
        for ((fi, t) in trailFrames) {
            val tr = trailTransforms.getValue(fi)
            var mx = 0f
            for (k in 0..1000) {
                val fx = t[0] + (t[2] - t[0]) * k / 1000
                val fy = t[1] + (t[3] - t[1]) * k / 1000
                val (x, y) = tr.apply(fx, fy)
                val ix = Math.round(x).toInt()
                val iy = Math.round(y).toInt()
                if (ix !in 30 until w - 30 || iy !in 30 until h - 30) continue
                if (starsInSnap.any { hypot(it.x - ix, it.y - iy) < 8 }) continue
                mx = maxOf(mx, snap[ix, iy, 1])
            }
            println("След в кадре $fi: максимум %.4f, фон + 5σ = %.4f".format(mx, bg + 5 * sigma))
            assertTrue(mx < bg + 5 * sigma, "след кадра $fi остался: $mx")
        }
        assertTrue(live.rejectedSamples > 1000, "κσ ничего не отбросила")
    }

    @Test
    fun rejectsBlurredEmptyInvalidAndWrongSize() = L10n.with(Lang.RU) {
        val w = 800
        val h = 600
        val live = LiveStacker(w, h, 1)
        // до опорного кадра: пустой кадр — нет звёзд
        val black = assertIs<LiveFrameResult.Rejected>(live.add(FloatImage(w, h, 1)))
        assertEquals(LiveRejectKind.NO_STARS, black.kind)
        assertEquals("Мало звёзд в кадре: 0", black.reason)
        assertNull(live.referenceFwhmPx)
        assertIs<LiveFrameResult.Accepted>(live.add(driftFrame(0, w, h, channels = 1).first))
        val refFwhm = live.referenceFwhmPx!!
        assertIs<LiveFrameResult.Accepted>(live.add(driftFrame(1, w, h, channels = 1).first))
        // размытый кадр (PSF вдвое шире — ветер/тряска)
        val blurred = assertIs<LiveFrameResult.Rejected>(live.add(driftFrame(2, w, h, channels = 1, psfSigma = 2.4).first))
        assertEquals(LiveRejectKind.BLURRED, blurred.kind, blurred.reason)
        assertTrue(blurred.reason.startsWith("Звёзды размыты"), blurred.reason)
        println("FWHM опорного %.2f; размытый: ${blurred.reason}".format(refFwhm))
        // пустой кадр после опорного
        assertEquals(LiveRejectKind.NO_STARS, assertIs<LiveFrameResult.Rejected>(live.add(FloatImage(w, h, 1))).kind)
        // NaN и бесконечность
        val nan = driftFrame(3, w, h, channels = 1).first.also { it[10, 10, 0] = Float.NaN }
        assertEquals(LiveRejectKind.INVALID, assertIs<LiveFrameResult.Rejected>(live.add(nan)).kind)
        val inf = driftFrame(3, w, h, channels = 1).first.also { it[11, 10, 0] = Float.POSITIVE_INFINITY }
        assertEquals(LiveRejectKind.INVALID, assertIs<LiveFrameResult.Rejected>(live.add(inf)).kind)
        // другой размер или число каналов
        assertEquals(LiveRejectKind.SIZE_MISMATCH, assertIs<LiveFrameResult.Rejected>(live.add(FloatImage(640, 480, 1))).kind)
        assertEquals(LiveRejectKind.SIZE_MISMATCH, assertIs<LiveFrameResult.Rejected>(live.add(FloatImage(w, h, 3))).kind)
        // кадр другого участка неба — не совмещается
        val other = SyntheticSky.render(catalog, 250.0, 40.0, 0.0, 30.0, w, h, noise = 0.05, seed = 9, snrMag = 5.5)
        assertEquals(LiveRejectKind.NO_MATCH, assertIs<LiveFrameResult.Rejected>(live.add(other.first)).kind)
        assertEquals(2, live.acceptedCount)
        assertEquals(8, live.rejectedCount)
        // RGB: невалидное значение в одном канале
        val rgb = LiveStacker(w, h, 3)
        val bad = driftFrame(0, w, h).first.also { it[5, 5, 2] = Float.NEGATIVE_INFINITY }
        assertEquals(LiveRejectKind.INVALID, assertIs<LiveFrameResult.Rejected>(rgb.add(bad)).kind)
    }

    @Test
    fun snapshotPreviewAndResetAreSafeFromAnotherThread() {
        val w = 800
        val h = 600
        val live = LiveStacker(w, h, 3)
        val frames = (0 until 8).map { driftFrame(it, w, h).first }
        val error = AtomicReference<Throwable?>(null)
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val snapshots = java.util.concurrent.atomic.AtomicInteger(0)
        val reader = Thread {
            try {
                while (running.get()) {
                    val s = live.snapshot()
                    check(s.width == w && s.height == h && s.channels == 3)
                    check(s.data.all { it.isFinite() })
                    val p = live.preview(256)
                    check(p.width <= 256 && p.height <= 256 && p.channels == 3)
                    snapshots.incrementAndGet()
                }
            } catch (t: Throwable) {
                error.set(t)
            }
        }.apply { start() }
        for (f in frames) assertIs<LiveFrameResult.Accepted>(live.add(f))
        running.set(false)
        reader.join()
        error.get()?.let { throw it }
        assertTrue(snapshots.get() > 0)
        // предпросмотр — усреднение блоков 4×4
        val p = live.preview(200)
        assertEquals(200, p.width)
        assertEquals(150, p.height)
        val s = live.snapshot()
        var sum = 0.0
        for (y in 40 until 44) for (x in 80 until 84) sum += s[x, y, 0]
        assertEquals(sum / 16, p[20, 10, 0].toDouble(), 1e-5)
        // сброс
        live.reset()
        assertEquals(0, live.acceptedCount)
        assertNull(live.referenceFwhmPx)
        assertTrue(live.snapshot().data.all { it == 0f })
        assertIs<LiveFrameResult.Accepted>(live.add(frames[3]))
        assertEquals(1, live.acceptedCount)
        // опорный кадр переносится тождественно — без пересэмплинга
        assertTrue(live.snapshot().data.contentEquals(frames[3].data))
    }

    @Test
    fun addTimingOnPhoneSizedRgbFrames() {
        // 2040×1530×3 — суперпиксель RAW 12 Мп телефона
        val w = 2040
        val h = 1530
        val live = LiveStacker(w, h, 3)
        val times = ArrayList<Double>()
        for (i in 0 until 8) {
            val (img, _) = driftFrame(i, w, h, noise = 0.03)
            // мусор от генерации синтетических кадров не должен попадать в замер add()
            System.gc()
            val t0 = System.nanoTime()
            val r = live.add(img)
            val ms = (System.nanoTime() - t0) / 1e6
            assertIs<LiveFrameResult.Accepted>(r, "кадр $i")
            times.add(ms)
        }
        val steady = times.drop(2)
        println("Живое сложение 2040×1530×3: add() %s мс, среднее после прогрева %.0f мс".format(times.joinToString { "%.0f".format(it) }, steady.average()))
        // Медиана, а не каждый кадр: на общих раннерах CI (2 ядра) отдельные замеры прыгают из-за соседей.
        val limit = if (System.getenv("CI") != null) 1200.0 else 400.0
        val median = steady.sorted()[steady.size / 2]
        assertTrue(median <= limit, "медиана add() $median мс > $limit мс: $times")
        live.snapshot()
    }
}
