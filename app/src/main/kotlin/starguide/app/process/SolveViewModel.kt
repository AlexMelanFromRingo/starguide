package starguide.app.process

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.net.toUri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import starguide.app.AppContainer
import starguide.app.R
import starguide.app.camera.MediaSaver
import starguide.app.data.CameraLenses
import starguide.core.journal.JournalEntry
import starguide.core.optics.CameraLens
import starguide.core.sky.GeoLocation
import starguide.core.solve.SolveFailure
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Состояние экрана распознавания. */
data class SolveUi(
    val uri: String? = null,
    val stage: Stage = Stage.PICK,
    val phase: SolvePhase = SolvePhase.FINDING,
    /** Сколько звёзд нашлось (после этапа поиска). */
    val detected: Int? = null,
    val outcome: SolveOutcomeUi? = null,
    /** Снимок не прочитан (текст для пользователя). */
    val loadError: String? = null,
    val layers: AnnotationLayers = AnnotationLayers(),
    /** Подсказка поля из EXIF (ЭФР) — для пояснения при отказе. */
    val focal35: Double? = null,
    val busy: Boolean = false,
    val savedUri: String? = null,
    val journalId: String? = null,
    /** Разовое сообщение (тост). */
    @StringRes val message: Int? = null,
) {
    enum class Stage { PICK, LOADING, WORKING, SOLVED, FAILED, ERROR }

    val solved: SolveOutcomeUi.Solved? get() = outcome as? SolveOutcomeUi.Solved
    val failed: SolveOutcomeUi.Failed? get() = outcome as? SolveOutcomeUi.Failed
}

/**
 * Распознавание фото: чтение (≤ 2000 пикс.), подсказки из EXIF или объективов телефона, решатель на
 * [compute] с отменой, подписи, сохранение подписанного снимка и запись в журнал ([entryId] — обновить запись).
 * Выбранная ссылка хранится в [handle] — после гибели процесса распознавание запускается заново.
 */
@SuppressLint("StaticFieldLeak") // context — контекст приложения, не Activity
class SolveViewModel(
    private val container: AppContainer,
    private val context: Context,
    private val handle: SavedStateHandle,
    initialUri: String?,
    private val entryId: String?,
    private val compute: CoroutineDispatcher = Dispatchers.Default,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val _ui = MutableStateFlow(SolveUi())
    val ui: StateFlow<SolveUi> = _ui.asStateFlow()

    /** Снимок для показа: с подписями (после распознавания) или без; в красном режиме — красный. */
    private val _image = MutableStateFlow<ImageBitmap?>(null)
    val image: StateFlow<ImageBitmap?> = _image.asStateFlow()

    private var source: Bitmap? = null
    private var exif: PhotoExif = PhotoExif()
    private var job: Job? = null
    private var renderJob: Job? = null
    private var red = container.settings.settings.value.redMode

    init {
        val uri = handle.get<String>(KEY_URI) ?: initialUri
        if (uri != null) start(uri)
        viewModelScope.launch {
            container.settings.settings.map { it.redMode }.distinctUntilChanged().collect { r ->
                if (r != red) {
                    red = r
                    rerender()
                }
            }
        }
    }

    /**
     * Выбрано фото в Photo Picker. Постоянное право не берётся: распознавание идёт, пока приложение живо, — хватает
     * временного; если снимок попадёт в журнал, право возьмёт журнал.
     */
    fun pick(uri: Uri) {
        start(uri.toString())
    }

    fun retry() {
        _ui.value.uri?.let(::start)
    }

    fun cancel() {
        val j = job ?: return
        if (!j.isActive) return
        j.cancel()
        _ui.update {
            it.copy(
                stage = SolveUi.Stage.FAILED,
                outcome = SolveOutcomeUi.Failed(context.getString(R.string.proc_solve_cancelled), SolveFailure.CANCELLED, it.detected ?: 0),
            )
        }
    }

    fun setLayers(l: AnnotationLayers) {
        _ui.update { it.copy(layers = l) }
        rerender()
    }

    fun messageShown() = _ui.update { it.copy(message = null) }

    private fun start(uri: String) {
        handle[KEY_URI] = uri
        job?.cancel()
        source = null
        _image.value = null
        _ui.value = SolveUi(uri = uri, stage = SolveUi.Stage.LOADING, layers = _ui.value.layers)
        job = viewModelScope.launch {
            try {
                val u = uri.toUri()
                val zone = container.settings.settings.value.place?.zone() ?: ZoneId.systemDefault()
                val bmp = withContext(io) {
                    FrameDecoders.decodeBitmap(context, u) { w, h -> FrameDecoders.targetSizeLongSide(w, h, SolvePipeline.MAX_SIDE) }
                }
                source = bmp
                exif = withContext(io) { FrameDecoders.readExif(context, u, zone) }
                rerender()
                _ui.update { it.copy(stage = SolveUi.Stage.WORKING, phase = SolvePhase.FINDING, focal35 = exif.focal35mm) }
                val lenses: List<CameraLens> = if (exif.focal35mm != null) {
                    emptyList()
                } else {
                    runCatching { CameraLenses.lenses(container.cameraHardware.read()) }.getOrDefault(emptyList()).ifEmpty { CameraLens.FALLBACK }
                }
                val hints = SolvePipeline.hints(exif.focal35mm, lenses)
                val location = if (exif.latDeg != null && exif.lonDeg != null) GeoLocation(exif.latDeg!!, exif.lonDeg!!) else container.settings.settings.value.place?.location
                val time = exif.time ?: container.clock.now()
                val outcome = withContext(compute) {
                    val lum = FrameDecoders.bitmapLuminance(bmp)
                    val planets = SolvePipeline.planets(location, time)
                    SolvePipeline.run(container.catalog, lum, hints, planets, cancel = { !isActive }) { phase, n ->
                        if (isActive) _ui.update { it.copy(phase = phase, detected = n ?: it.detected) }
                    }
                }
                _ui.update {
                    it.copy(
                        stage = if (outcome is SolveOutcomeUi.Solved) SolveUi.Stage.SOLVED else SolveUi.Stage.FAILED,
                        outcome = outcome,
                    )
                }
                rerender()
            } catch (e: CancellationException) {
                throw e
            } catch (e: FrameDecodeException) {
                _ui.update { it.copy(stage = SolveUi.Stage.ERROR, loadError = e.userMessage(context)) }
            } catch (e: OutOfMemoryError) {
                _ui.update { it.copy(stage = SolveUi.Stage.ERROR, loadError = context.getString(R.string.proc_err_memory_any)) }
            } catch (e: Exception) {
                _ui.update { it.copy(stage = SolveUi.Stage.ERROR, loadError = e.message ?: e.javaClass.simpleName) }
            }
        }
    }

    /** Перерисовать снимок с текущими слоями и режимом. */
    private fun rerender() {
        val src = source ?: return
        val state = _ui.value
        val annotation = state.solved?.annotation
        renderJob?.cancel()
        renderJob = viewModelScope.launch(compute) {
            val a = annotation?.let { state.layers.filter(it) }
            val bmp = if (a == null && !red) src else AnnotationRenderer.render(src, a ?: EMPTY, red)
            _image.value = bmp.asImageBitmap()
        }
    }

    /** Сохранить подписанный снимок (без красного тона) в Pictures/StarGuide/solved. */
    fun saveAnnotated() {
        if (_ui.value.busy) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            val saved = runCatching { saveAnnotatedNow() }
            _ui.update { it.copy(busy = false, message = if (saved.isSuccess) R.string.proc_saved else R.string.proc_save_failed) }
        }
    }

    private suspend fun saveAnnotatedNow(): String {
        _ui.value.savedUri?.let { return it }
        val src = source ?: error("no image")
        val solved = _ui.value.solved ?: error("not solved")
        val layers = _ui.value.layers
        val uri = withContext(compute) {
            val bmp = AnnotationRenderer.render(src, layers.filter(solved.annotation), red = false)
            try {
                withContext(io) {
                    MediaSaver.save(context, FOLDER, "SG_solved_${stamp()}.jpg", "image/jpeg") { out -> bmp.compress(Bitmap.CompressFormat.JPEG, 95, out) }
                }
            } finally {
                bmp.recycle()
            }
        }.toString()
        _ui.update { it.copy(savedUri = uri) }
        return uri
    }

    /** Запись в журнал (или обновление записи [entryId]) с найденными объектами и подписанным снимком. */
    fun addToJournal() {
        val st = _ui.value
        val solved = st.solved ?: return
        val uri = st.uri ?: return
        if (st.busy) return
        viewModelScope.launch {
            _ui.update { it.copy(busy = true) }
            val annotated = runCatching { saveAnnotatedNow() }.getOrNull()
            val now = container.clock.now()
            val place = container.settings.settings.value.place
            val loc = (if (exif.latDeg != null && exif.lonDeg != null) GeoLocation(exif.latDeg!!, exif.lonDeg!!) else place?.location)?.rounded()
            val observed = (exif.time ?: now).toEpochMilli()
            // журнал читается с диска асинхронно: обновляемую запись ищем после загрузки
            if (entryId != null) withTimeoutOrNull(5_000) { container.journal.loaded.first { it } }
            val existing = entryId?.let { id -> container.journal.entries.value.firstOrNull { it.id == id } }
            val entry = if (existing != null) {
                existing.copy(
                    targetIds = (existing.targetIds + solved.objectIds).distinct(),
                    photoUris = if (uri in existing.photoUris) existing.photoUris else existing.photoUris + uri,
                    annotatedUri = annotated ?: existing.annotatedUri,
                    solvedRaDeg = solved.wcs.centerRaDeg,
                    solvedDecDeg = solved.wcs.centerDecDeg,
                    solvedFovDeg = solved.fovLongDeg,
                )
            } else {
                JournalEntry(
                    id = "solve-${now.toEpochMilli()}",
                    createdAt = now.toEpochMilli(),
                    observedAt = observed,
                    title = solved.centreName ?: solved.objects.firstOrNull()?.label ?: context.getString(R.string.proc_solve_title),
                    targetIds = solved.objectIds,
                    exposureS = exif.exposureS,
                    iso = exif.iso,
                    latRounded = loc?.latDeg,
                    lonRounded = loc?.lonDeg,
                    bortle = container.settings.settings.value.skyBortle,
                    photoUris = listOf(uri),
                    annotatedUri = annotated,
                    solvedRaDeg = solved.wcs.centerRaDeg,
                    solvedDecDeg = solved.wcs.centerDecDeg,
                    solvedFovDeg = solved.fovLongDeg,
                    source = "solve",
                )
            }
            val ok = runCatching {
                if (existing != null) container.journal.update(entry) else container.journal.add(entry)
            }.isSuccess
            _ui.update {
                it.copy(busy = false, journalId = if (ok) entry.id else it.journalId, message = if (ok) R.string.proc_journal_added else R.string.proc_journal_failed)
            }
        }
    }

    private fun stamp(): String = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(container.clock.now())

    override fun onCleared() {
        job?.cancel()
        source = null
    }

    companion object {
        const val FOLDER = "solved"
        private const val KEY_URI = "solve_uri"
        private val EMPTY = starguide.core.solve.Annotation(emptyList(), emptyList(), emptyList(), emptyList())
    }
}
