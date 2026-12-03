package starguide.core.solve

import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** Пара «пиксель ↔ направление на небе» для подгонки WCS. */
internal class FitPoint(val x: Double, val y: Double, val v: Vec3)

internal class FitResult(val wcs: Wcs, val inliers: BooleanArray, val rms: Double, val tier: Int) {
    val inlierCount: Int get() = inliers.count { it }
}

/**
 * МНК-подгонка WCS с центром проекции в центре кадра (совместно по ξ и η).
 *
 * Уровни модели дисторсии (u, v нормированы на половину диагонали, r² = u² + v²):
 * - 0: только CD (аффинная часть) — 6 параметров;
 * - 1: + радиальная k1·r² (общая для обеих осей, как у реальных объективов) — 7;
 * - 2: + радиальная k2·r⁴ — 8;
 * - 3: k2·r⁴ + полный многочлен 2–3 степени по каждой оси (децентрировка, наклон; k1 входит в него) — 21,
 *   только при многих звёздах.
 * Радиальные члены строятся в направлении текущей CD, поэтому подгонка линейна; несколько внешних итераций
 * уточняют CD и центр проекции. Затем модель раскладывается на CD и многочлены A, B в пикселях (раскладка [Wcs]).
 */
internal object WcsFit {
    /** Минимум точек для уровня. */
    val MIN_POINTS = intArrayOf(4, 10, 16, 40)
    private val PARAMS = intArrayOf(6, 7, 8, 21)

    /** Номер столбца k1 (−1 — нет), k2, начала многочлена по ξ (по η — +7). */
    private fun colK1(tier: Int) = if (tier == 1 || tier == 2) 6 else -1
    private fun colK2(tier: Int) = when (tier) {
        2 -> 7
        3 -> 6
        else -> -1
    }
    private fun colPoly(tier: Int) = if (tier == 3) 7 else -1

    /** Одночлены полного многочлена 2–3 степени (p, q). */
    private val POLY = arrayOf(intArrayOf(2, 0), intArrayOf(1, 1), intArrayOf(0, 2), intArrayOf(3, 0), intArrayOf(2, 1), intArrayOf(1, 2), intArrayOf(0, 3))

    /**
     * Подбор уровня дисторсии не выше [maxTier] по байесовскому информационному критерию на общем наборе точек:
     * более сложная модель принимается, только если заметно лучше объясняет данные.
     */
    fun fitBest(w: Int, h: Int, pts: List<FitPoint>, start: Wcs, maxTier: Int, minClipPx: Double = 1.5): FitResult? {
        var best = fit(w, h, pts, start, 0, minClipPx) ?: return null
        for (t in 1..maxTier.coerceAtMost(3)) {
            if (best.inlierCount < MIN_POINTS[t]) break
            val r = fit(w, h, pts, best.wcs, t, minClipPx) ?: continue
            if (r.inlierCount < MIN_POINTS[t] || r.inlierCount < best.inlierCount * 0.9) continue
            val bicBest = bic(best.wcs, pts, best.inliers, PARAMS[best.tier])
            val bicNew = bic(r.wcs, pts, best.inliers, PARAMS[t])
            if (bicNew < bicBest - 6.0 || (r.inlierCount > best.inlierCount + 2 && r.rms <= best.rms * 1.1)) best = r
        }
        return best
    }

    /** BIC по остаткам в пикселях на точках [mask]. */
    private fun bic(wcs: Wcs, pts: List<FitPoint>, mask: BooleanArray, params: Int): Double {
        var rss = 0.0
        var n = 0
        for (k in pts.indices) if (mask[k]) {
            val p = wcs.vectorToPixel(pts[k].v) ?: return Double.POSITIVE_INFINITY
            rss += (p.first - pts[k].x).let { it * it } + (p.second - pts[k].y).let { it * it }
            n += 2
        }
        if (n == 0) return Double.POSITIVE_INFINITY
        return n * ln(max(rss, 1e-12) / n) + params * ln(n.toDouble())
    }

    fun fit(w: Int, h: Int, pts: List<FitPoint>, start: Wcs, tier: Int, minClipPx: Double = 1.5): FitResult? {
        val np = PARAMS[tier]
        if (pts.size < max(MIN_POINTS[tier], np / 2 + 2)) return null
        val cx = (w - 1) / 2.0
        val cy = (h - 1) / 2.0
        val s = hypot(w.toDouble(), h.toDouble()) / 2
        var c = start.pixelToVector(cx, cy)
        // CD в нормированных единицах (градусы на половину диагонали) — направление радиальных членов
        var cd0 = DoubleArray(4) { start.cd[it] * s }
        val u = DoubleArray(pts.size) { (pts[it].x - cx) / s }
        val v = DoubleArray(pts.size) { (pts[it].y - cy) / s }
        val active = BooleanArray(pts.size) { true }
        var wcs: Wcs? = null
        for (clipRound in 0 until 5) {
            var sol = DoubleArray(np)
            for (outer in 0 until 6) {
                val (east, north) = tangentBasis(c)
                val ata = Array(np) { DoubleArray(np) }
                val atb = DoubleArray(np)
                val rowX = DoubleArray(np)
                val rowY = DoubleArray(np)
                var used = 0
                for (k in pts.indices) {
                    if (!active[k]) continue
                    val p = pts[k].v
                    val dot = p.dot(c)
                    if (dot <= 1e-6) continue
                    val xi = Math.toDegrees(p.dot(east) / dot)
                    val eta = Math.toDegrees(p.dot(north) / dot)
                    design(u[k], v[k], tier, cd0, rowX, rowY)
                    for (i in 0 until np) {
                        atb[i] += rowX[i] * xi + rowY[i] * eta
                        for (j in i until np) ata[i][j] += rowX[i] * rowX[j] + rowY[i] * rowY[j]
                    }
                    used++
                }
                if (used < max(MIN_POINTS[tier], np / 2 + 2)) return null
                for (i in 0 until np) for (j in 0 until i) ata[i][j] = ata[j][i]
                sol = solve(ata, atb) ?: return null
                // центр проекции — в точку, видимую в центре кадра; CD для радиальных членов — из решения
                val off = abs(sol[0]) + abs(sol[3])
                c = (c + east * Math.toRadians(sol[0]) + north * Math.toRadians(sol[3])).normalized()
                val newCd = doubleArrayOf(sol[1], sol[2], sol[4], sol[5])
                val cdChange = (0..3).sumOf { abs(newCd[it] - cd0[it]) } / (0..3).sumOf { abs(cd0[it]) }
                cd0 = newCd
                if (off < 1e-9 && (tier == 0 || cdChange < 1e-9)) break
            }
            val cand = toWcs(w, h, cx, cy, s, c, tier, sol, cd0) ?: return null
            if (tier > 0 && !valid(cand, w, h, s)) return null
            val res = DoubleArray(pts.size) { Double.NaN }
            var sum = 0.0
            var n = 0
            for (k in pts.indices) {
                val p = cand.vectorToPixel(pts[k].v) ?: continue
                val r = hypot(p.first - pts[k].x, p.second - pts[k].y)
                res[k] = r
                if (active[k]) {
                    sum += r * r; n++
                }
            }
            if (n == 0) return null
            val rms = sqrt(sum / n)
            wcs = cand
            val limit = max(3.0 * rms, minClipPx)
            var changed = false
            for (k in pts.indices) {
                val ok = !res[k].isNaN() && res[k] <= limit
                if (ok != active[k]) {
                    active[k] = ok; changed = true
                }
            }
            if (!changed) break
        }
        val final = wcs ?: return null
        var sum = 0.0
        var n = 0
        for (k in pts.indices) if (active[k]) {
            val p = final.vectorToPixel(pts[k].v) ?: continue
            sum += (p.first - pts[k].x).let { it * it } + (p.second - pts[k].y).let { it * it }
            n++
        }
        if (n < MIN_POINTS[tier]) return null
        return FitResult(final, active, sqrt(sum / n), tier)
    }

    /**
     * Строки матрицы плана для ξ ([rx]) и η ([ry]).
     * Столбцы: 0–2 — ξ: 1, u, v; 3–5 — η: 1, u, v; далее k1, k2 и многочлены — см. [colK1], [colK2], [colPoly].
     */
    private fun design(u: Double, v: Double, tier: Int, cd0: DoubleArray, rx: DoubleArray, ry: DoubleArray) {
        rx.fill(0.0); ry.fill(0.0)
        rx[0] = 1.0; rx[1] = u; rx[2] = v
        ry[3] = 1.0; ry[4] = u; ry[5] = v
        if (tier == 0) return
        val r2 = u * u + v * v
        val lx = cd0[0] * u + cd0[1] * v
        val ly = cd0[2] * u + cd0[3] * v
        val k1 = colK1(tier)
        if (k1 >= 0) {
            rx[k1] = lx * r2; ry[k1] = ly * r2
        }
        val k2 = colK2(tier)
        if (k2 >= 0) {
            rx[k2] = lx * r2 * r2; ry[k2] = ly * r2 * r2
        }
        val pc = colPoly(tier)
        if (pc >= 0) {
            for ((t, pq) in POLY.withIndex()) {
                val m = pow(u, pq[0]) * pow(v, pq[1])
                rx[pc + t] = m
                ry[pc + 7 + t] = m
            }
        }
    }

    private fun pow(x: Double, n: Int): Double {
        var r = 1.0
        repeat(n) { r *= x }
        return r
    }

    private fun toWcs(w: Int, h: Int, cx: Double, cy: Double, s: Double, c: Vec3, tier: Int, p: DoubleArray, cdRad: DoubleArray): Wcs? {
        val a = p[1]
        val b = p[2]
        val cc = p[4]
        val d = p[5]
        val det = a * d - b * cc
        if (!(abs(det) > 1e-18)) return null
        val m00 = d / det
        val m01 = -b / det
        val m10 = -cc / det
        val m11 = a / det
        val order = if (tier == 0) 0 else if (tier == 1) 3 else 5
        val n = Wcs.distortionSize(order)
        val da = DoubleArray(n)
        val db = DoubleArray(n)
        fun add(pp: Int, qq: Int, ca: Double, cb: Double) {
            val deg = pp + qq
            val k = Wcs.distortionSize(deg - 1) + (deg - pp)
            val f = Math.pow(s, (1 - deg).toDouble())
            da[k] += ca * f
            db[k] += cb * f
        }
        // радиальная часть в небесных единицах: CDrad·(u, v)·(k1 r² + k2 r⁴) → (A, B) = CD⁻¹·CDrad·(u, v)·g(r)
        val q00 = m00 * cdRad[0] + m01 * cdRad[2]
        val q01 = m00 * cdRad[1] + m01 * cdRad[3]
        val q10 = m10 * cdRad[0] + m11 * cdRad[2]
        val q11 = m10 * cdRad[1] + m11 * cdRad[3]
        val ck1 = colK1(tier)
        if (ck1 >= 0) {
            val k1 = p[ck1]
            // u·r² = u³ + u·v², v·r² = u²·v + v³
            add(3, 0, q00 * k1, q10 * k1); add(1, 2, q00 * k1, q10 * k1)
            add(2, 1, q01 * k1, q11 * k1); add(0, 3, q01 * k1, q11 * k1)
        }
        val ck2 = colK2(tier)
        if (ck2 >= 0) {
            val k2 = p[ck2]
            // u·r⁴ = u⁵ + 2u³v² + uv⁴, v·r⁴ = u⁴v + 2u²v³ + v⁵
            add(5, 0, q00 * k2, q10 * k2); add(3, 2, 2 * q00 * k2, 2 * q10 * k2); add(1, 4, q00 * k2, q10 * k2)
            add(4, 1, q01 * k2, q11 * k2); add(2, 3, 2 * q01 * k2, 2 * q11 * k2); add(0, 5, q01 * k2, q11 * k2)
        }
        val pc = colPoly(tier)
        if (pc >= 0) {
            for ((t, pq) in POLY.withIndex()) {
                val qx = p[pc + t]
                val qy = p[pc + 7 + t]
                add(pq[0], pq[1], m00 * qx + m01 * qy, m10 * qx + m11 * qy)
            }
        }
        val (ra, dec) = Spherical.raDec(c)
        val cd = doubleArrayOf(a / s, b / s, cc / s, d / s)
        return try {
            Wcs(w, h, cx, cy, ra, dec, cd, if (order >= 2) da else DoubleArray(0), if (order >= 2) db else DoubleArray(0))
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    /** Дисторсия не складывает плоскость и не слишком велика в пределах кадра. */
    private fun valid(wcs: Wcs, w: Int, h: Int, s: Double): Boolean {
        if (!wcs.hasDistortion) return true
        val poly = Poly2(wcs.distA, wcs.distB)
        for (iy in 0..8) for (ix in 0..8) {
            val u = ix / 8.0 * (w - 1) - wcs.crpixX
            val v = iy / 8.0 * (h - 1) - wcs.crpixY
            val j = poly.jacobian(u, v)
            val det = (1 + j[0]) * (1 + j[3]) - j[1] * j[2]
            if (det < 0.5 || det > 2.0) return false
            if (hypot(j[4], j[5]) > 0.25 * s) return false
        }
        return true
    }

    fun tangentBasis(c: Vec3): Pair<Vec3, Vec3> {
        val (ra, dec) = Spherical.raDec(c)
        val a = Math.toRadians(ra)
        val d = Math.toRadians(dec)
        return Vec3(-sin(a), cos(a), 0.0) to Vec3(-sin(d) * cos(a), -sin(d) * sin(a), cos(d))
    }

    /** Решение симметричной системы методом Гаусса с выбором главного элемента (с малой регуляризацией). */
    fun solve(a0: Array<DoubleArray>, b0: DoubleArray): DoubleArray? {
        val n = b0.size
        val a = Array(n) { a0[it].copyOf() }
        val b = b0.copyOf()
        for (i in 0 until n) a[i][i] += 1e-12 * (abs(a[i][i]) + 1e-30)
        for (col in 0 until n) {
            var piv = col
            for (r in col + 1 until n) if (abs(a[r][col]) > abs(a[piv][col])) piv = r
            if (abs(a[piv][col]) < 1e-300) return null
            if (piv != col) {
                val t = a[piv]; a[piv] = a[col]; a[col] = t
                val tb = b[piv]; b[piv] = b[col]; b[col] = tb
            }
            for (r in col + 1 until n) {
                val f = a[r][col] / a[col][col]
                if (f == 0.0) continue
                for (k in col until n) a[r][k] -= f * a[col][k]
                b[r] -= f * b[col]
            }
        }
        val x = DoubleArray(n)
        for (i in n - 1 downTo 0) {
            var sum = b[i]
            for (k in i + 1 until n) sum -= a[i][k] * x[k]
            x[i] = sum / a[i][i]
        }
        return if (x.all { it.isFinite() }) x else null
    }
}
