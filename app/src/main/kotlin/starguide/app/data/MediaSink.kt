package starguide.app.data

import android.content.Context
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import starguide.app.camera.MediaSaver
import starguide.core.image.FloatImage
import starguide.core.image.Stretch
import starguide.core.image.Tiff16

/** Сохранение результатов обработки в галерею (Pictures/StarGuide/<папка>). Возвращает content:// URI. */
interface MediaSink {
    /** Линейное изображение → 16-битный TIFF без изменений. */
    suspend fun saveTiff(folder: String, name: String, linear: FloatImage): String

    /** Линейное изображение → JPEG с автоматическим растяжением. */
    suspend fun saveStretchedJpeg(folder: String, name: String, linear: FloatImage): String
}

class GalleryMediaSink(private val context: Context) : MediaSink {
    override suspend fun saveTiff(folder: String, name: String, linear: FloatImage): String = withContext(Dispatchers.IO) {
        MediaSaver.save(context, folder, "$name.tif", "image/tiff") { Tiff16.write(linear, it) }.toString()
    }

    override suspend fun saveStretchedJpeg(folder: String, name: String, linear: FloatImage): String = withContext(Dispatchers.IO) {
        val stretched = Stretch.auto(linear)
        val bmp = Bitmap.createBitmap(stretched.toArgb(), stretched.width, stretched.height, Bitmap.Config.ARGB_8888)
        try {
            MediaSaver.save(context, folder, "$name.jpg", "image/jpeg") { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }.toString()
        } finally {
            bmp.recycle()
        }
    }
}
