package starguide.core.testing

import starguide.core.catalog.Catalog
import starguide.core.image.FloatImage
import starguide.core.math.Spherical
import starguide.core.solve.Wcs
import java.util.SplittableRandom
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Генератор реалистичных синтетических снимков ночного неба для тестов решателя и сложения.
 * Самодостаточен: зависит только от `starguide.core` (Catalog, FloatImage, Wcs, Spherical) и JDK.
 *
 * Модель кадра:
 * - звёзды каталога (до [render] `limitMag`) проецируются гномонически (TAN) с центром в центре кадра,
 *   масштаб задан полем по длинной стороне (`fovLongDeg` — без учёта дисторсии), поворот — как [Wcs.rotationDeg];
 * - радиальная дисторсия Брауна: r_иск = r·(1 + k1·(r/R)²), R — половина диагонали (k1 < 0 — «бочка»);
 * - звезда — гауссиана σ = `psfSigma` пикс., пиковая яркость ∝ 10^(−0.4·m); при m = `snrMag` пик = 5·noise;
 *   насыщение на 1.0;
 * - фон `background` + линейный градиент засветки амплитудой `gradient` в случайном направлении;
 * - шум: гауссов σ = `noise` + дробовой (дисперсия 0.002·сигнал);
 * - горячие пиксели (одиночные), ложные звёзды (доля от числа заметных звёзд, яркости — как у настоящих),
 *   пропуск доли звёзд каталога, след спутника через весь кадр.
 *
 * Возвращает кадр и «истинный» WCS: центр, CD — точные, дисторсия — ряд обратного преобразования до 7-го порядка
 * (погрешность < 0.1 пикс. в углах при |k1| ≤ 0.03).
 */
object SyntheticSky {
    fun render(
        catalog: Catalog,
        centerRa: Double,
        centerDec: Double,
        rotationDeg: Double,
        fovLongDeg: Double,
        w: Int,
        h: Int,
        distortionK1: Double = 0.0,
        noise: Double = 0.01,
        gradient: Double = 0.0,
        hotPixels: Int = 0,
        falseStars: Double = 0.0,
        dropFraction: Double = 0.0,
        trail: Boolean = false,
        seed: Long = 1,
        mirrored: Boolean = false,
        limitMag: Double = 6.0,
        snrMag: Double = 4.5,
        background: Double = 0.08,
        psfSigma: Double = 1.2,
        channels: Int = 1,
    ): Pair<FloatImage, Wcs> {
        val rnd = SplittableRandom(seed)
        val truth = truthWcs(centerRa, centerDec, rotationDeg, fovLongDeg, w, h, distortionK1, mirrored)
        val linear = Wcs(w, h, truth.crpixX, truth.crpixY, truth.crvalRaDeg, truth.crvalDecDeg, truth.cd, DoubleArray(0), DoubleArray(0))
        val img = FloatImage(w, h, 1)
        // фон с градиентом
        val phi = rnd.nextDouble() * 2 * PI
        val cphi = cos(phi)
        val sphi = sin(phi)
        for (y in 0 until h) for (x in 0 until w) {
            val xn = (x - (w - 1) / 2.0) / (w / 2.0)
            val yn = (y - (h - 1) / 2.0) / (h / 2.0)
            img.data[y * w + x] = (background + gradient * 0.5 * (xn * cphi + yn * sphi)).toFloat()
        }
        // звёзды каталога
        val r2 = (w * w + h * h) / 4.0
        val amp5 = 5 * noise
        val drawn = ArrayList<Double>()
        for (s in catalog.stars) {
            if (s.mag > limitMag) continue
            if (dropFraction > 0 && rnd.nextDouble() < dropFraction) continue
            val p = linear.skyToPixel(s.raDeg, s.decDeg) ?: continue
            val u = p.first - truth.crpixX
            val v = p.second - truth.crpixY
            val f = 1 + distortionK1 * (u * u + v * v) / r2
            val x = truth.crpixX + u * f
            val y = truth.crpixY + v * f
            if (x < -10 || y < -10 || x > w + 10 || y > h + 10) continue
            val a = amp5 * 10.0.pow(-0.4 * (s.mag - snrMag))
            addGaussian(img, x, y, a, psfSigma, noise)
            if (s.mag <= snrMag + 0.5) drawn.add(s.mag)
        }
        // ложные звёзды с яркостями настоящих
        val nFalse = (falseStars * drawn.size).toInt()
        repeat(nFalse) {
            val m = if (drawn.isEmpty()) snrMag else drawn[rnd.nextInt(drawn.size)] + rnd.nextDouble() * 0.5
            addGaussian(img, rnd.nextDouble() * (w - 1), rnd.nextDouble() * (h - 1), amp5 * 10.0.pow(-0.4 * (m - snrMag)), psfSigma, noise)
        }
        if (trail) {
            // через весь кадр: от левого края к правому со случайными высотами
            val y0 = h * (0.1 + 0.8 * rnd.nextDouble())
            val y1 = h * (0.1 + 0.8 * rnd.nextDouble())
            addTrail(img, 0.0, y0, w - 1.0, y1, max(0.15, 15 * noise), 1.0)
        }
        addNoise(img, noise, rnd.nextLong())
        addHotPixels(img, hotPixels, rnd.nextLong())
        clamp(img)
        return toChannels(img, channels) to truth
    }

    /** «Истинный» WCS для параметров [render]. */
    fun truthWcs(
        centerRa: Double,
        centerDec: Double,
        rotationDeg: Double,
        fovLongDeg: Double,
        w: Int,
        h: Int,
        distortionK1: Double = 0.0,
        mirrored: Boolean = false,
    ): Wcs {
        val half = max(w, h) / 2.0
        val f = half / tan(Math.toRadians(fovLongDeg / 2))
        val scaleDeg = Math.toDegrees(1.0 / f)
        val cd = Wcs.cdFrom(scaleDeg, rotationDeg, mirrored)
        val (a, b) = if (distortionK1 == 0.0) DoubleArray(0) to DoubleArray(0) else inverseRadial(distortionK1, (w * w + h * h) / 4.0)
        return Wcs(w, h, (w - 1) / 2.0, (h - 1) / 2.0, centerRa, centerDec, cd, a, b)
    }

    /**
     * Ряд обратного преобразования для r_иск = r(1 + k ρ²): r = r_иск(1 − kρ² + 3k²ρ⁴ − 12k³ρ⁶), ρ² = (u²+v²)/R².
     * Коэффициенты A, B в раскладке [Wcs] (порядок 7).
     */
    private fun inverseRadial(k: Double, r2: Double): Pair<DoubleArray, DoubleArray> {
        val n = Wcs.distortionSize(7)
        val a = DoubleArray(n)
        val b = DoubleArray(n)
        val series = doubleArrayOf(-k / r2, 3 * k * k / (r2 * r2), -12 * k * k * k / (r2 * r2 * r2))
        for ((jm1, c) in series.withIndex()) {
            val j = jm1 + 1 // множитель (u² + v²)^j
            for (i in 0..j) {
                val binom = binom(j, i).toDouble()
                // u·u^(2i)·v^(2(j−i)) → в A; v·u^(2i)·v^(2(j−i)) → в B
                a[index(2 * i + 1, 2 * (j - i))] += c * binom
                b[index(2 * i, 2 * (j - i) + 1)] += c * binom
            }
        }
        return a to b
    }

    private fun index(p: Int, q: Int): Int {
        val d = p + q
        return Wcs.distortionSize(d - 1) + (d - p)
    }

    private fun binom(n: Int, k: Int): Long {
        var r = 1L
        for (i in 1..k) r = r * (n - k + i) / i
        return r
    }

    /**
     * Серия кадров для сложения: одно поле, у каждого кадра свой сдвиг (до [maxShiftPx]) и поворот (до [maxRotationDeg]),
     * свой шум. Кадры создаются лениво — для теста памяти их можно сразу писать на диск.
     * Возвращает (кадр, истинный WCS кадра).
     */
    fun frames(
        catalog: Catalog,
        centerRa: Double,
        centerDec: Double,
        fovLongDeg: Double,
        w: Int,
        h: Int,
        count: Int,
        maxShiftPx: Double = 15.0,
        maxRotationDeg: Double = 0.5,
        noise: Double = 0.05,
        seed: Long = 1,
        channels: Int = 1,
        snrMag: Double = 6.0,
        background: Double = 0.1,
    ): Sequence<Pair<FloatImage, Wcs>> = sequence {
        val rnd = SplittableRandom(seed)
        val base = truthWcs(centerRa, centerDec, 0.0, fovLongDeg, w, h)
        for (i in 0 until count) {
            val dx = (rnd.nextDouble() * 2 - 1) * maxShiftPx
            val dy = (rnd.nextDouble() * 2 - 1) * maxShiftPx
            val rot = (rnd.nextDouble() * 2 - 1) * maxRotationDeg
            val (ra, dec) = base.pixelToSky(base.crpixX + dx, base.crpixY + dy)
            yield(
                render(
                    catalog, ra, dec, rot, fovLongDeg, w, h, noise = noise, seed = rnd.nextLong(),
                    snrMag = snrMag, background = background, channels = channels,
                ),
            )
        }
    }

    /** Гауссово пятно амплитудой [amp] (до насыщения не ограничивается — см. [clamp]). */
    fun addGaussian(img: FloatImage, x: Double, y: Double, amp: Double, sigma: Double, noise: Double = 0.01) {
        if (amp <= 0) return
        val cut = max(0.05 * noise, 1e-5)
        val rad = sigma * sqrt(2 * max(1.0, ln(amp / cut)))
        val r = ceil(rad).toInt()
        val ix = floor(x).toInt()
        val iy = floor(y).toInt()
        val k = 1.0 / (2 * sigma * sigma)
        for (yy in max(0, iy - r)..min(img.height - 1, iy + r + 1)) for (xx in max(0, ix - r)..min(img.width - 1, ix + r + 1)) {
            val d2 = (xx - x) * (xx - x) + (yy - y) * (yy - y)
            if (d2 > rad * rad) continue
            img.data[yy * img.width + xx] += (amp * exp(-d2 * k)).toFloat()
        }
    }

    /** След (спутник/самолёт) от (x0, y0) до (x1, y1): поперечный профиль — гауссиана [width]. */
    fun addTrail(img: FloatImage, x0: Double, y0: Double, x1: Double, y1: Double, amp: Double, width: Double = 1.0, channel: Int = -1) {
        val len = hypot(x1 - x0, y1 - y0)
        if (len <= 0) return
        val nx = -(y1 - y0) / len
        val ny = (x1 - x0) / len
        val r = ceil(4 * width).toInt()
        val minX = max(0, floor(min(x0, x1)).toInt() - r)
        val maxX = min(img.width - 1, ceil(max(x0, x1)).toInt() + r)
        val minY = max(0, floor(min(y0, y1)).toInt() - r)
        val maxY = min(img.height - 1, ceil(max(y0, y1)).toInt() + r)
        val chans = if (channel >= 0) listOf(channel) else (0 until img.channels).toList()
        for (y in minY..maxY) for (x in minX..maxX) {
            val t = ((x - x0) * (x1 - x0) + (y - y0) * (y1 - y0)) / (len * len)
            if (t < 0 || t > 1) continue
            val d = (x - x0) * nx + (y - y0) * ny
            if (abs(d) > r) continue
            val v = (amp * exp(-d * d / (2 * width * width))).toFloat()
            for (c in chans) img.data[c * img.plane + y * img.width + x] += v
        }
    }

    /** Луна/фонарь: насыщенный диск радиуса [radius] и широкое гало засветки. */
    fun addMoon(img: FloatImage, x: Double, y: Double, radius: Double, haloAmp: Double = 0.6) {
        for (c in 0 until img.channels) for (yy in 0 until img.height) for (xx in 0 until img.width) {
            val d = hypot(xx - x, yy - y)
            val v = if (d <= radius) 1.0 else haloAmp / (1 + ((d - radius) / (radius * 2)).pow(2))
            val i = c * img.plane + yy * img.width + xx
            img.data[i] = min(1.0, img.data[i] + v).toFloat()
        }
    }

    /** Одиночные горячие пиксели (во всех каналах), значения 0.4…1.0. Возвращает их координаты. */
    fun addHotPixels(img: FloatImage, count: Int, seed: Long): List<Pair<Int, Int>> {
        val rnd = SplittableRandom(seed)
        val out = ArrayList<Pair<Int, Int>>()
        repeat(count) {
            val x = rnd.nextInt(img.width)
            val y = rnd.nextInt(img.height)
            val v = (0.4 + 0.6 * rnd.nextDouble()).toFloat()
            for (c in 0 until img.channels) img.data[c * img.plane + y * img.width + x] += v
            out.add(x to y)
        }
        return out
    }

    /** Гауссов шум σ = [sigma] + дробовой (дисперсия 0.002·сигнал над нулём). */
    fun addNoise(img: FloatImage, sigma: Double, seed: Long) {
        val rnd = SplittableRandom(seed)
        val d = img.data
        for (i in d.indices) {
            val s = max(0f, d[i]).toDouble()
            val sd = sqrt(sigma * sigma + 0.002 * s)
            d[i] += (sd * GAUSS[rnd.nextInt() and (GAUSS.size - 1)]).toFloat()
        }
    }

    fun clamp(img: FloatImage) {
        val d = img.data
        for (i in d.indices) d[i] = d[i].coerceIn(0f, 1f)
    }

    /** 1 канал → [channels] (RGB с лёгким цветовым разбросом: R 1.0, G 0.95, B 0.85). */
    fun toChannels(mono: FloatImage, channels: Int): FloatImage {
        if (channels == 1) return mono
        val out = FloatImage(mono.width, mono.height, channels)
        val k = floatArrayOf(1.0f, 0.95f, 0.85f)
        for (c in 0 until channels) {
            val f = k[c % 3]
            for (i in 0 until mono.plane) out.data[c * mono.plane + i] = mono.data[i] * f
        }
        return out
    }

    /** Поле зрения по длинной стороне для эквивалентного фокусного расстояния (35 мм, 36 мм по длинной стороне). */
    fun fovForEquiv35(f35: Double): Double = Math.toDegrees(2 * atan(18.0 / f35))

    /** Таблица гауссовых чисел (быстрый шум для больших кадров). */
    private val GAUSS: DoubleArray = run {
        val r = java.util.Random(12345)
        DoubleArray(1 shl 16) { r.nextGaussian() }
    }

    /** Направление на небе в [ra, dec] — удобство для тестов. */
    fun separation(ra1: Double, dec1: Double, ra2: Double, dec2: Double) = Spherical.separationDeg(ra1, dec1, ra2, dec2)
}
