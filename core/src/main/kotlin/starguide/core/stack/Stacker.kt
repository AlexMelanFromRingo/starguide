package starguide.core.stack

import starguide.core.i18n.L10n
import starguide.core.i18n.tr
import starguide.core.image.FloatImage
import starguide.core.solve.DetectedStar
import starguide.core.solve.StarDetector
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Способ сложения: AUTO — медиана при ≤ 5 кадрах, иначе каппа-сигма. */
enum class StackMethod { AUTO, MEAN, KAPPA_SIGMA, MEDIAN }

/**
 * @param tileRows наибольшая высота полосы; фактическая уменьшается, чтобы буфер отсчётов всех кадров полосы
 *   не превышал ~64 МБ
 * @param maxRmsPx кадры с худшей точностью совмещения отбрасываются
 * @param minMatches кадры с меньшим числом общих с опорным звёзд отбрасываются
 */
data class StackOptions(
    val method: StackMethod = StackMethod.AUTO,
    val kappa: Double = 2.5,
    val iterations: Int = 2,
    val tileRows: Int = 256,
    val maxRmsPx: Double = 2.0,
    val minMatches: Int = 6,
)

/**
 * Итог сложения: изображение в системе координат опорного кадра; [used] — сложенные кадры (по возрастанию),
 * [rejected] — отброшенные с причиной (текущий язык), [transforms] — «кадр → опорный» для использованных.
 */
data class StackReport(
    val image: FloatImage,
    val used: List<Int>,
    val rejected: List<Pair<Int, String>>,
    val transforms: Map<Int, Transform2D>,
    val referenceIndex: Int,
)

/**
 * Сложение серии кадров с совмещением по звёздам и ограниченной памятью.
 *
 * 1. Мастер-дарк (если есть тёмные кадры) — по полосам, во временный файл; вычитается из каждого кадра при чтении.
 * 2. Звёзды каждого кадра — по уменьшенной (≤ 2048 пикс.) яркости; опорный кадр — с наибольшим числом звёзд.
 * 3. Совмещение с опорным ([FrameAligner]): подобие, при плохой точности — аффинное, затем уточнение квадратичным
 *    переносом (перспектива при дрейфе неба и дисторсия широкоугольника к краям); кадры без звёзд,
 *    с < [StackOptions.minMatches] общими звёздами или СКО > [StackOptions.maxRmsPx] отбрасываются с объяснением.
 *    В отчёте [StackReport.transforms] — аффинная часть «кадр → опорный».
 * 4. Полосы выходного кадра: для каждого кадра читается только нужная полоса строк, обратное преобразование +
 *    билинейная интерполяция, затем по каждому пикселю — среднее, медиана или каппа-сигма (начало — по медиане и MAD).
 *    Пиксели без покрытия (края) = 0.
 *
 * Память: результат + буфер отсчётов полосы (≤ ~64 МБ) + одна полоса кадра. Ошибки входа — [IllegalArgumentException]
 * с понятным текстом; отмена — [CancellationException].
 */
class Stacker {
    fun stack(
        frames: FrameStore,
        darks: FrameStore? = null,
        options: StackOptions = StackOptions(),
        progress: (Float) -> Unit = {},
        cancel: () -> Boolean = { false },
    ): StackReport {
        val n = frames.count
        require(n > 0) { tr("no frames to stack", "нет кадров для сложения", "немає кадрів для складання") }
        val w = frames.width
        val h = frames.height
        val ch = frames.channels
        if (darks != null && darks.count > 0 && (darks.width != w || darks.height != h || darks.channels != ch)) differentSizes()
        require(options.kappa > 0 && options.iterations >= 0 && options.tileRows > 0) { "неверные параметры сложения" }
        fun checkCancel() {
            if (cancel()) throw CancellationException(tr("Stacking cancelled", "Сложение отменено", "Складання скасовано"))
        }
        checkCancel()
        var master: FloatRaster? = null
        val threads = min(MAX_THREADS, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)
        val pool: ExecutorService? = if (threads > 1) {
            Executors.newFixedThreadPool(threads) { r -> Thread(r, "starguide-stack").apply { isDaemon = true } }
        } else {
            null
        }
        try {
            val store: FrameStore = if (darks != null && darks.count > 0) {
                master = masterDark(darks, options, ::checkCancel)
                DarkSubtractedStore(frames, master)
            } else {
                frames
            }
            progress(0.05f)

            // звёзды по кадрам — небольшими пачками параллельно (каждая задача держит уменьшенный кадр)
            val stars = MutableList<List<DetectedStar>>(n) { emptyList() }
            if (n > 1) {
                var i0 = 0
                while (i0 < n) {
                    checkCancel()
                    val batch = min(DETECT_PARALLEL, n - i0)
                    val base = i0
                    parallelFor(pool, batch) { k -> stars[base + k] = detectFull(store, base + k) }
                    i0 += batch
                    progress(0.05f + 0.25f * i0 / n)
                }
            }
            val ref = if (n == 1) 0 else stars.indices.maxBy { stars[it].size }
            if (n > 1 && stars[ref].size < options.minMatches) {
                throw IllegalArgumentException(
                    tr(
                        "No stars found in the frames — nothing to align by",
                        "В кадрах не найдены звёзды — не по чему совмещать",
                        "У кадрах не знайдено зірок — немає за чим суміщати",
                    ),
                )
            }
            val transforms = LinkedHashMap<Int, Transform2D>()
            val warps = HashMap<Int, QuadWarp>()
            val rejected = ArrayList<Pair<Int, String>>()
            transforms[ref] = Transform2D.IDENTITY
            warps[ref] = QuadWarp.fromAffine(Transform2D.IDENTITY, w, h)
            val refX = DoubleArray(stars[ref].size) { stars[ref][it].x }
            val refY = DoubleArray(stars[ref].size) { stars[ref][it].y }
            for (i in 0 until n) {
                if (i == ref) continue
                checkCancel()
                val reason = alignOne(stars[ref], refX, refY, stars[i], w, h, options) { t, q ->
                    transforms[i] = t
                    warps[i] = q
                }
                if (reason != null) rejected.add(i to reason)
            }
            val used = transforms.keys.sorted()
            val method = when (options.method) {
                StackMethod.AUTO -> if (used.size <= 5) StackMethod.MEDIAN else StackMethod.KAPPA_SIGMA
                else -> options.method
            }
            val image = combineTiles(store, used, warps, method, options, w, h, ch, progress, ::checkCancel, pool, threads)
            progress(1f)
            return StackReport(image, used, rejected, used.associateWith { transforms.getValue(it) }, ref)
        } finally {
            pool?.shutdownNow()
            master?.close()
        }
    }

    /** null — кадр принят ([accept] вызван с аффинным «кадр → опорный» и переносом «опорный → кадр»), иначе причина отказа. */
    private fun alignOne(
        ref: List<DetectedStar>,
        refX: DoubleArray,
        refY: DoubleArray,
        s: List<DetectedStar>,
        w: Int,
        h: Int,
        o: StackOptions,
        accept: (Transform2D, QuadWarp) -> Unit,
    ): String? {
        if (s.size < 3) return tr("no stars found in the frame", "в кадре не найдены звёзды", "у кадрі не знайдено зірок")
        return when (val r = StarAlignment.align(ref, refX, refY, s, w, h, o.minMatches, o.maxRmsPx)) {
            is StarAlignment.Outcome.NoMatch -> if (r.matches == 0) {
                tr("could not align with the reference frame", "не удалось совместить с опорным кадром", "не вдалося сумістити з опорним кадром")
            } else {
                tr("too few common stars: ${r.matches}", "мало общих звёзд: ${r.matches}", "замало спільних зірок: ${r.matches}")
            }
            is StarAlignment.Outcome.BadFit -> {
                val e = L10n.num(r.rms, 1)
                tr("poor alignment: RMS $e px", "плохое совмещение: СКО $e пикс.", "погане суміщення: СКВ $e пікс.")
            }
            is StarAlignment.Outcome.Ok -> {
                accept(r.affine, r.warp)
                null
            }
        }
    }

    /** Звёзды кадра в координатах полного размера. */
    private fun detectFull(store: FrameStore, i: Int): List<DetectedStar> {
        val (lum, m) = store.luminancePreview(i, ALIGN_MAX_SIDE)
        val inv = 1.0 / m
        return StarDetector.detect(lum, maxStars = 80).map {
            if (m == 1.0) it else it.copy(x = (it.x + 0.5) * inv - 0.5, y = (it.y + 0.5) * inv - 0.5, fwhm = it.fwhm * inv)
        }
    }

    /** Мастер-дарк по полосам во временный файл. */
    private fun masterDark(darks: FrameStore, o: StackOptions, checkCancel: () -> Unit): FloatRaster {
        val nd = darks.count
        val w = darks.width
        val h = darks.height
        val ch = darks.channels
        val method = if (nd <= 5) StackMethod.MEDIAN else StackMethod.KAPPA_SIGMA
        val rows = max(1, min(h, (BUDGET / (nd.toLong() * w * ch * 4)).toInt()))
        val raster = FloatRaster(w, h, ch)
        try {
            val tmp = FloatArray(nd)
            val tmp2 = FloatArray(nd)
            var y0 = 0
            while (y0 < h) {
                checkCancel()
                val r = min(rows, h - y0)
                val bands = Array(nd) { darks.readRegion(it, 0, y0, w, r) }
                val out = FloatImage(w, r, ch)
                val samples = FloatArray(nd)
                for (i in out.data.indices) {
                    for (k in 0 until nd) samples[k] = bands[k].data[i]
                    out.data[i] = combine(samples, 0, nd, method, o.kappa, o.iterations, tmp, tmp2)
                }
                raster.writeRows(y0, out)
                y0 += r
            }
            return raster
        } catch (e: Throwable) {
            raster.close()
            throw e
        }
    }

    private fun combineTiles(
        store: FrameStore,
        used: List<Int>,
        warps: Map<Int, QuadWarp>,
        method: StackMethod,
        o: StackOptions,
        w: Int,
        h: Int,
        ch: Int,
        progress: (Float) -> Unit,
        checkCancel: () -> Unit,
        pool: ExecutorService?,
        threads: Int,
    ): FloatImage {
        val n = used.size
        val out = FloatImage(w, h, ch)
        val inv = used.map { warps.getValue(it) }
        val rowsBudget = (BUDGET / (n.toLong() * w * ch * 4)).toInt()
        val tileRows = max(1, min(o.tileRows, rowsBudget))
        // один буфер на все полосы: n кадров × пиксели полосы × каналы
        val buf = FloatArray(n * tileRows * w * ch)
        var ty0 = 0
        while (ty0 < h) {
            checkCancel()
            val ty1 = min(h, ty0 + tileRows)
            val tileP = (ty1 - ty0) * w
            buf.fill(Float.NaN, 0, n * tileP * ch)
            // раскладка буфера [кадр][канал][пиксель]: каждый поток пишет в свою непрерывную часть;
            // в памяти одновременно не больше [threads] полос кадров
            parallelFor(pool, n) { k -> warpInto(store, used[k], inv[k], ty0, ty1, w, h, ch, buf, k * ch * tileP) }
            checkCancel()
            val total = tileP * ch
            val chunks = if (pool == null) 1 else threads * 4
            val step = (total + chunks - 1) / chunks
            parallelFor(pool, chunks) { q ->
                val tmp = FloatArray(n)
                val tmp2 = FloatArray(n)
                for (i in q * step until min(total, (q + 1) * step)) {
                    val c = i / tileP
                    val p = i - c * tileP
                    out.data[c * w * h + ty0 * w + p] = combine(buf, i, n, method, o.kappa, o.iterations, tmp, tmp2, stride = ch * tileP)
                }
            }
            ty0 = ty1
            progress(0.3f + 0.7f * ty0 / h)
        }
        return out
    }

    /** Параллельный цикл; исключение задачи пробрасывается как есть. */
    private fun parallelFor(pool: ExecutorService?, count: Int, body: (Int) -> Unit) {
        if (pool == null || count <= 1) {
            for (i in 0 until count) body(i)
            return
        }
        val futures = (0 until count).map { i -> pool.submit(Callable { body(i) }) }
        var error: Throwable? = null
        for (f in futures) {
            try {
                f.get()
            } catch (e: ExecutionException) {
                if (error == null) error = e.cause ?: e
            }
        }
        error?.let { throw it }
    }

    /**
     * Перенос ([t] — «опорный → кадр») + билинейная интерполяция кадра в полосу [ty0, ty1) опорного кадра.
     * Полоса делится на блоки столбцов так, чтобы читаемая область кадра (образ блока) не превышала [REGION_BUDGET]
     * отсчётов независимо от поворота поля: при повороте θ образ полной полосы выше на W·sin θ строк.
     */
    private fun warpInto(store: FrameStore, idx: Int, t: QuadWarp, ty0: Int, ty1: Int, w: Int, h: Int, ch: Int, buf: FloatArray, dst: Int) {
        var blocks = 1
        while (true) {
            val bw = (w + blocks - 1) / blocks
            var fits = true
            var xa = 0
            while (xa < w) {
                val fp = footprint(t, xa, min(w, xa + bw), ty0, ty1, w, h)
                if (fp != null && fp.areaSamples(ch) > REGION_BUDGET) {
                    fits = false; break
                }
                xa += bw
            }
            if (fits || bw <= MIN_BLOCK) break
            blocks *= 2
        }
        val bw = (w + blocks - 1) / blocks
        var xa = 0
        while (xa < w) {
            val xb = min(w, xa + bw)
            footprint(t, xa, xb, ty0, ty1, w, h)?.let { warpBlock(store, idx, t, it, ty0, ty1, xa, xb, w, h, ch, buf, dst) }
            xa = xb
        }
    }

    /** Габарит в кадре (с запасом 2 пикс., обрезанный по кадру) образа блока [xa, xb) × [ty0, ty1); null — вне кадра. */
    private class Footprint(val x0: Int, val y0: Int, val x1: Int, val y1: Int) {
        fun areaSamples(ch: Int): Long = (x1 - x0 + 1).toLong() * (y1 - y0 + 1) * ch
    }

    private fun footprint(t: QuadWarp, xa: Int, xb: Int, ty0: Int, ty1: Int, w: Int, h: Int): Footprint? {
        var minX = Double.MAX_VALUE
        var maxX = -Double.MAX_VALUE
        var minY = Double.MAX_VALUE
        var maxY = -Double.MAX_VALUE
        fun probe(x: Double, y: Double) {
            val sx = t.mapX(x, y)
            val sy = t.mapY(x, y)
            minX = min(minX, sx); maxX = max(maxX, sx); minY = min(minY, sy); maxY = max(maxY, sy)
        }
        // модель гладкая и почти аффинная: экстремумы — на границе блока
        for (k in 0..16) {
            val x = xa + (xb - 1.0 - xa) * k / 16
            probe(x, ty0.toDouble()); probe(x, ty1 - 1.0)
        }
        for (k in 0..8) {
            val y = ty0 + (ty1 - 1.0 - ty0) * k / 8
            probe(xa.toDouble(), y); probe(xb - 1.0, y)
        }
        val bx0 = max(0, floor(minX).toInt() - 2)
        val bx1 = min(w - 1, ceil(maxX).toInt() + 2)
        val by0 = max(0, floor(minY).toInt() - 2)
        val by1 = min(h - 1, ceil(maxY).toInt() + 2)
        return if (bx0 > bx1 || by0 > by1) null else Footprint(bx0, by0, bx1, by1)
    }

    private fun warpBlock(
        store: FrameStore,
        idx: Int,
        t: QuadWarp,
        fp: Footprint,
        ty0: Int,
        ty1: Int,
        xa: Int,
        xb: Int,
        w: Int,
        h: Int,
        ch: Int,
        buf: FloatArray,
        dst: Int,
    ) {
        val bx0 = fp.x0
        val by0 = fp.y0
        val bw = fp.x1 - fp.x0 + 1
        val bh = fp.y1 - fp.y0 + 1
        val src = store.readRegion(idx, bx0, by0, bw, bh)
        val plane = bw * bh
        val tileP = (ty1 - ty0) * w
        val maxSx = w - 1.0
        val maxSy = h - 1.0
        val qa = t.a
        val qb = t.b
        val invS = 1.0 / t.s
        for (y in ty0 until ty1) {
            // вдоль строки v постоянно: x' = ax + u·(bx + cx·u)
            val vv = (y - t.cy) / t.s
            val ax = qa[0] + qa[2] * vv + qa[5] * vv * vv
            val bxq = qa[1] + qa[4] * vv
            val cxq = qa[3]
            val ay = qb[0] + qb[2] * vv + qb[5] * vv * vv
            val byq = qb[1] + qb[4] * vv
            val cyq = qb[3]
            val rowP = (y - ty0) * w
            for (x in xa until xb) {
                // u — напрямую (без накопления ошибки); почти целые координаты — точно целые (тождественный перенос без пересэмплинга)
                val u = (x - t.cx) * invS
                val sx = snap(ax + u * (bxq + cxq * u))
                val sy = snap(ay + u * (byq + cyq * u))
                if (sx >= -1e-6 && sy >= -1e-6 && sx <= maxSx + 1e-6 && sy <= maxSy + 1e-6) {
                    val cx = sx.coerceIn(0.0, maxSx)
                    val cy = sy.coerceIn(0.0, maxSy)
                    val ix = min(floor(cx).toInt(), w - 1)
                    val iy = min(floor(cy).toInt(), h - 1)
                    val fx = (cx - ix).toFloat()
                    val fy = (cy - iy).toFloat()
                    val lx = (ix - bx0).coerceIn(0, bw - 1)
                    val ly = (iy - by0).coerceIn(0, bh - 1)
                    val lx1 = min(lx + 1, bw - 1)
                    val ly1 = min(ly + 1, bh - 1)
                    val p = rowP + x
                    for (c in 0 until ch) {
                        val base = c * plane
                        val v00 = src.data[base + ly * bw + lx]
                        val v10 = src.data[base + ly * bw + lx1]
                        val v01 = src.data[base + ly1 * bw + lx]
                        val v11 = src.data[base + ly1 * bw + lx1]
                        val top = v00 + (v10 - v00) * fx
                        val bot = v01 + (v11 - v01) * fx
                        buf[dst + c * tileP + p] = top + (bot - top) * fy
                    }
                }
            }
        }
    }

    companion object {
        /** Длинная сторона изображения для поиска звёзд при совмещении. */
        const val ALIGN_MAX_SIDE = 2048

        /** Предел буфера отсчётов одной полосы (байт). */
        private const val BUDGET = 64L shl 20

        /**
         * Предел читаемой за раз области кадра (отсчётов): 2 млн × 4 байта = 8 МБ на поток. Неповёрнутая полоса
         * 12-Мп кадра укладывается целиком (чтение сплошными строками), повёрнутая делится на блоки столбцов.
         */
        private const val REGION_BUDGET = 2_000_000L

        /** Самый узкий блок столбцов. */
        private const val MIN_BLOCK = 64

        /** Нижняя граница σ при MAD = 0: половина ступени 8-битного кадра (значения нормированы на 0..1). */
        internal const val QUANT_FLOOR = 0.5 / 255.0

        /** Не больше потоков (каждый держит полосу кадра). */
        private const val MAX_THREADS = 8

        /** Кадров, в которых звёзды ищутся одновременно (каждый — до ~40 МБ). */
        private const val DETECT_PARALLEL = 3

        /**
         * Объединение отсчётов buf[off + k·stride], k < n (NaN — нет данных). Отсчёты сортируются (их немного);
         * каппа-сигма: первая итерация — от медианы и MAD (устойчиво к одиночному яркому следу), далее — от среднего
         * и СКО оставшихся; итог — среднее оставшихся. Без данных — 0.
         */
        internal fun combine(
            buf: FloatArray,
            off: Int,
            n: Int,
            method: StackMethod,
            kappa: Double,
            iterations: Int,
            tmp: FloatArray,
            tmp2: FloatArray,
            stride: Int = 1,
        ): Float {
            var m = 0
            var idx = off
            for (k in 0 until n) {
                val v = buf[idx]
                idx += stride
                if (v.isFinite()) tmp[m++] = v // NaN и ±∞ — нет данных
            }
            if (m == 0) return 0f
            if (m == 1) return tmp[0]
            if (method == StackMethod.MEAN) {
                var s = 0.0
                for (i in 0 until m) s += tmp[i]
                return (s / m).toFloat()
            }
            sortSmall(tmp, m)
            val half = m / 2
            val med = if (m and 1 == 1) tmp[half] else (tmp[half - 1] + tmp[half]) * 0.5f
            if (method != StackMethod.KAPPA_SIGMA || m <= 2) return med
            // MAD: слияние двух отсортированных последовательностей отклонений (левая часть — в обратном порядке)
            var li = half - 1
            var ri = if (m and 1 == 1) half else half
            var r = 0
            while (r < m) {
                val dl = if (li >= 0) med - tmp[li] else Float.MAX_VALUE
                val dr = if (ri < m) tmp[ri] - med else Float.MAX_VALUE
                if (dl <= dr) {
                    tmp2[r++] = dl; li--
                } else {
                    tmp2[r++] = dr; ri++
                }
                if (r > half) break
            }
            val mad = if (m and 1 == 1) tmp2[half] else (tmp2[half - 1] + tmp2[half]) * 0.5f
            // MAD = 0 (больше половины отсчётов совпадают — ровный фон 8-битных кадров): СКО всех отсчётов включало бы
            // сам выброс, поэтому σ берётся снизу — половина ступени 8 бит; отсчёты в пределах ±1 ступени остаются
            val floor = if (mad == 0f) QUANT_FLOOR else 0.0
            val sigma = max(mad * 1.4826, floor)
            var lo = med - kappa * sigma
            var hi = med + kappa * sigma
            var mean = med.toDouble()
            val iters = max(1, iterations)
            for (it in 0 until iters) {
                // отсчёты отсортированы — оставшиеся образуют непрерывный диапазон
                var a = 0
                while (a < m && tmp[a] < lo) a++
                var b = m - 1
                while (b >= a && tmp[b] > hi) b--
                if (b < a) return med
                var s = 0.0
                var s2 = 0.0
                for (i in a..b) {
                    val v = tmp[i].toDouble()
                    s += v; s2 += v * v
                }
                val c = b - a + 1
                mean = s / c
                val sd = sqrt(max(0.0, s2 / c - mean * mean))
                if (it == iters - 1 || sd == 0.0) break
                val sdEff = max(sd, floor)
                lo = mean - kappa * sdEff
                hi = mean + kappa * sdEff
            }
            return mean.toFloat()
        }

        /** Сортировка вставками первых [m] элементов (для десятков отсчётов быстрее общих методов). */
        private fun sortSmall(a: FloatArray, m: Int) {
            if (m > 48) {
                java.util.Arrays.sort(a, 0, m)
                return
            }
            for (i in 1 until m) {
                val v = a[i]
                var j = i - 1
                while (j >= 0 && a[j] > v) {
                    a[j + 1] = a[j]; j--
                }
                a[j + 1] = v
            }
        }
    }
}
