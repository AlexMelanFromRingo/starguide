package starguide.core.solve

import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Астрометрическое решение снимка: гномоническая проекция (TAN) + полиномиальная дисторсия в духе SIP.
 *
 * Пиксели: центр пикселя (i, j) — точка (i, j), y вниз (как в [starguide.core.image.FloatImage]);
 * [crpixX], [crpixY] — в тех же координатах (не 1-based, как в FITS).
 *
 * Прямое преобразование (пиксель → небо):
 * 1. `u = x − crpixX`, `v = y − crpixY`;
 * 2. `u' = u + A(u, v)`, `v' = v + B(u, v)` — дисторсия;
 * 3. `(ξ, η) = CD · (u', v')` — промежуточные координаты в градусах: ξ к востоку (рост RA), η к северу;
 * 4. обратная гномоническая проекция вокруг ([crvalRaDeg], [crvalDecDeg]).
 *
 * Многочлены A и B ([distA], [distB]) — коэффициенты при одночленах `u^p·v^q` с `2 ≤ p+q ≤ N` в порядке
 * степени d = 2..N, внутри степени p = d..0: `u², uv, v², u³, u²v, uv², v³, …`; u, v — в пикселях.
 * Размер массива определяет порядок N: 3 (N=2), 7 (N=3), 12 (N=4), 18 (N=5), …; пустой — без дисторсии.
 *
 * Обычный (не зеркальный) снимок неба имеет `det CD > 0` (восток слева, если север сверху), зеркальный — `det CD < 0`.
 */
class Wcs(
    val width: Int,
    val height: Int,
    val crpixX: Double,
    val crpixY: Double,
    val crvalRaDeg: Double,
    val crvalDecDeg: Double,
    val cd: DoubleArray,
    val distA: DoubleArray,
    val distB: DoubleArray,
) {
    private val dist: Poly2? = if (distA.isEmpty() && distB.isEmpty()) null else Poly2(distA, distB)
    private val det = cd[0] * cd[3] - cd[1] * cd[2]
    private val inv = doubleArrayOf(cd[3] / det, -cd[1] / det, -cd[2] / det, cd[0] / det)
    private val c = Spherical.eqj(crvalRaDeg, crvalDecDeg)
    private val east: Vec3
    private val north: Vec3

    init {
        require(width > 0 && height > 0) { "размер кадра должен быть положительным" }
        require(cd.size == 4 && cd.all { it.isFinite() } && det != 0.0) { "CD должна быть невырожденной матрицей 2×2" }
        require(crvalRaDeg.isFinite() && crvalDecDeg.isFinite() && crpixX.isFinite() && crpixY.isFinite()) { "нечисловые параметры WCS" }
        val a = Math.toRadians(crvalRaDeg)
        val d = Math.toRadians(crvalDecDeg)
        east = Vec3(-sin(a), cos(a), 0.0)
        north = Vec3(-sin(d) * cos(a), -sin(d) * sin(a), cos(d))
    }

    /** Направление (единичный вектор J2000) для пикселя. */
    fun pixelToVector(x: Double, y: Double): Vec3 {
        var u = x - crpixX
        var v = y - crpixY
        if (dist != null) {
            val du = dist.a(u, v)
            val dv = dist.b(u, v)
            u += du; v += dv
        }
        val xi = Math.toRadians(cd[0] * u + cd[1] * v)
        val eta = Math.toRadians(cd[2] * u + cd[3] * v)
        return (c + east * xi + north * eta).normalized()
    }

    /** (RA, Dec) в градусах для пикселя; RA в [0, 360). */
    fun pixelToSky(x: Double, y: Double): Pair<Double, Double> = Spherical.raDec(pixelToVector(x, y))

    /**
     * Пиксель для (RA, Dec). `null` — точка за касательной плоскостью (дальше 90° от центра проекции)
     * или так далеко за кадром, что многочлен дисторсии там необратим.
     */
    fun skyToPixel(raDeg: Double, decDeg: Double): Pair<Double, Double>? = vectorToPixel(Spherical.eqj(raDeg, decDeg))

    fun vectorToPixel(s: Vec3): Pair<Double, Double>? {
        val (up, vp) = vectorToUndistorted(s) ?: return null
        if (dist == null) return (up + crpixX) to (vp + crpixY)
        val uv = undistortInverse(up, vp) ?: return null
        return (uv.first + crpixX) to (uv.second + crpixY)
    }

    /** Смещение от crpix в «неискажённых» пикселях (до применения обратной дисторсии); null за полусферой. */
    internal fun vectorToUndistorted(s: Vec3): Pair<Double, Double>? {
        val dot = s.dot(c)
        if (dot <= 1e-6) return null
        val xi = Math.toDegrees(s.dot(east) / dot)
        val eta = Math.toDegrees(s.dot(north) / dot)
        return (inv[0] * xi + inv[1] * eta) to (inv[2] * xi + inv[3] * eta)
    }

    /** Неискажённое смещение для пикселя (u + A, v + B). */
    internal fun undistort(x: Double, y: Double): Pair<Double, Double> {
        val u = x - crpixX
        val v = y - crpixY
        if (dist == null) return u to v
        return (u + dist.a(u, v)) to (v + dist.b(u, v))
    }

    /** Решение (u, v) + D(u, v) = (up, vp) методом Ньютона. */
    internal fun undistortInverse(up: Double, vp: Double): Pair<Double, Double>? {
        val p = dist ?: return up to vp
        var u = up - p.a(up, vp)
        var v = vp - p.b(up, vp)
        val tol = 1e-7 * (1.0 + abs(up) + abs(vp)) + 1e-9
        for (iter in 0 until 30) {
            val j = p.jacobian(u, v)
            val fu = u + j[4] - up
            val fv = v + j[5] - vp
            val j00 = 1 + j[0]
            val j01 = j[1]
            val j10 = j[2]
            val j11 = 1 + j[3]
            val dj = j00 * j11 - j01 * j10
            if (!(dj > 0.05)) return null // складка многочлена — обратного нет
            val du = (j11 * fu - j01 * fv) / dj
            val dv = (-j10 * fu + j00 * fv) / dj
            u -= du; v -= dv
            if (!u.isFinite() || !v.isFinite()) return null
            if (abs(du) + abs(dv) < tol) {
                return u to v
            }
        }
        return null
    }

    val centerRaDeg: Double get() = pixelToSky((width - 1) / 2.0, (height - 1) / 2.0).first
    val centerDecDeg: Double get() = pixelToSky((width - 1) / 2.0, (height - 1) / 2.0).second

    /** Угловой размер кадра по длинной стороне (между серединами коротких сторон, с учётом дисторсии). */
    val fovLongDeg: Double
        get() = if (width >= height) {
            val yc = (height - 1) / 2.0
            Angles.separationDeg(pixelToVector(-0.5, yc), pixelToVector(width - 0.5, yc))
        } else {
            val xc = (width - 1) / 2.0
            Angles.separationDeg(pixelToVector(xc, -0.5), pixelToVector(xc, height - 0.5))
        }

    /** Угловой размер кадра по короткой стороне. */
    val fovShortDeg: Double
        get() = if (width >= height) {
            val xc = (width - 1) / 2.0
            Angles.separationDeg(pixelToVector(xc, -0.5), pixelToVector(xc, height - 0.5))
        } else {
            val yc = (height - 1) / 2.0
            Angles.separationDeg(pixelToVector(-0.5, yc), pixelToVector(width - 0.5, yc))
        }

    /** Масштаб в центре проекции, ″/пикс. */
    val scaleArcsecPerPx: Double get() = sqrt(abs(det)) * 3600.0

    /**
     * Поворот: угол направления на север в кадре от «верха» (−y), против часовой стрелки на экране, [0, 360).
     * 0 — север сверху; 90 — север слева.
     */
    val rotationDeg: Double
        get() {
            val nx = inv[1]
            val ny = inv[3]
            return Angles.wrap360(Math.toDegrees(atan2(-nx, -ny)))
        }

    /** Зеркальный снимок (det CD < 0). */
    val mirrored: Boolean get() = det < 0

    /** Есть ли полиномиальная дисторсия. */
    val hasDistortion: Boolean get() = dist != null

    /** Тот же WCS для изображения, уменьшенного (m < 1) или увеличенного с множителем m (см. FloatImage.downscaled). */
    fun rescaled(m: Double, newWidth: Int, newHeight: Int): Wcs {
        val order = if (distA.isEmpty()) 0 else Poly2.orderOf(distA.size)
        val a = DoubleArray(distA.size)
        val b = DoubleArray(distB.size)
        var k = 0
        for (d in 2..order) for (p in d downTo 0) {
            val f = Math.pow(m, (1 - d).toDouble())
            a[k] = distA[k] * f
            b[k] = distB[k] * f
            k++
        }
        return Wcs(
            newWidth, newHeight, (crpixX + 0.5) * m - 0.5, (crpixY + 0.5) * m - 0.5, crvalRaDeg, crvalDecDeg,
            DoubleArray(4) { cd[it] / m }, a, b,
        )
    }

    override fun toString(): String =
        "Wcs(${width}×$height, центр ${"%.3f".format(centerRaDeg)}, ${"%.3f".format(centerDecDeg)}, " +
            "поле ${"%.2f".format(fovLongDeg)}°, ${"%.2f".format(scaleArcsecPerPx)}″/пикс, поворот ${"%.2f".format(rotationDeg)}°, " +
            "зеркальный=$mirrored, дисторсия=${distA.size})"

    companion object {
        /**
         * CD-матрица по масштабу (градусы на пиксель), повороту ([rotationDeg] — см. [Wcs.rotationDeg]) и зеркальности.
         */
        fun cdFrom(scaleDegPerPx: Double, rotationDeg: Double, mirrored: Boolean = false): DoubleArray {
            val t = Math.toRadians(rotationDeg)
            val ct = cos(t)
            val st = sin(t)
            // север в пикселях: (−sin t, −cos t); восток — 90° против часовой (или по часовой для зеркала)
            val ex = if (mirrored) ct else -ct
            val ey = if (mirrored) -st else st
            val nx = -st
            val ny = -ct
            return doubleArrayOf(scaleDegPerPx * ex, scaleDegPerPx * ey, scaleDegPerPx * nx, scaleDegPerPx * ny)
        }

        /** WCS с центром проекции в центре кадра. */
        fun create(
            width: Int,
            height: Int,
            centerRaDeg: Double,
            centerDecDeg: Double,
            scaleArcsecPerPx: Double,
            rotationDeg: Double,
            mirrored: Boolean = false,
            distA: DoubleArray = DoubleArray(0),
            distB: DoubleArray = DoubleArray(0),
        ) = Wcs(
            width, height, (width - 1) / 2.0, (height - 1) / 2.0, centerRaDeg, centerDecDeg,
            cdFrom(scaleArcsecPerPx / 3600.0, rotationDeg, mirrored), distA, distB,
        )

        /** Число коэффициентов многочлена порядка [order] (одночлены степени 2..order). */
        fun distortionSize(order: Int): Int = if (order < 2) 0 else (order + 1) * (order + 2) / 2 - 3
    }
}

/** Пара многочленов A, B (одночлены степени 2..N) с производными. Потокобезопасна (без общего состояния). */
internal class Poly2(a: DoubleArray, b: DoubleArray) {
    val order: Int = orderOf(maxOf(a.size, b.size))
    private val ca = DoubleArray(Wcs.distortionSize(order)).also { a.copyInto(it) }
    private val cb = DoubleArray(Wcs.distortionSize(order)).also { b.copyInto(it) }

    init {
        require(ca.all { it.isFinite() } && cb.all { it.isFinite() }) { "нечисловые коэффициенты дисторсии" }
    }

    fun a(u: Double, v: Double): Double = eval(ca, u, v)

    fun b(u: Double, v: Double): Double = eval(cb, u, v)

    private fun eval(c: DoubleArray, u: Double, v: Double): Double {
        val pu = DoubleArray(order + 1)
        val pv = DoubleArray(order + 1)
        pu[0] = 1.0; pv[0] = 1.0
        for (i in 1..order) {
            pu[i] = pu[i - 1] * u; pv[i] = pv[i - 1] * v
        }
        var s = 0.0
        var k = 0
        for (d in 2..order) for (p in d downTo 0) s += c[k++] * pu[p] * pv[d - p]
        return s
    }

    /** [dA/du, dA/dv, dB/du, dB/dv, A, B]. */
    fun jacobian(u: Double, v: Double): DoubleArray {
        val pu = DoubleArray(order + 1)
        val pv = DoubleArray(order + 1)
        pu[0] = 1.0; pv[0] = 1.0
        for (i in 1..order) {
            pu[i] = pu[i - 1] * u; pv[i] = pv[i - 1] * v
        }
        var au = 0.0
        var av = 0.0
        var bu = 0.0
        var bv = 0.0
        var sa = 0.0
        var sb = 0.0
        var k = 0
        for (d in 2..order) for (p in d downTo 0) {
            val q = d - p
            val mono = pu[p] * pv[q]
            val du = if (p > 0) p * pu[p - 1] * pv[q] else 0.0
            val dv = if (q > 0) q * pu[p] * pv[q - 1] else 0.0
            sa += ca[k] * mono; sb += cb[k] * mono
            au += ca[k] * du; av += ca[k] * dv
            bu += cb[k] * du; bv += cb[k] * dv
            k++
        }
        return doubleArrayOf(au, av, bu, bv, sa, sb)
    }

    companion object {
        fun orderOf(size: Int): Int {
            if (size == 0) return 0
            var n = 2
            while (Wcs.distortionSize(n) < size) n++
            require(Wcs.distortionSize(n) == size) { "неверное число коэффициентов дисторсии: $size" }
            return n
        }
    }
}
