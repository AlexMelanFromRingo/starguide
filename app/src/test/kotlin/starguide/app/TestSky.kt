package starguide.app

import starguide.core.catalog.Catalog
import starguide.core.image.FloatImage
import starguide.core.solve.Wcs
import java.util.SplittableRandom
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Минимальный генератор синтетического неба (часть `core/src/test/.../SyntheticSky.kt`): звёзды каталога в TAN-проекции,
 * гауссовы пятна (пик ∝ 10^(−0.4 m), при m = [snrMag] пик = 5σ шума), фон и гауссов шум. Без дисторсии и помех.
 */
object TestSky {
    fun truthWcs(centerRa: Double, centerDec: Double, rotationDeg: Double, fovLongDeg: Double, w: Int, h: Int): Wcs {
        val f = max(w, h) / 2.0 / tan(Math.toRadians(fovLongDeg / 2))
        return Wcs(w, h, (w - 1) / 2.0, (h - 1) / 2.0, centerRa, centerDec, Wcs.cdFrom(Math.toDegrees(1.0 / f), rotationDeg), DoubleArray(0), DoubleArray(0))
    }

    fun render(
        catalog: Catalog,
        centerRa: Double,
        centerDec: Double,
        rotationDeg: Double,
        fovLongDeg: Double,
        w: Int,
        h: Int,
        noise: Double = 0.01,
        seed: Long = 1,
        limitMag: Double = 6.0,
        snrMag: Double = 4.5,
        background: Double = 0.08,
        psfSigma: Double = 1.2,
    ): FloatImage {
        val wcs = truthWcs(centerRa, centerDec, rotationDeg, fovLongDeg, w, h)
        val img = FloatImage(w, h, 1)
        img.data.fill(background.toFloat())
        for (s in catalog.stars) {
            if (s.mag > limitMag) continue
            val p = wcs.skyToPixel(s.raDeg, s.decDeg) ?: continue
            if (p.first < -10 || p.second < -10 || p.first > w + 10 || p.second > h + 10) continue
            addGaussian(img, p.first, p.second, 5 * noise * 10.0.pow(-0.4 * (s.mag - snrMag)), psfSigma, noise)
        }
        val rnd = SplittableRandom(seed)
        val g = java.util.Random(rnd.nextLong())
        for (i in img.data.indices) img.data[i] = (img.data[i] + noise * g.nextGaussian()).toFloat().coerceIn(0f, 1f)
        return img
    }

    private fun addGaussian(img: FloatImage, x: Double, y: Double, amp: Double, sigma: Double, noise: Double) {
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
}
