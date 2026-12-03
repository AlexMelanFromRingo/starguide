package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.catalog.Constellation
import starguide.core.catalog.Star
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.sky.Body
import starguide.core.testing.SyntheticSky
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnnotatorTest {
    private val catalog = Catalog.default

    private fun assertInsideFrame(a: Annotation, wcs: Wcs) {
        val eps = 1e-3
        for (l in a.lines) for ((x, y) in listOf(l.x1 to l.y1, l.x2 to l.y2)) {
            assertTrue(x >= -0.5 - eps && x <= wcs.width - 0.5 + eps && y >= -0.5 - eps && y <= wcs.height - 0.5 + eps, "линия вне кадра: $l")
        }
    }

    @Test
    fun solvedOrionFrame() = L10n.with(Lang.RU) {
        val (img, truth) = SyntheticSky.render(
            catalog, 83.8, -5.4, 23.0, 70.0, 2000, 1500, distortionK1 = -0.03, noise = 0.01, gradient = 0.05,
            hotPixels = 100, falseStars = 0.3, dropFraction = 0.3, trail = true, seed = 1,
        )
        val solved = (PlateSolver(catalog).solve(img, SolveHints(70.0)) as SolveOutcome.Solved).result
        val a = Annotator.annotate(solved.wcs, catalog)
        assertTrue("CON:Ori" in a.objectIds, a.objectIds.toString())
        assertTrue("M42" in a.objectIds, a.objectIds.toString())
        assertTrue(a.objectIds.size == a.objectIds.distinct().size)
        assertTrue(a.lines.count { it.kind == AnnoLine.Kind.CONSTELLATION } > 20)
        assertInsideFrame(a, solved.wcs)
        // подпись Бетельгейзе — у настоящего положения звезды
        val label = a.labels.single { it.text == "Бетельгейзе" }
        assertEquals(AnnoLabel.Kind.STAR, label.kind)
        val truePos = truth.skyToPixel(88.7929, 7.4071)!!
        assertTrue(hypot(label.x - truePos.first, label.y - truePos.second) < 3.0, "подпись ${label.x}, ${label.y} vs $truePos")
        assertTrue(a.labels.any { it.kind == AnnoLabel.Kind.CONSTELLATION && it.text == "Орион" })
        // эллипс M42: размер 66′ по большой оси, большая ось на север
        val m42 = a.ellipses.single { it.label == "M42" }
        val scaleDeg = truth.scaleArcsecPerPx / 3600
        assertEquals(66.0 / 60 / 2 / scaleDeg, m42.rx.toDouble(), 66.0 / 60 / 2 / scaleDeg * 0.05)
        assertEquals(60.0 / 60 / 2 / scaleDeg, m42.ry.toDouble(), 60.0 / 60 / 2 / scaleDeg * 0.05)
        // север в кадре при повороте 23°: (−sin 23°, −cos 23°)
        val northAngle = Math.toDegrees(kotlin.math.atan2(-kotlin.math.cos(Math.toRadians(23.0)), -kotlin.math.sin(Math.toRadians(23.0))))
        assertEquals(0.0, Angles.wrap180(m42.angleDeg - northAngle), 1.0)
        assertTrue(a.labels.any { it.kind == AnnoLabel.Kind.DSO && it.text == "Туманность Ориона" })
    }

    @Test
    fun labelsFollowLanguage() {
        val wcs = SyntheticSky.truthWcs(83.8, -5.4, 0.0, 70.0, 1600, 1200)
        L10n.with(Lang.EN) {
            val a = Annotator.annotate(wcs, catalog)
            assertTrue(a.labels.any { it.text == "Betelgeuse" })
            assertTrue(a.labels.any { it.text == "Orion" })
        }
        L10n.with(Lang.UK) {
            // украинские названия каталога могут ещё заполняться — сверяем с локализованным полем, а не строкой
            val expected = catalog.constellation("Ori")!!.name
            assertTrue(Annotator.annotate(wcs, catalog).labels.any { it.kind == AnnoLabel.Kind.CONSTELLATION && it.text == expected })
        }
    }

    @Test
    fun segmentCrossingFrameWithBothEndsOutsideIsClipped() {
        // самый длинный отрезок фигуры Ориона; кадр 3° с центром в его середине — оба конца далеко за кадром
        val ori = catalog.constellation("Ori")!!
        val (ha, hb) = ori.lines.flatMap { p -> p.toList().zipWithNext() }.maxBy { (a, b) ->
            val sa = catalog.star(a)!!
            val sb = catalog.star(b)!!
            Spherical.separationDeg(sa.raDeg, sa.decDeg, sb.raDeg, sb.decDeg)
        }
        val sa = catalog.star(ha)!!
        val sb = catalog.star(hb)!!
        val mid = (Spherical.eqj(sa.raDeg, sa.decDeg) + Spherical.eqj(sb.raDeg, sb.decDeg)).normalized()
        val (ra, dec) = Spherical.raDec(mid)
        for (k1 in listOf(0.0, -0.03)) {
            val wcs = SyntheticSky.truthWcs(ra, dec, 30.0, 3.0, 1200, 900, distortionK1 = k1)
            assertTrue(wcs.skyToPixel(sa.raDeg, sa.decDeg)!!.let { !(it.first in 0.0..1199.0 && it.second in 0.0..899.0) })
            val a = Annotator.annotate(wcs, catalog)
            assertInsideFrame(a, wcs)
            val c = a.lines.filter { it.kind == AnnoLine.Kind.CONSTELLATION }
            assertTrue(c.isNotEmpty(), "отрезок не нарисован (k1=$k1)")
            // ломаная проходит через центр кадра и упирается в границы
            val nearCenter = c.any { l -> distToSegment(599.5, 449.5, l) < 1.0 }
            assertTrue(nearCenter, "линия не проходит через центр: $c")
            val onBorder = c.flatMap { listOf(it.x1 to it.y1, it.x2 to it.y2) }.count { (x, y) ->
                abs(x + 0.5) < 1e-3 || abs(x - 1199.5) < 1e-3 || abs(y + 0.5) < 1e-3 || abs(y - 899.5) < 1e-3
            }
            assertTrue(onBorder >= 2, "концы не на границе: $c")
            assertTrue("CON:Ori" !in a.objectIds, "вершин и подписи в кадре нет")
        }
    }

    private fun distToSegment(px: Double, py: Double, l: AnnoLine): Double {
        val dx = (l.x2 - l.x1).toDouble()
        val dy = (l.y2 - l.y1).toDouble()
        val t = (((px - l.x1) * dx + (py - l.y1) * dy) / (dx * dx + dy * dy)).coerceIn(0.0, 1.0)
        return hypot(l.x1 + t * dx - px, l.y1 + t * dy - py)
    }

    @Test
    fun segmentsAreClippedAtTangentPlane() {
        // крошечный каталог (центр кадра — звезда 1):
        // 1–2: вторая звезда почти напротив (180°) — дуга не определена, не рисуется;
        // 1–3: обе в кадре; 1–4: звезда 4 за касательной плоскостью (100° от центра) — видимая часть до края кадра;
        // 5–6: обе за плоскостью — не рисуется
        fun star(hip: Int, ra: Double, dec: Double) = Star(hip, ra, dec, 1.0, null, "Tst", null, null, null)
        val stars = listOf(star(1, 10.0, 0.0), star(2, 190.0, 0.0), star(3, 12.0, 2.0), star(4, 110.0, 0.0), star(5, 200.0, 10.0), star(6, 220.0, -10.0))
        val con = Constellation("Tst", "Test", "Тест", 11.0, 1.0, listOf(intArrayOf(1, 2), intArrayOf(1, 3), intArrayOf(1, 4), intArrayOf(5, 6)))
        val cat = Catalog(stars, listOf(con), emptyList())
        val wcs = SyntheticSky.truthWcs(10.0, 0.0, 0.0, 120.0, 1000, 800, distortionK1 = -0.05)
        val a = Annotator.annotate(wcs, cat)
        assertInsideFrame(a, wcs)
        val center = wcs.skyToPixel(10.0, 0.0)!!
        // 1–3 — один короткий отрезок у центра; 1–4 — от центра до края кадра (радиальная линия прямая и при дисторсии)
        val fromCenter = a.lines.filter { hypot(it.x1 - center.first, it.y1 - center.second) < 0.01 }
        assertEquals(2, fromCenter.size, a.lines.toString())
        val toEdge = fromCenter.maxBy { hypot((it.x2 - it.x1).toDouble(), (it.y2 - it.y1).toDouble()) }
        assertTrue(abs(toEdge.x2 + 0.5) < 1e-3 || abs(toEdge.x2 - 999.5) < 1e-3, "линия 1–4 не доходит до края: $toEdge")
        assertEquals(2, a.lines.size, a.lines.toString())
        assertEquals(listOf("CON:Tst"), a.objectIds)
    }

    @Test
    fun planetsAndGrid() = L10n.with(Lang.RU) {
        val wcs = SyntheticSky.truthWcs(150.0, 20.0, 10.0, 60.0, 1600, 1200, distortionK1 = -0.02)
        val a = Annotator.annotate(wcs, catalog, planets = mapOf(Body.JUPITER to (151.0 to 21.0), Body.MARS to (330.0 to -20.0)), grid = true)
        assertTrue("BODY:JUPITER" in a.objectIds)
        assertTrue("BODY:MARS" !in a.objectIds)
        val j = a.labels.single { it.kind == AnnoLabel.Kind.PLANET }
        assertEquals("Юпитер", j.text)
        val p = wcs.skyToPixel(151.0, 21.0)!!
        assertTrue(hypot(j.x - p.first, j.y - p.second) < 0.01)
        assertTrue(a.lines.count { it.kind == AnnoLine.Kind.GRID } > 10)
        assertInsideFrame(a, wcs)
        // ids: сначала DSO, затем созвездия, затем тела
        val firstCon = a.objectIds.indexOfFirst { it.startsWith("CON:") }
        assertTrue(a.objectIds.indexOf("BODY:JUPITER") > firstCon)
        assertTrue("CON:Leo" in a.objectIds)
    }

    @Test
    fun liangBarskyBasics() {
        assertEquals(null, Annotator.liangBarsky(-10.0, -10.0, -5.0, -5.0, 0.0, 0.0, 10.0, 10.0))
        val t = Annotator.liangBarsky(-10.0, 5.0, 20.0, 5.0, 0.0, 0.0, 10.0, 10.0)!!
        assertEquals(1.0 / 3, t[0], 1e-12)
        assertEquals(2.0 / 3, t[1], 1e-12)
    }
}
