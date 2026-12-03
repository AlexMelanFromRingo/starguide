package starguide.core.stack

import starguide.core.i18n.tr
import starguide.core.image.AreaWeights
import starguide.core.image.FloatImage
import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Набор кадров одинакового размера для сложения. Кадры читаются по частям ([readRegion]) — сложение никогда не
 * держит в памяти все кадры целиком.
 */
interface FrameStore {
    val count: Int
    val width: Int
    val height: Int
    val channels: Int

    /** Прямоугольник кадра [index] (должен лежать внутри кадра), все каналы. */
    fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage

    /** Уменьшенная яркость кадра для поиска звёзд и множитель m (см. [FloatImage.downscaled]). */
    fun luminancePreview(index: Int, maxSide: Int): Pair<FloatImage, Double>
}

internal fun differentSizes(): Nothing =
    throw IllegalArgumentException(tr("frames have different sizes", "кадры разного размера", "кадри різного розміру"))

/**
 * Кадры в файлах каталога [dir]: `frame_00000.sgf`, … — 16 бит на отсчёт, планарно (канал за каналом, строка за строкой),
 * заголовок 64 байта: «SGF1», версия, ширина, высота, каналы, по каналу — min и max (float) для обратного
 * масштабирования `v = min + u·(max − min)/65535`. Диапазон хранится по каждому кадру, поэтому отрицательные значения
 * (после вычитания чёрного уровня) и значения > 1 (после баланса белого) не обрезаются.
 *
 * При открытии подхватывает уже записанные кадры (например, после перезапуска процесса).
 * [readRegion] читает только нужные строки (RandomAccessFile), потокобезопасен.
 */
class FileFrameStore(private val dir: File) : FrameStore {
    private val files = ArrayList<File>()
    private val ranges = ArrayList<FloatArray>()
    private var w = 0
    private var h = 0
    private var c = 0

    /** Номер следующего кадра: после наибольшего существующего (дыры в нумерации не заполняются). */
    private var nextIndex = 0

    /** Запись кадров — по одной (параллельные [add] не теряют и не путают кадры); чтение при этом не блокируется. */
    private val writeLock = Any()

    init {
        if (!dir.exists() && !dir.mkdirs()) throw IOException(tr("Cannot create folder $dir", "Не удалось создать папку $dir", "Не вдалося створити теку $dir"))
        val existing = dir.listFiles { f -> NAME.matches(f.name) }.orEmpty().sortedBy { indexOf(it) }
        for (f in existing) {
            val hdr = readHeader(f)
            if (files.isEmpty()) {
                w = hdr.w; h = hdr.h; c = hdr.c
            } else if (hdr.w != w || hdr.h != h || hdr.c != c) {
                differentSizes()
            }
            files.add(f)
            ranges.add(hdr.ranges)
            nextIndex = max(nextIndex, indexOf(f) + 1)
        }
        // недописанные кадры прошлого запуска
        dir.listFiles { f -> f.name.endsWith(".sgf.tmp") }?.forEach { it.delete() }
    }

    override val count: Int @Synchronized get() = files.size
    override val width: Int @Synchronized get() = w
    override val height: Int @Synchronized get() = h
    override val channels: Int @Synchronized get() = c

    /**
     * Записать кадр (атомарно: во временный файл, затем переименование). Потокобезопасно: параллельные вызовы
     * выполняются по очереди. При ошибке записи временный файл удаляется, хранилище не меняется.
     */
    fun add(img: FloatImage) {
        require(img.channels in 1..MAX_CHANNELS) { "поддерживается 1…$MAX_CHANNELS каналов" }
        synchronized(writeLock) {
            synchronized(this) {
                if (files.isNotEmpty() && (img.width != w || img.height != h || img.channels != c)) differentSizes()
            }
            val n = img.plane
            val range = FloatArray(img.channels * 2)
            for (ch in 0 until img.channels) {
                var lo = Float.POSITIVE_INFINITY
                var hi = Float.NEGATIVE_INFINITY
                for (i in ch * n until (ch + 1) * n) {
                    val v = img.data[i]
                    if (v.isFinite()) {
                        if (v < lo) lo = v
                        if (v > hi) hi = v
                    }
                }
                if (lo > hi) {
                    lo = 0f; hi = 0f
                }
                range[2 * ch] = lo
                range[2 * ch + 1] = hi
            }
            var index = nextIndex
            // не перезаписывать чужой файл кадра (другой экземпляр хранилища в той же папке)
            while (File(dir, nameOf(index)).isFile) index++
            val target = File(dir, nameOf(index))
            val tmp = File(dir, target.name + ".tmp")
            try {
                BufferedOutputStream(FileOutputStream(tmp), 1 shl 16).use { out ->
                    val head = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN)
                    head.put(MAGIC).putInt(1).putInt(img.width).putInt(img.height).putInt(img.channels)
                    for (v in range) head.putFloat(v)
                    out.write(head.array())
                    val row = ByteBuffer.allocate(img.width * 2).order(ByteOrder.LITTLE_ENDIAN)
                    for (ch in 0 until img.channels) {
                        val lo = range[2 * ch]
                        val span = range[2 * ch + 1] - lo
                        val k = if (span > 0) 65535f / span else 0f
                        for (y in 0 until img.height) {
                            row.clear()
                            val base = ch * n + y * img.width
                            for (x in 0 until img.width) {
                                val v = img.data[base + x]
                                val u = if (v.isFinite()) ((v - lo) * k).roundToInt().coerceIn(0, 65535) else 0
                                row.putShort(u.toShort())
                            }
                            out.write(row.array())
                        }
                    }
                }
                Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
            } catch (e: Throwable) {
                tmp.delete()
                throw e
            }
            synchronized(this) {
                if (files.isEmpty()) {
                    w = img.width; h = img.height; c = img.channels
                }
                files.add(target)
                ranges.add(range)
            }
            nextIndex = index + 1
        }
    }

    /** Удалить все кадры. */
    fun clear() {
        synchronized(writeLock) {
            synchronized(this) {
                for (f in files) f.delete()
                dir.listFiles { f -> f.name.endsWith(".sgf.tmp") }?.forEach { it.delete() }
                files.clear()
                ranges.clear()
                w = 0; h = 0; c = 0
            }
            nextIndex = 0
        }
    }

    override fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage {
        val file: File
        val range: FloatArray
        val fw: Int
        val fh: Int
        val ch: Int
        synchronized(this) {
            require(index in files.indices) { "нет кадра $index" }
            file = files[index]; range = ranges[index]; fw = this.w; fh = this.h; ch = c
        }
        require(w > 0 && h > 0 && x0 >= 0 && y0 >= 0 && x0 + w <= fw && y0 + h <= fh) { "область ($x0, $y0, $w×$h) вне кадра ${fw}×$fh" }
        val out = FloatImage(w, h, ch)
        RandomAccessFile(file, "r").use { raf ->
            val ch0 = raf.channel
            val contiguous = w == fw
            val buf = ByteBuffer.allocate(if (contiguous) w * h * 2 else w * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (c in 0 until ch) {
                val lo = range[2 * c]
                val k = (range[2 * c + 1] - lo) / 65535f
                val dst = c * w * h
                if (contiguous) {
                    readFully(ch0, buf, HEADER + ((c.toLong() * fh + y0) * fw) * 2)
                    for (i in 0 until w * h) out.data[dst + i] = lo + (buf.getShort(i * 2).toInt() and 0xFFFF) * k
                } else {
                    for (y in 0 until h) {
                        readFully(ch0, buf, HEADER + ((c.toLong() * fh + y0 + y) * fw + x0) * 2)
                        val row = dst + y * w
                        for (x in 0 until w) out.data[row + x] = lo + (buf.getShort(x * 2).toInt() and 0xFFFF) * k
                    }
                }
            }
        }
        return out
    }

    override fun luminancePreview(index: Int, maxSide: Int): Pair<FloatImage, Double> = streamingLuminancePreview(this, index, maxSide)

    private class Header(val w: Int, val h: Int, val c: Int, val ranges: FloatArray)

    companion object {
        const val MAX_CHANNELS = 4
        private const val HEADER = 64
        private val MAGIC = "SGF1".toByteArray(Charsets.US_ASCII)
        private val NAME = Regex("frame_\\d{5,}\\.sgf")

        private fun nameOf(index: Int) = "frame_%05d.sgf".format(java.util.Locale.ROOT, index)

        private fun indexOf(f: File): Int = f.name.removePrefix("frame_").removeSuffix(".sgf").toIntOrNull() ?: -1

        private fun readFully(ch: java.nio.channels.FileChannel, buf: ByteBuffer, pos: Long) {
            buf.clear()
            var p = pos
            while (buf.hasRemaining()) {
                val n = ch.read(buf, p)
                if (n < 0) throw IOException(tr("Frame file is truncated", "Файл кадра обрезан", "Файл кадру обрізаний"))
                p += n
            }
            buf.flip()
        }

        private fun readHeader(f: File): Header {
            RandomAccessFile(f, "r").use { raf ->
                val b = ByteArray(HEADER)
                raf.readFully(b)
                val bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN)
                val magic = ByteArray(4).also { bb.get(it) }
                if (!magic.contentEquals(MAGIC)) throw IOException(tr("Not a frame file: ${f.name}", "Это не файл кадра: ${f.name}", "Це не файл кадру: ${f.name}"))
                bb.int // версия
                val w = bb.int
                val h = bb.int
                val c = bb.int
                if (w <= 0 || h <= 0 || c !in 1..MAX_CHANNELS) throw IOException("SGF: ${w}×$h×$c")
                val r = FloatArray(2 * c) { bb.float }
                if (raf.length() < HEADER + w.toLong() * h * c * 2) throw IOException(tr("Frame file is truncated", "Файл кадра обрезан", "Файл кадру обрізаний"))
                return Header(w, h, c, r)
            }
        }
    }
}

/** Кадры в памяти (для небольших серий и тестов). */
class MemoryFrameStore(frames: List<FloatImage>) : FrameStore {
    private val frames = frames.toList()

    init {
        val f0 = this.frames.firstOrNull()
        if (f0 != null && this.frames.any { it.width != f0.width || it.height != f0.height || it.channels != f0.channels }) differentSizes()
    }

    override val count get() = frames.size
    override val width get() = frames.firstOrNull()?.width ?: 0
    override val height get() = frames.firstOrNull()?.height ?: 0
    override val channels get() = frames.firstOrNull()?.channels ?: 0

    override fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage = frames[index].crop(x0, y0, w, h)

    override fun luminancePreview(index: Int, maxSide: Int): Pair<FloatImage, Double> = frames[index].luminance().downscaled(maxSide)
}

/**
 * Уменьшенная яркость кадра по полосам строк — тот же результат, что `luminance().downscaled(maxSide)`,
 * но в памяти только полоса и результат.
 */
internal fun streamingLuminancePreview(store: FrameStore, index: Int, maxSide: Int): Pair<FloatImage, Double> {
    val w = store.width
    val h = store.height
    val m = if (max(w, h) <= maxSide) 1.0 else maxSide.toDouble() / max(w, h)
    val nw = if (m == 1.0) w else max(1, floor(w * m + 1e-9).toInt())
    val nh = if (m == 1.0) h else max(1, floor(h * m + 1e-9).toInt())
    val out = FloatArray(nw * nh)
    val wsum = DoubleArray(nh)
    val xw = AreaWeights(w, nw, m)
    val rowsPerChunk = max(1, min(h, (8 shl 20) / max(1, w * store.channels * 4)))
    val tmp = FloatArray(nw)
    var y0 = 0
    while (y0 < h) {
        val rows = min(rowsPerChunk, h - y0)
        val lum = store.readRegion(index, 0, y0, w, rows).luminance()
        for (r in 0 until rows) {
            val y = y0 + r
            val base = r * w
            for (i in 0 until nw) {
                var s = 0.0
                for (k in xw.start[i] until xw.start[i + 1]) s += lum.data[base + xw.index[k]] * xw.weight[k]
                tmp[i] = s.toFloat()
            }
            // вклад строки y в выходные строки j: пересечение [y, y+1) и [j/m, (j+1)/m)
            val j0 = floor(y * m).toInt()
            var j = j0
            while (j < nh && j / m < y + 1) {
                val wgt = min(y + 1.0, (j + 1) / m) - max(y.toDouble(), j / m)
                if (wgt > 1e-12) {
                    val ob = j * nw
                    for (i in 0 until nw) out[ob + i] += (tmp[i] * wgt).toFloat()
                    wsum[j] += wgt
                }
                j++
            }
        }
        y0 += rows
    }
    for (j in 0 until nh) if (wsum[j] > 0) {
        val k = (1.0 / wsum[j]).toFloat()
        for (i in 0 until nw) out[j * nw + i] *= k
    }
    return FloatImage(nw, nh, 1, out) to m
}

/** Временный растр float32 на диске (мастер-дарк): запись полосами, чтение областей. Удаляется при закрытии. */
internal class FloatRaster(val width: Int, val height: Int, val channels: Int, dir: File? = null) : Closeable {
    private val file: File = File.createTempFile("starguide-", ".f32", dir)
    private val raf = RandomAccessFile(file, "rw").also { it.setLength(width.toLong() * height * channels * 4) }

    @Synchronized
    fun writeRows(y0: Int, img: FloatImage) {
        require(img.width == width && img.channels == channels && y0 + img.height <= height)
        val buf = ByteBuffer.allocate(width * img.height * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (c in 0 until channels) {
            buf.clear()
            val base = c * img.plane
            for (i in 0 until img.plane) buf.putFloat(img.data[base + i])
            buf.flip()
            raf.channel.write(buf, ((c.toLong() * height + y0) * width) * 4)
        }
    }

    @Synchronized
    fun read(x0: Int, y0: Int, w: Int, h: Int): FloatImage {
        val out = FloatImage(w, h, channels)
        // целые строки — одним чтением на канал, иначе построчно
        val rowsPerRead = if (w == width) h else 1
        val buf = ByteBuffer.allocate(w * rowsPerRead * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (c in 0 until channels) {
            var y = 0
            while (y < h) {
                buf.clear()
                var p = ((c.toLong() * height + y0 + y) * width + x0) * 4
                while (buf.hasRemaining()) {
                    val n = raf.channel.read(buf, p)
                    if (n < 0) break
                    p += n
                }
                buf.flip()
                val dst = c * w * h + y * w
                for (i in 0 until w * rowsPerRead) out.data[dst + i] = buf.getFloat(i * 4)
                y += rowsPerRead
            }
        }
        return out
    }

    override fun close() {
        try {
            raf.close()
        } finally {
            file.delete()
        }
    }
}

/** Кадры с вычтенным мастер-дарком. */
internal class DarkSubtractedStore(private val base: FrameStore, private val dark: FloatRaster) : FrameStore {
    override val count get() = base.count
    override val width get() = base.width
    override val height get() = base.height
    override val channels get() = base.channels

    override fun readRegion(index: Int, x0: Int, y0: Int, w: Int, h: Int): FloatImage {
        val img = base.readRegion(index, x0, y0, w, h)
        val d = dark.read(x0, y0, w, h)
        for (i in img.data.indices) img.data[i] -= d.data[i]
        return img
    }

    override fun luminancePreview(index: Int, maxSide: Int) = streamingLuminancePreview(this, index, maxSide)
}
