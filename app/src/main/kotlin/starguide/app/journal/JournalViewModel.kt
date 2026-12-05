package starguide.app.journal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.data.Clock
import starguide.app.data.JournalRepository
import starguide.app.data.JournalWarning
import starguide.app.data.Settings
import starguide.app.data.SettingsRepository
import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFormatException
import starguide.core.journal.JournalTooLargeException
import starguide.core.journal.JournalStats
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID
import kotlin.math.roundToLong
import starguide.core.text.truncateSafe

// ---------- Список ----------

data class JournalProgress(
    val messier: Int = 0,
    val messierTotal: Int = 110,
    val constellations: Int = 0,
    val constellationsTotal: Int = 88,
    val integrationS: Double = 0.0,
)

data class JournalListUi(
    val loaded: Boolean = false,
    /** Всего записей (без фильтра). */
    val total: Int = 0,
    /** Записи после фильтра. */
    val entries: List<JournalEntry> = emptyList(),
    val progress: JournalProgress = JournalProgress(),
)

/** Результат экспорта/импорта для сообщения внизу экрана. */
sealed interface JournalMessage {
    data object Exported : JournalMessage
    data object ExportFailed : JournalMessage
    data class Imported(val added: Int) : JournalMessage

    /** [reason] — понятная причина из `core` (битый файл, версия, размер) или null для ошибок доступа к файлу. */
    data class ImportFailed(val reason: String?) : JournalMessage
}

class JournalViewModel(private val repo: JournalRepository, catalogProvider: () -> Catalog) : ViewModel() {
    private val catalog by lazy(catalogProvider)

    /** Текст фильтра по объекту (состояние Compose — чтобы поле ввода не теряло курсор). */
    var query by mutableStateOf("")
        private set

    val warning: StateFlow<JournalWarning?> = repo.warning

    private val _message = MutableStateFlow<JournalMessage?>(null)
    val message: StateFlow<JournalMessage?> = _message.asStateFlow()

    val ui: StateFlow<JournalListUi> = combine(repo.entries, repo.loaded, snapshotFlow { query }) { list, loaded, q ->
        JournalListUi(loaded = loaded, total = list.size, entries = filter(list, q), progress = progress(list))
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), JournalListUi())

    fun onQueryChange(q: String) {
        query = q.truncateSafe(60)
    }

    fun dismissWarning() = repo.dismissWarning()

    fun messageShown() {
        _message.value = null
    }

    /** Экспорт в поток, открытый вызывающим (SAF). Поток закрывается здесь. */
    fun export(open: () -> OutputStream?) {
        viewModelScope.launch {
            _message.value = try {
                withContext(Dispatchers.IO) { (open() ?: throw IOException("no output stream")).use { repo.exportTo(it) } }
                JournalMessage.Exported
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                JournalMessage.ExportFailed
            }
        }
    }

    /** Импорт из потока, открытого вызывающим (SAF). Поток закрывается здесь. */
    fun import(open: () -> InputStream?) {
        viewModelScope.launch {
            val r = try {
                withContext(Dispatchers.IO) { (open() ?: throw IOException("no input stream")).use { repo.importFrom(it) } }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            _message.value = r.fold(
                onSuccess = { JournalMessage.Imported(it) },
                onFailure = { JournalMessage.ImportFailed((it as? JournalFormatException)?.message ?: (it as? JournalTooLargeException)?.message) },
            )
        }
    }

    private fun progress(list: List<JournalEntry>) = JournalProgress(
        messier = JournalStats.messierDone(list, catalog),
        messierTotal = catalog.dsos.count { it.messier != null },
        constellations = JournalStats.constellationsDone(list),
        constellationsTotal = catalog.constellations.size,
        integrationS = list.sumOf { it.integrationS() ?: 0.0 },
    )

    /** По объекту: id из поиска по каталогу (с учётом других обозначений: NGC224 = M31) или текст в названии записи. */
    private fun filter(list: List<JournalEntry>, q: String): List<JournalEntry> {
        if (q.isBlank()) return list
        val ids = catalog.search(q, 60).mapTo(HashSet()) { it.id }
        val needle = norm(q)
        return list.filter { e -> e.targetIds.any { (catalog.hit(it)?.id ?: it) in ids } || norm(e.title).contains(needle) }
    }

    private fun norm(s: String) = s.lowercase().replace('ё', 'е').replace(" ", "")
}

// ---------- Карточка записи ----------

data class EntryUi(
    val loaded: Boolean = false,
    val entry: JournalEntry? = null,
    val targets: List<TargetUi> = emptyList(),
)

class EntryViewModel(private val repo: JournalRepository, catalogProvider: () -> Catalog, private val id: String) : ViewModel() {
    private val catalog by lazy(catalogProvider)

    /** Идёт удаление: не показывать «запись не найдена» между удалением и уходом с экрана. */
    var deleting by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set

    val ui: StateFlow<EntryUi> = combine(repo.entries, repo.loaded) { list, loaded ->
        val e = list.firstOrNull { it.id == id }
        EntryUi(loaded, e, e?.targetIds.orEmpty().map { targetUi(catalog, it) })
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), EntryUi())

    fun delete(onDone: () -> Unit) {
        if (deleting) return
        deleting = true
        failed = false
        viewModelScope.launch {
            try {
                repo.delete(id)
                onDone()
            } catch (e: IOException) {
                deleting = false
                failed = true
            }
        }
    }
}

// ---------- Новая запись / правка ----------

enum class FormError { TARGET, EXPOSURE, ISO, FRAMES }

/**
 * Форма записи. [editId] — правка существующей записи (остальные её поля сохраняются), иначе новая
 * ручная запись; [initialTarget] — объект, с которым открыта форма (из атласа или после съёмки).
 */
class EntryFormViewModel(
    private val repo: JournalRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
    catalogProvider: () -> Catalog,
    val editId: String?,
    initialTarget: String?,
) : ViewModel() {
    private val catalog by lazy(catalogProvider)
    private var original: JournalEntry? = null

    var ready by mutableStateOf(editId == null)
        private set
    var notFound by mutableStateOf(false)
        private set
    var saving by mutableStateOf(false)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    /** Не сохранено, потому что журнал достиг предела размера (а не из-за ошибки файла). */
    var saveTooLarge by mutableStateOf(false)
        private set
    var errors by mutableStateOf(emptySet<FormError>())
        private set

    var targets by mutableStateOf(emptyList<TargetUi>())
        private set
    var query by mutableStateOf("")
        private set
    var results by mutableStateOf(emptyList<TargetUi>())
        private set

    /** Результаты относятся к текущему [query] (чтобы не мигало «ничего не найдено» во время поиска). */
    var resultsFor by mutableStateOf("")
        private set
    var title by mutableStateOf("")
        private set
    var observedAt: Instant by mutableStateOf(clock.now())
        private set
    var lens by mutableStateOf("")
        private set
    var exposure by mutableStateOf("")
        private set
    var iso by mutableStateOf("")
        private set
    var frames by mutableStateOf("")
        private set
    var notes by mutableStateOf("")
        private set
    var rating by mutableIntStateOf(0)
        private set
    var photos by mutableStateOf(emptyList<String>())
        private set

    /** Пользователь что-то изменил после открытия формы (для вопроса «Отменить изменения?» по «назад»). */
    var dirty by mutableStateOf(false)
        private set

    /** Название по выбранным объектам: подставляется, если своё не введено. */
    val autoTitle: String get() = targets.joinToString(", ") { it.label }

    init {
        // Индекс поиска (5000 звёзд) строится при первом запросе — строим заранее, пока пользователь не начал печатать.
        viewModelScope.launch(Dispatchers.Default) { catalog.search("M31", 1) }
        viewModelScope.launch {
            snapshotFlow { query to targets.map { it.id }.toSet() }.collectLatest { (q, chosen) ->
                val found = if (q.isBlank()) {
                    emptyList()
                } else {
                    withContext(Dispatchers.Default) { catalog.search(q, 16).filter { it.id !in chosen }.take(8).map(::targetUi) }
                }
                results = found
                resultsFor = q
            }
        }
        if (editId != null) {
            viewModelScope.launch {
                repo.loaded.first { it }
                val e = repo.entries.value.firstOrNull { it.id == editId }
                if (e == null) notFound = true else fill(e)
                ready = true
            }
        } else if (initialTarget != null) {
            viewModelScope.launch {
                val t = withContext(Dispatchers.Default) { targetUi(catalog, initialTarget) }
                if (targets.none { it.id == t.id }) targets = targets + t
            }
        }
    }

    private suspend fun fill(e: JournalEntry) {
        original = e
        val ts = withContext(Dispatchers.Default) { e.targetIds.map { targetUi(catalog, it) } }
        val comma = L10n.lang != Lang.EN
        targets = ts
        // название совпадает с автоматическим — оставляем поле пустым, чтобы оно следовало за объектами
        title = if (e.title == ts.joinToString(", ") { it.label }) "" else e.title
        observedAt = Instant.ofEpochMilli(e.observedAt)
        lens = e.lensLabel.orEmpty()
        exposure = e.exposureS?.let { decimalField(it, comma) }.orEmpty()
        iso = e.iso?.toString().orEmpty()
        frames = e.frames?.toString().orEmpty()
        notes = e.notes
        rating = e.rating.coerceIn(0, 5)
        photos = e.photoUris
    }

    fun onQueryChange(q: String) {
        query = q.truncateSafe(60)
    }

    fun addTarget(t: TargetUi) {
        dirty = true
        if (targets.none { it.id == t.id }) targets = targets + t
        query = ""
        errors = errors - FormError.TARGET
    }

    fun removeTarget(id: String) {
        dirty = true
        targets = targets.filter { it.id != id }
    }

    fun onTitleChange(v: String) {
        dirty = true
        title = v.truncateSafe(120)
        errors = errors - FormError.TARGET
    }

    fun onLensChange(v: String) {
        dirty = true
        lens = v.truncateSafe(80)
    }

    fun onExposureChange(v: String) {
        dirty = true
        exposure = v.truncateSafe(12)
        errors = errors - FormError.EXPOSURE
    }

    fun onIsoChange(v: String) {
        dirty = true
        iso = v.filter { it.isDigit() }.take(6)
        errors = errors - FormError.ISO
    }

    fun onFramesChange(v: String) {
        dirty = true
        frames = v.filter { it.isDigit() }.take(6)
        errors = errors - FormError.FRAMES
    }

    fun onNotesChange(v: String) {
        dirty = true
        notes = v.truncateSafe(4000)
    }

    fun onRatingChange(v: Int) {
        dirty = true
        rating = v.coerceIn(0, 5)
    }

    fun setDate(date: LocalDate, zone: ZoneId) {
        dirty = true
        observedAt = date.atTime(observedAt.atZone(zone).toLocalTime()).atZone(zone).toInstant()
    }

    fun setTime(hour: Int, minute: Int, zone: ZoneId) {
        dirty = true
        val d = observedAt.atZone(zone).toLocalDate()
        observedAt = d.atTime(LocalTime.of(hour, minute)).atZone(zone).toInstant()
    }

    fun addPhotos(uris: List<String>) {
        dirty = true
        photos = (photos + uris).distinct().take(50)
    }

    fun removePhoto(uri: String) {
        dirty = true
        photos = photos - uri
    }

    /** Общее накопление по введённым выдержке и кадрам (для подсказки), с. */
    fun integrationPreview(): Double? {
        val e = parseDecimal(exposure)?.takeIf { it > 0 } ?: return null
        val f = parseWhole(frames)?.takeIf { it > 0 } ?: return null
        return e * f
    }

    fun save(onSaved: () -> Unit) {
        if (saving || !ready || notFound) return
        val exp = parseDecimal(exposure)
        val isoV = parseWhole(iso)
        val fr = parseWhole(frames)
        val errs = buildSet {
            if (targets.isEmpty() && title.isBlank()) add(FormError.TARGET)
            if (exposure.isNotBlank() && (exp == null || exp <= 0.0 || exp > 3600.0)) add(FormError.EXPOSURE)
            if (iso.isNotBlank() && (isoV == null || isoV !in 1..409_600)) add(FormError.ISO)
            if (frames.isNotBlank() && (fr == null || fr !in 1..100_000)) add(FormError.FRAMES)
        }
        errors = errs
        if (errs.isNotEmpty()) return

        val now = clock.now().toEpochMilli()
        val base = original
        val s = settings.settings.value
        val sameShots = base != null && base.exposureS == exp && base.frames == fr
        val entry = (base ?: JournalEntry(id = UUID.randomUUID().toString(), createdAt = now, observedAt = 0, title = "", targetIds = emptyList())).copy(
            // и при правке: при слиянии журналов побеждает запись с большим createdAt, т. е. последняя версия
            createdAt = now,
            observedAt = observedAt.toEpochMilli(),
            title = title.trim().ifBlank { autoTitle },
            targetIds = targets.map { it.id },
            lensLabel = lens.trim().ifBlank { null },
            exposureS = exp,
            iso = isoV,
            frames = fr,
            totalIntegrationS = if (sameShots) base?.totalIntegrationS else if (exp != null && fr != null) exp * fr else null,
            latRounded = if (base != null) base.latRounded else s.place?.let { round2(it.location.latDeg) },
            lonRounded = if (base != null) base.lonRounded else s.place?.let { round2(it.location.lonDeg) },
            bortle = if (base != null) base.bortle else s.skyBortle.takeIf { s.loaded },
            photoUris = photos,
            notes = notes.trim(),
            rating = rating,
            source = base?.source ?: "manual",
        )
        saving = true
        saveFailed = false
        saveTooLarge = false
        viewModelScope.launch {
            try {
                if (base == null) repo.add(entry) else repo.update(entry)
                dirty = false
                onSaved()
            } catch (e: IOException) {
                saveFailed = true
                saveTooLarge = e is JournalTooLargeException
            } finally {
                saving = false
            }
        }
    }

    private fun round2(x: Double) = (x * 100).roundToLong() / 100.0
}

/**
 * «Отметить снятым» из атласа: короткая запись — объект [targetId], сейчас, без фото и настроек; место и засветка — из
 * настроек. Подробности дописываются правкой записи. Возвращает id записи; ошибка записи журнала — исключение.
 */
suspend fun quickMarkShot(repo: JournalRepository, settings: Settings, clock: Clock, catalog: Catalog, targetId: String): String {
    val now = clock.now().toEpochMilli()
    val t = withContext(Dispatchers.Default) { targetUi(catalog, targetId) }
    val entry = JournalEntry(
        id = UUID.randomUUID().toString(),
        createdAt = now,
        observedAt = now,
        title = t.label,
        targetIds = listOf(t.id),
        latRounded = settings.place?.let { (it.location.latDeg * 100).roundToLong() / 100.0 },
        lonRounded = settings.place?.let { (it.location.lonDeg * 100).roundToLong() / 100.0 },
        bortle = settings.skyBortle.takeIf { settings.loaded },
        source = "manual",
    )
    repo.add(entry)
    return entry.id
}
