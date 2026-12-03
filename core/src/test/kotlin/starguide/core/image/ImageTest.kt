package starguide.core.image

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.Random
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ImageTest {
    private fun randomImage(w: Int, h: Int, c: Int, seed: Long = 1): FloatImage {
        val r = Random(seed)
        return FloatImage(w, h, c, FloatArray(w * h * c) { r.nextFloat() })
    }

    @Test
    fun planarIndexing() {
        val img = FloatImage(4, 3, 3)
        img[2, 1, 2] = 0.5f
        assertEquals(0.5f, img.data[2 * 12 + 1 * 4 + 2])
        assertEquals(0.5f, img[2, 1, 2])
    }

    @Test
    fun tiffRoundTripRgbAndMono() {
        for (c in listOf(1, 3)) {
            // высота больше одной полосы, чтобы проверить несколько StripOffsets
            val img = randomImage(301, 157, c, seed = c.toLong())
            val bytes = ByteArrayOutputStream().also { Tiff16.write(img, it) }.toByteArray()
            assertEquals('I'.code.toByte(), bytes[0])
            val back = Tiff16.read(ByteArrayInputStream(bytes))
            assertEquals(img.width, back.width)
            assertEquals(img.height, back.height)
            assertEquals(c, back.channels)
            var maxErr = 0f
            for (i in img.data.indices) maxErr = maxOf(maxErr, abs(img.data[i] - back.data[i]))
            assertTrue(maxErr <= 1f / 65535f, "ошибка $maxErr")
        }
    }

    @Test
    fun tiffClampsAndRejectsGarbage() {
        val img = FloatImage(2, 1, 1, floatArrayOf(-0.5f, 1.7f))
        val back = Tiff16.read(ByteArrayInputStream(ByteArrayOutputStream().also { Tiff16.write(img, it) }.toByteArray()))
        assertEquals(0f, back.data[0])
        assertEquals(1f, back.data[1])
        assertFailsWith<IOException> { Tiff16.read(ByteArrayInputStream(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9))) }
        assertFailsWith<IOException> { Tiff16.read(ByteArrayInputStream(ByteArray(0))) }
    }

    @Test
    fun stretchPutsBackgroundAtTarget() {
        // линейный кадр: фон с разным уровнем по каналам (засветка) + шум + немного «звёзд»
        val r = Random(5)
        val w = 400
        val h = 300
        val img = FloatImage(w, h, 3)
        val bg = floatArrayOf(0.08f, 0.05f, 0.03f)
        for (c in 0..2) for (i in 0 until w * h) img.data[c * w * h + i] = bg[c] + 0.004f * r.nextGaussian().toFloat()
        repeat(200) {
            val i = r.nextInt(w * h)
            for (c in 0..2) img.data[c * w * h + i] = 0.9f
        }
        val out = Stretch.auto(img, 0.2)
        for (c in 0..2) {
            val (m, _) = Stats.medianSigma(out.data, c * w * h, w * h)
            assertEquals(0.2, m.toDouble(), 0.05, "канал $c")
        }
        assertTrue(out.data.all { it in 0f..1f })
        // звёзды остаются яркими
        assertTrue(out.data.max() > 0.9f)
    }

    @Test
    fun stretchConstantImageDoesNotCrash() {
        val out = Stretch.auto(FloatImage(10, 10, 1), 0.25)
        assertTrue(out.data.all { it.isFinite() })
    }

    @Test
    fun bayerSuperpixelRggb() {
        // 4×4 RGGB, чёрный уровень 64, белый 1023; R = 64+400, G = 64+200/64+300, B = 64+100
        val w = 4
        val h = 4
        val raw = ShortArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = when {
                y % 2 == 0 && x % 2 == 0 -> 464
                y % 2 == 1 && x % 2 == 1 -> 164
                y % 2 == 0 -> 264
                else -> 364
            }
            raw[y * w + x] = v.toShort()
        }
        val out = Bayer.superpixel(raw, w, h, w, CfaPattern.RGGB, floatArrayOf(64f), 1023f, floatArrayOf(2f, 1f, 1f, 1.5f))
        assertEquals(2, out.width)
        assertEquals(2, out.height)
        assertEquals(3, out.channels)
        val range = 1023f - 64f
        for (y in 0..1) for (x in 0..1) {
            assertEquals(400f / range * 2f, out[x, y, 0], 1e-6f)
            assertEquals((200f + 300f) / 2f / range, out[x, y, 1], 1e-6f)
            assertEquals(100f / range * 1.5f, out[x, y, 2], 1e-6f)
        }
    }

    @Test
    fun bayerRespectsStridePatternAndUnsigned() {
        // BGGR, шаг строки 6 при ширине 4, 4 чёрных уровня, значения > 32767 (беззнаковые)
        val w = 4
        val h = 2
        val stride = 6
        val raw = ShortArray(stride * h)
        // строка 0: B G B G, строка 1: G R G R
        val vals = intArrayOf(1100, 1200, 1100, 1200, 1300, 40000, 1300, 40000)
        for (y in 0 until h) for (x in 0 until w) raw[y * stride + x] = vals[y * w + x].toShort()
        val black = floatArrayOf(100f, 200f, 300f, 400f)
        val out = Bayer.superpixel(raw, w, h, stride, CfaPattern.BGGR, black, 65535f, floatArrayOf(1f, 1f, 1f))
        assertEquals((40000f - 400f) / (65535f - 400f), out[0, 0, 0], 1e-6f)
        assertEquals(((1200f - 200f) / (65535f - 200f) + (1300f - 300f) / (65535f - 300f)) / 2f, out[1, 0, 1], 1e-6f)
        assertEquals((1100f - 100f) / (65535f - 100f), out[0, 0, 2], 1e-6f)
    }

    @Test
    fun downscaleKeepsMeanAndGeometry() {
        val img = randomImage(1001, 503, 1, seed = 9)
        val (small, m) = img.downscaled(200)
        assertEquals(200.0 / 1001, m, 1e-12)
        assertEquals(200, small.width)
        assertEquals(100, small.height)
        assertEquals(img.data.average(), small.data.average(), 0.01)
        assertSame(img, img.downscaled(2000).first)
        // точечный источник: центр переходит по формуле x_мал = (x + 0.5)·m − 0.5
        val dot = FloatImage(400, 400, 1)
        for (y in 99..102) for (x in 199..202) dot[x, y, 0] = 1f
        val (d2, k) = dot.downscaled(100)
        var sx = 0.0
        var sy = 0.0
        var s = 0.0
        for (y in 0 until d2.height) for (x in 0 until d2.width) {
            val v = d2[x, y].toDouble(); sx += v * x; sy += v * y; s += v
        }
        assertEquals((200.5 + 0.5) * k - 0.5, sx / s, 1e-6)
        assertEquals((100.5 + 0.5) * k - 0.5, sy / s, 1e-6)
    }

    @Test
    fun argbRoundTripAndCrop() {
        val px = intArrayOf(0xFF102030.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF7F8081.toInt())
        val img = FloatImage.fromArgb(px, 2, 2)
        assertTrue(img.toArgb().contentEquals(px))
        val lum = img.luminance()
        assertEquals(1, lum.channels)
        assertEquals(1f, lum[1, 0], 1e-5f)
        val c = img.crop(1, 1, 1, 1)
        assertEquals(0x81 / 255f, c[0, 0, 2], 1e-6f)
        assertFailsWith<IllegalArgumentException> { img.crop(1, 1, 2, 2) }
    }
}
