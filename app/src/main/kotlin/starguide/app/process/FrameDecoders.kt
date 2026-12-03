package starguide.app.process

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.provider.MediaStore
import android.util.Half
import androidx.annotation.StringRes
import androidx.core.graphics.createBitmap
import androidx.exifinterface.media.ExifInterface
import kotlinx.serialization.json.Json
import starguide.app.R
import starguide.app.camera.Raw16Header
import starguide.core.image.Bayer
import starguide.core.image.CfaPattern
import starguide.core.image.FloatImage
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Кадр не прочитан. Текст для пользователя — [message] (строка ресурса [kind] с именем файла). */
class FrameDecodeException(val kind: Kind, val fileName: String, cause: Throwable? = null) : IOException("$kind: $fileName", cause) {
    enum class Kind(@StringRes val text: Int) {
        /** Формат не поддерживается (или DNG, который этот телефон не декодирует). */
        FORMAT(R.string.proc_err_format),

        /** Файл недоступен: удалён, нет доступа. */
        OPEN(R.string.proc_err_open),

        /** RAW-копия не Байер или повреждена. */
        RAW(R.string.proc_err_raw),

        /** Не хватило памяти. */
        MEMORY(R.string.proc_err_memory),
    }

    fun userMessage(context: Context): String = context.getString(kind.text, fileName)
}

/** EXIF снимка, нужный для распознавания и журнала. Пустые поля — нет данных. */
data class PhotoExif(
    val focal35mm: Double? = null,
    val time: Instant? = null,
    val latDeg: Double? = null,
    val lonDeg: Double? = null,
    val exposureS: Double? = null,
    val iso: Int? = null,
)

/**
 * Чтение кадров для сложения и распознавания: снимки по content://-ссылкам через [ImageDecoder]
 * (JPEG, PNG, HEIC, WebP; DNG — если телефон его декодирует) и RAW-копии своей съёмки (`.raw16` + JSON-заголовок).
 * Всё — в программной памяти (без аппаратных Bitmap), по одному кадру.
 */
object FrameDecoders {
    const val DEFAULT_MAX_PIXELS = 24_000_000

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Размер, в который уменьшается снимок [w]×[h], чтобы пикселей было не больше [maxPixels];
     * пропорции сохраняются (с точностью до пикселя), увеличения нет.
     */
    fun targetSize(w: Int, h: Int, maxPixels: Long): Pair<Int, Int> {
        require(w > 0 && h > 0) { "size must be positive: ${w}×$h" }
        require(maxPixels > 0) { "maxPixels must be positive" }
        if (w.toLong() * h <= maxPixels) return w to h
        val k = sqrt(maxPixels.toDouble() / (w.toDouble() * h))
        var tw = max(1, floor(w * k).toInt())
        var th = max(1, floor(h * k).toInt())
        // защита от округления: строго не больше бюджета
        while (tw.toLong() * th > maxPixels) if (tw >= th) tw-- else th--
        return tw to th
    }

    /** Размер, при котором длинная сторона ≤ [maxSide] (без увеличения). */
    fun targetSizeLongSide(w: Int, h: Int, maxSide: Int): Pair<Int, Int> {
        require(w > 0 && h > 0 && maxSide > 0) { "bad size" }
        val long = max(w, h)
        if (long <= maxSide) return w to h
        val k = maxSide.toDouble() / long
        return max(1, floor(w * k + 1e-9).toInt()) to max(1, floor(h * k + 1e-9).toInt())
    }

    /** Снимок → RGB 0..1 (не больше [maxPixels] пикселей). Ошибки — [FrameDecodeException]. */
    fun decode(context: Context, uri: Uri, maxPixels: Int = DEFAULT_MAX_PIXELS): FloatImage {
        val bmp = decodeBitmap(context, uri) { w, h -> targetSize(w, h, maxPixels.toLong()) }
        try {
            return bitmapToFloat(bmp)
        } catch (e: OutOfMemoryError) {
            throw FrameDecodeException(FrameDecodeException.Kind.MEMORY, displayName(context, uri), e)
        } finally {
            bmp.recycle()
        }
    }

    /**
     * Снимок как программный Bitmap; [size] по исходному размеру выбирает размер результата.
     * Поворот по EXIF ImageDecoder применяет сам.
     */
    fun decodeBitmap(context: Context, uri: Uri, size: (Int, Int) -> Pair<Int, Int>): Bitmap {
        try {
            val source = ImageDecoder.createSource(context.contentResolver, uri)
            return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val (tw, th) = size(info.size.width, info.size.height)
                if (tw != info.size.width || th != info.size.height) decoder.setTargetSize(tw, th)
            }
        } catch (e: FileNotFoundException) {
            throw FrameDecodeException(FrameDecodeException.Kind.OPEN, displayName(context, uri), e)
        } catch (e: SecurityException) {
            throw FrameDecodeException(FrameDecodeException.Kind.OPEN, displayName(context, uri), e)
        } catch (e: OutOfMemoryError) {
            throw FrameDecodeException(FrameDecodeException.Kind.MEMORY, displayName(context, uri), e)
        } catch (e: IOException) {
            // DecodeException и прочее: формат не распознан или файл повреждён
            throw FrameDecodeException(FrameDecodeException.Kind.FORMAT, displayName(context, uri), e)
        } catch (e: IllegalArgumentException) {
            throw FrameDecodeException(FrameDecodeException.Kind.FORMAT, displayName(context, uri), e)
        }
    }

    /** Bitmap → RGB 0..1 полосами строк (без копии всех пикселей сразу); RGBA_F16 — без потери точности. */
    @SuppressLint("HalfFloat") // отсчёты RGBA_F16 читаются как short и переводятся Half.toFloat — так и задумано
    fun bitmapToFloat(bmp: Bitmap): FloatImage {
        val w = bmp.width
        val h = bmp.height
        val img = FloatImage(w, h, 3)
        val n = w * h
        val d = img.data
        val rows = max(1, min(h, (1 shl 20) / max(1, w)))
        if (bmp.config == Bitmap.Config.RGBA_F16) {
            var y0 = 0
            while (y0 < h) {
                val r = min(rows, h - y0)
                val strip = Bitmap.createBitmap(bmp, 0, y0, w, r)
                try {
                    val buf = ByteBuffer.allocate(strip.byteCount).order(ByteOrder.nativeOrder())
                    strip.copyPixelsToBuffer(buf)
                    buf.flip()
                    val sb = buf.asShortBuffer()
                    val stride = strip.rowBytes / 2
                    for (yy in 0 until r) for (x in 0 until w) {
                        val p = yy * stride + x * 4
                        val i = (y0 + yy) * w + x
                        d[i] = Half.toFloat(sb.get(p))
                        d[n + i] = Half.toFloat(sb.get(p + 1))
                        d[2 * n + i] = Half.toFloat(sb.get(p + 2))
                    }
                } finally {
                    if (strip !== bmp) strip.recycle()
                }
                y0 += r
            }
            return img
        }
        val px = IntArray(w * rows)
        val k = 1f / 255f
        var y0 = 0
        while (y0 < h) {
            val r = min(rows, h - y0)
            bmp.getPixels(px, 0, w, 0, y0, w, r)
            val base = y0 * w
            for (j in 0 until w * r) {
                val p = px[j]
                d[base + j] = ((p ushr 16) and 0xFF) * k
                d[n + base + j] = ((p ushr 8) and 0xFF) * k
                d[2 * n + base + j] = (p and 0xFF) * k
            }
            y0 += r
        }
        return img
    }

    /** RGB (или 1 канал) 0..1 → ARGB_8888 полосами строк, без промежуточного массива всех пикселей. */
    fun floatToBitmap(img: FloatImage): Bitmap {
        val w = img.width
        val h = img.height
        val bmp = createBitmap(w, h)
        val n = img.plane
        val d = img.data
        val rgb = img.channels >= 3
        val rows = max(1, min(h, (1 shl 20) / max(1, w)))
        val px = IntArray(w * rows)
        var y0 = 0
        while (y0 < h) {
            val r = min(rows, h - y0)
            val base = y0 * w
            for (j in 0 until w * r) {
                val i = base + j
                val rr = to8(d[i])
                val gg = if (rgb) to8(d[n + i]) else rr
                val bb = if (rgb) to8(d[2 * n + i]) else rr
                px[j] = (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
            bmp.setPixels(px, 0, w, 0, y0, w, r)
            y0 += r
        }
        return bmp
    }

    private fun to8(v: Float): Int = if (v.isNaN()) 0 else (v.coerceIn(0f, 1f) * 255f + 0.5f).toInt()

    /** Яркость Bitmap (Rec. 709 по 8-битным значениям) — для распознавания, без промежуточного RGB. */
    fun bitmapLuminance(bmp: Bitmap): FloatImage {
        val w = bmp.width
        val h = bmp.height
        val img = FloatImage(w, h, 1)
        val rows = max(1, min(h, (1 shl 20) / max(1, w)))
        val px = IntArray(w * rows)
        val k = 1f / 255f
        var y0 = 0
        while (y0 < h) {
            val r = min(rows, h - y0)
            bmp.getPixels(px, 0, w, 0, y0, w, r)
            val base = y0 * w
            for (j in 0 until w * r) {
                val p = px[j]
                img.data[base + j] = (0.2126f * ((p ushr 16) and 0xFF) + 0.7152f * ((p ushr 8) and 0xFF) + 0.0722f * (p and 0xFF)) * k
            }
            y0 += r
        }
        return img
    }

    /**
     * RAW-копия кадра своей съёмки: `<base>.raw16` (16 бит без знака, little-endian, строки без выравнивания)
     * и `<base>.json` ([Raw16Header]) → суперпиксель 2×2 (RGB, вдвое меньше по сторонам) с чёрным уровнем и балансом белого.
     */
    fun decodeRaw16(file: File): FloatImage {
        val headerFile = File(file.parentFile, file.nameWithoutExtension + ".json")
        val header = try {
            json.decodeFromString(Raw16Header.serializer(), headerFile.readText())
        } catch (e: FileNotFoundException) {
            throw FrameDecodeException(FrameDecodeException.Kind.OPEN, file.name, e)
        } catch (e: Exception) {
            throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name, e)
        }
        val cfa = cfaPattern(header.cfa) ?: throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name)
        val w = header.width
        val h = header.height
        if (w < 2 || h < 2 || w.toLong() * h > 200_000_000L) throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name)
        if (header.blackLevel.size !in setOf(1, 4) || header.wbGains.size !in setOf(3, 4)) {
            throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name)
        }
        val n = w * h
        val raw = ShortArray(n)
        try {
            RandomAccessFile(file, "r").use { raf ->
                if (raf.length() < n * 2L) throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name)
                val ch = raf.channel
                val buf = ByteBuffer.allocate(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
                var done = 0
                var pos = 0L
                while (done < n) {
                    buf.clear()
                    buf.limit(min(buf.capacity(), (n - done) * 2))
                    while (buf.hasRemaining()) {
                        val got = ch.read(buf, pos)
                        if (got < 0) throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name)
                        pos += got
                    }
                    buf.flip()
                    val cnt = buf.remaining() / 2
                    buf.asShortBuffer().get(raw, done, cnt)
                    done += cnt
                }
            }
        } catch (e: FrameDecodeException) {
            throw e
        } catch (e: FileNotFoundException) {
            throw FrameDecodeException(FrameDecodeException.Kind.OPEN, file.name, e)
        } catch (e: IOException) {
            throw FrameDecodeException(FrameDecodeException.Kind.RAW, file.name, e)
        }
        return Bayer.superpixel(
            raw, w, h, w, cfa, header.blackLevel.toFloatArray(), header.whiteLevel, header.wbGains.toFloatArray(),
        )
    }

    /** `SENSOR_INFO_COLOR_FILTER_ARRANGEMENT` → шаблон Байера; RGB (4) и монохром — не Байер. */
    fun cfaPattern(code: Int): CfaPattern? = when (code) {
        0 -> CfaPattern.RGGB
        1 -> CfaPattern.GRBG
        2 -> CfaPattern.GBRG
        3 -> CfaPattern.BGGR
        else -> null
    }

    /** EXIF снимка; любые ошибки чтения → пустые поля. Время без смещения считается в поясе [zone]. */
    fun readExif(context: Context, uri: Uri, zone: ZoneId = ZoneId.systemDefault()): PhotoExif {
        val exif = try {
            context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) }
        } catch (e: Exception) {
            null
        } ?: return PhotoExif(time = fileTime(context, uri))
        val f35 = exif.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0).takeIf { it in 5..5000 }?.toDouble()
        val time = exifInstant(
            exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_DATETIME),
            exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL) ?: exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
            zone,
        ) ?: fileTime(context, uri)
        val ll = runCatching { exif.latLong }.getOrNull()?.takeIf { it.size == 2 && it[0].isFinite() && it[1].isFinite() && !(it[0] == 0.0 && it[1] == 0.0) }
        val exp = exif.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 && it.isFinite() }
        val iso = exif.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }
        return PhotoExif(f35, time, ll?.get(0), ll?.get(1), exp, iso)
    }

    /**
     * Время съёмки из EXIF: «2026:12:03 22:15:07» и смещение «+02:00» (OffsetTimeOriginal).
     * Без смещения — местное время в поясе [zone]. Мусор → null.
     */
    fun exifInstant(dateTime: String?, offset: String?, zone: ZoneId): Instant? {
        val s = dateTime?.trim()?.takeIf { it.length >= 19 } ?: return null
        val local = try {
            LocalDateTime.parse(s.substring(0, 19), EXIF_TIME)
        } catch (e: Exception) {
            return null
        }
        val off = offset?.trim()?.takeIf { it.isNotEmpty() }?.let { runCatching { ZoneOffset.of(it) }.getOrNull() }
        return if (off != null) OffsetDateTime.of(local, off).toInstant() else local.atZone(zone).toInstant()
    }

    /** Поле зрения по длинной стороне (36 мм кадра) для эквивалентного фокусного: 2·atan(36 / (2·f35)). */
    fun fovForEquiv35(f35: Double): Double = Math.toDegrees(2 * atan(36.0 / (2 * f35)))

    /** Время снимка из MediaStore (DATE_TAKEN / DATE_MODIFIED), если провайдер его отдаёт. */
    private fun fileTime(context: Context, uri: Uri): Instant? = runCatching {
        context.contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return@use null
            val taken = c.getColumnIndex(MediaStore.MediaColumns.DATE_TAKEN)
            if (taken >= 0 && !c.isNull(taken) && c.getLong(taken) > 0) return@use Instant.ofEpochMilli(c.getLong(taken))
            val mod = c.getColumnIndex(MediaStore.MediaColumns.DATE_MODIFIED)
            if (mod >= 0 && !c.isNull(mod) && c.getLong(mod) > 0) return@use Instant.ofEpochSecond(c.getLong(mod))
            null
        }
    }.getOrNull()

    /** Имя файла для сообщений (DISPLAY_NAME или последняя часть ссылки). */
    fun displayName(context: Context, uri: Uri): String = runCatching {
        context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment ?: uri.toString()

    private val EXIF_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
}
