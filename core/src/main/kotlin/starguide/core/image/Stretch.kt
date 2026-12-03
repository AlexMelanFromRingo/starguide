package starguide.core.image

import kotlin.math.max

/**
 * Автоматическое растяжение линейного кадра (по мотивам STF PixInsight).
 *
 * 1. По каждому каналу — медиана фона m_c и шум σ_c (MAD).
 * 2. Нейтрализация фона: из канала вычитается его медиана и добавляется общий «пьедестал» p = 2.8·σ̄,
 *    так что фон всех каналов оказывается на одном уровне (серый, без цветного оттенка засветки).
 * 3. Связанное (одинаковое для всех каналов) нормирование и MTF, переводящая уровень фона в [targetBackground];
 *    цвета звёзд сохраняются.
 */
object Stretch {
    fun auto(img: FloatImage, targetBackground: Double = 0.2): FloatImage {
        require(targetBackground > 0.0 && targetBackground < 1.0) { "targetBackground должен быть в (0, 1)" }
        val n = img.plane
        val med = FloatArray(img.channels)
        val sig = FloatArray(img.channels)
        for (c in 0 until img.channels) {
            val (m, s) = Stats.medianSigma(img.data, c * n, n)
            med[c] = m; sig[c] = s
        }
        val pedestal = max(2.8 * sig.average(), 1e-3)
        val minMed = med.min().toDouble()
        val denom = max(1.0 - minMed + pedestal, 1e-6)
        val x = pedestal / denom
        val t = targetBackground
        val mid = (x * (1 - t) / (x - 2 * t * x + t)).coerceIn(1e-6, 1 - 1e-6)
        val out = FloatImage(img.width, img.height, img.channels)
        for (c in 0 until img.channels) {
            val shift = pedestal - med[c]
            val base = c * n
            for (i in 0 until n) {
                val v = img.data[base + i]
                val y = if (v.isNaN()) 0.0 else ((v + shift) / denom).coerceIn(0.0, 1.0)
                out.data[base + i] = mtf(mid, y).toFloat()
            }
        }
        return out
    }

    /** Midtones transfer function: mtf(m, 0) = 0, mtf(m, m) = 0.5, mtf(m, 1) = 1. */
    fun mtf(m: Double, x: Double): Double = when {
        x <= 0.0 -> 0.0
        x >= 1.0 -> 1.0
        else -> (m - 1) * x / ((2 * m - 1) * x - m)
    }
}
