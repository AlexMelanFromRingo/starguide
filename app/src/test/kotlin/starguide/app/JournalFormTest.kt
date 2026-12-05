package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.data.Clock
import starguide.app.data.JournalRepository
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.data.Settings
import starguide.app.data.SettingsRepository
import starguide.app.journal.EntryFormViewModel
import starguide.app.journal.FormError
import starguide.app.journal.decText
import starguide.app.journal.hoursNumber
import starguide.app.journal.parseDecimal
import starguide.app.journal.parseWhole
import starguide.app.journal.raText
import starguide.app.journal.quickMarkShot
import starguide.app.journal.targetUi
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import starguide.core.sky.GeoLocation
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

@OptIn(ExperimentalCoroutinesApi::class)
class JournalFormTest {
    private val catalog = Catalog.default
    private val now = Instant.parse("2026-12-03T19:30:00Z")
    private var oldLang = L10n.lang

    private class MemJournal(initial: List<JournalEntry> = emptyList()) : JournalRepository {
        val state = MutableStateFlow(initial)
        override val entries: StateFlow<List<JournalEntry>> = state
        override suspend fun add(e: JournalEntry) = state.update { l -> l.filter { it.id != e.id } + e }
        override suspend fun update(e: JournalEntry) = add(e)
        override suspend fun delete(id: String) = state.update { l -> l.filter { it.id != id } }
        override suspend fun exportTo(out: OutputStream) = out.write(JournalCodec.encode(JournalFile(entries = state.value)).toByteArray())
        override suspend fun importFrom(input: InputStream): Result<Int> = Result.success(0)
    }

    private class MemSettings(s: Settings) : SettingsRepository {
        override val settings = MutableStateFlow(s)
        override suspend fun update(transform: (Settings) -> Settings) = settings.update(transform)
    }

    private val kyiv = Settings(loaded = true, place = Place(GeoLocation(50.4501, 30.5234), "Kyiv", PlaceSource.MANUAL), skyBortle = 5)

    private fun form(repo: MemJournal, editId: String? = null, target: String? = null) =
        EntryFormViewModel(repo, MemSettings(kyiv), Clock { now }, { catalog }, editId, target)

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        oldLang = L10n.lang
        L10n.lang = Lang.RU
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        L10n.lang = oldLang
    }

    @Test
    fun `object labels keep the designation once`() {
        assertEquals("M31 — Галактика Андромеды", targetUi(catalog, "M31").label)
        // имя уже начинается с обозначения — не повторяем его
        val m1 = targetUi(catalog, "M1").label
        assertTrue(m1, m1.startsWith("M1 — ") && Regex("M1\\b").findAll(m1).count() == 1)
        assertEquals("M31", targetUi(catalog, "NGC224").id)
        assertEquals("CON:Ori", targetUi(catalog, "CON:Ori").id)
        assertEquals("BODY:MARS", targetUi(catalog, "BODY:MARS").id)
        assertEquals("XYZ-unknown", targetUi(catalog, "XYZ-unknown").label)
    }

    @Test
    fun `number helpers accept comma, spaces and format hours and coordinates`() {
        assertEquals(0.5, parseDecimal("0,5")!!, 0.0)
        assertEquals(10.0, parseDecimal(" 10 ")!!, 0.0)
        assertNull(parseDecimal("abc"))
        assertNull(parseDecimal("NaN"))
        assertEquals(1600, parseWhole("1 600"))
        assertEquals("0", hoursNumber(0.0, comma = false))
        assertEquals("0.1", hoursNumber(300.0, comma = false))
        assertEquals("1,5", hoursNumber(5400.0, comma = true))
        assertEquals("12", hoursNumber(12 * 3600.0 + 100, comma = true))
        assertEquals("00h 42m 42s", raText(10.6751))
        assertEquals("+41° 16′", decText(41.2667))
        assertEquals("−5° 23′", decText(-5.39))
    }

    @Test
    fun `new entry is saved with object title, integration and rounded location`() = runTest {
        val repo = MemJournal()
        val vm = form(repo)
        vm.addTarget(targetUi(catalog, "M31"))
        vm.onExposureChange("10")
        vm.onIsoChange("1600")
        vm.onFramesChange("60")
        vm.onRatingChange(4)
        vm.onNotesChange("  ясно  ")
        var saved = false
        vm.save { saved = true }
        waitFor { saved }

        val e = repo.state.value.single()
        assertEquals(listOf("M31"), e.targetIds)
        assertEquals("M31 — Галактика Андромеды", e.title)
        assertEquals(now.toEpochMilli(), e.observedAt)
        assertEquals(600.0, e.totalIntegrationS!!, 1e-9)
        assertEquals(50.45, e.latRounded!!, 0.0)
        assertEquals(30.52, e.lonRounded!!, 0.0)
        assertEquals(5, e.bortle)
        assertEquals(4, e.rating)
        assertEquals("ясно", e.notes)
        assertEquals("manual", e.source)
    }

    @Test
    fun `form tracks unsaved changes until saved`() = runTest {
        val repo = MemJournal()
        val vm = form(repo, target = "M42")
        // объект, с которым открыта форма (подставляется в фоне), — не правка пользователя
        waitFor { vm.targets.isNotEmpty() }
        assertFalse(vm.dirty)
        vm.onNotesChange("Ветрено")
        assertTrue(vm.dirty)
        var saved = false
        vm.save { saved = true }
        waitFor { saved }
        assertFalse(vm.dirty)
    }

    @Test
    fun `quick mark creates a short entry with the object and now, without photos`() = runTest {
        val repo = MemJournal()
        val id = quickMarkShot(repo, kyiv, Clock { now }, catalog, "M42")
        val e = repo.state.value.single()
        assertEquals(id, e.id)
        assertEquals(listOf("M42"), e.targetIds)
        assertEquals(now.toEpochMilli(), e.observedAt)
        assertTrue(e.photoUris.isEmpty())
        assertTrue(e.title, e.title.startsWith("M42"))
        assertEquals(50.45, e.latRounded!!, 1e-9)
        assertEquals(5, e.bortle)
    }

    @Test
    fun `invalid input is not saved`() = runTest {
        val repo = MemJournal()
        val vm = form(repo)
        vm.save { error("не должно сохраняться без объекта и названия") }
        assertTrue(FormError.TARGET in vm.errors)

        vm.onTitleChange("Метеоры")
        vm.onExposureChange("0")
        vm.onFramesChange("0")
        vm.save { error("не должно сохраняться с нулевой выдержкой") }
        assertEquals(setOf(FormError.EXPOSURE, FormError.FRAMES), vm.errors)
        assertTrue(repo.state.value.isEmpty())
    }

    @Test
    fun `editing keeps the id and fields the form does not show`() = runTest {
        val original = JournalEntry(
            id = "e1", createdAt = 1_000, observedAt = 2_000, title = "Свой заголовок", targetIds = listOf("M42"),
            exposureS = 8.0, frames = 40, totalIntegrationS = 300.0, annotatedUri = "content://x/annotated", source = "stack",
            latRounded = 1.0, lonRounded = 2.0, solvedRaDeg = 83.8,
        )
        val repo = MemJournal(listOf(original))
        val vm = form(repo, editId = "e1")
        waitFor { vm.ready }
        assertFalse(vm.notFound)
        assertEquals("Свой заголовок", vm.title)
        assertEquals("8", vm.exposure)
        // кадры и выдержка не менялись — накопление из стека сохраняется
        var saved = false
        vm.save { saved = true }
        waitFor { saved }
        assertEquals(300.0, repo.state.value.single().totalIntegrationS!!, 0.0)

        vm.onFramesChange("50")
        saved = false
        vm.save { saved = true }
        waitFor { saved }
        val e = repo.state.value.single()
        assertEquals("e1", e.id)
        assertEquals(now.toEpochMilli(), e.createdAt)
        assertEquals(2_000L, e.observedAt)
        assertEquals(50, e.frames)
        assertEquals(400.0, e.totalIntegrationS!!, 1e-9)
        assertEquals("content://x/annotated", e.annotatedUri)
        assertEquals("stack", e.source)
        assertEquals(1.0, e.latRounded!!, 0.0)
        assertEquals(83.8, e.solvedRaDeg!!, 0.0)
    }

    /** Ждать условия в реальном времени: часть работы ViewModel идёт на Dispatchers.Default. */
    private suspend fun waitFor(cond: () -> Boolean) = withContext(Dispatchers.Default) {
        val until = System.currentTimeMillis() + 5_000
        while (!cond()) {
            check(System.currentTimeMillis() < until) { "не дождались" }
            Thread.sleep(5)
        }
    }
}
