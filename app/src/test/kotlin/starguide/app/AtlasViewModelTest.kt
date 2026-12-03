package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.atlas.AtlasCategory
import starguide.app.atlas.AtlasViewModel
import starguide.app.atlas.BestNights
import starguide.app.atlas.ObjectViewModel
import starguide.app.data.Clock
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.data.Settings
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalEntry
import starguide.core.optics.CameraLens
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class AtlasViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val catalog = Catalog.default
    private val kyiv = Place(GeoLocation(50.4501, 30.5234, 179.0), "Kyiv", PlaceSource.MANUAL, "Europe/Kyiv")
    private val now = Instant.parse("2026-12-14T15:00:00Z")
    private var oldLang = L10n.lang

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        oldLang = L10n.lang
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        L10n.lang = oldLang
    }

    private fun entry(id: String, vararg targets: String) =
        JournalEntry(id = id, createdAt = 1L, observedAt = 1L, title = id, targetIds = targets.toList())

    private fun TestScope.vm(
        place: Place? = null,
        journal: List<JournalEntry> = emptyList(),
        lensId: String? = null,
    ): AtlasViewModel {
        val settings = MutableStateFlow(Settings(loaded = true, place = place, captureLensId = lensId))
        return AtlasViewModel(
            catalog = catalog,
            settings = settings,
            journal = MutableStateFlow(journal),
            clock = Clock { now },
            lenses = { CameraLens.FALLBACK },
            compute = StandardTestDispatcher(testScheduler),
        )
    }

    private fun AtlasViewModel.ids() = ui.value.rows.map { it.item.id }

    @Test
    fun `query andromed finds M31 first in English and Russian`() = runTest(dispatcher) {
        val vm = vm()
        advanceUntilIdle()
        vm.onQuery("andromed")
        advanceUntilIdle()
        assertTrue(vm.ui.value.searching)
        assertEquals("M31", vm.ids().first())

        vm.onQuery("андромед")
        advanceUntilIdle()
        assertEquals("M31", vm.ids().first())
        assertTrue("созвездие тоже найдено", "CON:And" in vm.ids())
    }

    @Test
    fun `search waits for the debounce before replacing the list`() = runTest(dispatcher) {
        val vm = vm()
        advanceUntilIdle()
        assertEquals("M1", vm.ids().first())
        vm.onQuery("M42")
        advanceTimeBy(100)
        assertEquals("до истечения 150 мс список прежний", "M1", vm.ids().first())
        advanceUntilIdle()
        assertEquals("M42", vm.ids().first())

        vm.onQuery("")
        advanceUntilIdle()
        assertFalse(vm.ui.value.searching)
        assertEquals("M1", vm.ids().first())
    }

    @Test
    fun `not shot filter excludes journal targets including alternative ids`() = runTest(dispatcher) {
        val vm = vm(journal = listOf(entry("a", "M31"), entry("b", "NGC1976", "CON:Ori")))
        advanceUntilIdle()
        assertEquals(110, vm.ui.value.rows.size)
        val m31 = vm.ui.value.rows.first { it.item.id == "M31" }
        assertTrue(m31.shot)

        vm.toggleNotShot()
        advanceUntilIdle()
        val ids = vm.ids()
        assertFalse("M31" in ids)
        assertFalse("NGC1976 = M42", "M42" in ids)
        assertTrue("M1" in ids)
        assertEquals(108, ids.size)

        vm.selectCategory(AtlasCategory.CONSTELLATIONS)
        advanceUntilIdle()
        assertFalse("CON:Ori" in vm.ids())
        assertEquals(87, vm.ids().size)
    }

    @Test
    fun `planets category lists the seven planets`() = runTest(dispatcher) {
        val vm = vm()
        vm.selectCategory(AtlasCategory.PLANETS)
        advanceUntilIdle()
        assertEquals(Body.PLANETS.map { it.id }, vm.ids())
        assertEquals(7, vm.ids().size)
        // блеск планет считается и без места; положения — нет
        assertTrue(vm.ui.value.rows.all { it.mag != null && it.altDeg == null })
    }

    @Test
    fun `stars are named and sorted brightest first`() = runTest(dispatcher) {
        L10n.lang = Lang.EN
        val vm = vm()
        vm.selectCategory(AtlasCategory.STARS)
        advanceUntilIdle()
        val rows = vm.ui.value.rows
        assertTrue(rows.size > 50)
        assertEquals("Sirius", rows.first().item.title)
        assertTrue(rows.zipWithNext().all { (a, b) -> a.item.star!!.mag <= b.item.star!!.mag })
        assertTrue(rows.all { it.item.star!!.hasProperName })
    }

    @Test
    fun `without a place rows have no visibility and the visible filter is ignored`() = runTest(dispatcher) {
        val vm = vm()
        advanceUntilIdle()
        val ui = vm.ui.value
        assertNull(ui.place)
        assertEquals(0, ui.pendingVisibility)
        assertTrue(ui.rows.all { it.vis == null && it.altDeg == null })
        vm.toggleVisibleTonight()
        advanceUntilIdle()
        assertEquals(110, vm.ui.value.rows.size)
    }

    @Test
    fun `visibility tonight in Kyiv fills in and drives the visible filter`() = runTest(dispatcher) {
        val vm = vm(place = kyiv)
        advanceUntilIdle()
        val ui = vm.ui.value
        assertEquals(0, ui.pendingVisibility)
        val m42 = ui.rows.first { it.item.id == "M42" }
        assertNotNull(m42.vis?.windowStart)
        assertNotNull(m42.vis?.best)
        assertTrue("высота сейчас посчитана", m42.altDeg != null)
        // M7 (δ −34,8°) в Киеве не поднимается выше 5°
        assertNull(ui.rows.first { it.item.id == "M7" }.vis?.windowStart)

        vm.toggleVisibleTonight()
        advanceUntilIdle()
        val ids = vm.ids()
        assertTrue("M42" in ids)
        assertFalse("M7" in ids)
    }

    private fun TestScope.objectVm(id: String, place: Place? = kyiv, journal: List<JournalEntry> = emptyList()) = ObjectViewModel(
        id = id,
        catalog = catalog,
        settings = MutableStateFlow(Settings(loaded = true, place = place)),
        journal = MutableStateFlow(journal),
        clock = Clock { now },
        lenses = { CameraLens.FALLBACK },
        compute = StandardTestDispatcher(testScheduler),
    )

    @Test
    fun `object card for M42 has tonight's curve with Moon and Sun, lens advice and journal entries`() = runTest(dispatcher) {
        val vm = objectVm("NGC1976", journal = listOf(entry("a", "M42"), entry("b", "M31")))
        advanceUntilIdle()
        val ui = vm.ui.value
        assertEquals("M42", ui.item?.id)
        val t = ui.tonight!!
        assertNotNull(t.vis.windowStart)
        assertNotNull(t.vis.transit)
        assertEquals(t.vis.curve.size, t.moonCurve.size)
        assertEquals(t.vis.curve.size, t.sunCurve.size)
        assertTrue("ночью Солнце ниже −18°", t.sunCurve.any { it.second < -18 })
        assertEquals(listOf("a"), ui.entries.map { it.id })
        val lens = ui.lens!!
        assertNotNull(lens.plan)
        assertTrue(lens.framing!!.fits)
        assertNotNull(ui.position?.altDeg)
    }

    @Test
    fun `best nights are moonless, dark, high and at least an hour long`() = runTest(dispatcher) {
        val vm = objectVm("M42")
        advanceUntilIdle()
        val result = vm.ui.value.bestNights!!
        // M42 (δ −5,4°) в Киеве поднимается лишь до ~34°: порог снижен до кульминации − 5°
        assertEquals(34.1, result.culminationDeg, 0.2)
        assertTrue(result.lowered)
        assertEquals(result.culminationDeg - 5.0, result.minAltDeg, 1e-9)
        val nights = result.nights
        assertTrue("за 30 дней с 14 декабря есть безлунные ночи", nights.isNotEmpty())
        assertTrue(nights.size <= 5)
        assertEquals(nights.sortedBy { it.evening }, nights)
        val sky = SkyModel(kyiv.location)
        for (n in nights) {
            assertTrue(n.duration >= BestNights.MIN_DURATION)
            assertTrue(n.maxAltDeg >= result.minAltDeg)
            val mid = n.start.plus(n.duration.dividedBy(2))
            assertTrue("Солнце ниже −18°", sky.sunAltDeg(mid) < -17.5)
            assertTrue("Луна не мешает", sky.body(Body.MOON, mid).altDeg < 0.5 || sky.moonIllumination(mid) < BestNights.DARK_MOON_ILLUMINATION)
        }
    }

    @Test
    fun `best nights keep the 40 degree threshold for high objects`() = runTest(dispatcher) {
        val vm = objectVm("M31")
        advanceUntilIdle()
        val result = vm.ui.value.bestNights!!
        assertEquals(BestNights.MIN_ALT_DEG, result.minAltDeg, 1e-9)
        assertFalse(result.lowered)
        assertTrue(result.nights.all { it.maxAltDeg >= 40.0 && it.duration >= BestNights.MIN_DURATION })
    }

    @Test
    fun `constellation card lists its objects and stars, unknown id is reported`() = runTest(dispatcher) {
        val vm = objectVm("CON:Ori", place = null)
        advanceUntilIdle()
        val ui = vm.ui.value
        assertTrue("M42" in ui.conDsos.map { it.id })
        assertTrue(ui.conStars.isNotEmpty())
        assertTrue(ui.conStars.zipWithNext().all { (a, b) -> a.star!!.mag <= b.star!!.mag })
        assertTrue("Орион ~ 20–30°", ui.extentDeg!! in 15.0..40.0)
        assertNull("без места видимость не считается", ui.tonight)

        val unknown = objectVm("XYZ123")
        advanceUntilIdle()
        assertNull(unknown.ui.value.item)
    }

    @Test
    fun `planet card has magnitude and illumination`() = runTest(dispatcher) {
        val vm = objectVm("BODY:JUPITER")
        advanceUntilIdle()
        val pos = vm.ui.value.position!!
        assertTrue("Юпитер ярче −1,5m", pos.mag!! < -1.5)
        assertTrue(pos.illumination!! > 0.9)
        assertNotNull(vm.ui.value.lens?.plan)
    }

    @Test
    fun `fits the frame uses the selected capture lens`() = runTest(dispatcher) {
        val vm = vm(lensId = "5x")
        vm.selectCategory(AtlasCategory.NGC)
        advanceUntilIdle()
        assertEquals("5x", vm.ui.value.lens?.id)
        assertTrue("BARNARD_LOOP" in vm.ids())
        vm.toggleFitsFrame()
        advanceUntilIdle()
        val ids = vm.ids()
        assertFalse("петля Барнарда (14°) не влезает в 5x", "BARNARD_LOOP" in ids)
        assertTrue("NGC7000" in ids)
    }
}
