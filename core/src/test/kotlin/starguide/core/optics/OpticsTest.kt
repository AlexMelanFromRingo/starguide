package starguide.core.optics

import starguide.core.catalog.Catalog
import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.DsoType
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OpticsTest {
    private val catalog = Catalog.default
    private val main = CameraLens(
        id = "t", label = "t", focalMm = 6.5, aperture = 1.4, sensorWidthMm = 9.8, sensorHeightMm = 7.35,
        pixelsW = 4083, pixelsH = 3063, isoMin = 50, isoMax = 3200, exposureMinS = 1.0 / 8000, exposureMaxS = 30.0,
        supportsRaw = true, supportsManual = true, zoomFactor = 1.0,
    )
    private fun lens(id: String) = CameraLens.FALLBACK.first { it.id == id }

    @Test
    fun npfMatchesFormula() {
        // (16.856·1.4 + 0.0997·6.5 + 13.713·2.4) / 6.5 = 8.79 с. В плане ошибочно стояло 5.73 — см. отчёт.
        assertEquals(2.4, main.pixelPitchUm, 0.01)
        val n0 = ExposureAdvisor.npf(main, 0.0)
        assertEquals(8.79, n0, 0.05)
        assertEquals(2 * n0, ExposureAdvisor.npf(main, 60.0), 0.01)
        // у полюса cos δ ограничен снизу 0.05 — конечное значение
        assertEquals(n0 / 0.05, ExposureAdvisor.npf(main, 90.0), 1e-6)
        assertEquals(ExposureAdvisor.npf(main, 30.0), ExposureAdvisor.npf(main, -30.0), 1e-9)
    }

    @Test
    fun fieldOfViewAndEquivalent() {
        val ff = main.copy(focalMm = 50.0, sensorWidthMm = 36.0, sensorHeightMm = 24.0, pixelsW = 6000, pixelsH = 4000)
        assertEquals(39.6, ff.hFovDeg, 0.1)
        assertEquals(27.0, ff.vFovDeg, 0.1)
        assertEquals(46.8, ff.diagFovDeg, 0.1)
        assertEquals(50.0, ff.equiv35mm, 0.1)
        assertEquals(6.0, ff.pixelPitchUm, 1e-9)
        assertEquals(206.265 * 6.0 / 50.0, ff.arcsecPerPixel, 0.01)
    }

    @Test
    fun fallbackLensesAreS26Ultra() {
        assertEquals(listOf("1x", "0.6x", "3x", "5x"), CameraLens.FALLBACK.map { it.id })
        assertEquals(23.0, lens("1x").equiv35mm, 1.0)
        assertEquals(13.0, lens("0.6x").equiv35mm, 1.0)
        assertEquals(69.0, lens("3x").equiv35mm, 1.0)
        assertEquals(115.0, lens("5x").equiv35mm, 1.5)
        assertEquals(2.4, lens("1x").pixelPitchUm, 0.02)
        assertEquals(1.0, lens("3x").pixelPitchUm, 0.02)
        for (l in CameraLens.FALLBACK) {
            assertTrue(l.hFovDeg > l.vFovDeg && l.diagFovDeg > l.hFovDeg, l.id)
            assertTrue(l.label.isNotBlank())
        }
        // самый широкий — 0.6x
        assertEquals("0.6x", CameraLens.FALLBACK.maxBy { it.diagFovDeg }.id)
    }

    @Test
    fun planCoversTotalTime() {
        for (sky in SkyBrightness.entries) for (dec in listOf(-70.0, 0.0, 45.0, 89.0)) for (l in CameraLens.FALLBACK + main) {
            val p = ExposureAdvisor.plan(l, dec, sky, totalMinutes = 10.0)
            assertTrue(p.frames * p.recommendedS >= 600.0 - 1e-9, "${l.id} $sky $dec: ${p.frames}×${p.recommendedS}")
            assertEquals(p.frames * p.recommendedS, p.totalS, 1e-9)
            assertTrue(p.recommendedS <= 1.5 * p.npfStrictS + 1e-9 || p.recommendedS <= l.exposureMinS * 1.0001)
            assertTrue(p.recommendedS <= l.exposureMaxS)
            assertTrue(p.iso in l.isoMin..l.isoMax, "iso ${p.iso}")
            assertEquals(2 * p.npfStrictS, p.npfRelaxedS, 1e-9)
        }
    }

    @Test
    fun planStandardStepsAndIso() {
        val p = ExposureAdvisor.plan(main, 0.0, SkyBrightness.RURAL, 10.0)
        // 1.5 × 8.79 = 13.2 → ступень 13 с
        assertEquals(13.0, p.recommendedS)
        assertFalse(p.limitedByCamera)
        // 1600 × (1.4/1.8)² = 968 → ближайшая ступень 800
        assertEquals(800, p.iso)
        assertEquals(47, p.frames)
        assertEquals(500.0 / main.equiv35mm, p.rule500S, 0.01)
        val dark = ExposureAdvisor.plan(main, 0.0, SkyBrightness.DARK, 10.0)
        val city = ExposureAdvisor.plan(main, 0.0, SkyBrightness.CITY, 10.0)
        assertTrue(dark.iso > p.iso && city.iso < p.iso)
    }

    @Test
    fun cameraLimitIsReported() {
        val slow = main.copy(exposureMaxS = 0.5)
        val p = ExposureAdvisor.plan(slow, 20.0, SkyBrightness.SUBURB, 10.0)
        assertTrue(p.limitedByCamera)
        assertTrue(p.recommendedS <= 0.5)
        assertTrue(p.frames * p.recommendedS >= 600.0)
        L10n.with(Lang.RU) {
            val tips = ExposureAdvisor.plan(slow, 20.0, SkyBrightness.SUBURB, 10.0).tips
            assertTrue(tips.any { "0,5" in it && "с" in it }, tips.toString())
        }
        // экзотически короткий предел: ниже всех ступеней — берётся сам предел
        val tiny = main.copy(exposureMaxS = 1.0 / 20000, exposureMinS = 1.0 / 40000)
        val t = ExposureAdvisor.plan(tiny, 0.0, SkyBrightness.DARK, 1.0)
        assertEquals(1.0 / 20000, t.recommendedS, 1e-12)
        assertTrue(t.frames > 0)
    }

    @Test
    fun framingOfAndromeda() {
        val m31 = catalog.dso("M31")!!
        val f = ExposureAdvisor.framing(lens("1x"), m31)
        assertTrue(f.fits)
        assertTrue(f.fractionOfShortSide > 0.03, "fraction=${f.fractionOfShortSide}")
        val gc = catalog.dso("GC")!!
        assertFalse(ExposureAdvisor.framing(lens("5x").copy(focalMm = 60.0), gc).fits)
        L10n.with(Lang.RU) { assertTrue(ExposureAdvisor.framing(lens("1x"), m31).verdict.isNotBlank()) }
        L10n.with(Lang.EN) { assertTrue(ExposureAdvisor.framing(lens("1x"), m31).verdict.first().isUpperCase()) }
        // размер неизвестен — точечный объект, влезает
        val unknown = m31.copy(sizeMajArcmin = null, sizeMinArcmin = null)
        assertTrue(ExposureAdvisor.framing(lens("5x"), unknown).fits)
    }

    @Test
    fun bestLensChoice() {
        assertEquals("0.6x", ExposureAdvisor.bestLens(CameraLens.FALLBACK, catalog.dso("GC")!!).id)
        val m42 = ExposureAdvisor.bestLens(CameraLens.FALLBACK, catalog.dso("M42")!!).id
        assertTrue(m42 == "5x" || m42 == "3x", m42)
        // без объекта — основная камера
        assertEquals("1x", ExposureAdvisor.bestLens(CameraLens.FALLBACK, null).id)
        // огромный объект, который не влезает никуда, — самый широкий
        val huge = DeepSkyObject("X", emptyList(), "x", DsoType.NEBULA, 0.0, 0.0, 5.0, 6000.0, 6000.0, "", "", 1, null)
        assertEquals("0.6x", ExposureAdvisor.bestLens(CameraLens.FALLBACK, huge).id)
        // единственный объектив
        assertEquals("1x", ExposureAdvisor.bestLens(listOf(lens("1x")), catalog.dso("M42")!!).id)
        // выбранный объектив действительно вмещает объект
        for (d in catalog.dsos) {
            val l = ExposureAdvisor.bestLens(CameraLens.FALLBACK, d)
            val fitsSomewhere = CameraLens.FALLBACK.any { ExposureAdvisor.framing(it, d).fits }
            if (fitsSomewhere) assertTrue(ExposureAdvisor.framing(l, d).fits, "${d.id} → ${l.id}")
        }
    }

    @Test
    fun skyBrightnessIsLocalized() {
        L10n.with(Lang.RU) { assertEquals("тёмное небо", SkyBrightness.DARK.displayName) }
        L10n.with(Lang.EN) { assertEquals("dark sky", SkyBrightness.DARK.displayName) }
        L10n.with(Lang.UK) { assertEquals("темне небо", SkyBrightness.DARK.displayName) }
        assertEquals(listOf(8, 6, 4, 2), SkyBrightness.entries.map { it.bortle })
    }

    @Test
    fun npfIsInsensitiveToSign() {
        assertTrue(abs(ExposureAdvisor.npf(main, -89.0) - ExposureAdvisor.npf(main, 89.0)) < 1e-9)
    }

    @Test
    fun samsungShortExposureLimitRecommendsLiveStacking() {
        // Galaxy S26 Ultra, физическая основная камера: 6.5 мм f/1.4, 9.792×7.344 мм, 4080×3060, выдержка до 0.255 с, ISO 9..3200
        val main = CameraLens("5", "1x", 6.5, 1.4, 9.792, 7.344, 4080, 3060, 9, 3200, 43219e-9, 0.255098784, true, true, 1.0, "5")
        val p = ExposureAdvisor.plan(main, 41.0, SkyBrightness.SUBURB, 10.0)
        kotlin.test.assertTrue(p.liveStackingRecommended)
        kotlin.test.assertTrue(p.limitedByCamera)
        kotlin.test.assertEquals(3200, p.iso)
        kotlin.test.assertTrue(p.recommendedS <= 0.255 + 1e-9)
        kotlin.test.assertTrue(p.frames >= 2300, "кадров ${p.frames}")
        // объектив без жёсткого предела — обычная серия
        val normal = main.copy(exposureMaxS = 30.0)
        kotlin.test.assertFalse(ExposureAdvisor.plan(normal, 41.0, SkyBrightness.SUBURB, 10.0).liveStackingRecommended)
    }
}
