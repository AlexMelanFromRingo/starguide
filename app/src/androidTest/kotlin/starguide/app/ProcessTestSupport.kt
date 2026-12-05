package starguide.app

import android.app.Activity
import android.app.Instrumentation
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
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
 * Синтетическое небо для инструментальных тестов (минимальная копия `core/src/test/.../SyntheticSky.kt`):
 * звёзды каталога в TAN-проекции, гауссовы пятна, фон, гауссов шум.
 */
object SynthSky {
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
        val f = max(w, h) / 2.0 / tan(Math.toRadians(fovLongDeg / 2))
        val wcs = Wcs(w, h, (w - 1) / 2.0, (h - 1) / 2.0, centerRa, centerDec, Wcs.cdFrom(Math.toDegrees(1.0 / f), rotationDeg), DoubleArray(0), DoubleArray(0))
        val img = FloatImage(w, h, 1)
        img.data.fill(background.toFloat())
        for (s in catalog.stars) {
            if (s.mag > limitMag) continue
            val p = wcs.skyToPixel(s.raDeg, s.decDeg) ?: continue
            if (p.first < -10 || p.second < -10 || p.first > w + 10 || p.second > h + 10) continue
            addGaussian(img, p.first, p.second, 5 * noise * 10.0.pow(-0.4 * (s.mag - snrMag)), psfSigma, noise)
        }
        val g = java.util.Random(SplittableRandom(seed).nextLong())
        for (i in img.data.indices) img.data[i] = (img.data[i] + noise * g.nextGaussian()).toFloat().coerceIn(0f, 1f)
        return img
    }

    /** Серия: одно поле, у каждого кадра свой сдвиг (до [maxShiftPx] пикс.) и поворот (до [maxRotationDeg]). */
    fun frames(catalog: Catalog, ra: Double, dec: Double, fov: Double, w: Int, h: Int, count: Int, maxShiftPx: Double, maxRotationDeg: Double, noise: Double, snrMag: Double, seed: Long): List<FloatImage> {
        val rnd = SplittableRandom(seed)
        val f = max(w, h) / 2.0 / tan(Math.toRadians(fov / 2))
        val base = Wcs(w, h, (w - 1) / 2.0, (h - 1) / 2.0, ra, dec, Wcs.cdFrom(Math.toDegrees(1.0 / f), 0.0), DoubleArray(0), DoubleArray(0))
        return List(count) {
            val dx = (rnd.nextDouble() * 2 - 1) * maxShiftPx
            val dy = (rnd.nextDouble() * 2 - 1) * maxShiftPx
            val rot = (rnd.nextDouble() * 2 - 1) * maxRotationDeg
            val (cra, cdec) = base.pixelToSky(base.crpixX + dx, base.crpixY + dy)
            render(catalog, cra, cdec, rot, fov, w, h, noise = noise, seed = rnd.nextLong(), snrMag = snrMag, background = 0.1)
        }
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

/** Снимки для тестов в MediaStore (Pictures/StarGuideTests) и их удаление. */
object TestMedia {
    fun insertPng(context: Context, name: String, img: FloatImage): Uri {
        val px = img.toArgb()
        val bmp = Bitmap.createBitmap(px, img.width, img.height, Bitmap.Config.ARGB_8888)
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/StarGuideTests")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values)
            ?: error("MediaStore insert failed")
        resolver.openOutputStream(uri)!!.use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
        bmp.recycle()
        return uri
    }

    fun delete(context: Context, uris: Collection<String?>) {
        for (u in uris) if (u != null) runCatching { context.contentResolver.delete(Uri.parse(u), null, null) }
    }

    /** Ссылка открывается и читается как изображение. */
    fun readable(context: Context, uri: String): Boolean = runCatching {
        context.contentResolver.openInputStream(Uri.parse(uri))!!.use { it.read() >= 0 }
    }.getOrDefault(false)
}

/**
 * Подмена системного Photo Picker: перехватывает запуск выбора фото (ACTION_PICK_IMAGES или запасные
 * GET_CONTENT/OPEN_DOCUMENT) и сразу возвращает [uris]. Подключать `instrumentation.addMonitor(stub)`.
 */
class PickerStub(var uris: List<Uri>) : Instrumentation.ActivityMonitor() {
    @Volatile
    var launches = 0

    override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
        val action = intent.action ?: return null
        if (action != MediaStore.ACTION_PICK_IMAGES && !action.endsWith("PICK_IMAGES") &&
            action != Intent.ACTION_GET_CONTENT && action != Intent.ACTION_OPEN_DOCUMENT
        ) {
            return null
        }
        launches++
        val data = Intent()
        if (uris.isNotEmpty()) {
            data.data = uris.first()
            val clip = ClipData.newRawUri(null, uris.first())
            for (u in uris.drop(1)) clip.addItem(ClipData.Item(u))
            data.clipData = clip
        }
        data.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Instrumentation.ActivityResult(Activity.RESULT_OK, data)
    }
}

/**
 * Ждёт ровно один узел с тегом [tag]. В отличие от `waitUntilExactlyOneExists`, переживает гонку тестового
 * фреймворка Compose «performMeasureAndLayout called during measure layout», которая случается на медленных
 * эмуляторах, когда после возврата из другой Activity (заглушка Photo Picker) идёт вёрстка.
 */
fun androidx.compose.ui.test.junit4.ComposeTestRule.awaitTag(tag: String, timeoutMs: Long = 30_000) {
    val end = System.currentTimeMillis() + timeoutMs
    var last: Throwable? = null
    while (System.currentTimeMillis() < end) {
        try {
            if (onAllNodes(androidx.compose.ui.test.hasTestTag(tag)).fetchSemanticsNodes().size == 1) return
        } catch (e: Exception) {
            last = e
        }
        Thread.sleep(200)
    }
    throw AssertionError("узел «$tag» не появился за $timeoutMs мс", last)
}
