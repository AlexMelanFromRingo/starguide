package starguide.core.stack

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.image.FloatImage
import starguide.core.image.Stats
import starguide.core.solve.StarDetector
import starguide.core.testing.SyntheticSky
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StackerTest {
    private val catalog = Catalog.default

    private fun tempDir(): File = Files.createTempDirectory("sg-stack-test").toFile()

    /** 12 кадров 800×600 по плану: одно поле, сдвиги ≤ 15 пикс., поворот ≤ 0.5°, шум σ = 0.05. */
    private fun planFrames(): MutableList<FloatImage> =
        SyntheticSky.frames(catalog, 83.8, -5.4, 30.0, 800, 600, 12, maxShiftPx = 15.0, maxRotationDeg = 0.5, noise = 0.05, seed = 3, snrMag = 5.5)
            .map { it.first }.toMutableList()

    @Test
    fun stacksPlanSeriesRejectsBlackFrameAndRemovesTrail() = L10n.with(Lang.RU) {
        val frames = planFrames()
        // кадр 3 — со следом спутника, кадр 7 — чёрный
        SyntheticSky.addTrail(frames[3], 0.0, 120.0, 799.0, 470.0, 0.5, 1.2)
        frames[7] = FloatImage(800, 600, 1)
        val dir = tempDir()
        try {
            val store = FileFrameStore(dir)
            frames.forEach { store.add(it) }
            val progress = ArrayList<Float>()
            val r = Stacker().stack(store, progress = { progress.add(it) })
            assertEquals(listOf(7), r.rejected.map { it.first }, r.rejected.toString())
            assertEquals("в кадре не найдены звёзды", r.rejected.single().second)
            assertEquals(11, r.used.size)
            assertTrue(7 !in r.used && 3 in r.used)
            assertEquals(r.used.toSet(), r.transforms.keys)
            assertEquals(Transform2D.IDENTITY, r.transforms[r.referenceIndex])
            assertTrue(progress.isNotEmpty() && progress.zipWithNext().all { (a, b) -> b >= a } && progress.last() == 1f)
            // шум фона в центральной части (без краёв неполного покрытия)
            val crop = r.image.crop(60, 60, 680, 480)
            val (bg, sigma) = Stats.medianSigma(crop.data, 0, crop.data.size)
            val limit = 0.05 / sqrt(11.0) * 1.3
            println("Сложение 11 кадров: фон %.4f, шум %.4f (предел %.4f), опорный ${r.referenceIndex}".format(bg, sigma, limit))
            assertTrue(sigma <= limit, "шум $sigma > $limit")
            // след: в координатах опорного кадра — образ линии кадра 3; звёзды на линии не считаются
            val t3 = r.transforms.getValue(3)
            val stars = StarDetector.detect(r.image, maxStars = 300)
            var maxOnTrail = 0f
            for (i in 0..800) {
                val (x, y) = t3.apply(i.toDouble(), 120.0 + 350.0 * i / 799.0)
                val ix = Math.round(x).toInt()
                val iy = Math.round(y).toInt()
                if (ix !in 30..769 || iy !in 30..569) continue
                if (stars.any { hypot(it.x - ix, it.y - iy) < 8 }) continue
                maxOnTrail = maxOf(maxOnTrail, r.image[ix, iy])
            }
            println("След: максимум %.4f, фон + 5σ = %.4f".format(maxOnTrail, bg + 5 * sigma))
            assertTrue(maxOnTrail < bg + 5 * sigma, "след остался: $maxOnTrail")
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun darkFrameRemovesStableHotPixels() {
        // кадры без сдвига: горячие пиксели в одних и тех же местах матрицы, каппа-сигма их не уберёт
        val base = SyntheticSky.frames(catalog, 83.8, -5.4, 30.0, 640, 480, 6, maxShiftPx = 0.0, maxRotationDeg = 0.0, noise = 0.02, seed = 4, snrMag = 5.5)
            .map { it.first }.toList()
        val hot = List(40) { (17 + it * 37 % 600) to (11 + it * 53 % 460) }
        fun withHot(img: FloatImage) = img.copy().also { f -> hot.forEach { (x, y) -> f[x, y, 0] = f[x, y, 0] + 0.6f } }
        val lights = MemoryFrameStore(base.map(::withHot))
        val darks = MemoryFrameStore(List(4) { k ->
            FloatImage(640, 480, 1).also { d -> SyntheticSky.addNoise(d, 0.005, 100L + k); hot.forEach { (x, y) -> d[x, y, 0] = d[x, y, 0] + 0.6f } }
        })
        val plain = Stacker().stack(lights)
        val cleaned = Stacker().stack(lights, darks)
        val (bg, sigma) = Stats.medianSigma(cleaned.image.data, 0, cleaned.image.plane)
        var plainExcess = 0.0
        var cleanExcess = 0.0
        for ((x, y) in hot) {
            plainExcess += plain.image[x, y] - bg
            cleanExcess += cleaned.image[x, y] - bg
        }
        plainExcess /= hot.size
        cleanExcess /= hot.size
        println("Горячие пиксели: без дарка +%.3f, с дарком %+.4f (шум %.4f)".format(plainExcess, cleanExcess, sigma))
        assertTrue(plainExcess > 0.4)
        assertTrue(abs(cleanExcess) < 3 * sigma + 0.01)
        assertEquals(6, cleaned.used.size)
    }

    /** Запуск [StackMemoryCheck] в отдельной JVM с -Xmx512m; (код выхода, вывод). */
    private fun runMemoryCheck(vararg extra: String): Pair<Int, String> {
        val dir = tempDir()
        try {
            val java = File(System.getProperty("java.home"), "bin/java").absolutePath
            val cp = System.getProperty("java.class.path")
            val p = ProcessBuilder(listOf(java, "-Xmx512m", "-cp", cp, StackMemoryCheck::class.java.name, dir.absolutePath) + extra)
                .redirectErrorStream(true).start()
            val out = StringBuilder()
            val reader = Thread { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }.apply { start() }
            val finished = p.waitFor(240, TimeUnit.SECONDS)
            if (!finished) p.destroyForcibly()
            reader.join(5000)
            assertTrue(finished, "проверка памяти не уложилась во время")
            return p.exitValue() to out.toString().trim()
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun boundedMemoryInSeparateJvmWith512Mb() {
        // Отдельная JVM с -Xmx512m: 30 кадров 2000×1500×3 (≈ 1 ГБ во float) не помещаются в кучу целиком,
        // а сложение через FileFrameStore проходит.
        val (code, out) = runMemoryCheck()
        println("Проверка памяти: $out")
        assertEquals(0, code, out)
        val ok = Regex("OK used=(\\d+)").find(out)
        assertTrue(ok != null && ok.groupValues[1].toInt() >= 28, out)
        // контроль: те же кадры, удерживаемые в памяти, в эту кучу не влезают — значит, проверка действительно что-то проверяет
        val (ctrl, ctrlOut) = runMemoryCheck("memory")
        println("Контроль (кадры в памяти): $ctrlOut")
        assertEquals(3, ctrl, ctrlOut)
    }

    @Test
    fun cancelThrowsQuickly() {
        val store = MemoryFrameStore(planFrames())
        val t0 = System.nanoTime()
        assertFailsWith<CancellationException> { Stacker().stack(store, cancel = { true }) }
        // отмена посреди работы
        var calls = 0
        assertFailsWith<CancellationException> { Stacker().stack(store, cancel = { ++calls > 5 }) }
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3000)
    }

    @Test
    fun differentSizesGiveClearError() = L10n.with(Lang.RU) {
        val a = FloatImage(800, 600, 1)
        val b = FloatImage(640, 480, 1)
        val e1 = assertFailsWith<IllegalArgumentException> { MemoryFrameStore(listOf(a, b)) }
        assertEquals("кадры разного размера", e1.message)
        val dir = tempDir()
        try {
            val store = FileFrameStore(dir)
            store.add(a)
            val e2 = assertFailsWith<IllegalArgumentException> { store.add(b) }
            assertEquals("кадры разного размера", e2.message)
            val e3 = assertFailsWith<IllegalArgumentException> { Stacker().stack(store, MemoryFrameStore(listOf(b))) }
            assertEquals("кадры разного размера", e3.message)
        } finally {
            dir.deleteRecursively()
        }
        assertFailsWith<IllegalArgumentException> { Stacker().stack(MemoryFrameStore(emptyList())) }
        // одни чёрные кадры — понятный отказ
        val e4 = assertFailsWith<IllegalArgumentException> { Stacker().stack(MemoryFrameStore(List(3) { FloatImage(200, 100, 1) })) }
        assertEquals("В кадрах не найдены звёзды — не по чему совмещать", e4.message)
    }

    @Test
    fun singleFrameAndMeanMedian() {
        val frames = planFrames().take(4)
        val one = Stacker().stack(MemoryFrameStore(frames.take(1)))
        assertEquals(listOf(0), one.used)
        assertEquals(frames[0].data.toList(), one.image.data.toList())
        for (m in StackMethod.entries) {
            val r = Stacker().stack(MemoryFrameStore(frames), options = StackOptions(method = m))
            assertEquals(4, r.used.size, "$m")
        }
    }

    @Test
    fun wideFieldDriftUsesNonAffineWarp() {
        // штатив без гида, объектив 70°: небо уходит на ~2.6° за серию — перспектива меняется, к краям смещения
        // растут квадратично; аффинной модели не хватает (СКО > 2 пикс.), нужен квадратичный перенос
        val w = 1600
        val h = 1200
        val base = SyntheticSky.truthWcs(83.8, -5.4, 0.0, 70.0, w, h)
        val frames = (0 until 10).map { i ->
            val (ra, dec) = base.pixelToSky(base.crpixX + 6.0 * i, base.crpixY + 2.0 * i)
            SyntheticSky.render(catalog, ra, dec, 0.05 * i, 70.0, w, h, noise = 0.02, seed = 40L + i, snrMag = 5.0)
        }
        val r = Stacker().stack(MemoryFrameStore(frames.map { it.first }), options = StackOptions(method = StackMethod.MEAN))
        assertEquals(10, r.used.size, r.rejected.toString())
        val truth = frames[r.referenceIndex].second
        val proj = catalog.stars.filter { it.mag <= 7.0 }.mapNotNull { s -> truth.skyToPixel(s.raDeg, s.decDeg) }
            .filter { it.first in 30.0..(w - 31.0) && it.second in 30.0..(h - 31.0) }
        val errs = StarDetector.detect(r.image, maxStars = 60).mapNotNull { st ->
            val near = proj.filter { hypot(it.first - st.x, it.second - st.y) < 8.0 }
            if (near.size != 1) null else hypot(near[0].first - st.x, near[0].second - st.y)
        }.sorted()
        println("Дрейф 70°: звёзд ${errs.size}, медиана %.3f, максимум %.3f пикс.".format(errs[errs.size / 2], errs.last()))
        assertTrue(errs.size >= 20)
        assertTrue(errs.last() < 0.3, "ошибка положения ${errs.last()}")
    }

    @Test
    fun fileFrameStoreRoundTripAndReopen() {
        val dir = tempDir()
        try {
            val img = FloatImage(301, 207, 3)
            val rnd = java.util.Random(1)
            for (i in img.data.indices) img.data[i] = (rnd.nextFloat() * 1.4f - 0.2f) // отрицательные и > 1 сохраняются
            val store = FileFrameStore(dir)
            store.add(img)
            store.add(img)
            val region = store.readRegion(1, 17, 33, 200, 101)
            val step = 1.4f / 65535f
            for (c in 0..2) for (y in 0 until 101) for (x in 0 until 200) {
                assertTrue(abs(region[x, y, c] - img[17 + x, 33 + y, c]) <= step, "($x, $y, $c)")
            }
            val full = store.readRegion(0, 0, 0, 301, 207)
            assertTrue(img.data.indices.all { abs(full.data[it] - img.data[it]) <= step })
            // поток против уменьшения в памяти
            val (pv, m) = store.luminancePreview(0, 100)
            val (exp, m2) = full.luminance().downscaled(100)
            assertEquals(m2, m)
            assertTrue(pv.data.indices.all { abs(pv.data[it] - exp.data[it]) < 1e-4 })
            // повторное открытие подхватывает кадры
            val again = FileFrameStore(dir)
            assertEquals(2, again.count)
            assertEquals(301, again.width)
            assertEquals(3, again.channels)
            assertFailsWith<IllegalArgumentException> { again.readRegion(0, 250, 0, 100, 10) }
            again.clear()
            assertEquals(0, FileFrameStore(dir).count)
        } finally {
            dir.deleteRecursively()
        }
    }
}
