package starguide.core.image

import starguide.core.i18n.tr
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/**
 * Несжатый 16-битный TIFF (baseline): запись 1 или 3 канала (PlanarConfiguration = 1, полосы ~64 КБ),
 * чтение несжатых 8/16-битных TIFF с полосами (chunky или planar, II или MM), 1–4 канала (альфа отбрасывается).
 * Значения 0..1 ↔ 0..65535.
 */
object Tiff16 {
    private const val T_WIDTH = 256
    private const val T_HEIGHT = 257
    private const val T_BITS = 258
    private const val T_COMPRESSION = 259
    private const val T_PHOTOMETRIC = 262
    private const val T_STRIP_OFFSETS = 273
    private const val T_SAMPLES = 277
    private const val T_ROWS_PER_STRIP = 278
    private const val T_STRIP_BYTES = 279
    private const val T_XRES = 282
    private const val T_YRES = 283
    private const val T_PLANAR = 284
    private const val T_RES_UNIT = 296
    private const val T_SOFTWARE = 305
    private const val T_SAMPLE_FORMAT = 339

    private const val SHORT = 3
    private const val LONG = 4
    private const val RATIONAL = 5
    private const val ASCII = 2

    fun write(img: FloatImage, out: OutputStream) {
        require(img.channels == 1 || img.channels == 3) { "TIFF: поддерживается 1 или 3 канала, а не ${img.channels}" }
        val w = img.width
        val h = img.height
        val spp = img.channels
        val rowBytes = w.toLong() * spp * 2
        val rowsPerStrip = (65536L / rowBytes).toInt().coerceIn(1, h)
        val strips = (h + rowsPerStrip - 1) / rowsPerStrip
        val software = "StarGuide\u0000".toByteArray(Charsets.US_ASCII)

        data class Entry(val tag: Int, val type: Int, val count: Int, val inline: Long = 0, val extra: ByteArray? = null)

        val le = ByteOrder.LITTLE_ENDIAN
        fun shorts(vararg v: Int) = ByteBuffer.allocate(v.size * 2).order(le).apply { v.forEach { putShort(it.toShort()) } }.array()
        fun longs(v: LongArray) = ByteBuffer.allocate(v.size * 4).order(le).apply { v.forEach { putInt(it.toInt()) } }.array()
        val rational72 = ByteBuffer.allocate(8).order(le).putInt(72).putInt(1).array()

        val stripBytes = LongArray(strips) { s -> minOf(rowsPerStrip, h - s * rowsPerStrip) * rowBytes }
        // раскладка: заголовок 8 | IFD | дополнительные данные | пиксели
        val entries = mutableListOf(
            Entry(T_WIDTH, LONG, 1, w.toLong()),
            Entry(T_HEIGHT, LONG, 1, h.toLong()),
            if (spp == 1) Entry(T_BITS, SHORT, 1, 16) else Entry(T_BITS, SHORT, 3, extra = shorts(16, 16, 16)),
            Entry(T_COMPRESSION, SHORT, 1, 1),
            Entry(T_PHOTOMETRIC, SHORT, 1, if (spp == 1) 1L else 2L),
            Entry(T_STRIP_OFFSETS, LONG, strips), // заполним ниже
            Entry(T_SAMPLES, SHORT, 1, spp.toLong()),
            Entry(T_ROWS_PER_STRIP, LONG, 1, rowsPerStrip.toLong()),
            Entry(T_STRIP_BYTES, LONG, strips, if (strips == 1) stripBytes[0] else 0, if (strips == 1) null else longs(stripBytes)),
            Entry(T_XRES, RATIONAL, 1, extra = rational72),
            Entry(T_YRES, RATIONAL, 1, extra = rational72),
            Entry(T_PLANAR, SHORT, 1, 1),
            Entry(T_RES_UNIT, SHORT, 1, 2),
            Entry(T_SOFTWARE, ASCII, software.size, extra = if (software.size > 4) software else null),
            if (spp == 1) Entry(T_SAMPLE_FORMAT, SHORT, 1, 1) else Entry(T_SAMPLE_FORMAT, SHORT, 3, extra = shorts(1, 1, 1)),
        )
        val ifdSize = 2 + entries.size * 12 + 4
        var extraOffset = 8L + ifdSize
        val extraOffsets = HashMap<Int, Long>()
        for (e in entries) {
            val bytes = e.extra ?: continue
            extraOffsets[e.tag] = extraOffset
            extraOffset += bytes.size + (bytes.size and 1)
        }
        val stripOffsetsArrayOffset = if (strips > 1) extraOffset else -1L
        if (strips > 1) extraOffset += strips * 4L
        val pixelStart = extraOffset
        val stripOffsets = LongArray(strips) { s -> pixelStart + s * rowsPerStrip * rowBytes }
        require(pixelStart + h * rowBytes < 0xFFFF_FFFFL) { "TIFF: изображение слишком велико" }

        val o = BufferedOutputStream(out, 1 shl 16)
        val head = ByteBuffer.allocate((pixelStart).toInt()).order(le)
        head.put('I'.code.toByte()).put('I'.code.toByte()).putShort(42).putInt(8)
        head.putShort(entries.size.toShort())
        for (e in entries) {
            head.putShort(e.tag.toShort()).putShort(e.type.toShort()).putInt(e.count)
            when {
                e.tag == T_STRIP_OFFSETS -> head.putInt((if (strips == 1) stripOffsets[0] else stripOffsetsArrayOffset).toInt())
                e.extra != null -> head.putInt(extraOffsets.getValue(e.tag).toInt())
                e.type == SHORT -> head.putShort(e.inline.toShort()).putShort(0)
                e.type == ASCII -> {
                    val b = ByteArray(4); software.copyInto(b, 0, 0, minOf(4, software.size)); head.put(b)
                }
                else -> head.putInt(e.inline.toInt())
            }
        }
        head.putInt(0)
        for (e in entries) {
            val bytes = e.extra ?: continue
            head.position(extraOffsets.getValue(e.tag).toInt())
            head.put(bytes)
        }
        if (strips > 1) {
            head.position(stripOffsetsArrayOffset.toInt())
            head.put(longs(stripOffsets))
        }
        o.write(head.array())
        val row = ByteArray(rowBytes.toInt())
        val n = img.plane
        for (y in 0 until h) {
            var p = 0
            val base = y * w
            for (x in 0 until w) for (c in 0 until spp) {
                val v = to16(img.data[c * n + base + x])
                row[p++] = (v and 0xFF).toByte()
                row[p++] = (v ushr 8).toByte()
            }
            o.write(row)
        }
        o.flush()
    }

    fun read(input: InputStream): FloatImage {
        val bytes = DataInputStream(input).readAllBytes()
        try {
            return parse(bytes)
        } catch (e: IOException) {
            throw e
        } catch (e: RuntimeException) {
            throw IOException(tr("Damaged TIFF file", "Повреждённый файл TIFF", "Пошкоджений файл TIFF") + ": ${e.message}", e)
        }
    }

    private fun parse(bytes: ByteArray): FloatImage {
        if (bytes.size < 8) throw IOException(tr("Not a TIFF file", "Это не файл TIFF", "Це не файл TIFF"))
        val order = when {
            bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte() -> ByteOrder.LITTLE_ENDIAN
            bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte() -> ByteOrder.BIG_ENDIAN
            else -> throw IOException(tr("Not a TIFF file", "Это не файл TIFF", "Це не файл TIFF"))
        }
        val b = ByteBuffer.wrap(bytes).order(order)
        if (b.getShort(2).toInt() != 42) throw IOException(tr("Not a TIFF file", "Это не файл TIFF", "Це не файл TIFF"))
        val ifd = b.getInt(4)
        val count = b.getShort(ifd).toInt() and 0xFFFF
        val tags = HashMap<Int, LongArray>()
        for (i in 0 until count) {
            val p = ifd + 2 + i * 12
            val tag = b.getShort(p).toInt() and 0xFFFF
            val type = b.getShort(p + 2).toInt() and 0xFFFF
            val n = b.getInt(p + 4)
            val size = when (type) {
                1, 2, 6, 7 -> 1
                3, 8 -> 2
                4, 9 -> 4
                else -> 8
            }
            val dataPos = if (n.toLong() * size <= 4) p + 8 else b.getInt(p + 8)
            if (type == 3 || type == 4 || type == 1) {
                if (n < 0 || n > 1_000_000) throw IOException("TIFF: tag $tag count $n")
                tags[tag] = LongArray(n) { k ->
                    when (type) {
                        3 -> (b.getShort(dataPos + 2 * k).toLong() and 0xFFFF)
                        4 -> (b.getInt(dataPos + 4 * k).toLong() and 0xFFFF_FFFFL)
                        else -> (b.get(dataPos + k).toLong() and 0xFF)
                    }
                }
            }
        }
        fun one(tag: Int, def: Long? = null): Long =
            tags[tag]?.firstOrNull() ?: def ?: throw IOException("TIFF: нет тега $tag")
        val w = one(T_WIDTH).toInt()
        val h = one(T_HEIGHT).toInt()
        val spp = one(T_SAMPLES, 1).toInt()
        val bits = one(T_BITS, 1).toInt()
        val compression = one(T_COMPRESSION, 1).toInt()
        val planar = one(T_PLANAR, 1).toInt()
        val photometric = one(T_PHOTOMETRIC, 1).toInt()
        if (compression != 1) {
            throw IOException(tr("Compressed TIFF is not supported", "Сжатый TIFF не поддерживается", "Стиснутий TIFF не підтримується"))
        }
        if (bits != 8 && bits != 16) {
            throw IOException(tr("Only 8- and 16-bit TIFF is supported", "Поддерживается только 8- и 16-битный TIFF", "Підтримується лише 8- і 16-бітний TIFF"))
        }
        if (w <= 0 || h <= 0 || spp !in 1..4) throw IOException("TIFF: ${w}×$h×$spp")
        val outCh = if (spp >= 3) 3 else 1
        val offsets = tags[T_STRIP_OFFSETS] ?: throw IOException("TIFF: нет StripOffsets")
        val rowsPerStrip = one(T_ROWS_PER_STRIP, h.toLong()).coerceAtMost(h.toLong()).toInt().coerceAtLeast(1)
        val bps = bits / 8
        val img = FloatImage(w, h, outCh)
        val n = w * h
        val scale = if (bits == 16) 1f / 65535f else 1f / 255f
        val invert = photometric == 0
        fun sample(pos: Int): Float {
            val v = if (bps == 2) (b.getShort(pos).toInt() and 0xFFFF) else (b.get(pos).toInt() and 0xFF)
            val f = v * scale
            return if (invert) 1f - f else f
        }
        val stripsPerPlane = (h + rowsPerStrip - 1) / rowsPerStrip
        if (planar == 1) {
            if (offsets.size < stripsPerPlane) throw IOException("TIFF: мало полос")
            for (y in 0 until h) {
                val s = y / rowsPerStrip
                val rowPos = offsets[s].toInt() + (y - s * rowsPerStrip) * w * spp * bps
                for (x in 0 until w) {
                    val px = rowPos + x * spp * bps
                    for (c in 0 until outCh) img.data[c * n + y * w + x] = sample(px + c * bps)
                }
            }
        } else {
            if (offsets.size < stripsPerPlane * spp) throw IOException("TIFF: мало полос")
            for (c in 0 until outCh) for (y in 0 until h) {
                val s = c * stripsPerPlane + y / rowsPerStrip
                val rowPos = offsets[s].toInt() + (y % rowsPerStrip) * w * bps
                for (x in 0 until w) img.data[c * n + y * w + x] = sample(rowPos + x * bps)
            }
        }
        return img
    }

    private fun to16(v: Float): Int = if (v.isNaN()) 0 else (v.coerceIn(0f, 1f) * 65535f).roundToInt()
}
