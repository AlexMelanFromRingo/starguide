package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.sky.Body
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/** Отрезок в пикселях снимка. */
data class AnnoLine(val x1: Float, val y1: Float, val x2: Float, val y2: Float, val kind: Kind) {
    enum class Kind { CONSTELLATION, GRID }
}

/** Подпись, привязанная к точке объекта (смещение текста выбирает отрисовщик). */
data class AnnoLabel(val x: Float, val y: Float, val text: String, val kind: Kind) {
    enum class Kind { STAR, DSO, CONSTELLATION, PLANET }
}

/**
 * Эллипс объекта дальнего космоса: центр, полуоси [rx] (большая, вдоль позиционного угла) и [ry],
 * поворот оси rx от оси +x кадра в сторону +y (как `Canvas.rotate`), [label] — короткое обозначение («M42»).
 */
data class AnnoEllipse(val x: Float, val y: Float, val rx: Float, val ry: Float, val angleDeg: Float, val label: String)

/** Векторная аннотация в пикселях снимка; [objectIds] — DSO («M42»), созвездия («CON:Ori»), тела («BODY:MARS»). */
data class Annotation(val lines: List<AnnoLine>, val labels: List<AnnoLabel>, val ellipses: List<AnnoEllipse>, val objectIds: List<String>)

/**
 * Подписи для решённого снимка: линии созвездий (обрезанные по кадру и по касательной плоскости проекции, с учётом
 * дисторсии — длинные отрезки разбиваются на короткие хорды), названия ярких звёзд, эллипсы DSO по каталожному размеру (позиционный угол
 * неизвестен — большая ось на север), планеты, при [grid] — сетка RA/Dec. Тексты — на текущем языке.
 *
 * [planets] — (RA, Dec) в градусах; WCS и каталог в J2000, но координаты «на дату» из `SkyModel.body` тоже годятся:
 * прецессия за десятилетия (≤ 0.4°) для подписи несущественна. [starLabelMag] — подписываются звёзды с собственным
 * именем ярче этого блеска. Метки привязаны к точке объекта, смещение текста выбирает отрисовщик.
 */
object Annotator {
    fun annotate(
        wcs: Wcs,
        catalog: Catalog,
        planets: Map<Body, Pair<Double, Double>> = emptyMap(),
        starLabelMag: Double = 2.5,
        grid: Boolean = false,
    ): Annotation {
        val clip = Clipper(wcs)
        val lines = ArrayList<AnnoLine>()
        val labels = ArrayList<AnnoLabel>()
        val ellipses = ArrayList<AnnoEllipse>()
        val dsoIds = ArrayList<String>()
        val conIds = ArrayList<String>()
        val bodyIds = ArrayList<String>()

        // созвездия
        for (con in catalog.constellations) {
            var touches = false
            for (poly in con.lines) {
                for (k in poly.indices) {
                    val s = catalog.star(poly[k]) ?: continue
                    val p = wcs.skyToPixel(s.raDeg, s.decDeg)
                    if (p != null && clip.inside(p.first, p.second)) touches = true
                    if (k == 0) continue
                    val a = catalog.star(poly[k - 1]) ?: continue
                    clip.segment(Spherical.eqj(a.raDeg, a.decDeg), Spherical.eqj(s.raDeg, s.decDeg), AnnoLine.Kind.CONSTELLATION, lines)
                }
            }
            val lp = wcs.skyToPixel(con.labelRaDeg, con.labelDecDeg)
            if (lp != null && clip.inside(lp.first, lp.second)) {
                touches = true
                labels.add(AnnoLabel(lp.first.toFloat(), lp.second.toFloat(), con.name, AnnoLabel.Kind.CONSTELLATION))
            }
            if (touches) conIds.add(con.id)
        }

        // яркие звёзды с именами
        for (s in catalog.stars) {
            if (s.mag >= starLabelMag || !s.hasProperName) continue
            val p = wcs.skyToPixel(s.raDeg, s.decDeg) ?: continue
            if (clip.inside(p.first, p.second)) labels.add(AnnoLabel(p.first.toFloat(), p.second.toFloat(), s.displayName, AnnoLabel.Kind.STAR))
        }

        // объекты дальнего космоса
        for (d in catalog.dsos.sortedBy { it.mag ?: 99.0 }) {
            val c = Spherical.eqj(d.raDeg, d.decDeg)
            val p = wcs.vectorToPixel(c) ?: continue
            if (!clip.inside(p.first, p.second)) continue
            dsoIds.add(d.id)
            val maj = (d.sizeMajArcmin ?: DEFAULT_SIZE_ARCMIN) / 60.0
            val min = (d.sizeMinArcmin ?: d.sizeMajArcmin ?: DEFAULT_SIZE_ARCMIN) / 60.0
            val (east, north) = tangent(c)
            val pn = wcs.vectorToPixel(offset(c, north, maj / 2))
            val pe = wcs.vectorToPixel(offset(c, east, min / 2))
            val rx: Double
            val ry: Double
            val ang: Double
            if (pn != null && pe != null) {
                rx = hypot(pn.first - p.first, pn.second - p.second)
                ry = hypot(pe.first - p.first, pe.second - p.second)
                ang = Math.toDegrees(atan2(pn.second - p.second, pn.first - p.first))
            } else {
                val scale = wcs.scaleArcsecPerPx / 3600.0
                rx = maj / 2 / scale; ry = min / 2 / scale; ang = -90.0 - wcs.rotationDeg
            }
            ellipses.add(
                AnnoEllipse(p.first.toFloat(), p.second.toFloat(), max(rx, MIN_RADIUS_PX).toFloat(), max(ry, MIN_RADIUS_PX).toFloat(), ang.toFloat(), d.designation),
            )
            // полное название — отдельной подписью, если оно не повторяет обозначение
            val name = d.name
            if (name.isNotBlank() && (d.designation.isEmpty() || !name.startsWith(d.designation))) {
                labels.add(AnnoLabel(p.first.toFloat(), p.second.toFloat(), name, AnnoLabel.Kind.DSO))
            }
        }

        // планеты, Луна, Солнце
        for ((body, rd) in planets) {
            val p = wcs.skyToPixel(rd.first, rd.second) ?: continue
            if (!clip.inside(p.first, p.second)) continue
            labels.add(AnnoLabel(p.first.toFloat(), p.second.toFloat(), body.displayName, AnnoLabel.Kind.PLANET))
            bodyIds.add(body.id)
        }

        if (grid) gridLines(wcs, clip, lines)

        return Annotation(lines, labels, ellipses, (dsoIds + conIds + bodyIds).distinct())
    }

    private const val DEFAULT_SIZE_ARCMIN = 5.0

    /** Косинус угла от центра проекции, до которого рисуются дуги (≈ 88.9°). */
    private const val PLANE_EPS = 0.02
    private const val MIN_RADIUS_PX = 3.0

    private fun tangent(c: Vec3): Pair<Vec3, Vec3> {
        val (ra, dec) = Spherical.raDec(c)
        val a = Math.toRadians(ra)
        val d = Math.toRadians(dec)
        return Vec3(-sin(a), cos(a), 0.0) to Vec3(-sin(d) * cos(a), -sin(d) * sin(a), cos(d))
    }

    private fun offset(c: Vec3, dir: Vec3, deg: Double): Vec3 = (c + dir * tan(Math.toRadians(deg))).normalized()

    /** Сетка RA/Dec: шаг по полю зрения, линии — короткими дугами. */
    private fun gridLines(wcs: Wcs, clip: Clipper, out: MutableList<AnnoLine>) {
        val fov = wcs.fovLongDeg
        val step = when {
            fov > 60 -> 15.0
            fov > 30 -> 10.0
            fov > 12 -> 5.0
            fov > 5 -> 2.0
            else -> 1.0
        }
        val center = wcs.pixelToVector((wcs.width - 1) / 2.0, (wcs.height - 1) / 2.0)
        val radius = Math.toDegrees(atan(hypot(wcs.width.toDouble(), wcs.height.toDouble()) / 2 * wcs.scaleArcsecPerPx / 3600.0 * Math.PI / 180)) * 1.3 + step
        val sub = max(0.5, min(step / 4, fov / 40))
        fun near(v: Vec3) = Angles.separationDeg(v, center) < min(89.0, radius)
        // круги склонения
        var dec = -90.0 + step
        while (dec < 90.0 - 1e-9) {
            var ra = 0.0
            while (ra < 360.0 - 1e-9) {
                val a = Spherical.eqj(ra, dec)
                val b = Spherical.eqj(ra + sub, dec)
                if (near(a) || near(b)) clip.segment(a, b, AnnoLine.Kind.GRID, out)
                ra += sub
            }
            dec += step
        }
        // меридианы
        var ra = 0.0
        while (ra < 360.0 - 1e-9) {
            var d = -90.0
            while (d < 90.0 - 1e-9) {
                val a = Spherical.eqj(ra, d)
                val b = Spherical.eqj(ra, min(90.0, d + sub))
                if (near(a) || near(b)) clip.segment(a, b, AnnoLine.Kind.GRID, out)
                d += sub
            }
            ra += step
        }
    }

    /**
     * Обрезка дуг большого круга по кадру. В «неискажённых» пикселях (гномоническая проекция + CD) дуга — прямая;
     * она обрезается по габариту образа кадра, делится на короткие хорды (≤ 12 пикс.), каждая переводится в пиксели
     * снимка (обратная дисторсия) и обрезается по прямоугольнику кадра; соседние сонаправленные хорды склеиваются.
     */
    private class Clipper(val wcs: Wcs) {
        val x0 = -0.5
        val y0 = -0.5
        val x1 = wcs.width - 0.5
        val y1 = wcs.height - 0.5
        private val box: DoubleArray

        init {
            var minU = Double.MAX_VALUE
            var minV = Double.MAX_VALUE
            var maxU = -Double.MAX_VALUE
            var maxV = -Double.MAX_VALUE
            val n = 24
            for (i in 0..n) {
                val t = i / n.toDouble()
                for ((x, y) in listOf(x0 + t * (x1 - x0) to y0, x0 + t * (x1 - x0) to y1, x0 to y0 + t * (y1 - y0), x1 to y0 + t * (y1 - y0))) {
                    val (u, v) = wcs.undistort(x, y)
                    minU = min(minU, u); maxU = max(maxU, u); minV = min(minV, v); maxV = max(maxV, v)
                }
            }
            val mu = 0.02 * (maxU - minU) + 2
            val mv = 0.02 * (maxV - minV) + 2
            box = doubleArrayOf(minU - mu, minV - mv, maxU + mu, maxV + mv)
        }

        fun inside(x: Double, y: Double) = x >= x0 && x <= x1 && y >= y0 && y <= y1

        private val center = Spherical.eqj(wcs.crvalRaDeg, wcs.crvalDecDeg)

        fun segment(a0: Vec3, b0: Vec3, kind: AnnoLine.Kind, out: MutableList<AnnoLine>) {
            // дуга обрезается касательной плоскостью: конец за ней заменяется точкой дуги чуть перед плоскостью
            // (≈ 89° от центра проекции); если за плоскостью оба конца или они почти противоположны — дуги не видно
            var a = a0
            var b = b0
            val da = a.dot(center)
            val db = b.dot(center)
            if (da <= PLANE_EPS && db <= PLANE_EPS) return
            if (da <= PLANE_EPS || db <= PLANE_EPS) {
                if (a.dot(b) < -0.999) return
                val front = if (da > PLANE_EPS) a else b
                val back = if (da > PLANE_EPS) b else a
                // точки малой дуги — нормированные (1 − t)·front + t·back; ищем t, где dot(центр) = PLANE_EPS
                var lo = 0.0
                var hi = 1.0
                repeat(40) {
                    val mid = (lo + hi) / 2
                    if ((front * (1 - mid) + back * mid).normalized().dot(center) > PLANE_EPS) lo = mid else hi = mid
                }
                val cut = (front * (1 - lo) + back * lo).normalized()
                if (da > PLANE_EPS) b = cut else a = cut
            }
            val ua = wcs.vectorToUndistorted(a) ?: return
            val ub = wcs.vectorToUndistorted(b) ?: return
            val t = liangBarsky(ua.first, ua.second, ub.first, ub.second, box[0], box[1], box[2], box[3]) ?: return
            val du = ub.first - ua.first
            val dv = ub.second - ua.second
            val len = hypot(du, dv) * (t[1] - t[0])
            if (!wcs.hasDistortion) {
                val p = doubleArrayOf(ua.first + du * t[0] + wcs.crpixX, ua.second + dv * t[0] + wcs.crpixY, ua.first + du * t[1] + wcs.crpixX, ua.second + dv * t[1] + wcs.crpixY)
                flush(emit(p[0], p[1], p[2], p[3], kind, out, null), kind, out)
                return
            }
            val n = ceil(len / 12.0).toInt().coerceIn(1, 2000)
            var prev: Pair<Double, Double>? = null
            var run: DoubleArray? = null // склеиваемый отрезок x1, y1, x2, y2
            for (i in 0..n) {
                val tt = t[0] + (t[1] - t[0]) * i / n
                val p = wcs.undistortInverse(ua.first + du * tt, ua.second + dv * tt)?.let { (it.first + wcs.crpixX) to (it.second + wcs.crpixY) }
                if (p != null && prev != null) {
                    run = emit(prev.first, prev.second, p.first, p.second, kind, out, run)
                } else if (p == null) {
                    run = flush(run, kind, out)
                }
                prev = p
            }
            flush(run, kind, out)
        }

        /** Обрезает хорду по кадру и либо продлевает текущий отрезок, либо начинает новый. */
        private fun emit(ax: Double, ay: Double, bx: Double, by: Double, kind: AnnoLine.Kind, out: MutableList<AnnoLine>, run: DoubleArray?): DoubleArray? {
            val t = liangBarsky(ax, ay, bx, by, x0, y0, x1, y1)
            if (t == null) return flush(run, kind, out)
            val sx = ax + (bx - ax) * t[0]
            val sy = ay + (by - ay) * t[0]
            val ex = ax + (bx - ax) * t[1]
            val ey = ay + (by - ay) * t[1]
            if (run != null && abs(run[2] - sx) < 1e-6 && abs(run[3] - sy) < 1e-6 && collinear(run, ex, ey)) {
                run[2] = ex; run[3] = ey
                return if (t[1] < 1.0) flush(run, kind, out) else run
            }
            flush(run, kind, out)
            val r = doubleArrayOf(sx, sy, ex, ey)
            return if (t[1] < 1.0) flush(r, kind, out) else r
        }

        private fun collinear(run: DoubleArray, ex: Double, ey: Double): Boolean {
            val dx1 = run[2] - run[0]
            val dy1 = run[3] - run[1]
            val dx2 = ex - run[2]
            val dy2 = ey - run[3]
            val l1 = hypot(dx1, dy1)
            val l2 = hypot(dx2, dy2)
            if (l1 < 1e-9 || l2 < 1e-9) return true
            // отклонение не больше 0.15 пикс. на длине отрезка
            val cross = abs(dx1 * dy2 - dy1 * dx2) / l2
            return cross < 0.15 && (dx1 * dx2 + dy1 * dy2) > 0
        }

        private fun flush(run: DoubleArray?, kind: AnnoLine.Kind, out: MutableList<AnnoLine>): DoubleArray? {
            if (run != null && hypot(run[2] - run[0], run[3] - run[1]) > 1e-6) {
                out.add(AnnoLine(run[0].toFloat(), run[1].toFloat(), run[2].toFloat(), run[3].toFloat(), kind))
            }
            return null
        }
    }

    /** Параметры [t0, t1] части отрезка внутри прямоугольника, null — снаружи. */
    internal fun liangBarsky(ax: Double, ay: Double, bx: Double, by: Double, xmin: Double, ymin: Double, xmax: Double, ymax: Double): DoubleArray? {
        val dx = bx - ax
        val dy = by - ay
        var t0 = 0.0
        var t1 = 1.0
        val p = doubleArrayOf(-dx, dx, -dy, dy)
        val q = doubleArrayOf(ax - xmin, xmax - ax, ay - ymin, ymax - ay)
        for (i in 0..3) {
            if (p[i] == 0.0) {
                if (q[i] < 0) return null
            } else {
                val r = q[i] / p[i]
                if (p[i] < 0) {
                    if (r > t1) return null
                    if (r > t0) t0 = r
                } else {
                    if (r < t0) return null
                    if (r < t1) t1 = r
                }
            }
        }
        return if (t1 - t0 > 1e-12) doubleArrayOf(t0, t1) else null
    }
}
