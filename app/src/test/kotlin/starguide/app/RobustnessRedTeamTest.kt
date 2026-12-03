package starguide.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.atlas.BestNights
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.app.data.CameraLenses
import starguide.app.data.Clock
import starguide.app.data.DataStoreSettingsRepository
import starguide.app.data.FileJournalRepository
import starguide.app.data.JournalRepository
import starguide.app.data.JournalWarning
import starguide.app.data.OpenMeteoWeatherRepository
import starguide.app.data.Settings
import starguide.app.data.WeatherState
import starguide.app.plan.PlanCalc
import starguide.app.plan.PlanInputs
import starguide.app.plan.PlanViewModel
import starguide.app.settings.parseCoordinate
import starguide.app.sky.SkyTarget
import starguide.app.sky.SkyViewModel
import starguide.app.sky.enu
import starguide.core.catalog.Catalog
import starguide.core.guide.Orientation
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import starguide.core.math.Spherical
import starguide.core.optics.CameraLens
import starguide.core.optics.SkyBrightness
import starguide.core.plan.Target
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.time.Duration.Companion.minutes

/**
 * Красная команда: устойчивость моделей экранов и репозиториев к необычным, но реальным условиям.
 * Каждый тест здесь падает на текущем коде и описывает ожидаемое поведение.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RobustnessRedTeamTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var main: TestDispatcher
    private var langBefore: Lang = L10n.lang

    @Before
    fun setUp() {
        main = StandardTestDispatcher()
        Dispatchers.setMain(main)
        PlanCalc.clearCache()
        langBefore = L10n.lang
        L10n.lang = Lang.EN
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        PlanCalc.clearCache()
        L10n.lang = langBefore
    }

    // ---------- Камеры: фокусное 0, матрица 0×0 ----------

    private fun hw(focal: Float = 6.3f, w: Float? = 9.8f, h: Float? = 7.4f, id: String = "0") = CameraHardware(
        id = id, physicalOf = null, openable = true, facingBack = true, hardwareLevel = "FULL",
        focalLengthsMm = listOf(focal), apertures = listOf(1.8f), sensorWidthMm = w, sensorHeightMm = h,
        pixelArray = null, pixelArrayMaxRes = null, jpegMax = android.util.Size(4000, 3000), yuvMax = null, rawMax = null,
        isoMin = 50, isoMax = 3200, maxAnalogIso = null, exposureMinNs = 100_000L, exposureMaxNs = 30_000_000_000L,
        maxFrameDurationNs = null, manualSensor = true, raw = true, manualPostProcessing = true, burst = true,
        logicalMulti = false, physicalIds = emptyList(), zoomRatioMin = null, zoomRatioMax = null,
        minFocusDistanceDiopters = null, hyperfocalDiopters = null, focusCalibration = null,
        noiseReductionOff = true, oisAvailable = false, cfa = null, whiteLevel = null,
    )

    private fun containerWith(cams: List<CameraHardware>) = object : TestContainer() {
        override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
            override suspend fun read(): List<CameraHardware> = cams
        }
    }

    /** Камера с фокусным 0 (внешняя/виртуальная): ЭФР 0 → zoom = 0/0 = NaN → NaN.roundToInt() бросает. */
    @Test
    fun `camera - focal length 0 does not crash lens list`() {
        val r = runCatching { CameraLenses.lenses(listOf(hw(focal = 0f))) }
        assertTrue("CameraLenses.lenses бросил ${r.exceptionOrNull()}", r.isSuccess)
    }

    /** Матрица 0×0 мм: ЭФР = ∞ → zoom = ∞/∞ = NaN → то же исключение. */
    @Test
    fun `camera - zero-size sensor does not crash lens list`() {
        val r = runCatching { CameraLenses.lenses(listOf(hw(w = 0f, h = 0f))) }
        assertTrue("CameraLenses.lenses бросил ${r.exceptionOrNull()}", r.isSuccess)
    }

    /**
     * Экран «План» строит входы через CameraLenses.lenses внутри combine без try: исключение выходит из viewModelScope
     * (на устройстве — падение приложения). Ожидается календарь на 42 ночи с объективами по умолчанию.
     */
    @Test
    fun `plan - camera with focal length 0 still gives a calendar`() = runTest(main) {
        val c = containerWith(listOf(hw(focal = 0f)))
        val vm = PlanViewModel(c, main)
        advanceUntilIdle()
        assertEquals(42, vm.ui.value.calendar.size)
    }

    /**
     * Экран «Небо»: поле зрения основной камеры с фокусным 0 — 180°, Projection.focalPxForView требует (0°, 180°)
     * и бросает в recompute() внутри viewModelScope.launch — падение экрана AR.
     */
    @Test
    fun `sky - main camera with focal length 0 does not crash AR`() = runTest(main) {
        val c = containerWith(listOf(hw(focal = 0f)))
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = main, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        assertNotNull(vm.live.value.cam)
    }

    /** То же для матрицы 0×0 мм: поле 0° → require падает. */
    @Test
    fun `sky - main camera with zero-size sensor does not crash AR`() = runTest(main) {
        val c = containerWith(listOf(hw(w = 0f, h = 0f)))
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = main, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        assertNotNull(vm.live.value.cam)
    }

    // ---------- Настройки (DataStore) ----------

    private class MemoryPrefs(initial: Preferences) : DataStore<Preferences> {
        private val state = MutableStateFlow(initial)
        override val data: Flow<Preferences> = state
        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val next = transform(state.value)
            state.value = next
            return next
        }
    }

    /**
     * В хранилище высота места = NaN (битый файл/старая версия). read() строит GeoLocation, init бросает
     * IllegalArgumentException внутри map после catch — поток настроек умирает, на устройстве исключение уходит
     * в appScope без обработчика (падение при каждом запуске). Ожидается: место без высоты или без места, loaded = true.
     */
    @Test
    fun `settings - NaN height in storage does not kill the settings flow`() {
        val errors = ArrayList<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, e -> errors += e })
        val store = MemoryPrefs(
            preferencesOf(doublePreferencesKey("lat") to 50.45, doublePreferencesKey("lon") to 30.52, doublePreferencesKey("height") to Double.NaN),
        )
        val repo = DataStoreSettingsRepository(store, scope)
        assertTrue("исключение в потоке настроек: $errors", errors.isEmpty())
        assertTrue("настройки так и не загрузились", repo.settings.value.loaded)
    }

    /** fov_scale = NaN в хранилище: coerceIn(0.7, 1.3) пропускает NaN. */
    @Test
    fun `settings - NaN fov scale in storage is clamped`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val store = MemoryPrefs(preferencesOf(doublePreferencesKey("fov_scale") to Double.NaN))
        val repo = DataStoreSettingsRepository(store, scope)
        val v = repo.settings.value.fovScale
        assertTrue("fovScale = $v", v in 0.7..1.3)
    }

    /** ...и этот NaN роняет экран «Небо»: focalPxForView(require fovScale > 0) в recompute(). */
    @Test
    fun `sky - NaN fov scale from settings does not crash AR`() = runTest(main) {
        val c = TestContainer()
        c.settings.update { it.copy(fovScale = Double.NaN) }
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = main, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        assertNotNull(vm.live.value.cam)
    }

    /**
     * Поправка компаса «0,0,0,0,0,0,0,0,0» (битая строка в DataStore: принимается любые 9 чисел) — оси камеры
     * не вычисляются никогда, AR молча мёртв, а интерфейс пишет «откалибровано». Mat3.fromList отбрасывает NaN,
     * но не вырожденную матрицу. Ожидается: негодная поправка игнорируется, как NaN.
     */
    @Test
    fun `sky - degenerate stored compass correction does not silently disable AR`() = runTest(main) {
        val c = TestContainer()
        c.settings.update { it.copy(compassCorrection = List(9) { 0.0 }) }
        val vm = SkyViewModel(c, c.fakeOrientation, "M42", compute = main, refreshMs = 0)
        vm.setViewport(1080f, 2000f)
        advanceUntilIdle()
        val sky = SkyModel(c.settings.settings.value.place!!.location)
        val aa = Spherical.altAz(SkyTarget.resolve(c.catalog, "M42")!!.enu(sky, c.clock.now()))
        vm.startSensors()
        repeat(5) {
            c.fakeOrientation.emit(Orientation.rotationLookingAt(aa.altDeg, aa.azDeg))
            advanceUntilIdle()
            Thread.sleep(40)
        }
        assertNotNull("оси камеры не вычисляются при поправке из нулей", vm.live.value.axes)
    }

    // ---------- Погода ----------

    /**
     * Ответ с временем вне диапазона Instant: OpenMeteo.parse бросает DateTimeException, refresh() её не ловит
     * (контракт: «не бросает исключений»), PlanViewModel вызывает refresh в collectLatest без try — падение.
     */
    @Test
    fun `weather - garbage timestamps become Error, refresh does not throw`() = runTest {
        val body = """{"latitude":50.45,"longitude":30.52,"timezone":"Europe/Kyiv","hourly":{"time":[99999999999999999],"cloud_cover":[10]}}"""
        val repo = OpenMeteoWeatherRepository(File(tmp.root, "forecast.json"), Clock { Instant.parse("2026-12-05T15:00:00Z") }, StandardTestDispatcher(testScheduler)) { body }
        val r = runCatching { repo.refresh(GeoLocation(50.45, 30.52)) }
        assertTrue("refresh бросил ${r.exceptionOrNull()}", r.isSuccess)
        assertTrue(repo.state.value is WeatherState.Error || repo.state.value is WeatherState.Ready)
    }

    // ---------- Съёмка: диск заполнен ----------

    private class DiskFullJournal : JournalRepository {
        override val entries: StateFlow<List<JournalEntry>> = MutableStateFlow(emptyList())
        override suspend fun add(e: JournalEntry) = throw IOException("write failed: ENOSPC (No space left on device)")
        override suspend fun update(e: JournalEntry) = throw IOException("write failed: ENOSPC (No space left on device)")
        override suspend fun delete(id: String) = throw IOException("ENOSPC")
        override suspend fun exportTo(out: OutputStream) {}
        override suspend fun importFrom(input: InputStream): Result<Int> = Result.failure(IOException("ENOSPC"))
    }

    private class OneFrameCamera : ManualCamera {
        override val state: StateFlow<CamState> = MutableStateFlow(CamState.Closed)
        override suspend fun open(hw: CameraHardware, preview: android.view.Surface?, previewSize: android.util.Size?, settings: CaptureSettings, mainEquivMm: Double?) {}
        override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
            for (i in 0 until count) onFrame(CapturedFrame(startIndex + i, dark, 0L, 10_000_000_000L, 1600, jpegUri = "content://media/$i"))
        }
        override fun close() {}
    }

    private class DiskFullContainer(private val base: TestContainer, cams: List<CameraHardware>) : AppContainer by base {
        override val journal: JournalRepository = DiskFullJournal()
        override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
            override suspend fun read(): List<CameraHardware> = cams
        }
        override fun newManualCamera(): ManualCamera = OneFrameCamera()
        override suspend fun onCaptureFinished(info: CaptureSessionInfo) = super<AppContainer>.onCaptureFinished(info)
    }

    /**
     * Серия снята, тёмные кадры пропущены («Пропустить»), а память телефона заполнена (как раз после серии RAW):
     * skipDarks() запускает finish() без try, journal.add бросает IOException — необработанное исключение во
     * viewModelScope, на устройстве падение приложения. Ожидается Done (или Failed) без падения.
     */
    @Test
    fun `capture - disk full when skipping darks does not crash`() = runTest(main) {
        val c = DiskFullContainer(TestContainer(), listOf(hw()))
        val vm = CaptureViewModel(c, "M31", tmp.newFolder("sessions"))
        advanceUntilIdle()
        assertNotNull("объектив должен быть выбран", vm.ui.value.lens)
        vm.update { it.copy(frames = 2, darkFrames = 3) }
        vm.start(null)
        advanceUntilIdle()
        assertTrue("ожидание тёмных: ${vm.ui.value.series}", vm.ui.value.series is SeriesState.AwaitDarks)
        vm.skipDarks()
        advanceUntilIdle()
        val s = vm.ui.value.series
        assertTrue("серия не завершилась: $s", s is SeriesState.Done || s is SeriesState.Failed)
    }

    // ---------- Журнал: размер ----------

    /**
     * Журнал пишется без ограничения размера, а читается только до 20 МБ. После импорта двух экспортов по ~11 МБ
     * (или долгой работы) записывается файл 22 МБ; при следующем запуске он объявляется «повреждённым», убирается
     * в journal.broken-*.json, журнал пуст — и импортировать копию обратно тоже нельзя (тот же предел).
     */
    @Test
    fun `journal - a journal the app wrote itself is readable on next start`() = runTest(timeout = 3.minutes) {
        val file = File(tmp.root, "journal.json")
        val notes = "ж".repeat(4000)
        fun part(prefix: String) = JournalFile(
            entries = (0 until 1400).map { i -> JournalEntry("$prefix$i", 1_000L + i, 1_000L + i, "M31", listOf("M31"), notes = notes) },
        )
        val a = FileJournalRepository(file, this, StandardTestDispatcher(testScheduler), nowMillis = { 1L })
        assertTrue(a.importFrom(JournalCodec.encode(part("a")).byteInputStream()).isSuccess)
        assertTrue(a.importFrom(JournalCodec.encode(part("b")).byteInputStream()).isSuccess)
        assertEquals(2800, a.entries.value.size)
        val written = file.length()
        assertTrue("файл журнала записан: $written байт", written > JournalCodec.MAX_BYTES)

        val b = FileJournalRepository(file, this, StandardTestDispatcher(testScheduler), nowMillis = { 2L })
        advanceUntilIdle()
        assertNull("журнал $written байт, записанный приложением, объявлен повреждённым: ${b.warning.value}", b.warning.value as? JournalWarning.Damaged)
        assertEquals(2800, b.entries.value.size)
    }

    // ---------- Язык ----------

    /**
     * Смена языка во время расчёта календаря (SyncLanguage меняет глобальный L10n.lang в главном потоке, расчёт идёт
     * на Dispatchers.Default). PlanCalc вычисляет ключ кэша с языком на начало расчёта, а тексты берёт по мере расчёта:
     * смешанный результат кладётся в кэш под «английским» ключом и потом выдаётся при возврате на английский.
     * Переключение здесь детерминировано: на первой проверке «снята ли цель».
     */
    @Test
    fun `i18n - language switch mid-computation does not poison the plan cache`() {
        L10n.lang = Lang.EN
        val flipping = object : AbstractSet<String>() {
            var flipped = false
            override val size: Int get() = 0
            override fun iterator(): Iterator<String> = emptyList<String>().iterator()
            override fun contains(element: String): Boolean {
                if (!flipped) {
                    flipped = true
                    L10n.lang = Lang.RU
                }
                return false
            }
        }
        val inputs = PlanInputs(
            GeoLocation(50.45, 30.52), ZoneId.of("Europe/Kyiv"), null, flipping, CameraLens.FALLBACK, SkyBrightness.SUBURB, Lang.EN,
        )
        val start = LocalDate.of(2026, 12, 7)
        PlanCalc.nights(inputs, Catalog.default, start, 14)
        L10n.lang = Lang.EN // пользователь вернул английский
        val cached = PlanCalc.cached(inputs, Catalog.default, start, 14)
        assertNotNull(cached)
        val phases = cached!!.map { it.moon.phaseName }
        val en = setOf("New Moon", "First quarter", "Full Moon", "Last quarter", "Waxing crescent", "Waxing gibbous", "Waning gibbous", "Waning crescent")
        assertTrue("в «английском» кэше русские фазы: $phases", phases.all { it in en })
    }

    // ---------- Полярная ночь в карточке объекта ----------

    /**
     * Полюс в январе: Солнце весь день ниже −18°, это лучшее небо на Земле. «План» считает такую ночь тёмной
     * (NightBounds.darkStart для POLAR_NIGHT), а BestNights.night требует astroDusk/astroDawn и возвращает null:
     * у M31 на высоте ~41° круглые сутки — «нет хороших ночей за 30 дней».
     */
    @Test
    fun `atlas - best nights exist during polar night`() {
        val m31 = Catalog.default.dso("M31")!!
        val r = BestNights.find(Target.Dso(m31), GeoLocation(89.9, 0.0), ZoneId.of("UTC"), LocalDate.of(2027, 1, 5))
        assertTrue("culmination ${r.culminationDeg}, порог ${r.minAltDeg}, ночей ${r.nights.size}", r.nights.isNotEmpty())
    }

    // ---------- Ввод координат ----------

    /** Координаты из Википедии/GeoHack пишут минус как U+2212: «−33.8688» (Сидней) отвергается как неверная широта. */
    @Test
    fun `place - unicode minus sign in coordinates is accepted`() {
        assertEquals("«−33.8688» не разобрано", -33.8688, parseCoordinate("\u221233.8688", 90.0) ?: Double.NaN, 1e-9)
    }
}
