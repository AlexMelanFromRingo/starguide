package starguide.app.camera

import android.os.StatFs
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import starguide.app.AppContainer
import starguide.app.data.CameraHardware
import starguide.app.data.CameraLenses
import starguide.app.sky.SkyTarget
import starguide.core.catalog.CatalogHit
import starguide.core.optics.CameraLens
import starguide.core.optics.ExposureAdvisor
import starguide.core.optics.ExposurePlan
import starguide.core.optics.SkyBrightness
import starguide.core.sky.SkyModel
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.abs

/** Состояние живого сложения. [preview] — растянутый ARGB превью стека ([previewW]×[previewH]). */
data class LiveUi(
    val accepted: Int = 0,
    val rejected: Int = 0,
    val exposureS: Double = 0.0,
    val lastReject: String? = null,
    val preview: IntArray? = null,
    val previewW: Int = 0,
    val previewH: Int = 0,
    val saving: Boolean = false,
)

sealed interface SeriesState {
    data object Idle : SeriesState
    data class Live(val live: LiveUi) : SeriesState
    /** Живое сложение сохранено. [journalFailed] — как у [Done]: результат в галерее, но запись в журнал не удалась. */
    data class LiveDone(val frames: Int, val exposureS: Double, val jpegUri: String?, val tiffUri: String?, val journalFailed: Boolean = false) : SeriesState
    data object Running : SeriesState
    data class AwaitDarks(val info: CaptureSessionInfo) : SeriesState
    /**
     * Серия закончена, кадры на диске. [journalFailed] — запись в журнал не удалась (например, память заполнена):
     * экран говорит об этом, но серия всё равно готова к сложению.
     */
    data class Done(val info: CaptureSessionInfo, val cancelled: Boolean, val journalFailed: Boolean = false) : SeriesState
    data class Failed(val message: String) : SeriesState
}

/** Фокус: идёт ли блокировка автофокусом и чем кончилась. */
enum class FocusLockState { NONE, RUNNING, LOCKED, FAILED }

data class CaptureUi(
    val loading: Boolean = true,
    val lenses: List<CameraLens> = emptyList(),
    val lens: CameraLens? = null,
    val settings: CaptureSettings? = null,
    val target: SkyTarget? = null,
    val plan: ExposurePlan? = null,
    val series: SeriesState = SeriesState.Idle,
    val freeBytes: Long = Long.MAX_VALUE,
    /** Сколько занимают временные копии RAW всех сессий ([starguide.app.data.SessionStore]). */
    val rawCopiesBytes: Long = 0,
    val focusLock: FocusLockState = FocusLockState.NONE,
)

/**
 * Экран съёмки. Поток: главный — состояние экрана, открытие/закрытие камеры (по одному: прежнее открытие отменяется,
 * [openMutex] не даёт двум `open()` идти одновременно); [AppContainer.io] — серия (`camera.capture`) и запись файлов.
 * Во время серии ([busy]) настройки и камера не меняются: тёмные кадры снимаются с настройками светлых из сессии,
 * а потеря поверхности превью (пересоздание Activity) серию не обрывает — после серии камера открывается заново на
 * текущей поверхности.
 */
class CaptureViewModel(
    private val container: AppContainer,
    targetId: String?,
    private val baseDir: File,
    /** Монотонное время для окна повторного открытия (подменяется в тестах). */
    private val nanoTime: () -> Long = System::nanoTime,
) : ViewModel() {
    private val _ui = MutableStateFlow(CaptureUi(target = SkyTarget.resolve(container.catalog, targetId)))
    val ui: StateFlow<CaptureUi> = _ui
    val camera: ManualCamera = container.newManualCamera()
    private val io = container.io
    private var hardware: Map<String, CameraHardware> = emptyMap()
    private var mainEquiv: Double? = null
    private var surface: Surface? = null

    /** Что открыто (объектив/форматы/режим/поверхность); null — камеру надо (пере)открыть при первой возможности. */
    private var openedKey: String? = null
    private var openJob: Job? = null
    private val openMutex = Mutex()
    private var retryJob: Job? = null

    /** Начало окна повторной попытки (System.nanoTime конца открытия; [OPENING] — открытие идёт); null — повтора не будет. */
    private var retryFrom: Long? = null
    private var job: Job? = null

    /** Сессия текущей серии (закреплена в [AppContainer.sessions] до конца серии, включая тёмные кадры). */
    private var activeSession: String? = null
    @Volatile private var cancelRequested = false
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    init {
        viewModelScope.launch {
            val hw = runCatching { container.cameraHardware.read() }.getOrDefault(emptyList())
            hardware = hw.associateBy { it.id }
            mainEquiv = CameraLenses.main(hw)?.equiv35mm
            val lenses = CameraLenses.lenses(hw)
            val saved = container.settings.settings.value.captureLensId
            val lens = lenses.firstOrNull { it.id == saved } ?: pickDefault(lenses)
            val (free, raw) = withContext(io) { storage() }
            _ui.update { it.copy(loading = false, lenses = lenses, lens = lens, freeBytes = free, rawCopiesBytes = raw) }
            lens?.let { selectLens(it, recommend = true) }
        }
        // подписка без таймеров: просыпается только при смене состояния камеры
        viewModelScope.launch { camera.state.collect { if (it is CamState.Error) onCameraError() } }
    }

    /** Идёт серия, живое сложение или ожидание тёмных кадров: камера занята, настройки не меняются. */
    private fun busy(s: SeriesState = _ui.value.series) = s is SeriesState.Running || s is SeriesState.Live || s is SeriesState.AwaitDarks

    private fun pickDefault(lenses: List<CameraLens>): CameraLens? {
        val t = _ui.value.target
        val manual = lenses.filter { it.supportsManual }.ifEmpty { lenses }
        val dso = (t as? SkyTarget.Dso)?.dso
        return if (dso != null && manual.isNotEmpty()) ExposureAdvisor.bestLens(manual, dso) else manual.minByOrNull { abs(it.zoomFactor - 1.0) }
    }

    fun selectLens(lens: CameraLens, recommend: Boolean = false) {
        if (busy()) return
        val prev = _ui.value.settings
        val base = prev?.copy(lensId = lens.id, raw = prev.raw && lens.supportsRaw) ?: CaptureSettings(lensId = lens.id, exposureS = 10.0, iso = 1600, frames = 30, raw = lens.supportsRaw, jpeg = true)
        _ui.update { it.copy(lens = lens, settings = base) }
        viewModelScope.launch { container.settings.update { it.copy(captureLensId = lens.id) } }
        if (recommend || prev == null) recommend() else clampToLens()
        reopen()
    }

    private fun targetDec(): Double {
        val place = container.settings.settings.value.place
        return when (val t = _ui.value.target) {
            is SkyTarget.Dso -> t.dso.decDeg
            is SkyTarget.StarT -> t.star.decDeg
            is SkyTarget.Con -> t.con.labelDecDeg
            is SkyTarget.BodyT -> place?.let { SkyModel(it.location).body(t.body, container.clock.now()).decDeg } ?: 0.0
            null -> 0.0
        }
    }

    fun recommend() {
        if (busy()) return
        val lens = _ui.value.lens ?: return
        val s = _ui.value.settings ?: return
        val bortle = container.settings.settings.value.skyBortle
        val sky = SkyBrightness.entries.minBy { abs(it.bortle - bortle) }
        val plan = ExposureAdvisor.plan(lens, targetDec(), sky, 10.0)
        val mode = if (plan.liveStackingRecommended) CaptureMode.LIVE else CaptureMode.SERIES
        val next = s.copy(exposureS = plan.recommendedS, iso = plan.iso, frames = plan.frames.coerceIn(1, 300), mode = mode)
        _ui.update { it.copy(plan = plan, settings = next) }
        if (mode != s.mode) reopen()
    }

    private fun clampToLens() {
        val lens = _ui.value.lens ?: return
        val s = _ui.value.settings ?: return
        _ui.update { it.copy(settings = s.copy(exposureS = s.exposureS.coerceIn(lens.exposureMinS, lens.exposureMaxS), iso = s.iso.coerceIn(lens.isoMin, lens.isoMax))) }
    }

    /** Правка настроек. Во время серии не принимается: камера снимает с настройками, зафиксированными в сессии. */
    fun update(f: (CaptureSettings) -> CaptureSettings) {
        if (busy()) return
        val s = _ui.value.settings ?: return
        val next = f(s)
        _ui.update { it.copy(settings = next) }
        clampToLens()
        if (next.raw != s.raw || next.jpeg != s.jpeg || next.mode != s.mode) reopen()
        else if (next.focusInfinity != s.focusInfinity || next.focusDiopters != s.focusDiopters) camera.updatePreview(_ui.value.settings ?: next)
    }

    /**
     * Поверхность превью появилась или исчезла (TextureView; при пересоздании Activity — исчезла и пришла новая).
     * Во время серии камера не закрывается: кадры идут в ImageReader, превью не нужно, — серия продолжается, а
     * после неё камера откроется на текущей поверхности ([afterSeries]).
     */
    fun onSurface(s: Surface?) {
        if (s === surface) return
        surface = s
        openedKey = null
        if (s == null) {
            if (busy()) return
            openJob?.cancel()
            retryJob?.cancel()
            camera.close()
        } else {
            reopen()
        }
    }

    /** [retry] — это повторная попытка: после неё повторов больше нет. */
    private fun reopen(retry: Boolean = false) {
        val s = surface ?: return
        val settings = _ui.value.settings ?: return
        val hw = hardware[settings.lensId] ?: return
        if (busy()) return
        val key = "${hw.id}/${settings.raw}/${settings.jpeg}/${settings.mode}/${System.identityHashCode(s)}"
        if (key == openedKey) return
        openedKey = key
        retryJob?.cancel()
        // прежнее открытие (быстрая смена объектива) отменяется и дожидается: два open() одновременно не идут
        val prev = openJob
        prev?.cancel()
        openJob = viewModelScope.launch {
            prev?.cancelAndJoin()
            retryFrom = if (retry) null else OPENING
            openMutex.withLock { camera.open(hw, s, null, settings, mainEquiv) }
            if (retryFrom == OPENING) retryFrom = nanoTime()
        }
    }

    /**
     * Камеру мог ещё держать предыдущий экран (CameraX в «Небе»): ошибка открытия или отключение в первые 2 с после
     * него — одна повторная попытка через 600 мс.
     */
    private fun onCameraError() {
        val from = retryFrom ?: return
        if (from != OPENING && nanoTime() - from > RETRY_WINDOW_MS * 1_000_000) return
        retryFrom = null
        if (busy() || surface == null) return
        retryJob?.cancel()
        retryJob = viewModelScope.launch {
            delay(RETRY_DELAY_MS)
            retryJob = null
            openedKey = null
            reopen(retry = true)
        }
    }

    /**
     * После серии (живого сложения, тёмных кадров): если поверхность сменилась или серия оборвалась сбоем — открыть
     * камеру заново на текущей поверхности; если поверхности нет (ушли с экрана) — закрыть.
     */
    private fun afterSeries() {
        if (busy()) return
        activeSession?.let(container.sessions::unpin)
        activeSession = null
        if (surface == null) {
            openJob?.cancel()
            retryJob?.cancel()
            camera.close()
            openedKey = null
        } else {
            reopen()
        }
    }

    fun start(orientation: FloatArray?) {
        if (job?.isActive == true || busy()) return
        val settings = _ui.value.settings ?: return
        val lens = _ui.value.lens ?: return
        cancelRequested = false
        val now = container.clock.now()
        val id = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(now)
        val place = container.settings.settings.value.place?.location?.rounded()
        var info = CaptureSessionInfo(
            id = id, startedAtMs = now.toEpochMilli(), settings = settings, targetId = _ui.value.target?.id,
            lensLabel = lens.label, focalMm = lens.focalMm, latRounded = place?.latDeg, lonRounded = place?.lonDeg,
            orientation = orientation?.toList().orEmpty(),
        )
        val dir = File(baseDir, id)
        // снимаемую сессию не удалят ни кнопка «Удалить копии», ни уборка
        container.sessions.pin(id)
        activeSession = id
        _ui.update { it.copy(series = SeriesState.Running) }
        job = viewModelScope.launch {
            try {
                // кадры (DNG/RAW/JPEG — десятки МБ) и session.json пишутся не в главном потоке
                withContext(io) {
                    camera.capture(settings, id, dir, 0, settings.frames, false, { cancelRequested }) { f ->
                        info = info.copy(frames = info.frames + f)
                        save(dir, info)
                    }
                }
                if (cancelRequested) finish(dir, info, cancelled = true)
                else if (settings.darkFrames > 0) _ui.update { it.copy(series = SeriesState.AwaitDarks(info)) }
                else finish(dir, info, cancelled = false)
            } catch (e: Exception) {
                // настоящая отмена (экран закрыт) — не сбой серии; тайм-аут или сбой камеры — сбой
                currentCoroutineContext().ensureActive()
                withContext(io) { save(dir, info.copy(error = e.message)) }
                failed(e)
            } finally {
                afterSeries()
            }
        }
    }

    /** Серия оборвалась сбоем: камеру — заново (новые сессия и ImageReader), на экране — ошибка. */
    private fun failed(e: Throwable) {
        openedKey = null
        _ui.update { it.copy(series = SeriesState.Failed(e.message ?: e.javaClass.simpleName)) }
    }

    /** Тёмные кадры — с выдержкой, ISO, объективом и фокусом светлых кадров этой сессии, а не с текущих настроек экрана. */
    fun captureDarks() {
        val st = _ui.value.series as? SeriesState.AwaitDarks ?: return
        if (job?.isActive == true) return
        var info = st.info
        val settings = info.settings
        val dir = File(baseDir, info.id)
        cancelRequested = false
        _ui.update { it.copy(series = SeriesState.Running) }
        job = viewModelScope.launch {
            try {
                withContext(io) {
                    camera.capture(settings.copy(delayS = 0), info.id, dir, info.frames.size, settings.darkFrames, true, { cancelRequested }) { f ->
                        info = info.copy(frames = info.frames + f)
                        save(dir, info)
                    }
                }
                finish(dir, info, cancelled = false)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                failed(e)
            } finally {
                afterSeries()
            }
        }
    }

    fun skipDarks() {
        val st = _ui.value.series as? SeriesState.AwaitDarks ?: return
        if (job?.isActive == true) return
        job = viewModelScope.launch {
            try {
                finish(File(baseDir, st.info.id), st.info, cancelled = false)
            } finally {
                afterSeries()
            }
        }
    }

    fun cancel() {
        cancelRequested = true
    }

    @Volatile private var liveSave = true

    /** Живое сложение: кадры с камеры → LiveStacker; превью обновляется раз в ~2 с. */
    fun startLive() {
        if (job?.isActive == true || busy()) return
        val settings = _ui.value.settings?.copy(mode = CaptureMode.LIVE) ?: return
        val lens = _ui.value.lens ?: return
        cancelRequested = false
        liveSave = true
        val started = container.clock.now()
        val id = "live-" + DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(started)
        _ui.update { it.copy(series = SeriesState.Live(LiveUi())) }
        job = viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            var stacker: starguide.core.stack.LiveStacker? = null
            var lastPreview = 0L
            var exposureNs = 0L
            try {
                camera.live(settings, { cancelRequested }) { img, meta ->
                    val st = stacker ?: starguide.core.stack.LiveStacker(img.width, img.height, img.channels).also { stacker = it }
                    val r = runCatching { st.add(img) }.getOrElse { starguide.core.stack.LiveFrameResult.Rejected(it.message ?: "error", starguide.core.stack.LiveRejectKind.INVALID) }
                    if (r is starguide.core.stack.LiveFrameResult.Accepted) exposureNs += meta.exposureNs ?: (settings.exposureS * 1e9).toLong()
                    val now = System.currentTimeMillis()
                    var prev: starguide.core.image.FloatImage? = null
                    if (st.acceptedCount > 0 && now - lastPreview > 2_000) {
                        lastPreview = now
                        prev = starguide.core.image.Stretch.auto(st.preview(1024))
                    }
                    _ui.update { u ->
                        val cur = (u.series as? SeriesState.Live)?.live ?: LiveUi()
                        u.copy(series = SeriesState.Live(cur.copy(
                            accepted = st.acceptedCount, rejected = st.rejectedCount, exposureS = exposureNs / 1e9,
                            lastReject = (r as? starguide.core.stack.LiveFrameResult.Rejected)?.reason ?: cur.lastReject,
                            preview = prev?.toArgb() ?: cur.preview, previewW = prev?.width ?: cur.previewW, previewH = prev?.height ?: cur.previewH,
                        )))
                    }
                }
                val st = stacker
                if (!liveSave || st == null || st.acceptedCount == 0) {
                    _ui.update { it.copy(series = if (liveSave) SeriesState.Failed(NOTHING_STACKED) else SeriesState.Idle) }
                    return@launch
                }
                _ui.update { u -> u.copy(series = SeriesState.Live(((u.series as? SeriesState.Live)?.live ?: LiveUi()).copy(saving = true))) }
                val result = st.snapshot()
                val tiff = runCatching { container.media.saveTiff(id, "SG_$id", result) }.getOrNull()
                val jpeg = runCatching { container.media.saveStretchedJpeg(id, "SG_$id", result) }.getOrNull()
                val place = container.settings.settings.value.place?.location?.rounded()
                val journaled = try {
                    container.journal.add(
                        starguide.core.journal.JournalEntry(
                            id = id, createdAt = container.clock.now().toEpochMilli(), observedAt = started.toEpochMilli(),
                            title = _ui.value.target?.title ?: lens.label, targetIds = listOfNotNull(_ui.value.target?.id),
                            lensLabel = lens.label, focalMm = lens.focalMm, exposureS = settings.exposureS, iso = settings.iso,
                            frames = st.acceptedCount, totalIntegrationS = exposureNs / 1e9, latRounded = place?.latDeg, lonRounded = place?.lonDeg,
                            bortle = container.settings.settings.value.skyBortle, photoUris = listOfNotNull(jpeg, tiff), source = "live",
                        ),
                    )
                    true
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // память заполнена и т. п.: результат уже в галерее — предупреждение, а не провал
                    false
                }
                _ui.update { it.copy(series = SeriesState.LiveDone(st.acceptedCount, exposureNs / 1e9, jpeg, tiff, journalFailed = !journaled)) }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                withContext(kotlinx.coroutines.Dispatchers.Main) { failed(e) }
            } finally {
                // состояние камеры и поверхности — в главном потоке
                viewModelScope.launch { afterSeries() }
            }
        }
    }

    /** Остановить живое сложение: [save] — сохранить результат, иначе отбросить. */
    fun stopLive(save: Boolean) {
        liveSave = save
        cancelRequested = true
    }

    fun lockFocus() {
        if (busy()) return
        val s = _ui.value.settings ?: return
        _ui.update { it.copy(focusLock = FocusLockState.RUNNING) }
        viewModelScope.launch {
            val ok = runCatching { camera.focusLock(s) }.getOrDefault(false)
            if (ok) _ui.update { it.copy(focusLock = FocusLockState.LOCKED, settings = it.settings?.copy(afLock = true)) }
            else _ui.update { it.copy(focusLock = FocusLockState.FAILED) }
        }
    }

    fun reset() {
        if (busy()) return
        _ui.update { it.copy(series = SeriesState.Idle) }
        viewModelScope.launch { refreshStorage() }
    }

    /** Удалить временные копии RAW всех сессий, кроме снимаемой сейчас (кадры в галерее остаются). */
    fun deleteRawCopies() {
        viewModelScope.launch {
            withContext(io) { runCatching { container.sessions.deleteAll() } }
            refreshStorage()
        }
    }

    private suspend fun refreshStorage() {
        val (free, raw) = withContext(io) { storage() }
        _ui.update { it.copy(freeBytes = free, rawCopiesBytes = raw) }
    }

    /** Свободное место и размер копий RAW (в фоновом потоке). */
    private fun storage(): Pair<Long, Long> = freeSpace() to runCatching { container.sessions.totalBytes() }.getOrDefault(0L)

    /**
     * Конец серии. Не бросает (кроме отмены корутины): кадры уже на диске, поэтому ошибка записи в журнал
     * (память заполнена и т. п.) — не провал серии, а предупреждение в [SeriesState.Done.journalFailed].
     * session.json пишется до журнала и с completed = true при любом исходе записи в журнал.
     */
    private suspend fun finish(dir: File, info0: CaptureSessionInfo, cancelled: Boolean) {
        val info = info0.copy(completed = !cancelled, cancelled = cancelled)
        withContext(io) { save(dir, info) }
        val journalOk = try {
            onSessionFinished(info)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        val (free, raw) = withContext(io) { storage() }
        _ui.update { it.copy(series = SeriesState.Done(info, cancelled, journalFailed = !journalOk), freeBytes = free, rawCopiesBytes = raw) }
    }

    /** Точка расширения: запись в журнал (подключается, когда есть репозиторий журнала). */
    private suspend fun onSessionFinished(info: CaptureSessionInfo) {
        container.onCaptureFinished(info)
    }

    /** session.json (через временный файл). Ошибка записи (нет места) не прерывает серию: кадры важнее метаданных. */
    private fun save(dir: File, info: CaptureSessionInfo): Boolean = runCatching {
        dir.mkdirs()
        val tmp = File(dir, "session.json.tmp")
        tmp.writeText(json.encodeToString(CaptureSessionInfo.serializer(), info))
        val target = File(dir, "session.json")
        tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))
    }.getOrDefault(false)

    private fun freeSpace(): Long = runCatching { StatFs(baseDir.apply { mkdirs() }.path).availableBytes }.getOrDefault(Long.MAX_VALUE)

    override fun onCleared() {
        cancelRequested = true
        activeSession?.let(container.sessions::unpin)
        camera.close()
    }

    companion object {
        /** Маркер «ничего не сложилось» — экран показывает локализованный текст. */
        const val NOTHING_STACKED = "\u0000nothing"

        /** Окно после открытия, в котором ошибка камеры даёт одну повторную попытку, и пауза перед ней. */
        const val RETRY_WINDOW_MS = 2_000L
        const val RETRY_DELAY_MS = 600L
        private const val OPENING = Long.MIN_VALUE

        fun sessionsDir(filesDir: File) = File(filesDir, "sessions")
        fun hitTitle(h: CatalogHit) = h.title
        fun now(): Instant = Instant.now()
    }
}
