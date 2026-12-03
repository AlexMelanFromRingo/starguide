package starguide.core.stack

import starguide.core.image.FloatImage
import java.util.SplittableRandom
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Аналитический набор кадров для red-team тестов сложения: звёзды заданы в опорном кадре, кадр i — их образ через
 * [toFrame] (опорный → кадр); области генерируются по запросу, поэтому большие серии не занимают ни памяти, ни диска.
 * Считает прочитанные байты и наибольшую запрошенную область.
 */
internal class AnalyticStore(
    override val width: Int,
    override val height: Int,
    override val channels: Int,
    private val stars: List<DoubleArray>,
    private val toFrame: List<Transform2D>,
    private val bg: Float = 0.1f,
) : FrameStore {
    val bytesRead = AtomicLong()
    val maxRegionBytes = AtomicLong()
    override val count get() = toFrame.size

    override fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage {
        require(x0 >= 0 && y0 >= 0 && x0 + w <= width && y0 + h <= height)
        val img = FloatImage(w, h, channels)
        img.data.fill(bg)
        val t = toFrame[index]
        val plane = w * h
        for (s in stars) {
            val (fx, fy) = t.apply(s[0], s[1])
            if (fx < x0 - 6 || fy < y0 - 6 || fx > x0 + w + 6 || fy > y0 + h + 6) continue
            for (yy in max(y0, fy.toInt() - 6)..min(y0 + h - 1, fy.toInt() + 6)) for (xx in max(x0, fx.toInt() - 6)..min(x0 + w - 1, fx.toInt() + 6)) {
                val d2 = (xx - fx) * (xx - fx) + (yy - fy) * (yy - fy)
                val v = (s[2] * exp(-d2 / (2 * 1.5 * 1.5))).toFloat()
                for (c in 0 until channels) img.data[c * plane + (yy - y0) * w + (xx - x0)] += v
            }
        }
        val b = w.toLong() * h * channels * 4
        bytesRead.addAndGet(b)
        maxRegionBytes.accumulateAndGet(b) { a, c -> max(a, c) }
        return img
    }

    override fun luminancePreview(index: Int, maxSide: Int) = streamingLuminancePreview(this, index, maxSide)

    companion object {
        fun randomStars(w: Int, h: Int, n: Int, seed: Long): List<DoubleArray> {
            val rnd = SplittableRandom(seed)
            return List(n) { doubleArrayOf(20 + rnd.nextDouble() * (w - 40), 20 + rnd.nextDouble() * (h - 40), 0.05 + 0.6 * rnd.nextDouble()) }
        }

        /** Поворот на [deg] вокруг центра кадра + сдвиг. */
        fun rotAboutCenter(w: Int, h: Int, deg: Double, dx: Double = 0.0, dy: Double = 0.0): Transform2D {
            val cx = (w - 1) / 2.0
            val cy = (h - 1) / 2.0
            val r = Transform2D.similarity(1.0, deg, 0.0, 0.0)
            val c = r.apply(cx, cy)
            return Transform2D(r.a, r.b, r.c, r.d, cx - c.first + dx, cy - c.second + dy)
        }
    }
}
