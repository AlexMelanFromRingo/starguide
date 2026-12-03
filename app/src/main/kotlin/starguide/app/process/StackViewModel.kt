package starguide.app.process

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.AppContainer
import starguide.app.R
import starguide.app.data.releaseUnused
import starguide.core.stack.StackMethod
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Сессия съёмки как источник: сколько светлых и тёмных кадров, есть ли RAW. [available] — файлы сессии на месте. */
data class SessionSummary(val id: String, val lights: Int, val darks: Int, val raw: Boolean, val available: Boolean)

/** Готовое сложение. [rejected] — отброшенные кадры (номер с 1 и причина), [entryId] — запись журнала. */
data class StackResultUi(
    val jpegUri: String,
    val tiffUri: String?,
    val used: Int,
    val total: Int,
    val rejected: List<Rejection>,
    val entryId: String?,
)

sealed interface StackRun {
    data object Idle : StackRun
    data class Running(val phase: StackPhase?, val fraction: Float, val done: Int, val count: Int) : StackRun
    data class Done(val result: StackResultUi) : StackRun
    data class Failed(val message: String) : StackRun
    data object Cancelled : StackRun
}

data class StackUi(
    val sessionId: String? = null,
    val session: SessionSummary? = null,
    val useSession: Boolean = false,
    val lights: List<String> = emptyList(),
    val darks: List<String> = emptyList(),
    val method: StackMethod = StackMethod.AUTO,
    val run: StackRun = StackRun.Idle,
    @StringRes val message: Int? = null,
) {
    /** Можно начинать: ≥ 2 светлых кадров из выбранного источника. */
    val canStart: Boolean
        get() = run !is StackRun.Running &&
            (if (useSession) (session?.available == true && session.lights >= 2) else lights.size >= 2)
}

/**
 * Экран сложения: выбор источника (сессия / Photo Picker), тёмные кадры, метод; запуск [StackWorker] как
 * уникальной работы и наблюдение за ней. Id работы, выбранные ссылки и метод хранятся в [handle] — экран переживает
 * поворот и гибель процесса; вернувшись на экран во время сложения, пользователь снова видит прогресс.
 */
@SuppressLint("StaticFieldLeak") // context — контекст приложения, не Activity
class StackViewModel(
    private val container: AppContainer,
    private val context: Context,
    private val handle: SavedStateHandle,
    sessionId: String?,
    private val workManager: WorkManager,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _ui = MutableStateFlow(
        StackUi(
            sessionId = sessionId,
            useSession = handle[KEY_USE_SESSION] ?: (sessionId != null),
            lights = handle.get<ArrayList<String>>(KEY_LIGHTS).orEmpty(),
            darks = handle.get<ArrayList<String>>(KEY_DARKS).orEmpty(),
            method = handle.get<String>(KEY_METHOD)?.let { runCatching { StackMethod.valueOf(it) }.getOrNull() } ?: StackMethod.AUTO,
        ),
    )
    val ui: StateFlow<StackUi> = _ui.asStateFlow()

    private val _preview = MutableStateFlow<ImageBitmap?>(null)

    /** Уменьшенный (≤ 1600 пикс.) результат для показа. */
    val preview: StateFlow<ImageBitmap?> = _preview.asStateFlow()

    private var observeJob: Job? = null
    private var previewFor: String? = null

    /** Ссылки последнего запущенного сложения: их права отдаёт StackWorker, когда закончит. */
    private var startedWith: Set<String> = emptySet()

    init {
        if (sessionId != null) {
            viewModelScope.launch {
                val summary = withContext(io) { summarize(sessionId) }
                _ui.update { it.copy(session = summary, useSession = it.useSession && summary.available) }
            }
        }
        val saved = handle.get<String>(KEY_WORK)?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        if (saved != null) {
            observe(saved)
        } else {
            // вернулись на экран, пока сложение идёт, — показать его
            viewModelScope.launch {
                val running = runCatching { workManager.getWorkInfosForUniqueWorkFlow(StackWorker.UNIQUE_NAME).first() }.getOrNull()
                    ?.firstOrNull { !it.state.isFinished }
                if (running != null && handle.get<String>(KEY_WORK) == null) observe(running.id)
            }
        }
    }

    fun useSession(on: Boolean) {
        handle[KEY_USE_SESSION] = on
        _ui.update { it.copy(useSession = on) }
    }

    fun addLights(uris: List<Uri>) {
        persist(uris)
        val list = (_ui.value.lights + uris.map { it.toString() }).distinct().take(MAX_FRAMES)
        handle[KEY_LIGHTS] = ArrayList(list)
        if (_ui.value.lights.size + uris.size > MAX_FRAMES) _ui.update { it.copy(message = R.string.proc_too_many) }
        _ui.update { it.copy(lights = list, useSession = if (list.isNotEmpty()) false else it.useSession) }
        if (list.isNotEmpty()) handle[KEY_USE_SESSION] = false
    }

    fun addDarks(uris: List<Uri>) {
        persist(uris)
        val list = (_ui.value.darks + uris.map { it.toString() }).distinct().take(MAX_FRAMES)
        handle[KEY_DARKS] = ArrayList(list)
        _ui.update { it.copy(darks = list) }
    }

    fun clearLights() {
        val old = _ui.value.lights
        handle[KEY_LIGHTS] = ArrayList<String>()
        _ui.update { it.copy(lights = emptyList()) }
        releaseUnused(old)
    }

    fun clearDarks() {
        val old = _ui.value.darks
        handle[KEY_DARKS] = ArrayList<String>()
        _ui.update { it.copy(darks = emptyList()) }
        releaseUnused(old)
    }

    /**
     * Отдать постоянные права на снятые с выбора ссылки, если они не нужны ни выбору, ни запущенному сложению, ни
     * журналу. Пока журнал не прочитан, ничего не отдаётся.
     */
    private fun releaseUnused(uris: Collection<String>) {
        if (uris.isEmpty() || !container.journal.loaded.value) return
        val keep = startedWith + _ui.value.lights + _ui.value.darks + starguide.app.data.journalUris(container.journal.entries.value)
        container.appScope.launch(io) { container.uriGrants.releaseUnused(uris, keep) }
    }

    override fun onCleared() {
        // экран закрыт: выбор пропал — права на не отданные в сложение ссылки больше не нужны
        releaseUnused(_ui.value.lights + _ui.value.darks)
    }

    fun setMethod(m: StackMethod) {
        handle[KEY_METHOD] = m.name
        _ui.update { it.copy(method = m) }
    }

    fun messageShown() = _ui.update { it.copy(message = null) }

    /** Запустить сложение (уникальная работа: вторая не запускается, а показывается идущая). */
    fun start() {
        val st = _ui.value
        if (!st.canStart) return
        viewModelScope.launch {
            val running = runCatching { workManager.getWorkInfosForUniqueWorkFlow(StackWorker.UNIQUE_NAME).first() }.getOrNull()
                ?.firstOrNull { !it.state.isFinished }
            if (running != null) {
                _ui.update { it.copy(message = R.string.proc_another_running) }
                observe(running.id)
                return@launch
            }
            val request = if (st.useSession && st.sessionId != null) {
                StackRequest(sessionId = st.sessionId, method = st.method.name)
            } else {
                StackRequest(lights = st.lights, darks = st.darks, method = st.method.name)
            }
            // сложение может идти после гибели процесса: постоянные права (повторный запуск — взять снова: прошлое
            // сложение их отдало); отдаст их StackWorker, когда закончит
            val inputs = request.lights + request.darks
            startedWith = inputs.toSet()
            val input = withContext(io) {
                inputs.forEach { container.uriGrants.take(it) }
                StackWorker.inputFor(context, request)
            }
            val work = OneTimeWorkRequestBuilder<StackWorker>().setInputData(input).addTag(StackWorker.UNIQUE_NAME)
                // повтор (нет foreground-сервиса из фона) — через 30 с, 60 с…; число попыток ограничивает сам StackWorker
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, StackWorker.BACKOFF_S, TimeUnit.SECONDS)
                .build()
            workManager.enqueueUniqueWork(StackWorker.UNIQUE_NAME, ExistingWorkPolicy.KEEP, work)
            observe(work.id)
        }
    }

    fun cancel() {
        handle.get<String>(KEY_WORK)?.let { runCatching { workManager.cancelWorkById(UUID.fromString(it)) } }
    }

    /** Новое сложение: забыть результат прошлого. */
    fun reset() {
        observeJob?.cancel()
        handle.remove<String>(KEY_WORK)
        previewFor = null
        _preview.value = null
        _ui.update { it.copy(run = StackRun.Idle) }
    }

    private fun observe(id: UUID) {
        handle[KEY_WORK] = id.toString()
        observeJob?.cancel()
        _ui.update { it.copy(run = StackRun.Running(null, 0f, 0, 0)) }
        observeJob = viewModelScope.launch {
            var seen = false
            // работы нет (давно удалена из базы WorkManager) — вернуться к выбору кадров
            val stale = launch {
                kotlinx.coroutines.delay(STALE_MS)
                if (!seen) reset()
            }
            workManager.getWorkInfoByIdFlow(id).collect { info ->
                if (info == null) {
                    if (seen) _ui.update { it.copy(run = StackRun.Idle) }
                    return@collect
                }
                seen = true
                stale.cancel()
                val run = toRun(info)
                _ui.update { it.copy(run = run) }
                if (run is StackRun.Done) loadPreview(run.result.jpegUri)
            }
        }
    }

    private fun toRun(info: WorkInfo): StackRun = when (info.state) {
        WorkInfo.State.ENQUEUED, WorkInfo.State.BLOCKED -> StackRun.Running(null, 0f, 0, 0)
        WorkInfo.State.RUNNING -> {
            val p = info.progress
            val phase = p.getString(StackWorker.KEY_PHASE)?.let { runCatching { StackPhase.valueOf(it) }.getOrNull() }
            StackRun.Running(phase, p.getFloat(StackWorker.KEY_FRACTION, 0f), p.getInt(StackWorker.KEY_DONE, 0), p.getInt(StackWorker.KEY_COUNT, 0))
        }
        WorkInfo.State.SUCCEEDED -> {
            val d = info.outputData
            val jpeg = d.getString(StackWorker.KEY_JPEG)
            if (jpeg == null) {
                StackRun.Failed(context.getString(R.string.proc_stack_failed))
            } else {
                StackRun.Done(
                    StackResultUi(
                        jpegUri = jpeg,
                        tiffUri = d.getString(StackWorker.KEY_TIFF),
                        used = d.getInt(StackWorker.KEY_USED, 0),
                        total = d.getInt(StackWorker.KEY_TOTAL, 0),
                        rejected = StackWorker.decodeRejected(d.getString(StackWorker.KEY_REJECTED)),
                        entryId = d.getString(StackWorker.KEY_ENTRY),
                    ),
                )
            }
        }
        WorkInfo.State.FAILED -> StackRun.Failed(info.outputData.getString(StackWorker.KEY_ERROR) ?: context.getString(R.string.proc_stack_failed))
        WorkInfo.State.CANCELLED -> StackRun.Cancelled
    }

    private fun loadPreview(uri: String) {
        if (previewFor == uri) return
        previewFor = uri
        viewModelScope.launch {
            val bmp = withContext(io) {
                runCatching {
                    FrameDecoders.decodeBitmap(context, uri.toUri()) { w, h -> FrameDecoders.targetSizeLongSide(w, h, PREVIEW_SIDE) }
                }.getOrNull()
            }
            _preview.value = bmp?.asImageBitmap()
        }
    }

    /** Право нужно уже при выборе: экран переживает гибель процесса (выбор — в [handle]), временное право — нет. */
    private fun persist(uris: List<Uri>) {
        for (u in uris) container.uriGrants.take(u.toString())
    }

    private fun summarize(id: String): SessionSummary {
        val dir = File(container.sessionsDir, id)
        val info = StackWorker.readSession(dir) ?: return SessionSummary(id, 0, 0, raw = false, available = false)
        val (lights, darks) = sessionSources(dir, info)
        return SessionSummary(id, lights.size, darks.size, raw = lights.isNotEmpty() && lights.all { it is FrameSource.Raw }, available = lights.size >= 2)
    }

    companion object {
        const val MAX_FRAMES = 200
        const val PREVIEW_SIDE = 1600
        private const val STALE_MS = 5_000L
        private const val KEY_WORK = "stack_work"
        private const val KEY_LIGHTS = "stack_lights"
        private const val KEY_DARKS = "stack_darks"
        private const val KEY_METHOD = "stack_method"
        private const val KEY_USE_SESSION = "stack_use_session"
    }
}
