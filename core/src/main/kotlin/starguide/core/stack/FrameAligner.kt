package starguide.core.stack

import starguide.core.solve.DetectedStar
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Результат совмещения: [transform] переводит координаты кадра в координаты опорного. */
data class AlignResult(val transform: Transform2D, val matches: Int, val rmsPx: Double)

/**
 * Совмещение кадра с опорным по звёздам: треугольники «звезда + две из 6 ближайших» среди ~30 ярчайших
 * сравниваются по форме (подобие, без зеркала), совпавшие голосуют за пары звёзд; лучшая гипотеза (подобие по двум
 * парам) уточняется МНК по всем ближайшим парам с сужением допуска (подобие или аффинное при [allowAffine]).
 * Возвращает null, если общих звёзд нет или совпадение может быть случайным.
 */
object FrameAligner {
    private const val TOP = 30
    private const val K = 6
    private const val EPS = 0.012

    fun align(ref: List<DetectedStar>, frame: List<DetectedStar>, allowAffine: Boolean = false): AlignResult? =
        alignDetailed(ref, frame, allowAffine)?.result

    /** Совмещение и сами пары: координаты звёзд кадра ([fx], [fy]) и опорного ([rx], [ry]). */
    internal class Detailed(val result: AlignResult, val fx: DoubleArray, val fy: DoubleArray, val rx: DoubleArray, val ry: DoubleArray)

    internal fun alignDetailed(ref: List<DetectedStar>, frame: List<DetectedStar>, allowAffine: Boolean = false): Detailed? {
        if (ref.size < 3 || frame.size < 3) return null
        val r = ref.sortedByDescending { it.flux }.take(80)
        val f = frame.sortedByDescending { it.flux }.take(80)
        val rx = DoubleArray(r.size) { r[it].x }
        val ry = DoubleArray(r.size) { r[it].y }
        val fx = DoubleArray(f.size) { f[it].x }
        val fy = DoubleArray(f.size) { f[it].y }
        val nr = min(TOP, r.size)
        val nf = min(TOP, f.size)
        val refTris = triangles(rx, ry, nr)
        val frameTris = triangles(fx, fy, nf)
        // индекс треугольников опорного кадра по (r2, r3)
        val nb = (1.0 / EPS).toInt() + 1
        val grid = HashMap<Int, MutableList<Tri>>()
        for (t in refTris) grid.getOrPut(cell(t.r2, nb) * nb + cell(t.r3, nb)) { ArrayList() }.add(t)
        val votes = Array(nf) { IntArray(nr) }
        for (t in frameTris) {
            val c2 = cell(t.r2, nb)
            val c3 = cell(t.r3, nb)
            for (i in c2 - 1..c2 + 1) for (j in c3 - 1..c3 + 1) {
                val list = grid[i * nb + j] ?: continue
                for (u in list) {
                    if (abs(u.r2 - t.r2) > EPS || abs(u.r3 - t.r3) > EPS || u.parity != t.parity) continue
                    val sr = t.s1 / u.s1
                    if (sr < 0.7 || sr > 1.4) continue
                    votes[t.v[0]][u.v[0]]++
                    votes[t.v[1]][u.v[1]]++
                    votes[t.v[2]][u.v[2]]++
                }
            }
        }
        // кандидаты соответствий: (звезда кадра, звезда опорного) с наибольшими голосами
        val pairs = ArrayList<IntArray>()
        for (i in 0 until nf) {
            var best = -1
            var bv = 0
            var second = 0
            for (j in 0 until nr) {
                val v = votes[i][j]
                if (v > bv) {
                    second = bv; bv = v; best = j
                } else if (v > second) second = v
            }
            if (best >= 0 && bv >= 2 && bv > second) pairs.add(intArrayOf(i, best, bv))
        }
        if (pairs.size < 2) return null
        pairs.sortByDescending { it[2] }
        val cand = pairs.take(12)
        val area = max(1.0, (rx.max() - rx.min()) * (ry.max() - ry.min()))
        val tol0 = max(3.0, 0.004 * sqrt(area))
        var bestT: Transform2D? = null
        var bestCount = 0
        for (p in cand.indices) for (q in p + 1 until cand.size) {
            val a = cand[p]
            val b = cand[q]
            val t = similarityFrom2(fx[a[0]], fy[a[0]], fx[b[0]], fy[b[0]], rx[a[1]], ry[a[1]], rx[b[1]], ry[b[1]]) ?: continue
            if (t.scale < 0.7 || t.scale > 1.4) continue
            val n = countMatches(t, fx, fy, rx, ry, tol0)
            if (n > bestCount) {
                bestCount = n; bestT = t
            }
        }
        var t = bestT ?: return null
        if (bestCount < 3) return null
        // уточнение по всем звёздам
        var tol = tol0
        var matches: List<IntArray> = emptyList()
        var rms = Double.NaN
        var affineUsed = false
        for (iter in 0 until 6) {
            matches = nearestPairs(t, fx, fy, rx, ry, tol)
            if (matches.size < 3) return null
            affineUsed = allowAffine && matches.size >= 6
            val nt = fit(matches, fx, fy, rx, ry, affineUsed) ?: return null
            t = nt
            rms = residualRms(t, matches, fx, fy, rx, ry)
            val newTol = max(1.0, min(tol, 3.0 * rms + 0.3))
            if (newTol >= tol * 0.98 && iter >= 1) break
            tol = newTol
        }
        matches = nearestPairs(t, fx, fy, rx, ry, tol)
        if (matches.size < 3) return null
        rms = residualRms(t, matches, fx, fy, rx, ry)
        // проверка на случайность: λ — ожидаемое число случайных пар при таком допуске. Пары, которыми модель
        // определяется (2 у подобия, 3 у аффинного), совпадают с ней по построению — свидетельством не считаются.
        val lambda = f.size.toDouble() * r.size * Math.PI * tol * tol / area
        val evidence = matches.size - (if (affineUsed) 3 else 2)
        if (evidence < 1 || poissonTailLog(evidence, lambda) > ln(1e-6)) return null
        return Detailed(
            AlignResult(t, matches.size, rms),
            DoubleArray(matches.size) { fx[matches[it][0]] }, DoubleArray(matches.size) { fy[matches[it][0]] },
            DoubleArray(matches.size) { rx[matches[it][1]] }, DoubleArray(matches.size) { ry[matches[it][1]] },
        )
    }

    private class Tri(val v: IntArray, val r2: Double, val r3: Double, val s1: Double, val parity: Int)

    private fun cell(r: Double, nb: Int) = floor(r / EPS).toInt().coerceIn(0, nb - 1)

    /** Локальные треугольники, вершины упорядочены по убыванию противолежащих сторон. */
    private fun triangles(x: DoubleArray, y: DoubleArray, n: Int): List<Tri> {
        val out = ArrayList<Tri>()
        val seen = HashSet<Long>()
        for (i in 0 until n) {
            val nb = (0 until n).filter { it != i && hypot(x[it] - x[i], y[it] - y[i]) > 3 }
                .sortedBy { hypot(x[it] - x[i], y[it] - y[i]) }.take(K)
            for (u in nb.indices) for (w in u + 1 until nb.size) {
                val v = intArrayOf(i, nb[u], nb[w])
                val key = v.sorted().let { (it[0].toLong() shl 40) or (it[1].toLong() shl 20) or it[2].toLong() }
                if (!seen.add(key)) continue
                val s = doubleArrayOf(
                    hypot(x[v[1]] - x[v[2]], y[v[1]] - y[v[2]]),
                    hypot(x[v[0]] - x[v[2]], y[v[0]] - y[v[2]]),
                    hypot(x[v[0]] - x[v[1]], y[v[0]] - y[v[1]]),
                )
                // сортировка по убыванию сторон
                for (p in 0 until 2) for (q in 0 until 2 - p) if (s[q] < s[q + 1]) {
                    val ts = s[q]; s[q] = s[q + 1]; s[q + 1] = ts
                    val tv = v[q]; v[q] = v[q + 1]; v[q + 1] = tv
                }
                if (s[0] < 8) continue
                val r2 = s[1] / s[0]
                val r3 = s[2] / s[0]
                // почти равнобедренные (неоднозначный порядок вершин) и вырожденные — пропускаем
                if (1 - r2 < 2 * EPS || r2 - r3 < 2 * EPS || r2 + r3 - 1 < 0.01) continue
                val cross = (x[v[1]] - x[v[0]]) * (y[v[2]] - y[v[0]]) - (y[v[1]] - y[v[0]]) * (x[v[2]] - x[v[0]])
                out.add(Tri(v, r2, r3, s[0], if (cross >= 0) 1 else -1))
            }
        }
        return out
    }

    /** Подобие по двум парам точек (кадр → опорный). */
    private fun similarityFrom2(x1: Double, y1: Double, x2: Double, y2: Double, u1: Double, v1: Double, u2: Double, v2: Double): Transform2D? {
        val dx = x2 - x1
        val dy = y2 - y1
        val du = u2 - u1
        val dv = v2 - v1
        val den = dx * dx + dy * dy
        if (den < 1e-9) return null
        // (du + i dv) = (p + i q)(dx + i dy)
        val p = (du * dx + dv * dy) / den
        val q = (dv * dx - du * dy) / den
        return Transform2D(p, -q, q, p, u1 - (p * x1 - q * y1), v1 - (q * x1 + p * y1))
    }

    private fun countMatches(t: Transform2D, fx: DoubleArray, fy: DoubleArray, rx: DoubleArray, ry: DoubleArray, tol: Double): Int {
        var n = 0
        for (i in fx.indices) {
            val px = t.a * fx[i] + t.b * fy[i] + t.tx
            val py = t.c * fx[i] + t.d * fy[i] + t.ty
            for (j in rx.indices) if (abs(rx[j] - px) <= tol && abs(ry[j] - py) <= tol && hypot(rx[j] - px, ry[j] - py) <= tol) {
                n++; break
            }
        }
        return n
    }

    /** Взаимно ближайшие пары (кадр i, опорный j) в пределах [tol]. */
    private fun nearestPairs(t: Transform2D, fx: DoubleArray, fy: DoubleArray, rx: DoubleArray, ry: DoubleArray, tol: Double): List<IntArray> {
        val best = IntArray(fx.size) { -1 }
        val dist = DoubleArray(fx.size) { Double.MAX_VALUE }
        for (i in fx.indices) {
            val px = t.a * fx[i] + t.b * fy[i] + t.tx
            val py = t.c * fx[i] + t.d * fy[i] + t.ty
            for (j in rx.indices) {
                val d = hypot(rx[j] - px, ry[j] - py)
                if (d <= tol && d < dist[i]) {
                    dist[i] = d; best[i] = j
                }
            }
        }
        val owner = HashMap<Int, Int>()
        for (i in fx.indices) {
            val j = best[i]
            if (j < 0) continue
            val o = owner[j]
            if (o == null || dist[i] < dist[o]) owner[j] = i
        }
        return owner.entries.map { (j, i) -> intArrayOf(i, j) }
    }

    /** МНК: подобие (4 параметра) или аффинное (6). */
    private fun fit(m: List<IntArray>, fx: DoubleArray, fy: DoubleArray, rx: DoubleArray, ry: DoubleArray, affine: Boolean): Transform2D? {
        val n = m.size
        var mx = 0.0
        var my = 0.0
        var mu = 0.0
        var mv = 0.0
        for (p in m) {
            mx += fx[p[0]]; my += fy[p[0]]; mu += rx[p[1]]; mv += ry[p[1]]
        }
        mx /= n; my /= n; mu /= n; mv /= n
        if (!affine) {
            var sxx = 0.0
            var a = 0.0
            var b = 0.0
            for (p in m) {
                val x = fx[p[0]] - mx
                val y = fy[p[0]] - my
                val u = rx[p[1]] - mu
                val v = ry[p[1]] - mv
                sxx += x * x + y * y
                a += x * u + y * v
                b += x * v - y * u
            }
            if (sxx < 1e-12) return null
            val p = a / sxx
            val q = b / sxx
            return Transform2D(p, -q, q, p, mu - (p * mx - q * my), mv - (q * mx + p * my))
        }
        var sxx = 0.0
        var sxy = 0.0
        var syy = 0.0
        var sxu = 0.0
        var syu = 0.0
        var sxv = 0.0
        var syv = 0.0
        for (p in m) {
            val x = fx[p[0]] - mx
            val y = fy[p[0]] - my
            val u = rx[p[1]] - mu
            val v = ry[p[1]] - mv
            sxx += x * x; sxy += x * y; syy += y * y
            sxu += x * u; syu += y * u; sxv += x * v; syv += y * v
        }
        val det = sxx * syy - sxy * sxy
        if (abs(det) < 1e-12) return null
        val a = (sxu * syy - syu * sxy) / det
        val b = (syu * sxx - sxu * sxy) / det
        val c = (sxv * syy - syv * sxy) / det
        val d = (syv * sxx - sxv * sxy) / det
        return Transform2D(a, b, c, d, mu - (a * mx + b * my), mv - (c * mx + d * my))
    }

    private fun residualRms(t: Transform2D, m: List<IntArray>, fx: DoubleArray, fy: DoubleArray, rx: DoubleArray, ry: DoubleArray): Double {
        var s = 0.0
        for (p in m) {
            val (x, y) = t.apply(fx[p[0]], fy[p[0]])
            s += (x - rx[p[1]]).let { it * it } + (y - ry[p[1]]).let { it * it }
        }
        return sqrt(s / m.size)
    }

    /** ln P(X ≥ n), X ~ Пуассон(λ). */
    internal fun poissonTailLog(n: Int, lambda: Double): Double {
        if (n <= 0) return 0.0
        if (lambda <= 0) return Double.NEGATIVE_INFINITY
        var lf = 0.0
        for (i in 2..n) lf += ln(i.toDouble())
        val first = -lambda + n * ln(lambda) - lf
        var sum = 0.0
        var term = 0.0
        var k = n
        while (true) {
            sum += exp(term)
            k++
            term += ln(lambda) - ln(k.toDouble())
            if (term < -40 || k > n + 1000) break
        }
        return min(0.0, first + ln(sum))
    }
}
