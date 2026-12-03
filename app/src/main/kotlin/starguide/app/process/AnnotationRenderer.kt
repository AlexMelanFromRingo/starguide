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
            line.strokeWidth = if (grid) 1.0f * u else 1.9f * u
            canvas.drawLine(l.x1, l.y1, l.x2, l.y2, line)
        }

        // эллипсы объектов
        line.strokeWidth = 1.6f * u
        line.color = if (red) RED_INK else ACCENT
        val rect = RectF()
        for (e in annotation.ellipses) {
            canvas.withRotation(e.angleDeg, e.x, e.y) {
                rect.set(e.x - e.rx, e.y - e.ry, e.x + e.rx, e.y + e.ry)
                drawOval(rect, line)
            }
        }
        val planetDot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (red) RED_INK else PLANET; style = Paint.Style.STROKE; strokeWidth = 1.9f * u }
        for (l in annotation.labels) if (l.kind == AnnoLabel.Kind.PLANET) canvas.drawCircle(l.x, l.y, 8 * u, planetDot)

        // подписи по важности: созвездия, планеты, звёзды, обозначения объектов (ярче — раньше), их названия;
        // подпись, которой негде встать без наложения, пропускается
        val placer = LabelPlacer(canvas, w, h, u)
        val ink = if (red) RED_INK else INK
        val dim = if (red) RED_DIM else DIM
        val acc = if (red) RED_INK else ACCENT
        val pl = if (red) RED_INK else PLANET
        for (l in annotation.labels.filter { it.kind == AnnoLabel.Kind.CONSTELLATION }) {
            placer.place(l.text, 20f * u, dim, BOLD, force = true, listOf(Anchor(l.x, l.y + 20f * u / 3, Align.CENTER)))
        }
        for (l in annotation.labels.filter { it.kind == AnnoLabel.Kind.PLANET }) {
            placer.place(l.text, 17f * u, pl, BOLD, force = true, around(l.x, l.y, 11 * u))
        }
        for (l in annotation.labels.filter { it.kind == AnnoLabel.Kind.STAR }) {
            placer.place(l.text, 15f * u, ink, Typeface.DEFAULT, force = false, around(l.x, l.y, 7 * u))
        }
        for (e in annotation.ellipses) {
            // служебные обозначения без номера («BARNARD_LOOP», «HYADES») не пишем — объект подписан названием
            if (e.label.none { it.isDigit() }) continue
            val r = max(e.rx, e.ry) * 0.72f + 3 * u
            placer.place(e.label, 15f * u, acc, BOLD, force = false, around(e.x, e.y, r))
        }
        for (l in annotation.labels.filter { it.kind == AnnoLabel.Kind.DSO }) {
            placer.place(l.text, 13f * u, acc, Typeface.DEFAULT, force = false, around(l.x, l.y, 9 * u))
        }
        return out
    }

    private val BOLD: Typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)

    private enum class Align { LEFT, RIGHT, CENTER }

    /** Точка привязки текста: базовая линия на [y], [align] — откуда отсчитывается ширина. */
    private class Anchor(val x: Float, val y: Float, val align: Align)

    /** Места для подписи вокруг точки на расстоянии [r]: справа-сверху, справа-снизу, слева-сверху, слева-снизу, под, над. */
    private fun around(x: Float, y: Float, r: Float): List<Anchor> = listOf(
        Anchor(x + r, y - r * 0.4f, Align.LEFT),
        Anchor(x + r, y + r * 1.2f, Align.LEFT),
        Anchor(x - r, y - r * 0.4f, Align.RIGHT),
        Anchor(x - r, y + r * 1.2f, Align.RIGHT),
        Anchor(x, y + r * 2.2f, Align.CENTER),
        Anchor(x, y - r * 1.4f, Align.CENTER),
    )

    /** Расставляет подписи с ореолом без наложений (по прямоугольникам) и не за краями снимка. */
    private class LabelPlacer(private val canvas: Canvas, private val w: Int, private val h: Int, private val u: Float) {
        private val placed = ArrayList<RectF>()
        private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
        private val halo = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            color = HALO
        }

        fun place(s: String, size: Float, color: Int, face: Typeface, force: Boolean, anchors: List<Anchor>) {
            text.typeface = face
            text.textSize = size
            text.color = color
            val tw = text.measureText(s)
            var chosen: RectF? = null
            for (a in anchors) {
                val r = box(a, tw, size)
                if (placed.none { RectF.intersects(it, r) }) {
                    chosen = r
                    break
                }
            }
            if (chosen == null) {
                if (!force) return
                chosen = box(anchors.first(), tw, size)
            }
            placed.add(chosen)
            halo.typeface = face
            halo.textSize = size
            halo.strokeWidth = size * 0.24f
            val baseline = chosen.bottom - size * 0.25f - PAD * u
            canvas.drawText(s, chosen.left + PAD * u, baseline, halo)
            canvas.drawText(s, chosen.left + PAD * u, baseline, text)
        }

        /** Прямоугольник текста (с небольшим полем) у привязки, сдвинутый внутрь снимка. */
        private fun box(a: Anchor, tw: Float, size: Float): RectF {
            val left0 = when (a.align) {
                Align.LEFT -> a.x
                Align.RIGHT -> a.x - tw
                Align.CENTER -> a.x - tw / 2
            }
            val bw = tw + 2 * PAD * u
            val bh = size * 1.1f + 2 * PAD * u
            val left = min(max(0f, left0 - PAD * u), w - bw).coerceAtLeast(0f)
            val top = min(max(0f, a.y - size * 0.85f - PAD * u), h - bh).coerceAtLeast(0f)
            return RectF(left, top, left + bw, top + bh)
        }

        private companion object {
            const val PAD = 2f
        }
    }
}
