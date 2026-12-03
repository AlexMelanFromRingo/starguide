package starguide.core.stack

import starguide.core.image.FloatImage
import starguide.core.solve.DetectedStar
import starguide.core.testing.SyntheticSky
import java.io.File
import java.nio.file.Files
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Red team: сложение и хранилище кадров. Каждый тест показывает найденную ошибку
 * (падает на текущем коде; после исправления должен проходить).
 */
class RedTeamStackTest {
    private fun tempDir(): File = Files.createTempDirectory("sg-redteam").toFile()

    /**
     * Stacker.kt:398–403 — при MAD = 0 (больше половины отсчётов совпадают — обычное дело для 8-битных JPEG-кадров
     * с ровным фоном) σ берётся как СКО **всех** отсчётов, включая выброс. Для m отсчётов с одним выбросом на D
     * σ = D/√m, и выброс отсекается только при √m > κ, т. е. при κ = 2.5 — никогда для m ≤ 6.
     * AUTO выбирает каппа-сигму именно с 6 кадров — след спутника в одном из 6 кадров проходит в результат с весом 1/6.
     */
    @Test
    fun kappaSigmaKeepsOutlierWhenMadIsZero() {
        val tmp = FloatArray(8)
        val tmp2 = FloatArray(8)
        val v = floatArrayOf(0.1f, 0.1f, 0.1f, 0.1f, 0.1f, 0.9f)
        val r = Stacker.combine(v, 0, v.size, StackMethod.KAPPA_SIGMA, 2.5, 2, tmp, tmp2)
        assertEquals(0.1f, r, 1e-4f, "каппа-сигма [0.1×5, 0.9] = $r (выброс не отсечён; медиана была бы 0.1)")
    }

    /** Фон — ровно 26/255 (8-битный уровень, а не граница округления). */
    private val BG = 26f / 255f

    /** То же на уровне [Stacker] (AUTO, 6 кадров): 8-битный ровный фон, след спутника в одном кадре остаётся в стеке. */
    @Test
    fun sixQuantizedFramesKeepSatelliteTrail() {
        val w = 800
        val h = 600
        val stars = AnalyticStore.randomStars(w, h, 120, 3)
        val frames = (0 until 6).map { i ->
            val img = FloatImage(w, h, 1).also { it.data.fill(BG) }
            for (s in stars) SyntheticSky.addGaussian(img, s[0] + 2.0 * i, s[1] + 1.0 * i, s[2], 1.5)
            // шум ≈ 0.2 младшего разряда 8 бит: после шумоподавления телефона фон JPEG «плоский»
            val rnd = java.util.Random(100L + i)
            for (k in img.data.indices) img.data[k] += (0.0008 * rnd.nextGaussian()).toFloat()
            if (i == 3) SyntheticSky.addTrail(img, 0.0, 150.0, w - 1.0, 450.0, 0.5, 1.2)
            for (k in img.data.indices) img.data[k] = (round(img.data[k].coerceIn(0f, 1f) * 255f) / 255f)
            img
        }
        val r = Stacker().stack(MemoryFrameStore(frames))
        assertEquals(6, r.used.size, r.rejected.toString())
        // след в координатах опорного кадра; берём точки линии вдали от звёзд
        val t3 = r.transforms.getValue(3)
        var sum = 0.0
        var n = 0
        for (k in 0..200) {
            val x = 100.0 + 3.0 * k
            val y = 150.0 + (450.0 - 150.0) * x / (w - 1.0)
            if (stars.any { kotlin.math.hypot(it[0] + 6 - x, it[1] + 3 - y) < 12 }) continue
            val (rx, ry) = t3.apply(x, y)
            val v = r.image[Math.round(rx).toInt(), Math.round(ry).toInt()]
            sum += v - BG; n++
        }
        val residual = sum / n
        println("след в стеке из 6 кадров: средний остаток ${"%.4f".format(residual)} (ожидалось ≈ 0, без отсечения ≈ ${0.5 / 6})")
        assertTrue(residual < 0.01, "след спутника не отсечён: остаток ${"%.4f".format(residual)} над фоном (≈ ${(residual * 255).toInt()} ед. 8 бит)")
    }

    /**
     * Stacker.kt:286–297 (warpInto) — для каждой полосы читается габаритный прямоугольник её образа в кадре. При повороте
     * кадра на θ высота прямоугольника ≈ tileRows + W·sin θ, и одновременно таких прямоугольников [threads] (до 8).
     * Обещанная граница памяти (5.2: ≤ ~300 МБ на 12 Мп) соблюдается только без поворота: 9 кадров 4000×3000×3
     * с поворотом 0° складываются в -Xmx300m, а с поворотом поля 10° (≈ 45 мин съёмки с штатива на средних широтах)
     * падают по памяти даже в -Xmx400m (нужно ~600 МБ; 45° — ~1.2 ГБ). Чтение с диска растёт в 5.7× (10°) и 11× (45°).
     */
    @Test
    fun rotatedFramesBreakTheMemoryBound() {
        val (c0, out0) = runChild("300m", 0.0)
        println("поворот 0°, -Xmx300m: $out0")
        assertEquals(0, c0, "контроль (0°) должен проходить: $out0")
        val (c10, out10) = runChild("400m", 10.0)
        println("поворот 10°, -Xmx400m: $out10")
        assertEquals(0, c10, "поворот 10° — нехватка памяти: $out10")
    }

    private fun runChild(xmx: String, deg: Double): Pair<Int, String> {
        val java = File(System.getProperty("java.home"), "bin/java").absolutePath
        val cp = System.getProperty("java.class.path")
        val p = ProcessBuilder(listOf(java, "-Xmx$xmx", "-cp", cp, RotatedStackMemoryCheck::class.java.name, deg.toString()))
            .redirectErrorStream(true).start()
        val out = StringBuilder()
        val reader = Thread { p.inputStream.bufferedReader().forEachLine { out.appendLine(it) } }.apply { start() }
        if (!p.waitFor(10, TimeUnit.MINUTES)) {
            p.destroyForcibly()
            return -1 to "timeout"
        }
        reader.join()
        return p.exitValue() to out.toString().trim()
    }

    /**
     * FrameStore.kt:101–134 — номер кадра берётся под блокировкой, а запись и переименование — без неё: параллельные
     * [FileFrameStore.add] пишут в один и тот же `frame_00000.sgf.tmp`, переименование «проигравших» падает с
     * исключением, кадры теряются (а при другом раскладе в списке оказываются два элемента на один файл с разными диапазонами).
     */
    @Test
    fun concurrentAddsLoseFrames() {
        val dir = tempDir()
        try {
            val store = FileFrameStore(dir)
            val errors = Collections.synchronizedList(ArrayList<Throwable>())
            val go = CountDownLatch(1)
            val threads = (0 until 8).map { k ->
                Thread {
                    go.await()
                    try {
                        store.add(FloatImage(256, 192, 1).also { it.data.fill(k.toFloat()); it.data[0] = -1f; it.data[1] = 100f })
                    } catch (e: Throwable) {
                        errors.add(e)
                    }
                }.apply { start() }
            }
            go.countDown()
            threads.forEach { it.join() }
            val onDisk = dir.list()!!.filter { it.endsWith(".sgf") }.size
            val values = (0 until store.count).map { Math.round(store.readRegion(it, 10, 10, 1, 1).data[0]) }.toSet()
            assertTrue(
                errors.isEmpty() && store.count == 8 && onDisk == 8 && values.size == 8,
                "8 параллельных add: исключений ${errors.size} (${errors.firstOrNull()}), count=${store.count}, файлов $onDisk, различных кадров ${values.size}",
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * FrameStore.kt:103–127 — при ошибке записи или переименования (например, нет места на диске посреди 70-МБ кадра)
     * временный `frame_NNNNN.sgf.tmp` не удаляется. Здесь ошибка переименования вызвана каталогом с именем цели.
     */
    @Test
    fun failedAddLeavesTempFileBehind() {
        val dir = tempDir()
        try {
            val store = FileFrameStore(dir)
            File(dir, "frame_00000.sgf/x").also { it.parentFile.mkdirs(); it.writeText("x") }
            val thrown = runCatching { store.add(FloatImage(64, 48, 1)) }.exceptionOrNull()
            assertTrue(thrown != null, "контроль: запись должна была упасть")
            val leftovers = dir.list()!!.filter { it.endsWith(".tmp") }
            assertTrue(leftovers.isEmpty(), "после ошибки ($thrown) остался временный файл: $leftovers")
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * FrameStore.kt:102–103, 127 — номер нового кадра = число найденных файлов. Если в серии есть «дыра»
     * (frame_00000, frame_00002 — например, один файл удалён), следующий add перезаписывает frame_00002, который уже
     * в списке: в хранилище две записи на один файл, исходный кадр 2 потерян.
     */
    @Test
    fun reopenedStoreWithGapOverwritesExistingFrame() {
        val dir = tempDir()
        try {
            val s = FileFrameStore(dir)
            for (k in 0 until 3) s.add(FloatImage(32, 32, 1).also { it.data.fill(k.toFloat()); it.data[0] = -1f; it.data[1] = 10f })
            File(dir, "frame_00001.sgf").delete()
            val s2 = FileFrameStore(dir)
            s2.add(FloatImage(32, 32, 1).also { it.data.fill(7f); it.data[0] = -1f; it.data[1] = 10f })
            val values = (0 until s2.count).map { Math.round(s2.readRegion(it, 5, 5, 1, 1).data[0]) }
            assertEquals(listOf(0, 2, 7), values, "кадр 2 перезаписан новым: $values; файлы ${dir.list()!!.sorted()}")
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * FrameAligner.kt:110–111 — проверка на случайность считает и две пары, по которым построена гипотеза (подобие по
     * двум парам совпадает с ними точно), поэтому для несвязанных полей принимается «совмещение» по 3 звёздам
     * (P ≈ 4e-7 < 1e-6, хотя независимое совпадение одно). Stacker спасает только порог minMatches = 6.
     */
    @Test
    fun alignerAcceptsUnrelatedStarFields() {
        fun field(seed: Long) = AnalyticStore.randomStars(2000, 1500, 80, seed).map { DetectedStar(it[0], it[1], it[2] * 14, it[2], 3.5, 9) }
        val r = FrameAligner.align(field(7), field(1007), allowAffine = true)
        assertNull(r, "несвязанные поля «совмещены»: $r")
    }

    /** Stacker.kt:398–403 — при MAD = 0 σ = СКО с +Inf = Inf, границы ±Inf: один +Inf-пиксель кадра даёт +Inf в стеке. */
    @Test
    fun kappaSigmaPropagatesInfinity() {
        val tmp = FloatArray(8)
        val tmp2 = FloatArray(8)
        val v = floatArrayOf(0.1f, 0.1f, 0.1f, 0.1f, 0.1f, 0.1f, Float.POSITIVE_INFINITY)
        val r = Stacker.combine(v, 0, v.size, StackMethod.KAPPA_SIGMA, 2.5, 2, tmp, tmp2)
        assertTrue(r.isFinite(), "каппа-сигма [0.1×6, +Inf] = $r")
    }
}
