package starguide.app

import org.junit.After
import org.junit.Assert.assertEquals
import kotlin.test.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.process.AnnotationLayers
import starguide.app.process.SolveOutcomeUi
import starguide.app.process.SolvePhase
import starguide.app.process.SolvePipeline
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.image.FloatImage
import starguide.core.optics.CameraLens
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.solve.AnnoLabel
import starguide.core.solve.AnnoLine
import starguide.core.solve.Annotation
import starguide.core.solve.SolveFailure
import java.time.Instant
import kotlin.test.assertIs

/** Логика экрана распознавания: подсказки, решатель, подписи, центр кадра — на синтетическом снимке Ориона. */
class SolveViewModelTest {
    private val catalog = Catalog.default
    private var saved = L10n.lang

    @Before fun setUp() { saved = L10n.lang; L10n.lang = Lang.EN }
    @After fun tearDown() { L10n.lang = saved }

    @Test
    fun orionFrameIsRecognisedWithoutExifUsingPhoneLenses() {
        val img = TestSky.render(catalog, 83.8, -5.4, 23.0, 70.0, 2000, 1500)
        val hints = SolvePipeline.hints(null, CameraLens.FALLBACK)
        val phases = ArrayList<SolvePhase>()
        var found: Int? = null
        val t0 = System.nanoTime()
        val out = SolvePipeline.run(
            catalog, img, hints,
            SolvePipeline.planets(GeoLocation(50.45, 30.52), Instant.parse("2026-12-14T22:00:00Z")),
        ) { p, n -> phases += p; if (n != null) found = n }
        println("распознано за ${(System.nanoTime() - t0) / 1_000_000} мс")
        val s = assertIs<SolveOutcomeUi.Solved>(out, (out as? SolveOutcomeUi.Failed)?.reason)
        assertEquals(listOf(SolvePhase.FINDING, SolvePhase.MATCHING), phases)
        assertTrue("звёзд найдено: $found", (found ?: 0) >= 20)
        assertTrue(s.objectIds.toString(), "M42" in s.objectIds)
        assertTrue(s.objectIds.toString(), "CON:Ori" in s.objectIds)
        assertEquals("CON:Ori", s.centreId)
        assertEquals("Orion", s.centreName)
        assertEquals(70.0, s.fovLongDeg, 2.0)
        assertTrue("короткая сторона ${s.fovShortDeg}", s.fovShortDeg in 50.0..58.0)
        assertTrue(s.stars >= 8)
        // объекты для списка: подписи на текущем языке, DSO раньше созвездий
        val m42 = s.objects.first { it.id == "M42" }
        assertTrue(m42.label, m42.label.startsWith("M42"))
        assertTrue(s.objects.indexOfFirst { it.id == "M42" } < s.objects.indexOfFirst { it.id == "CON:Ori" })
        // подписи созвездий есть, Бетельгейзе подписана
        assertTrue(s.annotation.labels.any { it.kind == AnnoLabel.Kind.CONSTELLATION && it.text == "Orion" })
        assertTrue(s.annotation.lines.any { it.kind == AnnoLine.Kind.CONSTELLATION })
    }

    @Test
    fun exifFocalLengthGivesFieldHint() {
        val h = SolvePipeline.hints(26.0, CameraLens.FALLBACK)
        assertEquals(Math.toDegrees(2 * Math.atan(36.0 / 52.0)), h.fovLongSideDeg!!, 1e-9)
        assertEquals(0.2, h.fovTolerance, 1e-9)
        assertTrue(h.candidateFovsDeg.isEmpty())
    }

    @Test
    fun withoutExifLensFieldsAndTypicalFieldsAreTried() {
        val h = SolvePipeline.hints(null, CameraLens.FALLBACK)
        assertNull(h.fovLongSideDeg)
        val main = CameraLens.FALLBACK.first()
        assertTrue(h.candidateFovsDeg.toString(), h.candidateFovsDeg.any { kotlin.math.abs(it - maxOf(main.hFovDeg, main.vFovDeg)) < 0.01 })
        for (f in SolvePipeline.EXTRA_FOVS) assertTrue("$f in ${h.candidateFovsDeg}", h.candidateFovsDeg.any { kotlin.math.abs(it / f - 1) < 0.05 })
        // без дублей ±5 %
        val c = h.candidateFovsDeg
        for (i in c.indices) for (j in i + 1 until c.size) assertTrue("$c", kotlin.math.abs(c[i] / c[j] - 1) >= 0.05)
        // нет объективов — только типовые поля
        assertEquals(SolvePipeline.EXTRA_FOVS.sortedDescending(), SolvePipeline.hints(null, emptyList()).candidateFovsDeg)
    }

    @Test
    fun blackFrameFailsWithUnderstandableReason() {
        val out = SolvePipeline.run(catalog, FloatImage(800, 600, 1), SolvePipeline.hints(null, emptyList()))
        val f = assertIs<SolveOutcomeUi.Failed>(out)
        assertEquals(SolveFailure.EMPTY, f.kind)
        assertTrue(f.reason, f.reason.isNotBlank())
    }

    @Test
    fun cancelledSearchStopsQuickly() {
        val img = TestSky.render(catalog, 83.8, -5.4, 23.0, 70.0, 1000, 750)
        val t0 = System.nanoTime()
        val out = SolvePipeline.run(catalog, img, SolvePipeline.hints(null, emptyList()), cancel = { true })
        assertIs<SolveOutcomeUi.Failed>(out)
        assertEquals(SolveFailure.CANCELLED, out.kind)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 3000)
    }

    @Test
    fun planetsNeedPlaceAndTime() {
        assertTrue(SolvePipeline.planets(null, Instant.EPOCH).isEmpty())
        assertTrue(SolvePipeline.planets(GeoLocation(50.0, 30.0), null).isEmpty())
        val p = SolvePipeline.planets(GeoLocation(50.0, 30.0), Instant.parse("2026-12-14T22:00:00Z"))
        assertEquals(setOf(Body.MOON) + Body.PLANETS, p.keys)
        assertTrue(p.values.all { (ra, dec) -> ra in 0.0..360.0 && dec in -90.0..90.0 })
    }

    @Test
    fun centreConstellationFallsBackToNearestLabel() {
        val wcs = TestSky.truthWcs(83.8, -5.4, 0.0, 70.0, 1600, 1200)
        // никого в кадре — ближайшая подпись вообще
        assertEquals("Ori", SolvePipeline.centreConstellation(catalog, wcs, emptyList())?.abbr)
        assertEquals("Ori", SolvePipeline.centreConstellation(catalog, wcs, listOf("M42", "CON:Tau", "CON:Ori", "CON:Lep"))?.abbr)
        // выбор только среди задетых кадром
        val c = assertNotNull(SolvePipeline.centreConstellation(catalog, wcs, listOf("M42", "CON:Tau", "CON:Lep")))
        assertTrue(c.abbr, c.abbr == "Tau" || c.abbr == "Lep")
    }

    @Test
    fun layersFilterAnnotation() {
        val a = Annotation(
            lines = listOf(AnnoLine(0f, 0f, 1f, 1f, AnnoLine.Kind.CONSTELLATION), AnnoLine(0f, 0f, 2f, 2f, AnnoLine.Kind.GRID)),
            labels = listOf(
                AnnoLabel(1f, 1f, "Orion", AnnoLabel.Kind.CONSTELLATION), AnnoLabel(1f, 1f, "Rigel", AnnoLabel.Kind.STAR),
                AnnoLabel(1f, 1f, "Orion Nebula", AnnoLabel.Kind.DSO), AnnoLabel(1f, 1f, "Mars", AnnoLabel.Kind.PLANET),
            ),
            ellipses = listOf(starguide.core.solve.AnnoEllipse(1f, 1f, 3f, 2f, 0f, "M42")),
            objectIds = listOf("M42", "CON:Ori"),
        )
        val def = AnnotationLayers().filter(a)
        assertEquals(listOf(AnnoLine.Kind.CONSTELLATION), def.lines.map { it.kind })
        assertEquals(4, def.labels.size)
        val gridOnly = AnnotationLayers(constellations = false, stars = false, objects = false, grid = true).filter(a)
        assertEquals(listOf(AnnoLine.Kind.GRID), gridOnly.lines.map { it.kind })
        assertTrue(gridOnly.labels.isEmpty() && gridOnly.ellipses.isEmpty())
        assertEquals(a.objectIds, gridOnly.objectIds)
    }

    @Test
    fun fovText() {
        assertEquals("68°×51°", SolvePipeline.fovText(68.2, 51.4) { x, d -> String.format(java.util.Locale.ROOT, "%.${d}f", x) })
        assertEquals("8.5°×6.4°", SolvePipeline.fovText(8.46, 6.4) { x, d -> String.format(java.util.Locale.ROOT, "%.${d}f", x) })
    }
}
