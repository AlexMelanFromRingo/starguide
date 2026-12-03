package starguide.core.stack

import starguide.core.i18n.L10n
import starguide.core.i18n.tr
import starguide.core.image.FloatImage
import starguide.core.image.Stats
import starguide.core.solve.DetectedStar
import starguide.core.solve.StarDetector
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Параметры живого сложения.
 * @param kappa отбраковка отсчёта пикселя, отклонившегося от текущего среднего больше чем на κσ (σ — по Уэлфорду)
 * @param warmupFrames с какого числа накопленных отсчётов пикселя включается отбраковка
 * @param minMatches кадр с меньшим числом общих с опорным звёзд не принимается
 * @param maxRmsPx кадр с худшей точностью совмещения не принимается
 * @param maxStars сколько ярчайших звёзд искать в кадре
 * @param rejectBlurredFactor кадр отбрасывается, если медианная FWHM звёзд больше опорной в столько раз (ветер, тряска)
 */
data class LiveStackOptions(
    val kappa: Double = 3.0,
    val warmupFrames: Int = 5,
    val minMatches: Int = 6,
    val maxRmsPx: Double = 1.5,
    val maxStars: Int = 60,
    val rejectBlurredFactor: Double = 1.6,
)

enum class LiveRejectKind { NO_STARS, NO_MATCH, BAD_FIT, BLURRED, SIZE_MISMATCH, INVALID }

sealed interface LiveFrameResult {
    /** Кадр добавлен; [transform] — «кадр → опорный», [fwhmPx] — медианная FWHM звёзд кадра. */
    data class Accepted(val transform: Transform2D, val matches: Int, val rmsPx: Double, val fwhmPx: Double) : LiveFrameResult

    /** Кадр не добавлен; [reason] — на текущем языке. */
    data class Rejected(val reason: String, val kind: LiveRejectKind) : LiveFrameResult
}

/**
 * Живое сложение коротких кадров по мере съёмки (камеры телефонов ограничивают выдержку долями секунды —
 * вместо сотен сохранённых кадров они сразу складываются в накопитель).
 *
 * Первый кадр, где найдено ≥ 8 звёзд, становится опорным; следующие совмещаются с ним по звёздам ([FrameAligner]:
 * подобие, при плохой точности — аффинное), переносятся билинейно и добавляются к среднему по Уэлфорду
 * (среднее и M2 для каждого отсчёта, число отсчётов — для каждого пикселя). Когда у пикселя накопилось
 * [LiveStackOptions.warmupFrames] отсчётов, новый отсчёт, отклонившийся хотя бы в одном канале больше чем на κσ
 * (σ — не меньше половины шума опорного кадра), не учитывается — так пропадают следы спутников и самолётов.
 *
 * Память: среднее и M2 (по 4 байта на отсчёт) + счётчик (4 байта на пиксель) + яркость кадра для поиска звёзд;
 * кадры не хранятся. [add] вызывается из одного потока; [snapshot] и [preview] можно вызывать параллельно из другого.
 */
class LiveStacker(val width: Int, val height: Int, val channels: Int, val options: LiveStackOptions = LiveStackOptions()) {
    init {
        require(width > 0 && height > 0 && channels in 1..4) { "недопустимый размер серии ${width}×$height×$channels" }
        require(options.kappa > 0 && options.warmupFrames >= 1 && options.rejectBlurredFactor > 1) { "неверные параметры живого сложения" }
    }

    private val plane = width * height
    private val mean = FloatArray(plane * channels)
    private val m2 = FloatArray(plane * channels)
    private val count = IntArray(plane)

    /** Блокировка накопителя (добавление против чтения снимка). */
    private val acc = Any()

    /** Последовательность вызовов [add] и [reset]. */
    private val sequence = Any()

    private val lumBuf = if (channels == 1) FloatArray(0) else FloatArray(plane)
    private val workspace = StarDetector.Workspace()
    private var refStars: List<DetectedStar>? = null
    private var refX = DoubleArray(0)
    private var refY = DoubleArray(0)
    private val noiseFloor = FloatArray(channels)

    @Volatile
    var acceptedCount: Int = 0
        private set

    @Volatile
    var rejectedCount: Int = 0
        private set

    /** Медианная FWHM звёзд опорного кадра (пикс.); null — опорного кадра ещё нет. */
    @Volatile
    var referenceFwhmPx: Double? = null
        private set

    /** Отсчётов, отброшенных каппа-сигмой (для отладки и статистики). */
    @Volatile
    var rejectedSamples: Long = 0
        private set

    fun add(frame: FloatImage): LiveFrameResult = synchronized(sequence) {
        val r = process(frame)
        if (r is LiveFrameResult.Accepted) acceptedCount++ else rejectedCount++
        r
    }

    private fun reject(kind: LiveRejectKind, reason: String) = LiveFrameResult.Rejected(reason, kind)

    private fun process(frame: FloatImage): LiveFrameResult {
        if (frame.width != width || frame.height != height || frame.channels != channels) {
            return reject(
                LiveRejectKind.SIZE_MISMATCH,
                tr(
                    "Frame size ${frame.width}×${frame.height} differs from the series ${width}×$height",
                    "Размер кадра ${frame.width}×${frame.height} отличается от серии ${width}×$height",
                    "Розмір кадру ${frame.width}×${frame.height} відрізняється від серії ${width}×$height",
                ),
            )
        }
        // яркость для поиска звёзд и заодно проверка на NaN/бесконечность
        val lum = luminanceChecked(frame) ?: return reject(
            LiveRejectKind.INVALID,
            tr("The frame contains invalid values (NaN or infinity)", "Кадр содержит недопустимые значения (NaN или бесконечность)", "Кадр містить неприпустимі значення (NaN або нескінченність)"),
        )
        val det = StarDetector.analyze(lum, options.maxStars, 5.0, workspace)
        val stars = det.stars
        val ref = refStars
        val minStars = if (ref == null) REFERENCE_MIN_STARS else max(3, options.minMatches)
        if (stars.size < minStars) {
            return reject(
                LiveRejectKind.NO_STARS,
                tr("Too few stars in the frame: ${stars.size}", "Мало звёзд в кадре: ${stars.size}", "Замало зірок у кадрі: ${stars.size}"),
            )
        }
        val fwhm = medianFwhm(stars)
        if (ref == null) {
            // опорный кадр
            for (c in 0 until channels) noiseFloor[c] = max(1e-4f, 0.5f * Stats.medianSigma(frame.data, c * plane, plane, 200_000).second)
            accumulate(frame, QuadWarp.fromAffine(Transform2D.IDENTITY, width, height))
            refStars = stars
            refX = DoubleArray(stars.size) { stars[it].x }
            refY = DoubleArray(stars.size) { stars[it].y }
            referenceFwhmPx = fwhm
            return LiveFrameResult.Accepted(Transform2D.IDENTITY, stars.size, 0.0, fwhm)
        }
        val refFwhm = referenceFwhmPx ?: fwhm
        if (fwhm > options.rejectBlurredFactor * refFwhm) {
            val a = L10n.num(fwhm, 1)
            val b = L10n.num(refFwhm, 1)
            return reject(
                LiveRejectKind.BLURRED,
                tr(
                    "Stars are blurred (wind or shake): FWHM $a px, reference $b px",
                    "Звёзды размыты (ветер или тряска): FWHM $a пикс., у опорного $b пикс.",
                    "Зорі розмиті (вітер або трясіння): FWHM $a пікс., в опорного $b пікс.",
                ),
            )
        }
        var r = FrameAligner.align(ref, stars, allowAffine = false)
        if (r != null && r.rmsPx > options.maxRmsPx) {
            val aff = FrameAligner.align(ref, stars, allowAffine = true)
            if (aff != null && aff.rmsPx < r.rmsPx) r = aff
        }
        // уточнение переноса (квадратичная модель — перспектива при дрейфе и дисторсия к краям кадра)
        var warp: QuadWarp? = null
        if (r != null && r.matches >= options.minMatches) {
            val fxs = DoubleArray(stars.size) { stars[it].x }
            val fys = DoubleArray(stars.size) { stars[it].y }
            val refined = WarpRefiner.refine(refX, refY, fxs, fys, r.transform, r.rmsPx, width, height)
            if (refined.matches >= options.minMatches && refined.rms <= r.rmsPx * 1.05 + 0.05) {
                warp = refined.warp
                r = AlignResult(r.transform, refined.matches, refined.rms)
            }
        }
        if (r == null || r.matches < options.minMatches) {
            return reject(
                LiveRejectKind.NO_MATCH,
                if (r == null) {
                    tr("Could not align with the reference frame", "Не удалось совместить с опорным кадром", "Не вдалося сумістити з опорним кадром")
                } else {
                    tr("Too few common stars: ${r.matches}", "Мало общих звёзд: ${r.matches}", "Замало спільних зірок: ${r.matches}")
                },
            )
        }
        if (r.rmsPx > options.maxRmsPx) {
            val e = L10n.num(r.rmsPx, 1)
            return reject(LiveRejectKind.BAD_FIT, tr("Poor alignment: RMS $e px", "Плохое совмещение: СКО $e пикс.", "Погане суміщення: СКВ $e пікс."))
        }
        accumulate(frame, warp ?: QuadWarp.fromAffine(r.transform.inverse(), width, height))
        return LiveFrameResult.Accepted(r.transform, r.matches, r.rmsPx, fwhm)
    }

    /** Яркость кадра (для 1 канала — сам кадр); null — есть нечисловые значения. */
    private fun luminanceChecked(frame: FloatImage): FloatImage? {
        val d = frame.data
        if (channels == 1) {
            for (v in d) if (!v.isFinite()) return null
            return frame
        }
        var bad = false
        if (channels == 3) {
            for (i in 0 until plane) {
                val r = d[i]
                val g = d[plane + i]
                val b = d[2 * plane + i]
                val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                if (!l.isFinite()) bad = true
                lumBuf[i] = l
            }
        } else {
            val k = 1f / channels
            for (i in 0 until plane) {
                var s = 0f
                for (c in 0 until channels) s += d[c * plane + i]
                if (!s.isFinite()) bad = true
                lumBuf[i] = s * k
            }
        }
        // веса положительны: любой NaN/±∞ во входе даёт нечисловую сумму (∞ − ∞ = NaN)
        return if (bad) null else FloatImage(width, height, 1, lumBuf)
    }

    private fun medianFwhm(stars: List<DetectedStar>): Double {
        val a = stars.take(30).map { it.fwhm }.sorted()
        return if (a.isEmpty()) 0.0 else a[a.size / 2]
    }

    /** Перенос кадра в систему опорного ([warp] — «опорный → кадр») и добавление к накопителю (параллельно по полосам строк). */
    private fun accumulate(frame: FloatImage, warp: QuadWarp) {
        synchronized(acc) {
            val bands = THREADS * 2
            val step = (height + bands - 1) / bands
            var rejected = 0L
            val parts = parallel(bands) { b ->
                val y0 = b * step
                val y1 = min(height, y0 + step)
                if (y0 < y1) accumulateRows(frame, warp, y0, y1) else 0L
            }
            for (p in parts) rejected += p
            rejectedSamples += rejected
        }
    }

    private fun accumulateRows(frame: FloatImage, t: QuadWarp, y0: Int, y1: Int): Long {
        val src = frame.data
        val w = width
        val h = height
        val maxX = w - 1.0
        val maxY = h - 1.0
        val warm = max(2, options.warmupFrames) // σ определена с двух отсчётов
        val kappa = options.kappa.toFloat()
        val v = FloatArray(channels)
        var rejected = 0L
        val qa = t.a
        val qb = t.b
        val du = 1.0 / t.s
        for (y in y0 until y1) {
            // вдоль строки v постоянно: x' = ax + u·(bx + cx·u)
            val vv = (y - t.cy) / t.s
            val ax = qa[0] + qa[2] * vv + qa[5] * vv * vv
            val bx = qa[1] + qa[4] * vv
            val cxq = qa[3]
            val ay = qb[0] + qb[2] * vv + qb[5] * vv * vv
            val by = qb[1] + qb[4] * vv
            val cyq = qb[3]
            var u = -t.cx / t.s
            var p = y * w
            for (x in 0 until w) {
                val sx = ax + u * (bx + cxq * u)
                val sy = ay + u * (by + cyq * u)
                if (sx >= -1e-6 && sy >= -1e-6 && sx <= maxX + 1e-6 && sy <= maxY + 1e-6) {
                    val cx = if (sx < 0.0) 0.0 else if (sx > maxX) maxX else sx
                    val cy = if (sy < 0.0) 0.0 else if (sy > maxY) maxY else sy
                    var ix = cx.toInt()
                    var iy = cy.toInt()
                    if (ix > w - 2) ix = max(0, w - 2)
                    if (iy > h - 2) iy = max(0, h - 2)
                    val fx = (cx - ix).toFloat()
                    val fy = (cy - iy).toFloat()
                    val x1 = min(ix + 1, w - 1)
                    val y1i = min(iy + 1, h - 1)
                    val i00 = iy * w + ix
                    val i10 = iy * w + x1
                    val i01 = y1i * w + ix
                    val i11 = y1i * w + x1
                    for (c in 0 until channels) {
                        val o = c * plane
                        val a = src[o + i00]
                        val b = src[o + i10]
                        val top = a + (b - a) * fx
                        val cc = src[o + i01]
                        val d = src[o + i11]
                        val bot = cc + (d - cc) * fx
                        v[c] = top + (bot - top) * fy
                    }
                    val n = count[p]
                    if (n == 0) {
                        for (c in 0 until channels) {
                            mean[c * plane + p] = v[c]
                            m2[c * plane + p] = 0f
                        }
                        count[p] = 1
                    } else {
                        var reject = false
                        if (n >= warm) {
                            val inv = 1f / (n - 1)
                            for (c in 0 until channels) {
                                val q = c * plane + p
                                val sd = max(sqrt(m2[q] * inv), noiseFloor[c])
                                if (abs(v[c] - mean[q]) > kappa * sd) {
                                    reject = true; break
                                }
                            }
                        }
                        if (reject) {
                            rejected++
                        } else {
                            val n1 = n + 1
                            val k = 1f / n1
                            for (c in 0 until channels) {
                                val q = c * plane + p
                                val m = mean[q]
                                val dlt = v[c] - m
                                val nm = m + dlt * k
                                mean[q] = nm
                                m2[q] += dlt * (v[c] - nm)
                            }
                            count[p] = n1
                        }
                    }
                }
                u += du
                p++
            }
        }
        return rejected
    }

    /** Текущее среднее (непокрытые пиксели = 0). Копия; можно вызывать из другого потока. */
    fun snapshot(): FloatImage {
        val out = FloatImage(width, height, channels)
        synchronized(acc) {
            for (c in 0 until channels) {
                val o = c * plane
                for (i in 0 until plane) out.data[o + i] = if (count[i] > 0) mean[o + i] else 0f
            }
        }
        return out
    }

    /**
     * Уменьшенный снимок для экрана: усреднение блоков k×k (k — наименьшее целое, при котором длинная сторона ≤ [maxSide]),
     * непокрытые пиксели не учитываются. Растяжение — на стороне приложения.
     */
    fun preview(maxSide: Int): FloatImage {
        require(maxSide >= 1) { "maxSide должен быть ≥ 1" }
        val k = max(1, ceil(max(width, height).toDouble() / maxSide).toInt())
        val ow = max(1, width / k)
        val oh = max(1, height / k)
        val out = FloatImage(ow, oh, channels)
        val sum = DoubleArray(channels)
        synchronized(acc) {
            for (oy in 0 until oh) for (ox in 0 until ow) {
                sum.fill(0.0)
                var n = 0
                for (y in oy * k until min(height, oy * k + k)) {
                    var p = y * width + ox * k
                    for (x in 0 until k) {
                        if (ox * k + x >= width) break
                        if (count[p] > 0) {
                            for (c in 0 until channels) sum[c] += mean[c * plane + p]
                            n++
                        }
                        p++
                    }
                }
                if (n > 0) for (c in 0 until channels) out.data[c * ow * oh + oy * ow + ox] = (sum[c] / n).toFloat()
            }
        }
        return out
    }

    /** Начать заново: накопитель очищается, опорного кадра нет. */
    fun reset() {
        synchronized(sequence) {
            synchronized(acc) {
                mean.fill(0f)
                m2.fill(0f)
                count.fill(0)
                refStars = null
                referenceFwhmPx = null
                acceptedCount = 0
                rejectedCount = 0
                rejectedSamples = 0
            }
        }
    }

    private fun <T> parallel(count: Int, body: (Int) -> T): List<T> {
        val pool = POOL ?: return List(count) { body(it) }
        val futures = List(count) { i -> pool.submit(Callable { body(i) }) }
        return futures.map {
            try {
                it.get()
            } catch (e: ExecutionException) {
                throw e.cause ?: e
            }
        }
    }

    companion object {
        /** Минимум звёзд, чтобы кадр стал опорным. */
        const val REFERENCE_MIN_STARS = 8

        private val THREADS = min(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)

        /** Общий небольшой пул (≤ 4 потоков-демонов) для всех живых сложений. */
        private val POOL: ExecutorService? = if (THREADS > 1) {
            Executors.newFixedThreadPool(THREADS) { r -> Thread(r, "starguide-live").apply { isDaemon = true } }
        } else {
            null
        }
    }
}
