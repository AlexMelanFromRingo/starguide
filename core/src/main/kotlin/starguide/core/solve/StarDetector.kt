package starguide.core.solve

import starguide.core.image.FloatImage
import starguide.core.image.Stats
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Найденная звезда. Координаты — центр пикселя (i, j) = (i, j); [flux] — сумма над фоном в апертуре,
 * [peak] — максимум над фоном, [fwhm] — по вторым моментам (пикс.), [area] — пикселей выше порога.
 */
data class DetectedStar(val x: Double, val y: Double, val flux: Double, val peak: Double, val fwhm: Double, val area: Int)

/** Итог детекции со служебной статистикой кадра (для понятных причин отказа). */
internal class Detection(
    val stars: List<DetectedStar>,
    val backgroundMedian: Double,
    val noise: Double,
    val saturatedFraction: Double,
    val maxValue: Double,
    val rejectedHot: Int,
    val rejectedElongated: Int,
    val rejectedLarge: Int,
    val cancelled: Boolean = false,
)

/**
 * Детектор звёзд: фон — медианы по сетке ячеек (с отсечением звёзд и медианным фильтром 3×3) с билинейной
 * интерполяцией, шум — MAD по ячейкам; поиск — по слегка сглаженному (1-2-1) кадру выше порога [sigma]·σ;
 * связные области → центроид с гауссовым окном (итеративно), поток в апертуре.
 * Отсеиваются одиночные горячие пиксели, вытянутые следы (спутники, самолёты) и крупные засвеченные пятна (Луна, фонари).
 */
object StarDetector {
    fun detect(lum: FloatImage, maxStars: Int = 60, sigma: Double = 5.0): List<DetectedStar> =
        analyze(lum, maxStars, sigma).stars

    /** Переиспользуемые буферы детектора (для потоковой обработки кадров; не потокобезопасны). */
    internal class Workspace {
        var tmp = FloatArray(0)
        var sm = FloatArray(0)
        var visited = ByteArray(0)
        val queue = Growable(IntArray(4096))

        fun ensure(n: Int) {
            if (sm.size != n) {
                tmp = FloatArray(n); sm = FloatArray(n); visited = ByteArray(n)
            } else {
                visited.fill(0)
            }
        }
    }

    /**
     * @param stop опрашивается между полосами строк; true — прервать (результат с [Detection.cancelled])
     */
    internal fun analyze(
        input: FloatImage,
        maxStars: Int = 60,
        sigma: Double = 5.0,
        ws: Workspace? = null,
        stop: (() -> Boolean)? = null,
    ): Detection {
        val lum = input.luminance()
        val w = lum.width
        val h = lum.height
        var img = lum.data
        var maxValue = Double.NEGATIVE_INFINITY
        var saturated = 0
        var bad = 0
        for (v in img) {
            if (!v.isFinite()) {
                bad++; continue
            }
            if (v > maxValue) maxValue = v.toDouble()
            if (v >= 0.98f) saturated++
        }
        val satFraction = saturated.toDouble() / max(1, img.size - bad)
        if (w < 8 || h < 8 || maxStars <= 0 || bad == img.size) {
            return Detection(emptyList(), 0.0, 0.0, satFraction, if (maxValue.isFinite()) maxValue else 0.0, 0, 0, 0)
        }
        if (bad > 0) {
            // битые пиксели (NaN, ±∞: дефект матрицы, деление на ноль при калибровке) — заменяются медианой кадра,
            // чтобы не обнулять детекцию и не портить поток соседних звёзд
            val fill = Stats.medianSigma(img, 0, img.size).first
            img = FloatArray(img.size) { val v = img[it]; if (v.isFinite()) v else fill }
        }
        val work = ws ?: Workspace()
        work.ensure(w * h)
        val sm = smooth121(img, w, h, work.tmp, work.sm)
        val bg = Background.estimate(sm, w, h)
        // шум сглаженного кадра ≈ 0.375 шума исходного (для белого шума)
        val visited = work.visited
        val queue = work.queue
        val maxArea = max(400, w * h / 2000)
        val candidates = ArrayList<DetectedStar>()
        val exclusion = ArrayList<DoubleArray>()
        var rejHot = 0
        var rejElong = 0
        var rejLarge = 0
        val rowBg = FloatArray(w)
        val rowSig = FloatArray(w)
        val k = sigma.toFloat()
        for (y in 0 until h) {
            if (stop != null && (y and 63) == 0 && stop()) {
                return Detection(emptyList(), bg.median.toDouble(), bg.noise.toDouble() / 0.375, satFraction, maxValue, rejHot, rejElong, rejLarge, cancelled = true)
            }
            bg.row(y, rowBg, rowSig)
            val base = y * w
            for (x in 0 until w) {
                val i = base + x
                if (visited[i].toInt() != 0) continue
                if (!(sm[i] - rowBg[x] > k * rowSig[x])) continue
                // связная область (8-связность) по сглаженному кадру
                val region = flood(i, sm, w, h, bg, k, visited, queue, maxArea + 1)
                val comp = region.pixels
                if (region.total > maxArea) {
                    rejLarge++
                    // зона вокруг компактного засвеченного пятна: блики и кольца у края Луны/фонаря — не звёзды
                    // (длинный след спутника не компактен и зону не создаёт)
                    if (region.compact) exclusion.add(region.zone())
                    continue
                }
                if (comp.size < 3) continue
                when (val r = measure(comp, img, w, h, bg)) {
                    is Measure.Star -> candidates.add(r.star)
                    Measure.Hot -> rejHot++
                    Measure.Elongated -> rejElong++
                    Measure.Bad -> {}
                }
                if (candidates.size > 20_000) break
            }
            if (candidates.size > 20_000) break
        }
        if (exclusion.isNotEmpty()) {
            candidates.removeAll { st -> exclusion.any { z -> hypot(st.x - z[0], st.y - z[1]) < z[2] } }
        }
        candidates.sortByDescending { it.flux }
        return Detection(
            candidates.take(maxStars), bg.median.toDouble(), bg.noise.toDouble() / 0.375, satFraction, maxValue,
            rejHot, rejElong, rejLarge,
        )
    }

    /**
     * Радиус полупотока (HFR, пикс.) звезды [s] в круге [radius]: Σ(I·r)/ΣI над локальным фоном
     * (медиана кольца шириной 3 пикс. за радиусом). NaN — если сигнала нет.
     */
    fun hfr(lum: FloatImage, s: DetectedStar, radius: Int = 12): Double {
        val img = lum.luminance()
        val r0 = max(2, radius)
        val ring = ArrayList<Float>()
        val cx = s.x
        val cy = s.y
        val x0 = floor(cx - r0 - 3).toInt()
        val x1 = ceil(cx + r0 + 3).toInt()
        val y0 = floor(cy - r0 - 3).toInt()
        val y1 = ceil(cy + r0 + 3).toInt()
        for (y in max(0, y0)..min(img.height - 1, y1)) for (x in max(0, x0)..min(img.width - 1, x1)) {
            val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
            if (d > r0 && d <= r0 + 3 && img[x, y].isFinite()) ring.add(img[x, y])
        }
        val bgv = if (ring.isEmpty()) 0f else Stats.medianInPlace(ring.toFloatArray())
        var sum = 0.0
        var sumR = 0.0
        for (y in max(0, y0)..min(img.height - 1, y1)) for (x in max(0, x0)..min(img.width - 1, x1)) {
            val d = sqrt((x - cx) * (x - cx) + (y - cy) * (y - cy))
            if (d > r0) continue
            // без отсечения отрицательных: шум фона в среднем даёт ноль, а не завышает радиус
            val v = img[x, y] - bgv
            if (!v.isFinite()) continue
            sum += v; sumR += v * d
        }
        return if (sum > 0) sumR / sum else Double.NaN
    }

    private sealed interface Measure {
        class Star(val star: DetectedStar) : Measure
        data object Hot : Measure
        data object Elongated : Measure
        data object Bad : Measure
    }

    private fun measure(comp: IntArray, img: FloatArray, w: Int, h: Int, bg: Background): Measure {
        // пик и центроид моментами по исходному кадру
        var peak = -Float.MAX_VALUE
        var pi = comp[0]
        var s = 0.0
        var sx = 0.0
        var sy = 0.0
        var minX = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
        for (i in comp) {
            val x = i % w
            val y = i / w
            val v = img[i] - bg.at(x, y)
            if (v > peak) {
                peak = v; pi = i
            }
            if (v > 0) {
                s += v; sx += v * x; sy += v * y
            }
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        if (!(s > 0) || !(peak > 0)) return Measure.Bad
        var cx = sx / s
        var cy = sy / s
        var mxx = 0.0
        var myy = 0.0
        var mxy = 0.0
        for (i in comp) {
            val x = i % w
            val y = i / w
            val v = img[i] - bg.at(x, y)
            if (v > 0) {
                mxx += v * (x - cx) * (x - cx); myy += v * (y - cy) * (y - cy); mxy += v * (x - cx) * (y - cy)
            }
        }
        mxx /= s; myy /= s; mxy /= s
        // горячий пиксель: соседи по кресту почти на уровне фона
        val px = pi % w
        val py = pi / w
        var nb = 0.0
        var nn = 0
        for ((dx, dy) in CROSS) {
            val x = px + dx
            val y = py + dy
            if (x in 0 until w && y in 0 until h) {
                nb += img[y * w + x] - bg.at(x, y); nn++
            }
        }
        if (nn > 0 && nb / nn < 0.2 * peak) return Measure.Hot
        // вытянутость по собственным числам матрицы моментов
        val tr = mxx + myy
        val dt = sqrt(max(0.0, (mxx - myy) * (mxx - myy) / 4 + mxy * mxy))
        val l1 = tr / 2 + dt
        val l2 = max(tr / 2 - dt, 1e-6)
        if (l1 > 2.25 && sqrt(l1 / l2) > 2.5) return Measure.Elongated
        val sigmaEst = sqrt(max(tr / 2, 0.25))
        // центроид с гауссовым окном (как XWIN в SExtractor)
        val sw = sigmaEst.coerceIn(0.7, 6.0)
        val rad = min(15, ceil(3 * sw).toInt() + 1)
        val startX = cx
        val startY = cy
        var ok = true
        for (iter in 0 until 12) {
            var ws = 0.0
            var wx = 0.0
            var wy = 0.0
            val ix = cx.roundToInt()
            val iy = cy.roundToInt()
            for (y in max(0, iy - rad)..min(h - 1, iy + rad)) for (x in max(0, ix - rad)..min(w - 1, ix + rad)) {
                val dx = x - cx
                val dy = y - cy
                val r2 = dx * dx + dy * dy
                if (r2 > rad * rad) continue
                val v = img[y * w + x] - bg.at(x, y)
                val wgt = v * exp(-r2 / (2 * sw * sw))
                ws += wgt; wx += wgt * dx; wy += wgt * dy
            }
            if (!(ws > 0)) {
                ok = false; break
            }
            val ddx = 2 * wx / ws
            val ddy = 2 * wy / ws
            cx += ddx; cy += ddy
            if (abs(cx - startX) > 3 || abs(cy - startY) > 3) {
                ok = false; break
            }
            if (abs(ddx) + abs(ddy) < 1e-4) break
        }
        if (!ok || !cx.isFinite() || !cy.isFinite()) {
            cx = startX; cy = startY
        }
        // поток в апертуре
        val fwhm = 2.3548 * sigmaEst
        val ra = max(3.0, max(2.0 * fwhm, sqrt(comp.size / Math.PI) + 1.0))
        val ir = ceil(ra).toInt()
        var flux = 0.0
        val icx = cx.roundToInt()
        val icy = cy.roundToInt()
        for (y in max(0, icy - ir)..min(h - 1, icy + ir)) for (x in max(0, icx - ir)..min(w - 1, icx + ir)) {
            val dx = x - cx
            val dy = y - cy
            if (dx * dx + dy * dy <= ra * ra) flux += img[y * w + x] - bg.at(x, y)
        }
        flux = max(flux, s)
        return Measure.Star(DetectedStar(cx, cy, flux, peak.toDouble(), fwhm, comp.size))
    }

    private val CROSS = listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1)

    internal class Growable(var a: IntArray) {
        var n = 0
        fun add(v: Int) {
            if (n == a.size) a = a.copyOf(a.size * 2)
            a[n++] = v
        }
    }

    /** Связная область: первые пиксели (не больше лимита), общее число и габариты. */
    private class Region(val pixels: IntArray, val total: Int, val minX: Int, val minY: Int, val maxX: Int, val maxY: Int) {
        /** Пятно, а не линия: занимает заметную долю своего габаритного прямоугольника. */
        val compact: Boolean
            get() {
                val bw = (maxX - minX + 1).toDouble()
                val bh = (maxY - minY + 1).toDouble()
                // диск заполняет ~π/4 квадрата; почти горизонтальный след — тонкая полоса
                return total >= 0.4 * bw * bh && max(bw, bh) <= 3 * min(bw, bh)
            }

        /** Круг (x, y, r), накрывающий область с запасом. */
        fun zone(): DoubleArray {
            val cx = (minX + maxX) / 2.0
            val cy = (minY + maxY) / 2.0
            val r = hypot((maxX - minX) / 2.0, (maxY - minY) / 2.0)
            return doubleArrayOf(cx, cy, r * 1.3 + 10)
        }
    }

    /** Заливка 8-связной области выше порога; хранит не больше [cap] пикселей, но помечает все. */
    private fun flood(start: Int, sm: FloatArray, w: Int, h: Int, bg: Background, k: Float, visited: ByteArray, q: Growable, cap: Int): Region {
        q.n = 0
        q.add(start)
        visited[start] = 1
        var head = 0
        var total = 0
        var minX = Int.MAX_VALUE
        var minY = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE
        var maxY = Int.MIN_VALUE
        val out = Growable(IntArray(16))
        while (head < q.n) {
            val i = q.a[head++]
            total++
            if (out.n < cap) out.add(i)
            val x = i % w
            val y = i / w
            if (x < minX) minX = x
            if (x > maxX) maxX = x
            if (y < minY) minY = y
            if (y > maxY) maxY = y
            for (dy in -1..1) {
                val yy = y + dy
                if (yy < 0 || yy >= h) continue
                for (dx in -1..1) {
                    val xx = x + dx
                    if (xx < 0 || xx >= w || (dx == 0 && dy == 0)) continue
                    val j = yy * w + xx
                    if (visited[j].toInt() != 0) continue
                    if (sm[j] - bg.at(xx, yy) > k * bg.sigmaAt(xx, yy)) {
                        visited[j] = 1
                        q.add(j)
                    }
                }
            }
        }
        return Region(out.a.copyOf(out.n), total, minX, minY, maxX, maxY)
    }

    /** Сглаживание ядром [1 2 1]/4 по обеим осям (края — повтор крайнего пикселя). */
    private fun smooth121(src: FloatArray, w: Int, h: Int, tmp: FloatArray, out: FloatArray): FloatArray {
        for (y in 0 until h) {
            val b = y * w
            for (x in 0 until w) {
                val l = src[b + max(0, x - 1)]
                val r = src[b + min(w - 1, x + 1)]
                tmp[b + x] = 0.25f * l + 0.5f * src[b + x] + 0.25f * r
            }
        }
        for (y in 0 until h) {
            val up = max(0, y - 1) * w
            val dn = min(h - 1, y + 1) * w
            val b = y * w
            for (x in 0 until w) out[b + x] = 0.25f * tmp[up + x] + 0.5f * tmp[b + x] + 0.25f * tmp[dn + x]
        }
        return out
    }
}

/** Карта фона и шума по сетке ячеек с билинейной интерполяцией между центрами ячеек. */
internal class Background private constructor(
    private val w: Int,
    private val h: Int,
    private val cs: Int,
    private val nx: Int,
    private val ny: Int,
    private val bg: FloatArray,
    private val sig: FloatArray,
    val median: Float,
    val noise: Float,
) {
    fun at(x: Int, y: Int): Float = interp(bg, x, y)
    fun sigmaAt(x: Int, y: Int): Float = interp(sig, x, y)

    private fun interp(a: FloatArray, x: Int, y: Int): Float {
        val gx = ((x + 0.5f) / cs - 0.5f).coerceIn(0f, (nx - 1).toFloat())
        val gy = ((y + 0.5f) / cs - 0.5f).coerceIn(0f, (ny - 1).toFloat())
        val x0 = gx.toInt()
        val y0 = gy.toInt()
        val x1 = min(nx - 1, x0 + 1)
        val y1 = min(ny - 1, y0 + 1)
        val fx = gx - x0
        val fy = gy - y0
        val a0 = a[y0 * nx + x0] * (1 - fx) + a[y0 * nx + x1] * fx
        val a1 = a[y1 * nx + x0] * (1 - fx) + a[y1 * nx + x1] * fx
        return a0 * (1 - fy) + a1 * fy
    }

    private val colBg = FloatArray(nx)
    private val colSig = FloatArray(nx)

    /** Фон и шум для всей строки [y] (быстрее, чем [at] для каждого пикселя). Не потокобезопасно. */
    fun row(y: Int, outBg: FloatArray, outSig: FloatArray) {
        val gy = ((y + 0.5f) / cs - 0.5f).coerceIn(0f, (ny - 1).toFloat())
        val y0 = gy.toInt()
        val y1 = min(ny - 1, y0 + 1)
        val fy = gy - y0
        for (i in 0 until nx) {
            colBg[i] = bg[y0 * nx + i] * (1 - fy) + bg[y1 * nx + i] * fy
            colSig[i] = sig[y0 * nx + i] * (1 - fy) + sig[y1 * nx + i] * fy
        }
        for (x in 0 until w) {
            val gx = ((x + 0.5f) / cs - 0.5f).coerceIn(0f, (nx - 1).toFloat())
            val x0 = gx.toInt()
            val x1 = min(nx - 1, x0 + 1)
            val fx = gx - x0
            outBg[x] = colBg[x0] * (1 - fx) + colBg[x1] * fx
            outSig[x] = colSig[x0] * (1 - fx) + colSig[x1] * fx
        }
    }

    companion object {
        fun estimate(sm: FloatArray, w: Int, h: Int): Background {
            // ячейка в несколько раз больше звезды; маленький кадр (фрагмент для фокусировки) — одна ячейка
            var cs = (max(w, h) / 24).coerceIn(32, 64)
            if (min(w, h) < 2 * cs) cs = max(w, h)
            val nx = ceil(w.toDouble() / cs).toInt()
            val ny = ceil(h.toDouble() / cs).toInt()
            val bg = FloatArray(nx * ny)
            val sig = FloatArray(nx * ny)
            val step = max(1, cs / 32)
            val buf = FloatArray((cs / step + 1) * (cs / step + 1))
            val buf2 = FloatArray(buf.size)
            for (cy in 0 until ny) for (cx in 0 until nx) {
                var n = 0
                var y = cy * cs
                while (y < min(h, (cy + 1) * cs)) {
                    var x = cx * cs
                    while (x < min(w, (cx + 1) * cs)) {
                        val v = sm[y * w + x]
                        if (!v.isNaN()) buf[n++] = v
                        x += step
                    }
                    y += step
                }
                if (n == 0) continue
                var med = 0f
                var s = 0f
                var lo = -Float.MAX_VALUE
                var hi = Float.MAX_VALUE
                // две итерации отсечения: звёзды и горячие пиксели не тянут медиану
                for (iter in 0 until 3) {
                    var m = 0
                    for (j in 0 until n) {
                        val v = buf[j]
                        if (v in lo..hi) buf2[m++] = v
                    }
                    if (m < 8) break
                    med = Stats.medianInPlace(buf2, m)
                    for (j in 0 until m) buf2[j] = abs(buf2[j] - med)
                    s = Stats.medianInPlace(buf2, m) * 1.4826f
                    if (s == 0f) {
                        // квантованный кадр: СКО вместо MAD
                        var acc = 0.0
                        var c = 0
                        for (j in 0 until n) {
                            val v = buf[j]
                            if (v in lo..hi) {
                                acc += (v - med).toDouble() * (v - med); c++
                            }
                        }
                        s = sqrt(acc / max(1, c)).toFloat()
                    }
                    lo = med - 3 * s
                    hi = med + 3 * s
                }
                bg[cy * nx + cx] = med
                sig[cy * nx + cx] = s
            }
            val bgF = median3x3(bg, nx, ny)
            val sigF = median3x3(sig, nx, ny)
            val gMed = Stats.medianInPlace(bgF.copyOf())
            val gSig = Stats.medianInPlace(sigF.copyOf())
            // нижняя граница шума: чёрный/квантованный кадр не должен давать порог 0
            val floor = max(1e-5f, 0.2f * gSig)
            for (i in sigF.indices) sigF[i] = max(sigF[i], floor)
            return Background(w, h, cs, nx, ny, bgF, sigF, gMed, max(gSig, 1e-5f))
        }

        private fun median3x3(a: FloatArray, nx: Int, ny: Int): FloatArray {
            if (nx < 3 && ny < 3) return a.copyOf()
            val out = FloatArray(a.size)
            val tmp = FloatArray(9)
            for (y in 0 until ny) for (x in 0 until nx) {
                var n = 0
                for (dy in -1..1) for (dx in -1..1) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx in 0 until nx && yy in 0 until ny) tmp[n++] = a[yy * nx + xx]
                }
                out[y * nx + x] = Stats.medianInPlace(tmp, n)
            }
            return out
        }
    }
}
