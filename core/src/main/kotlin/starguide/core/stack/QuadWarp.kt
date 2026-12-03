package starguide.core.stack

import starguide.core.solve.WcsFit
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Преобразование «опорный кадр → кадр» квадратичным многочленом в нормированных координатах опорного
 * (u = (x − cx)/s, v = (y − cy)/s): x' = a0 + a1·u + a2·v + a3·u² + a4·u·v + a5·v², y' — так же с b.
 *
 * Зачем больше, чем аффинное: при дрейфе неба по кадру (штатив без гида) меняется перспектива гномонической
 * проекции — смещение растёт к краям как δ·x²/f, а дисторсия широкоугольного объектива добавляет такой же
 * квадратичный член. За 10 минут у объектива 70° это десятки пикселей на краях, которые аффинная модель не берёт.
 */
internal class QuadWarp(val cx: Double, val cy: Double, val s: Double, val a: DoubleArray, val b: DoubleArray) {
    val isAffine: Boolean get() = a[3] == 0.0 && a[4] == 0.0 && a[5] == 0.0 && b[3] == 0.0 && b[4] == 0.0 && b[5] == 0.0

    fun mapX(x: Double, y: Double): Double {
        val u = (x - cx) / s
        val v = (y - cy) / s
        return a[0] + a[1] * u + a[2] * v + a[3] * u * u + a[4] * u * v + a[5] * v * v
    }

    fun mapY(x: Double, y: Double): Double {
        val u = (x - cx) / s
        val v = (y - cy) / s
        return b[0] + b[1] * u + b[2] * v + b[3] * u * u + b[4] * u * v + b[5] * v * v
    }

    companion object {
        /** Квадратичная форма аффинного преобразования [t] (опорный → кадр) для кадра w×h. */
        fun fromAffine(t: Transform2D, w: Int, h: Int): QuadWarp {
            val cx = (w - 1) / 2.0
            val cy = (h - 1) / 2.0
            val s = hypot(w.toDouble(), h.toDouble()) / 2
            // x' = t.a·(cx + s·u) + t.b·(cy + s·v) + t.tx
            val a = doubleArrayOf(t.a * cx + t.b * cy + t.tx, t.a * s, t.b * s, 0.0, 0.0, 0.0)
            val b = doubleArrayOf(t.c * cx + t.d * cy + t.ty, t.c * s, t.d * s, 0.0, 0.0, 0.0)
            return QuadWarp(cx, cy, s, a, b)
        }

        /** МНК по парам «опорный (rx, ry) → кадр (fx, fy)» с маской; квадратичная или аффинная модель. */
        fun fit(rx: DoubleArray, ry: DoubleArray, fx: DoubleArray, fy: DoubleArray, mask: BooleanArray, w: Int, h: Int, quadratic: Boolean): QuadWarp? {
            val cx = (w - 1) / 2.0
            val cy = (h - 1) / 2.0
            val s = hypot(w.toDouble(), h.toDouble()) / 2
            val np = if (quadratic) 6 else 3
            val ata = Array(np) { DoubleArray(np) }
            val atx = DoubleArray(np)
            val aty = DoubleArray(np)
            val phi = DoubleArray(6)
            var n = 0
            for (k in rx.indices) {
                if (!mask[k]) continue
                val u = (rx[k] - cx) / s
                val v = (ry[k] - cy) / s
                phi[0] = 1.0; phi[1] = u; phi[2] = v; phi[3] = u * u; phi[4] = u * v; phi[5] = v * v
                for (i in 0 until np) {
                    atx[i] += phi[i] * fx[k]
                    aty[i] += phi[i] * fy[k]
                    for (j in i until np) ata[i][j] += phi[i] * phi[j]
                }
                n++
            }
            if (n < np + 2) return null
            for (i in 0 until np) for (j in 0 until i) ata[i][j] = ata[j][i]
            val sa = WcsFit.solve(ata, atx) ?: return null
            val sb = WcsFit.solve(ata, aty) ?: return null
            return QuadWarp(cx, cy, s, DoubleArray(6) { if (it < np) sa[it] else 0.0 }, DoubleArray(6) { if (it < np) sb[it] else 0.0 })
        }
    }
}

/** Координата, отличающаяся от целой меньше чем на 1e−9, считается целой (тождественный перенос — без интерполяции). */
internal fun snap(v: Double): Double {
    val r = Math.rint(v)
    return if (abs(v - r) < 1e-9) r else v
}

/**
 * Уточнение модели переноса по звёздам: начиная с аффинного совмещения, звёзды опорного кадра заново сопоставляются
 * со звёздами кадра по предсказанию текущей модели, модель (квадратичная при ≥ 15 парах, иначе аффинная) подгоняется
 * МНК с отбраковкой выбросов; допуск сужается, а край кадра «дотягивается» по мере улучшения модели.
 */
internal object WarpRefiner {
    class Refined(val warp: QuadWarp, val rms: Double, val matches: Int)

    private const val MIN_QUAD = 15

    /**
     * @param frameToRef аффинное «кадр → опорный» из [FrameAligner]
     * @param affineRms его СКО (пикс.)
     */
    fun refine(
        refX: DoubleArray,
        refY: DoubleArray,
        frmX: DoubleArray,
        frmY: DoubleArray,
        frameToRef: Transform2D,
        affineRms: Double,
        w: Int,
        h: Int,
    ): Refined {
        val baseline = QuadWarp.fromAffine(frameToRef.inverse(), w, h)
        var warp = baseline
        var tol = max(3.0, 3 * affineRms + 1.0)
        var best = Refined(baseline, affineRms, 0)
        val diag = hypot(w.toDouble(), h.toDouble())
        var lastCount = -1
        for (iter in 0 until 6) {
            // пары по предсказанию: для каждой звезды опорного — ближайшая звезда кадра в пределах допуска
            val pr = ArrayList<Int>()
            val pf = ArrayList<Int>()
            val used = HashMap<Int, Int>()
            val dist = HashMap<Int, Double>()
            for (i in refX.indices) {
                val px = warp.mapX(refX[i], refY[i])
                val py = warp.mapY(refX[i], refY[i])
                var bj = -1
                var bd = tol
                for (j in frmX.indices) {
                    val d = hypot(frmX[j] - px, frmY[j] - py)
                    if (d <= bd) {
                        bd = d; bj = j
                    }
                }
                if (bj < 0) continue
                val prev = used[bj]
                if (prev == null || bd < dist.getValue(bj)) {
                    used[bj] = i; dist[bj] = bd
                }
            }
            for ((j, i) in used) {
                pr.add(i); pf.add(j)
            }
            val n = pr.size
            if (n < 6) break
            val rx = DoubleArray(n) { refX[pr[it]] }
            val ry = DoubleArray(n) { refY[pr[it]] }
            val fx = DoubleArray(n) { frmX[pf[it]] }
            val fy = DoubleArray(n) { frmY[pf[it]] }
            val quadratic = n >= MIN_QUAD
            val mask = BooleanArray(n) { true }
            var model: QuadWarp? = null
            var rms = 0.0
            for (round in 0 until 4) {
                val m = QuadWarp.fit(rx, ry, fx, fy, mask, w, h, quadratic) ?: break
                var sum = 0.0
                var cnt = 0
                val res = DoubleArray(n) { k -> hypot(m.mapX(rx[k], ry[k]) - fx[k], m.mapY(rx[k], ry[k]) - fy[k]) }
                for (k in 0 until n) if (mask[k]) {
                    sum += res[k] * res[k]; cnt++
                }
                rms = sqrt(sum / max(1, cnt))
                model = m
                val lim = max(3 * rms, 0.5)
                var changed = false
                for (k in 0 until n) {
                    val ok = res[k] <= lim
                    if (ok != mask[k]) {
                        mask[k] = ok; changed = true
                    }
                }
                if (!changed) break
            }
            val m = model ?: break
            // квадратичная модель не должна уводить кадр далеко от аффинной там, где звёзд нет
            if (!m.isAffine && !sane(m, baseline, w, h, 0.05 * diag)) break
            val inliers = mask.count { it }
            warp = m
            if (inliers >= 6 && (best.matches == 0 || rms <= best.rms * 1.2 || inliers > best.matches)) best = Refined(m, rms, inliers)
            tol = max(2.0, 4 * rms + 0.5)
            if (iter >= 2 && n == lastCount) break
            lastCount = n
        }
        return best
    }

    private fun sane(m: QuadWarp, base: QuadWarp, w: Int, h: Int, limit: Double): Boolean {
        for (iy in 0..4) for (ix in 0..4) {
            val x = ix / 4.0 * (w - 1)
            val y = iy / 4.0 * (h - 1)
            if (abs(m.mapX(x, y) - base.mapX(x, y)) > limit || abs(m.mapY(x, y) - base.mapY(x, y)) > limit) return false
        }
        return true
    }
}

/**
 * Совмещение кадра с опорным для сложения: подобие → (при плохой точности) аффинное → уточнение квадратичным
 * переносом ([WarpRefiner]). Общий для [Stacker] и [LiveStacker].
 */
internal object StarAlignment {
    sealed interface Outcome {
        /** [affine] — «кадр → опорный» (для отчёта), [warp] — «опорный → кадр» (для переноса). */
        class Ok(val affine: Transform2D, val warp: QuadWarp, val matches: Int, val rms: Double) : Outcome
        class NoMatch(val matches: Int) : Outcome
        class BadFit(val rms: Double) : Outcome
    }

    fun align(
        ref: List<starguide.core.solve.DetectedStar>,
        refX: DoubleArray,
        refY: DoubleArray,
        frame: List<starguide.core.solve.DetectedStar>,
        w: Int,
        h: Int,
        minMatches: Int,
        maxRms: Double,
    ): Outcome {
        var r = FrameAligner.align(ref, frame, allowAffine = false)
        if (r != null && r.rmsPx > maxRms) {
            val aff = FrameAligner.align(ref, frame, allowAffine = true)
            if (aff != null && aff.rmsPx < r.rmsPx) r = aff
        }
        if (r == null) return Outcome.NoMatch(0)
        if (r.matches < minMatches) return Outcome.NoMatch(r.matches)
        var warp = QuadWarp.fromAffine(r.transform.inverse(), w, h)
        var matches = r.matches
        var rms = r.rmsPx
        val fx = DoubleArray(frame.size) { frame[it].x }
        val fy = DoubleArray(frame.size) { frame[it].y }
        val refined = WarpRefiner.refine(refX, refY, fx, fy, r.transform, r.rmsPx, w, h)
        val better = refined.rms <= rms * 1.05 + 0.05 || (refined.rms <= maxRms && refined.matches > matches)
        if (refined.matches >= minMatches && better) {
            warp = refined.warp; matches = refined.matches; rms = refined.rms
        }
        if (rms > maxRms) return Outcome.BadFit(rms)
        return Outcome.Ok(r.transform, warp, matches, rms)
    }
}
