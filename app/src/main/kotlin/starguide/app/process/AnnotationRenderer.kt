package starguide.app.process

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withRotation
import starguide.core.solve.AnnoLabel
import starguide.core.solve.AnnoLine
import starguide.core.solve.Annotation
import kotlin.math.max
import kotlin.math.min

/** Слои подписей на распознанном снимке. */
data class AnnotationLayers(
    val constellations: Boolean = true,
    val stars: Boolean = true,
    val objects: Boolean = true,
    val grid: Boolean = false,
) {
    /** Оставить в [a] только включённые слои. */
    fun filter(a: Annotation): Annotation = Annotation(
        lines = a.lines.filter { if (it.kind == AnnoLine.Kind.GRID) grid else constellations },
        labels = a.labels.filter {
            when (it.kind) {
                AnnoLabel.Kind.CONSTELLATION -> constellations
                AnnoLabel.Kind.STAR -> stars
                AnnoLabel.Kind.DSO, AnnoLabel.Kind.PLANET -> objects
            }
        },
        ellipses = if (objects) a.ellipses else emptyList(),
        objectIds = a.objectIds,
    )
}

/**
 * Рисует векторную аннотацию поверх снимка: сетку RA/Dec, линии созвездий, эллипсы объектов, подписи с тёмным
 * ореолом (читаются и на ярком фоне). Толщина линий и кегль — пропорционально размеру снимка.
 * В красном режиме снимок переводится в оттенки красного, подписи — красные.
 */
object AnnotationRenderer {
    private const val SKY_LINE = 0xB396AAD2.toInt()
    private const val GRID = 0x6696AAD2
    private const val INK = 0xFFE9EEF7.toInt()
    private const val DIM = 0xFFB8C2D6.toInt()
    private const val ACCENT = 0xFFFFB547.toInt()
    private const val PLANET = 0xFFF4D03F.toInt()
    private const val RED_INK = 0xFFFF4A3A.toInt()
    private const val RED_DIM = 0xFFA8281E.toInt()
    private const val HALO = 0xD0000000.toInt()

    /** Красный режим: яркость → красный канал. */
    private val RED_MATRIX = ColorMatrix(
        floatArrayOf(
            0.30f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    )

    fun render(bitmap: Bitmap, annotation: Annotation, red: Boolean): Bitmap {
        val w = bitmap.width
        val h = bitmap.height
        val out = createBitmap(w, h)
        val canvas = Canvas(out)
        val photo = Paint(Paint.FILTER_BITMAP_FLAG)
        if (red) photo.colorFilter = ColorMatrixColorFilter(RED_MATRIX)
        canvas.drawBitmap(bitmap, 0f, 0f, photo)

        // единица масштаба: 1 на каждые 1000 пикс. длинной стороны (не тоньше, чем на маленьком превью)
        val u = max(0.6f, max(w, h) / 1000f)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

        for (l in annotation.lines) {
            val grid = l.kind == AnnoLine.Kind.GRID
            line.color = when {
                red -> if (grid) (RED_DIM and 0x00FFFFFF) or 0x66000000 else RED_DIM
                grid -> GRID
                else -> SKY_LINE
            }
            line.strokeWidth = if (grid) 0.9f * u else 1.6f * u
            canvas.drawLine(l.x1, l.y1, l.x2, l.y2, line)
        }

        val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        val halo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            color = HALO
        }

        // эллипсы объектов и их обозначения
        line.strokeWidth = 1.4f * u
        line.color = if (red) RED_INK else ACCENT
        val rect = RectF()
        for (e in annotation.ellipses) {
            canvas.withRotation(e.angleDeg, e.x, e.y) {
                rect.set(e.x - e.rx, e.y - e.ry, e.x + e.rx, e.y + e.ry)
                drawOval(rect, line)
            }
            val r = max(e.rx, e.ry)
            drawLabel(canvas, e.label, e.x + r * 0.72f + 3 * u, e.y - r * 0.72f - 3 * u, 13f * u, if (red) RED_INK else ACCENT, Typeface.DEFAULT_BOLD, text, halo, w, h)
        }

        for (l in annotation.labels) {
            when (l.kind) {
                AnnoLabel.Kind.CONSTELLATION -> {
                    val size = 17f * u
                    text.typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
                    text.textSize = size
                    val tw = text.measureText(l.text)
                    drawLabel(canvas, l.text, l.x - tw / 2, l.y + size / 3, size, if (red) RED_DIM else DIM, Typeface.DEFAULT_BOLD, text, halo, w, h)
                }
                AnnoLabel.Kind.STAR ->
                    drawLabel(canvas, l.text, l.x + 7 * u, l.y - 5 * u, 12.5f * u, if (red) RED_INK else INK, Typeface.DEFAULT, text, halo, w, h)
                AnnoLabel.Kind.DSO ->
                    drawLabel(canvas, l.text, l.x + 6 * u, l.y + 16 * u, 11.5f * u, if (red) RED_INK else ACCENT, Typeface.DEFAULT, text, halo, w, h)
                AnnoLabel.Kind.PLANET -> {
                    val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (red) RED_INK else PLANET; style = Paint.Style.STROKE; strokeWidth = 1.6f * u }
                    canvas.drawCircle(l.x, l.y, 7 * u, dot)
                    drawLabel(canvas, l.text, l.x + 10 * u, l.y + 5 * u, 14f * u, if (red) RED_INK else PLANET, Typeface.DEFAULT_BOLD, text, halo, w, h)
                }
            }
        }
        return out
    }

    /** Подпись с ореолом; не выходит за края снимка. */
    private fun drawLabel(canvas: Canvas, s: String, x0: Float, y0: Float, size: Float, color: Int, face: Typeface, text: Paint, halo: Paint, w: Int, h: Int) {
        text.typeface = face
        text.textSize = size
        text.color = color
        halo.typeface = face
        halo.textSize = size
        halo.strokeWidth = size * 0.24f
        val tw = text.measureText(s)
        val x = min(max(2f, x0), w - tw - 2f).coerceAtLeast(2f)
        val y = min(max(size, y0), h - size * 0.3f)
        canvas.drawText(s, x, y, halo)
        canvas.drawText(s, x, y, text)
    }
}
