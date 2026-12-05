package starguide.app.sky

import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import starguide.app.ui.theme.NightColors
import starguide.core.guide.CameraAxes
import starguide.core.guide.GuidanceState
import starguide.core.guide.ScreenCamera
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.sky.Body
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** Подписи сторон света в порядке С, СВ, В, … (8 штук) — передаются из ресурсов. */
class OverlayTexts(val directions: List<String>, val lensLabel: String?)

/** Отрисовщик неба поверх камеры. Создаётся один раз на экран, кэширует кисти. */
class SkyPainter(private val density: Float) {
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 13f * density; typeface = Typeface.DEFAULT }
    private val boldPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 15f * density; typeface = Typeface.DEFAULT_BOLD }

    // проекция без аллокаций: результат в px/py
    private var px = 0f
    private var py = 0f

    private fun project(a: CameraAxes, cam: ScreenCamera, x: Double, y: Double, z: Double): Boolean {
        val f = a.forward; val r = a.right; val u = a.up
        val d = x * f.x + y * f.y + z * f.z
        if (d < 0.05) return false
        px = (cam.widthPx / 2 + cam.focalPx * (x * r.x + y * r.y + z * r.z) / d).toFloat()
        py = (cam.heightPx / 2 - cam.focalPx * (x * u.x + y * u.y + z * u.z) / d).toFloat()
        return true
    }

    private fun project(a: CameraAxes, cam: ScreenCamera, v: Vec3) = project(a, cam, v.x, v.y, v.z)

    private fun inView(cam: ScreenCamera, m: Float = 30f) = px > -m && px < cam.widthPx + m && py > -m && py < cam.heightPx + m

    private fun starColor(bv: Float, c: NightColors): Color = if (c.red) c.ink else when {
        bv < 0.0f -> Color(0xFFBFD4FF)
        bv < 0.4f -> Color(0xFFEAF0FF)
        bv < 0.8f -> Color(0xFFFFF6E5)
        bv < 1.3f -> Color(0xFFFFE0B0)
        else -> Color(0xFFFFC38A)
    }

    private class PendingLabel(val text: String, val x: Float, val y: Float, val color: Color, val bold: Boolean, val dx: Float, val priority: Int)

    private val pending = ArrayList<PendingLabel>(256)
    private val placed = ArrayList<android.graphics.RectF>(256)

    /** Подпись откладывается и рисуется в конце кадра: сначала важные, наложения отбрасываются. */
    private fun label(text: String, x: Float, y: Float, color: Color, bold: Boolean = false, dx: Float = 8f, priority: Int = 0) {
        pending += PendingLabel(text, x, y, color, bold, dx, priority)
    }

    /** Области экрана под текстом подсказки и кнопками: подписи туда не попадают. */
    private var reserved: List<androidx.compose.ui.geometry.Rect> = emptyList()

    private fun DrawScope.flushLabels() {
        placed.clear()
        for (r in reserved) if (!r.isEmpty) placed += android.graphics.RectF(r.left, r.top, r.right, r.bottom)
        pending.sortByDescending { it.priority }
        val canvas = drawContext.canvas.nativeCanvas
        for (l in pending) {
            val p = if (l.bold) boldPaint else textPaint
            val w = p.measureText(l.text)
            val tx = if (l.x + l.dx * density + w > size.width - 4) l.x - l.dx * density - w else l.x + l.dx * density
            val top = l.y - p.textSize * 0.7f
            val r = android.graphics.RectF(tx - 2, top - 2, tx + w + 2, top + p.textSize + 2)
            if (placed.any { android.graphics.RectF.intersects(it, r) }) continue
            placed += r
            p.color = l.color.toArgb()
            p.setShadowLayer(3f * density, 0f, 0f, android.graphics.Color.BLACK)
            canvas.drawText(l.text, tx, l.y + p.textSize / 3, p)
        }
        pending.clear()
    }

    fun DrawScope.draw(
        snap: SkySnapshot?,
        axes: CameraAxes,
        cam: ScreenCamera,
        c: NightColors,
        texts: OverlayTexts,
        target: SkyTarget?,
        targetEnu: Vec3?,
        state: GuidanceState?,
        arrowAngle: Double?,
        frame: FrameLens?,
        showConstellations: Boolean = true,
        reserved: List<androidx.compose.ui.geometry.Rect> = emptyList(),
    ) {
        this@SkyPainter.reserved = reserved
        val d = density
        // сетка высот и горизонт
        for ((alt, isHorizon) in listOf(0.0 to true, 30.0 to false, 60.0 to false)) {
            val path = Path()
            var pen = false
            var az = 0.0
            while (az <= 360.0) {
                val v = Spherical.enu(alt, az)
                if (project(axes, cam, v) && abs(px) < cam.widthPx * 4 && abs(py) < cam.heightPx * 4) {
                    if (pen) path.lineTo(px, py) else path.moveTo(px, py)
                    pen = true
                } else {
                    pen = false
                }
                az += 2.0
            }
            drawPath(path, if (isHorizon) c.horizon else c.skyLine.copy(alpha = 0.35f), style = Stroke(width = (if (isHorizon) 2f else 1f) * d))
        }
        texts.directions.forEachIndexed { i, name ->
            if (project(axes, cam, Spherical.enu(1.5, i * 45.0)) && inView(cam)) label(name, px, py - 8 * d, c.horizon, bold = i % 2 == 0, dx = 0f, priority = 90)
        }
        if (snap == null) {
            flushLabels()
            return
        }
        // линии созвездий
        if (showConstellations) {
            val lineColor = c.skyLine.copy(alpha = if (c.red) 0.55f else 0.45f)
            val l = snap.lineXyz
            var i = 0
            while (i + 5 < l.size) {
                if (project(axes, cam, l[i].toDouble(), l[i + 1].toDouble(), l[i + 2].toDouble())) {
                    val x1 = px; val y1 = py
                    if (project(axes, cam, l[i + 3].toDouble(), l[i + 4].toDouble(), l[i + 5].toDouble())) {
                        if (!(max(x1, px) < 0 || min(x1, px) > cam.widthPx || max(y1, py) < 0 || min(y1, py) > cam.heightPx)) {
                            drawLine(lineColor, Offset(x1, y1), Offset(px, py), strokeWidth = 1f * d)
                        }
                    }
                }
                i += 6
            }
            for (lp in snap.conLabels) {
                if (project(axes, cam, lp.enu) && inView(cam, 0f)) label(lp.text.uppercase(), px, py, c.skyLine.copy(alpha = 0.8f), dx = 0f, priority = 20)
            }
        }
        // звёзды
        val xyz = snap.starXyz
        for (k in 0 until snap.starCount) {
            if (!project(axes, cam, xyz[k * 3].toDouble(), xyz[k * 3 + 1].toDouble(), xyz[k * 3 + 2].toDouble()) || !inView(cam)) continue
            val m = snap.starMag[k]
            val r = max(1.1f, 3.8f - 0.62f * m) * d * 0.8f
            drawCircle(starColor(snap.starBv[k], c).copy(alpha = min(1f, 0.35f + 0.22f * (5.5f - m))), r, Offset(px, py))
        }
        for ((k, name) in snap.starLabels) {
            if (project(axes, cam, xyz[k * 3].toDouble(), xyz[k * 3 + 1].toDouble(), xyz[k * 3 + 2].toDouble()) && inView(cam, 0f)) {
                label(name, px, py, c.ink.copy(alpha = 0.85f), priority = 60 - (snap.starMag[k] * 5).toInt())
            }
        }
        // объекты дальнего космоса
        val dsoColor = if (c.red) c.dim else Color(0xFFA0BEFF)
        for (o in snap.dsos) {
            if (o.altDeg < -2 || !project(axes, cam, o.enu) || !inView(cam)) continue
            val sel = target is SkyTarget.Dso && target.dso.id == o.dso.id
            val majPx = ((o.dso.sizeMajArcmin ?: 10.0) / 60.0).let { cam.focalPx * tan(Math.toRadians(it / 2)) }.toFloat()
            val minPx = ((o.dso.sizeMinArcmin ?: o.dso.sizeMajArcmin ?: 10.0) / 60.0).let { cam.focalPx * tan(Math.toRadians(it / 2)) }.toFloat()
            val rx = max(majPx, 7f * d)
            val ry = max(minPx, 7f * d)
            drawOval(if (sel) c.accent else dsoColor.copy(alpha = 0.7f), Offset(px - rx, py - ry), Size(rx * 2, ry * 2), style = Stroke(width = (if (sel) 2.5f else 1.2f) * d))
            if (sel || (o.altDeg > 5 && (o.dso.messier != null || o.dso.difficulty <= 1))) {
                label(if (sel) o.dso.name else o.dso.designation.ifEmpty { o.dso.name }, px + rx * 0.7f, py - ry * 0.7f, if (sel) c.accent else dsoColor, bold = sel, priority = if (sel) 100 else 30)
            }
        }
        // Луна и планеты
        for (b in snap.bodies) {
            if (!project(axes, cam, b.enu) || !inView(cam)) continue
            val isMoon = b.body == Body.MOON
            val sel = target is SkyTarget.BodyT && target.body == b.body
            val r = if (isMoon) max(cam.focalPx * tan(Math.toRadians(0.26)).toFloat(), 9f * d) else 4.5f * d
            drawCircle(if (c.red) c.ink else if (isMoon) Color(0xFFF5F0D8) else Color(0xFFFFD27F), r, Offset(px, py))
            label(b.body.displayName, px, py, if (sel) c.accent else c.ink, bold = sel, dx = 10f + r / d, priority = if (sel) 100 else 80)
        }
        // рамка кадра выбранного объектива (портрет: длинная сторона — вертикаль)
        if (frame != null) {
            // кадр снимка — в ориентации экрана: в альбомном виде длинная сторона по горизонтали
            val landscape = cam.widthPx > cam.heightPx
            val hw = (cam.focalPx * tan(Math.toRadians((if (landscape) frame.longFovDeg else frame.shortFovDeg) / 2))).toFloat()
            val hh = (cam.focalPx * tan(Math.toRadians((if (landscape) frame.shortFovDeg else frame.longFovDeg) / 2))).toFloat()
            val cx = cam.widthPx / 2; val cy = cam.heightPx / 2
            if (hw < cam.widthPx / 2 * 0.98f || hh < cam.heightPx / 2 * 0.98f) {
                drawRect(c.accent.copy(alpha = 0.8f), Offset(cx - hw, cy - hh), Size(hw * 2, hh * 2), style = Stroke(width = 1.5f * d))
                texts.lensLabel?.let { label(it, cx - hw, cy - hh - 10 * d, c.accent, dx = 0f, priority = 95) }
            }
        }
        flushLabels()
        // цель
        val cx = cam.widthPx / 2; val cy = cam.heightPx / 2
        if (targetEnu != null && project(axes, cam, targetEnu) && inView(cam, 0f)) {
            drawCircle(c.accent, 20f * d, Offset(px, py), style = Stroke(width = 2.5f * d))
        }
        // прицел
        val on = state == GuidanceState.ON_TARGET
        val ring = if (on) c.good else c.accent
        drawCircle(ring, 22f * d, Offset(cx, cy), style = Stroke(width = (if (on) 4f else 2f) * d))
        for ((dx, dy) in listOf(1f to 0f, -1f to 0f, 0f to 1f, 0f to -1f)) {
            drawLine(ring, Offset(cx + dx * 26 * d, cy + dy * 26 * d), Offset(cx + dx * 36 * d, cy + dy * 36 * d), strokeWidth = 2f * d)
        }
        // стрелка к цели
        if (arrowAngle != null && state != null && state != GuidanceState.ON_TARGET && state != GuidanceState.BELOW_HORIZON) {
            val len = min(cam.widthPx, cam.heightPx) * 0.28f
            val ex = cx + cos(arrowAngle).toFloat() * len
            val ey = cy + sin(arrowAngle).toFloat() * len
            val sx = cx + cos(arrowAngle).toFloat() * 34 * d
            val sy = cy + sin(arrowAngle).toFloat() * 34 * d
            drawLine(c.accent, Offset(sx, sy), Offset(ex, ey), strokeWidth = 7f * d, cap = StrokeCap.Round)
            rotate(Math.toDegrees(arrowAngle).toFloat(), Offset(ex, ey)) {
                val head = Path().apply {
                    moveTo(ex + 18 * d, ey)
                    lineTo(ex - 6 * d, ey - 14 * d)
                    lineTo(ex - 6 * d, ey + 14 * d)
                    close()
                }
                drawPath(head, c.accent)
            }
        }
    }
}
