package starguide.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import kotlin.test.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import starguide.app.camera.ExposureTester
import starguide.app.camera.ManualCamera
import starguide.app.camera.ProbeResult
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.app.data.Clock
import starguide.app.data.JournalRepository
import starguide.app.data.LocationRepository
import starguide.app.data.OrientationSample
import starguide.app.data.OrientationSource
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.data.Settings
import starguide.app.data.SettingsRepository
import starguide.app.data.WeatherRepository
import starguide.app.data.WeatherState
import starguide.app.plan.NightViewModel
import starguide.app.plan.PlanCalc
import starguide.app.plan.PlanViewModel
import starguide.app.plan.skyBrightnessOf
import starguide.core.catalog.Catalog
import starguide.core.journal.JournalEntry
import starguide.core.optics.SkyBrightness
import starguide.core.sky.GeoLocation
import starguide.core.weather.OpenMeteo
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class PlanViewModelTest {
    private lateinit var main: TestDispatcher

    @Before
    fun setUp() {
        main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        PlanCalc.clearCache()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private val kyiv = Place(GeoLocation(50.4501, 30.5234, 179.0), "Kyiv", PlaceSource.MANUAL, null)
    private val fixture: String by lazy { javaClass.classLoader!!.getResource("open_meteo_kyiv.json")!!.readText() }

    @Test
    fun `no place - needPlace and no calendar`() = runTest(main) {
        val c = TestContainer(Settings(loaded = true, place = null), Instant.parse("2026-12-05T15:00:00Z"))
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        val ui = vm.ui.value
        assertTrue(ui.needPlace)
        assertTrue(ui.settingsLoaded)
        assertNull(ui.tonight)
        assertTrue(ui.calendar.isEmpty())
        assertEquals(0, c.weather.refreshes)
    }

    @Test
    fun `network error - 42 nights are still built and weather is Error`() = runTest(main) {
        val c = TestContainer(Settings(loaded = true, place = kyiv), Instant.parse("2026-12-05T15:00:00Z"))
        c.weather.onRefresh = { WeatherState.Error("Unable to resolve host", null, R.string.plan_weather_err_offline) }
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        val ui = vm.ui.value
        assertFalse(ui.needPlace)
        assertTrue(ui.weather is WeatherState.Error)
        assertEquals(42, ui.calendar.size)
        assertFalse(ui.calendarLoading)
        // сетка Пн–Вс: первая ночь — понедельник, ночи подряд, сегодняшняя внутри
        assertEquals(DayOfWeek.MONDAY, ui.calendar.first().night.eveningDate.dayOfWeek)
        ui.calendar.zipWithNext { a, b -> assertEquals(a.night.eveningDate.plusDays(1), b.night.eveningDate) }
        assertEquals(LocalDate.of(2026, 12, 5), ui.tonightDate)
        assertTrue(ui.calendar.any { it.night.eveningDate == ui.tonightDate })
        assertTrue(ui.calendar.none { it.hasForecast })
        val tonight = assertNotNull(ui.tonight)
        assertFalse(tonight.hasForecast)
        assertTrue("цели этой ночи", tonight.topTargets.isNotEmpty())
        // пояс без прогноза — системный, место не трогаем
        assertNull(c.settings.settings.value.place!!.zoneId)
    }

    @Test
    fun `with the Kyiv forecast tonight has forecast and zone is stored`() = runTest(main) {
        val now = Instant.parse("2026-12-05T15:00:00Z")
        val c = TestContainer(Settings(loaded = true, place = kyiv), now)
        val forecast = OpenMeteo.parse(fixture, now)
        c.weather.onRefresh = { WeatherState.Ready(forecast, stale = false) }
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        val ui = vm.ui.value
        val tonight = assertNotNull(ui.tonight)
        assertTrue(tonight.hasForecast)
        assertEquals(LocalDate.of(2026, 12, 5), tonight.night.eveningDate)
        assertEquals("Europe/Kyiv", ui.zone.id)
        assertEquals("Europe/Kyiv", c.settings.settings.value.place!!.zoneId)
        assertEquals(42, ui.calendar.size)
        // прогноз до 18 декабря: ночи после горизонта — без прогноза
        assertTrue(ui.calendar.any { it.hasForecast })
        assertTrue(ui.calendar.any { !it.hasForecast && it.night.eveningDate.isAfter(LocalDate.of(2026, 12, 18)) })
        assertTrue(ui.windows.all { it.end > now })

        val ics = assertNotNull(vm.icsExport())
        assertTrue(ics.text.startsWith("BEGIN:VCALENDAR\r\n"))
        assertEquals(ics.nights, Regex("BEGIN:VEVENT").findAll(ics.text).count())
    }

    @Test
    fun `next page starts six weeks later, tonight stays`() = runTest(main) {
        val c = TestContainer(Settings(loaded = true, place = kyiv), Instant.parse("2026-12-05T15:00:00Z"))
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        val first = vm.ui.value.calendar.first().night.eveningDate
        vm.showPage(1)
        advanceUntilIdle()
        assertEquals(first.plusDays(42), vm.ui.value.calendar.first().night.eveningDate)
        assertEquals(LocalDate.of(2026, 12, 5), vm.ui.value.tonight!!.night.eveningDate)
    }

    @Test
    fun `after sunrise tonight is the coming evening`() = runTest(main) {
        // 09:00 по Киеву 6 декабря: прошлая ночь закончилась, ближайшая — вечер 6-го
        val c = TestContainer(Settings(loaded = true, place = kyiv.copy(zoneId = "Europe/Kyiv")), Instant.parse("2026-12-06T07:00:00Z"))
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        assertEquals(LocalDate.of(2026, 12, 6), vm.ui.value.tonightDate)
    }

    @Test
    fun `night card shows the requested night`() = runTest(main) {
        val c = TestContainer(Settings(loaded = true, place = kyiv.copy(zoneId = "Europe/Kyiv")), Instant.parse("2026-12-05T15:00:00Z"))
        val vm = NightViewModel(c, LocalDate.of(2026, 12, 14), main)
        advanceUntilIdle()
        val n = assertNotNull(vm.ui.value.night)
        assertEquals(LocalDate.of(2026, 12, 14), n.night.eveningDate)
        assertNotNull(vm.icsExport())
    }

    @Test
    fun `bortle maps to the nearest sky brightness`() {
        assertEquals(SkyBrightness.DARK, skyBrightnessOf(1))
        assertEquals(SkyBrightness.DARK, skyBrightnessOf(2))
        assertEquals(SkyBrightness.RURAL, skyBrightnessOf(4))
        assertEquals(SkyBrightness.SUBURB, skyBrightnessOf(6))
        assertEquals(SkyBrightness.CITY, skyBrightnessOf(9))
    }
}

/** Погода без сети: [onRefresh] задаёт новое состояние. */
class TestWeather : WeatherRepository {
    private val s = MutableStateFlow<WeatherState>(WeatherState.Idle)
    override val state: StateFlow<WeatherState> = s.asStateFlow()
    var onRefresh: ((GeoLocation) -> WeatherState)? = null
    var refreshes = 0

    override suspend fun refresh(loc: GeoLocation, force: Boolean) {
        refreshes++
        onRefresh?.let { s.value = it(loc) }
    }
}

class TestSettings(initial: Settings) : SettingsRepository {
    private val s = MutableStateFlow(initial)
    override val settings: StateFlow<Settings> = s.asStateFlow()
    override suspend fun update(transform: (Settings) -> Settings) = s.update(transform)
}

class TestJournal(initial: List<JournalEntry> = emptyList()) : JournalRepository {
    override val entries: StateFlow<List<JournalEntry>> = MutableStateFlow(initial)
    override suspend fun add(e: JournalEntry) = Unit
    override suspend fun update(e: JournalEntry) = Unit
    override suspend fun delete(id: String) = Unit
    override suspend fun exportTo(out: OutputStream) = Unit
    override suspend fun importFrom(input: InputStream): Result<Int> = Result.success(0)
}

/** Контейнер для ViewModel-тестов: всё в памяти, камер нет (берутся пресеты объективов). */
class TestContainer(settings: Settings, now: Instant) : AppContainer {
    override val appScope: CoroutineScope = CoroutineScope(SupervisorJob())
    override val clock: Clock = Clock { now }
    override val settings = TestSettings(settings)
    override val weather = TestWeather()
    override val journal: JournalRepository = TestJournal()
    override val catalog: Catalog = Catalog.default
    override val location: LocationRepository = object : LocationRepository {
        override suspend fun locate(timeoutMs: Long): Result<Place> = Result.failure(SecurityException("test"))
        override fun hasPermission(): Boolean = false
    }
    override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
        override suspend fun read(): List<CameraHardware> = emptyList()
    }
    override val exposureTester: ExposureTester = object : ExposureTester {
        override suspend fun run(target: CameraHardware, exposureNs: Long, iso: Int) = ProbeResult(ok = false, requestedNs = exposureNs, actualNs = null, iso = null, elapsedMs = 0, message = "test")
    }
    override val orientation: OrientationSource = object : OrientationSource {
        override val available = false
        override val hasCompass = false
        override fun samples() = emptyFlow<OrientationSample>()
    }
    override fun newManualCamera(): ManualCamera = error("not used in plan tests")
    override val sessionsDir: File = File("build/tmp/sessions-test")
}
