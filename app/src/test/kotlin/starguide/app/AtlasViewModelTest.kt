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
