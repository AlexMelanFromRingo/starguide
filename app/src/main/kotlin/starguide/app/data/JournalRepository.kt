package starguide.app.data

import androidx.core.util.AtomicFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import starguide.core.journal.JournalFormatException
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Журнал съёмки: записи, правка, экспорт и импорт JSON. */
interface JournalRepository {
    /** Записи, свежие наблюдения первыми (по observedAt убыв.). */
    val entries: StateFlow<List<JournalEntry>>

    /** Добавить запись; запись с тем же id заменяется. */
    suspend fun add(e: JournalEntry)

    /** Заменить запись с тем же id (если её нет — добавить, чтобы правка не пропала). */
    suspend fun update(e: JournalEntry)

    suspend fun delete(id: String)

    /** Записать весь журнал в JSON. Поток не закрывается. */
    suspend fun exportTo(out: OutputStream)

    /** Слить журнал из JSON с текущим. Результат — число новых записей; мусор/битый файл → failure. Поток не закрывается. */
    suspend fun importFrom(input: InputStream): Result<Int>

    /** Журнал прочитан с диска: до этого пустой [entries] не значит «записей нет». */
    val loaded: StateFlow<Boolean> get() = ALWAYS_LOADED

    /** Проблема с файлом журнала, о которой надо сказать пользователю; null — всё в порядке. */
    val warning: StateFlow<JournalWarning?> get() = NO_WARNING

    fun dismissWarning() {}
}

/** Что случилось с файлом журнала. Текст для пользователя подбирает интерфейс. */
sealed interface JournalWarning {
    /**
     * Файл не разобрался (битый JSON, неизвестная версия, больше JournalCodec.MAX_READ_BYTES). Он переименован в [backupName]
     * и журнал начат заново. [backupName] = null — сохранить копию не удалось, поэтому запись на диск
     * отключена, чтобы не затереть единственную копию.
     */
    data class Damaged(val backupName: String?) : JournalWarning

    /** Файл есть, но прочитать его не удалось (ошибка ввода-вывода); запись отключена до перезапуска. */
    data object Unreadable : JournalWarning
}

private val ALWAYS_LOADED: StateFlow<Boolean> = MutableStateFlow(true).asStateFlow()
private val NO_WARNING: StateFlow<JournalWarning?> = MutableStateFlow<JournalWarning?>(null).asStateFlow()

/**
 * Журнал в JSON-файле ([file], обычно `filesDir/journal.json`). Запись атомарная ([AtomicFile]: новый файл,
 * fsync, переименование), все изменения — под одним [Mutex], на [io]. Чтение начинается сразу в [scope];
 * любая операция сначала дожидается его.
 */
class FileJournalRepository(
    private val file: File,
    scope: CoroutineScope,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val nowMillis: () -> Long = System::currentTimeMillis,
    /** Постоянные права на фото записей: берутся, когда ссылка попадает в журнал, отдаются, когда её больше нет. */
    private val grants: UriGrants = UriGrants.NONE,
) : JournalRepository {
    private val atomic = AtomicFile(file)
    private val mutex = Mutex()
    private val _entries = MutableStateFlow<List<JournalEntry>>(emptyList())
    private val _loaded = MutableStateFlow(false)
    private val _warning = MutableStateFlow<JournalWarning?>(null)

    /** false — файл не удалось ни прочитать, ни сохранить его копию: не перезаписываем его. */
    private var writable = true

    override val entries: StateFlow<List<JournalEntry>> = _entries.asStateFlow()
    override val loaded: StateFlow<Boolean> = _loaded.asStateFlow()
    override val warning: StateFlow<JournalWarning?> = _warning.asStateFlow()

    init {
        scope.launch(io) { mutex.withLock { loadIfNeeded() } }
    }

    override fun dismissWarning() {
        _warning.value = null
    }

    override suspend fun add(e: JournalEntry) = edit { list -> list.filter { it.id != e.id } + e }

    override suspend fun update(e: JournalEntry) = edit { list -> list.filter { it.id != e.id } + e }

    override suspend fun delete(id: String) = edit { list -> list.filter { it.id != id } }

    override suspend fun exportTo(out: OutputStream) {
        val list = withContext(io) { mutex.withLock { loadIfNeeded(); _entries.value } }
        val bytes = JournalCodec.encode(JournalFile(JournalCodec.CURRENT_VERSION, list)).toByteArray(Charsets.UTF_8)
        withContext(io) {
            out.write(bytes)
            out.flush()
        }
    }

    override suspend fun importFrom(input: InputStream): Result<Int> = withContext(io) {
        val incoming = try {
            // предел импорта не меньше того, что приложение само пишет: свой экспорт всегда импортируется обратно
            JournalCodec.decode(input, JournalCodec.MAX_READ_BYTES)
        } catch (e: JournalFormatException) {
            return@withContext Result.failure(e)
        } catch (e: IOException) {
            return@withContext Result.failure(e)
        }
        mutex.withLock {
            loadIfNeeded()
            val current = _entries.value
            val known = current.mapTo(HashSet()) { it.id }
            val merged = JournalCodec.merge(JournalFile(entries = current), incoming).entries
            try {
                if (merged != current) persist(merged)
            } catch (e: IOException) {
                return@withContext Result.failure(e)
            }
            syncGrants(current, merged)
            Result.success(merged.count { it.id !in known })
        }
    }

    private suspend fun edit(transform: (List<JournalEntry>) -> List<JournalEntry>) = withContext(io) {
        mutex.withLock {
            loadIfNeeded()
            val before = _entries.value
            val next = sorted(transform(before))
            if (next != before) {
                persist(next)
                syncGrants(before, next)
            }
        }
    }

    /**
     * Под [mutex], после записи. Новые ссылки журнала — взять постоянное право (фото из Photo Picker переживёт
     * перезапуск; у своих и чужих без права это просто не удаётся); ссылки, которых в журнале больше нет (запись
     * удалена, фото убрано), — отдать право.
     */
    private fun syncGrants(before: List<JournalEntry>, after: List<JournalEntry>) {
        if (grants === UriGrants.NONE) return
        val was = journalUris(before)
        val now = journalUris(after)
        for (u in now) if (u !in was) runCatching { grants.take(u) }
        grants.releaseUnused(was - now, keep = now)
    }

    /**
     * Под [mutex]. Сначала файл, затем состояние: при ошибке записи в памяти остаётся то, что на диске.
     * Журнал больше [JournalCodec.MAX_FILE_BYTES] не растёт ([starguide.core.journal.JournalTooLargeException]),
     * поэтому файл, записанный здесь, всегда прочитается при следующем запуске (предел чтения — MAX_READ_BYTES).
     */
    private fun persist(list: List<JournalEntry>) {
        if (!writable) throw IOException("journal file is unreadable; not overwriting it")
        val bytes = JournalCodec.encodeForFile(JournalFile(JournalCodec.CURRENT_VERSION, list), currentBytes = file.length())
        val out = atomic.startWrite()
        try {
            out.write(bytes)
        } catch (e: Throwable) {
            atomic.failWrite(out)
            throw e
        }
        atomic.finishWrite(out)
        _entries.value = list
    }

    /** Под [mutex]. */
    private fun loadIfNeeded() {
        if (_loaded.value) return
        try {
            val f = atomic.openRead().use { JournalCodec.decode(it, JournalCodec.MAX_READ_BYTES) }
            _entries.value = sorted(f.entries)
        } catch (e: FileNotFoundException) {
            // Нет файла — пустой журнал. Файл есть, но не открывается — не трогаем его.
            if (file.exists()) unreadable() else _entries.value = emptyList()
        } catch (e: JournalFormatException) {
            if (file.length() == 0L) _entries.value = emptyList() else quarantine()
        } catch (e: IOException) {
            unreadable()
        }
        _loaded.value = true
    }

    private fun unreadable() {
        writable = false
        _warning.value = JournalWarning.Unreadable
    }

    /** Повреждённый файл — в сторону (`journal.broken-<epochMillis>.json`), начинаем пустой журнал. */
    private fun quarantine() {
        val broken = File(file.parentFile, "${file.nameWithoutExtension}.broken-${nowMillis()}.json")
        val kept = file.renameTo(broken) || runCatching { file.copyTo(broken, overwrite = false) }.isSuccess
        writable = kept
        _entries.value = emptyList()
        _warning.value = JournalWarning.Damaged(if (kept) broken.name else null)
    }

    private fun sorted(list: List<JournalEntry>): List<JournalEntry> = JournalCodec.merge(JournalFile(), JournalFile(entries = list)).entries
}
