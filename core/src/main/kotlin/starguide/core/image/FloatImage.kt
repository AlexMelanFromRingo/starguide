package starguide.core.image

import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Изображение с плавающей точкой: 1 канал (яркость) или 3 (RGB), значения обычно 0..1.
 *
 * Данные хранятся планарно: индекс = c·w·h + y·w + x.
 * Система координат пикселей во всём `core`: центр пикселя (i, j) — точка (i, j),
 * x растёт вправо, y — вниз; центр кадра — ((w − 1)/2, (h − 1)/2).
 */
class FloatImage(val width: Int, val height: Int, val channels: Int, val data: FloatArray) {
    init {
        require(width > 0 && height > 0) { "размер изображения должен быть положительным: ${width}×$height" }
        require(channels >= 1) { "число каналов должно быть ≥ 1" }
        require(data.size.toLong() == width.toLong() * height * channels) {
            "размер данных ${data.size} не равен ${width}×$height×$channels"
        }
    }

    constructor(width: Int, height: Int, channels: Int = 1) :
        this(width, height, channels, FloatArray(checkedSize(width, height, channels)))

    val plane: Int get() = width * height

    operator fun get(x: Int, y: Int, c: Int = 0): Float = data[c * width * height + y * width + x]

    operator fun set(x: Int, y: Int, c: Int, v: Float) {
        data[c * width * height + y * width + x] = v
    }

    /** Значение с проверкой границ: вне кадра — [outside]. */
    fun getOr(x: Int, y: Int, c: Int = 0, outside: Float = 0f): Float =
        if (x in 0 until width && y in 0 until height) get(x, y, c) else outside

    /**
     * Яркость: для 1 канала — само изображение (без копии), для 3 — Rec. 709 (0.2126 R + 0.7152 G + 0.0722 B),
     * для другого числа каналов — среднее.
     */
    fun luminance(): FloatImage {
        if (channels == 1) return this
        val n = plane
        val out = FloatArray(n)
        if (channels == 3) {
            for (i in 0 until n) out[i] = 0.2126f * data[i] + 0.7152f * data[n + i] + 0.0722f * data[2 * n + i]
        } else {
            val k = 1f / channels
            for (c in 0 until channels) for (i in 0 until n) out[i] += data[c * n + i] * k
        }
        return FloatImage(width, height, 1, out)
    }

    /**
     * Уменьшение усреднением по площади так, чтобы длинная сторона стала ≤ [maxSide].
     * Возвращает пару (изображение, множитель m ≤ 1). Если уменьшать не нужно — (this, 1.0).
     *
     * Множитель одинаков по обеим осям; связь координат (центры пикселей в целых точках):
     * `x_мал = (x + 0.5)·m − 0.5`, `x = (x_мал + 0.5)/m − 0.5`.
     */
    fun downscaled(maxSide: Int): Pair<FloatImage, Double> = downscaled(maxSide, null)!!

    /** То же с прерыванием: [stop] опрашивается каждые 64 строки; null — прервано. */
    internal fun downscaled(maxSide: Int, stop: (() -> Boolean)?): Pair<FloatImage, Double>? {
        require(maxSide >= 1) { "maxSide должен быть ≥ 1" }
        val longSide = max(width, height)
        if (longSide <= maxSide) return this to 1.0
        val m = maxSide.toDouble() / longSide
        val nw = max(1, floor(width * m + 1e-9).toInt())
        val nh = max(1, floor(height * m + 1e-9).toInt())
        val out = FloatImage(nw, nh, channels)
        val xw = AreaWeights(width, nw, m)
        val yw = AreaWeights(height, nh, m)
        val tmp = FloatArray(nw * height)
        for (c in 0 until channels) {
            val src = c * plane
            // по горизонтали
            for (y in 0 until height) {
                if (stop != null && (y and 63) == 0 && stop()) return null
                val row = src + y * width
                for (i in 0 until nw) {
                    var s = 0.0
                    for (k in xw.start[i] until xw.start[i + 1]) s += data[row + xw.index[k]] * xw.weight[k]
                    tmp[y * nw + i] = s.toFloat()
                }
            }
            // по вертикали
            val dst = c * nw * nh
            for (j in 0 until nh) {
                if (stop != null && (j and 63) == 0 && stop()) return null
                for (i in 0 until nw) {
                    var s = 0.0
                    for (k in yw.start[j] until yw.start[j + 1]) s += tmp[yw.index[k] * nw + i] * yw.weight[k]
                    out.data[dst + j * nw + i] = s.toFloat()
                }
            }
        }
        return out to m
    }

    /** Вырезка прямоугольника (должен лежать внутри кадра). */
    fun crop(x0: Int, y0: Int, w: Int, h: Int): FloatImage {
        require(w > 0 && h > 0 && x0 >= 0 && y0 >= 0 && x0 + w <= width && y0 + h <= height) {
            "область ($x0, $y0, $w×$h) вне кадра ${width}×$height"
        }
        val out = FloatImage(w, h, channels)
        for (c in 0 until channels) for (y in 0 until h) {
            System.arraycopy(data, c * plane + (y0 + y) * width + x0, out.data, c * w * h + y * w, w)
        }
        return out
    }

    fun copy(): FloatImage = FloatImage(width, height, channels, data.copyOf())

    /** Один канал как отдельное изображение (копия). */
    fun channel(c: Int): FloatImage {
        require(c in 0 until channels) { "нет канала $c" }
        return FloatImage(width, height, 1, data.copyOfRange(c * plane, (c + 1) * plane))
    }

    /** В 8-битный ARGB (значения 0..1 → 0..255 с ограничением; 1 канал — оттенки серого). */
    fun toArgb(): IntArray {
        val n = plane
        val out = IntArray(n)
        for (i in 0 until n) {
            val r: Int
            val g: Int
            val b: Int
            if (channels >= 3) {
                r = to8(data[i]); g = to8(data[n + i]); b = to8(data[2 * n + i])
            } else {
                r = to8(data[i]); g = r; b = r
            }
            out[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    companion object {
        /** Из 8-битного ARGB (как `Bitmap.getPixels`) в RGB 0..1. Гамма не снимается. */
        fun fromArgb(pixels: IntArray, w: Int, h: Int): FloatImage {
            require(pixels.size >= w * h) { "пикселей ${pixels.size}, нужно ${w * h}" }
            val img = FloatImage(w, h, 3)
            val n = w * h
            val k = 1f / 255f
            for (i in 0 until n) {
                val p = pixels[i]
                img.data[i] = ((p ushr 16) and 0xFF) * k
                img.data[n + i] = ((p ushr 8) and 0xFF) * k
                img.data[2 * n + i] = (p and 0xFF) * k
            }
            return img
        }

        private fun to8(v: Float): Int = if (v.isNaN()) 0 else (v.coerceIn(0f, 1f) * 255f).roundToInt()

        private fun checkedSize(w: Int, h: Int, c: Int): Int {
            val n = w.toLong() * h * c
            require(w > 0 && h > 0 && c >= 1 && n <= Int.MAX_VALUE - 8) { "недопустимый размер изображения ${w}×$h×$c" }
            return n.toInt()
        }
    }
}

/** Веса усреднения по площади при уменьшении n → nOut с множителем m (выходной пиксель i покрывает [i/m, (i+1)/m)). */
internal class AreaWeights(n: Int, nOut: Int, m: Double) {
    val start = IntArray(nOut + 1)
    val index: IntArray
    val weight: DoubleArray

    init {
        val idx = ArrayList<Int>()
        val wts = ArrayList<Double>()
        val inv = 1.0 / m
        for (i in 0 until nOut) {
            start[i] = idx.size
            val a = i * inv
            val b = min(n.toDouble(), (i + 1) * inv)
            var k = floor(a).toInt()
            while (k < b && k < n) {
                val cover = min(b, k + 1.0) - max(a, k.toDouble())
                if (cover > 1e-12) {
                    idx.add(k); wts.add(cover)
                }
                k++
            }
            val total = b - a
            for (j in start[i] until idx.size) wts[j] = wts[j] / total
        }
        start[nOut] = idx.size
        index = idx.toIntArray()
        weight = wts.toDoubleArray()
    }
}
