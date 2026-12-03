package starguide.app.camera

import android.os.StatFs
import android.view.Surface
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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

sealed interface SeriesState {
    data object Idle : SeriesState
    data object Running : SeriesState
    data class AwaitDarks(val info: CaptureSessionInfo) : SeriesState
    /**
     * Серия закончена, кадры на диске. [journalFailed] — запись в журнал не удалась (например, память заполнена):
     * экран говорит об этом, но серия всё равно готова к сложению.
     */
    data class Done(val info: CaptureSessionInfo, val cancelled: Boolean, val journalFailed: Boolean = false) : SeriesState
    data class Failed(val message: String) : SeriesState
}

data class CaptureUi(
    val loading: Boolean = true,
    val lenses: List<CameraLens> = emptyList(),
    val lens: CameraLens? = null,
    val settings: CaptureSettings? = null,
    val target: SkyTarget? = null,
    val plan: ExposurePlan? = null,
    val series: SeriesState = SeriesState.Idle,
    val freeBytes: Long = Long.MAX_VALUE,
)

class CaptureViewModel(private val container: AppContainer, targetId: String?, private val baseDir: File) : ViewModel() {
    private val _ui = MutableStateFlow(CaptureUi(target = SkyTarget.resolve(container.catalog, targetId)))
    val ui: StateFlow<CaptureUi> = _ui
    val camera: ManualCamera = container.newManualCamera()
    private var hardware: Map<String, CameraHardware> = emptyMap()
    private var mainEquiv: Double? = null
    private var surface: Surface? = null
    private var openedKey: String? = null
    private var job: Job? = null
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
            _ui.update { it.copy(loading = false, lenses = lenses, lens = lens, freeBytes = freeSpace()) }
            lens?.let { selectLens(it, recommend = true) }
        }
    }

    private fun pickDefault(lenses: List<CameraLens>): CameraLens? {
        val t = _ui.value.target
        val manual = lenses.filter { it.supportsManual }.ifEmpty { lenses }
        val dso = (t as? SkyTarget.Dso)?.dso
        return if (dso != null && manual.isNotEmpty()) ExposureAdvisor.bestLens(manual, dso) else manual.minByOrNull { abs(it.zoomFactor - 1.0) }
    }

    fun selectLens(lens: CameraLens, recommend: Boolean = false) {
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
        val lens = _ui.value.lens ?: return
        val s = _ui.value.settings ?: return
        val bortle = container.settings.settings.value.skyBortle
        val sky = SkyBrightness.entries.minBy { abs(it.bortle - bortle) }
        val plan = ExposureAdvisor.plan(lens, targetDec(), sky, 10.0)
        _ui.update { it.copy(plan = plan, settings = s.copy(exposureS = plan.recommendedS, iso = plan.iso, frames = plan.frames.coerceIn(1, 300))) }
    }

    private fun clampToLens() {
        val lens = _ui.value.lens ?: return
        val s = _ui.value.settings ?: return
        _ui.update { it.copy(settings = s.copy(exposureS = s.exposureS.coerceIn(lens.exposureMinS, lens.exposureMaxS), iso = s.iso.coerceIn(lens.isoMin, lens.isoMax))) }
    }

    fun update(f: (CaptureSettings) -> CaptureSettings) {
        val s = _ui.value.settings ?: return
        val next = f(s)
        _ui.update { it.copy(settings = next) }
        clampToLens()
        if (next.raw != s.raw || next.jpeg != s.jpeg) reopen()
        else if (next.focusInfinity != s.focusInfinity || next.focusDiopters != s.focusDiopters) (camera as? Camera2ManualCamera)?.updatePreview(next)
    }

    fun onSurface(s: Surface?) {
        surface = s
        if (s == null) {
            camera.close()
            openedKey = null
        } else {
            reopen()
        }
    }

    private fun reopen() {
        val s = surface ?: return
        val settings = _ui.value.settings ?: return
        val hw = hardware[settings.lensId] ?: return
        val key = "${hw.id}/${settings.raw}/${settings.jpeg}/${System.identityHashCode(s)}"
        if (key == openedKey || _ui.value.series is SeriesState.Running) return
        openedKey = key
        viewModelScope.launch { camera.open(hw, s, null, settings, mainEquiv) }
    }

    fun start(orientation: FloatArray?) {
        if (job?.isActive == true) return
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
        _ui.update { it.copy(series = SeriesState.Running) }
        job = viewModelScope.launch {
            try {
                camera.capture(settings, id, dir, 0, settings.frames, false, { cancelRequested }) { f ->
                    info = info.copy(frames = info.frames + f)
                    save(dir, info)
                }
                if (cancelRequested) finish(dir, info, cancelled = true)
                else if (settings.darkFrames > 0) _ui.update { it.copy(series = SeriesState.AwaitDarks(info)) }
                else finish(dir, info, cancelled = false)
            } catch (e: Exception) {
                save(dir, info.copy(error = e.message))
                _ui.update { it.copy(series = SeriesState.Failed(e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun captureDarks() {
        val st = _ui.value.series as? SeriesState.AwaitDarks ?: return
        val settings = _ui.value.settings ?: return
        var info = st.info
        val dir = File(baseDir, info.id)
        cancelRequested = false
        _ui.update { it.copy(series = SeriesState.Running) }
        job = viewModelScope.launch {
            try {
                camera.capture(settings.copy(delayS = 0), info.id, dir, info.frames.size, settings.darkFrames, true, { cancelRequested }) { f ->
                    info = info.copy(frames = info.frames + f)
                    save(dir, info)
                }
                finish(dir, info, cancelled = false)
            } catch (e: Exception) {
                _ui.update { it.copy(series = SeriesState.Failed(e.message ?: e.javaClass.simpleName)) }
            }
        }
    }

    fun skipDarks() {
        val st = _ui.value.series as? SeriesState.AwaitDarks ?: return
        viewModelScope.launch { finish(File(baseDir, st.info.id), st.info, cancelled = false) }
    }

    fun cancel() {
        cancelRequested = true
    }

    fun reset() = _ui.update { it.copy(series = SeriesState.Idle, freeBytes = freeSpace()) }

    /**
     * Конец серии. Не бросает (кроме отмены корутины): кадры уже на диске, поэтому ошибка записи в журнал
     * (память заполнена и т. п.) — не провал серии, а предупреждение в [SeriesState.Done.journalFailed].
     * session.json пишется до журнала и с completed = true при любом исходе записи в журнал.
     */
    private suspend fun finish(dir: File, info0: CaptureSessionInfo, cancelled: Boolean) {
        val info = info0.copy(completed = !cancelled, cancelled = cancelled)
        save(dir, info)
        val journalOk = try {
            onSessionFinished(info)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        _ui.update { it.copy(series = SeriesState.Done(info, cancelled, journalFailed = !journalOk), freeBytes = freeSpace()) }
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
        camera.close()
    }

    companion object {
        fun sessionsDir(filesDir: File) = File(filesDir, "sessions")
        fun hitTitle(h: CatalogHit) = h.title
        fun now(): Instant = Instant.now()
    }
}
