package starguide.app.data

import kotlinx.serialization.json.Json
import starguide.app.camera.CaptureSessionInfo
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Сессия съёмки на диске: [bytes] — сколько занимает папка, [startedAtMs] — начало серии (или время папки). */
data class StoredSession(val id: String, val bytes: Long, val startedAtMs: Long, val info: CaptureSessionInfo?)

/**
 * Временные копии RAW для сложения: `noBackupFilesDir/sessions/<id>/` — на каждый кадр `.raw16` (24–100 МБ) и `.json`
 * с заголовком, плюс `session.json`. Сами снимки (DNG/JPEG) лежат в галерее; копии нужны только для сложения.
 *
 * Сессию, которую сейчас снимают или складывают, закрепляют ([pin]) — её не удаляют ни вручную, ни при уборке.
 * Методы блокирующие (файлы): вызывать не в главном потоке.
 */
class SessionStore(private val root: File) {
    private val pinned: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    fun pin(id: String) {
        pinned += id
    }

    fun unpin(id: String) {
        pinned -= id
    }

    /** Сессии на диске, новые первыми. */
    fun list(): List<StoredSession> = dirs().map { d ->
        val info = read(d)
        StoredSession(d.name, sizeOf(d), info?.startedAtMs ?: d.lastModified(), info)
    }.sortedByDescending { it.startedAtMs }

    /** Сколько занимают все копии, байт. */
    fun totalBytes(): Long = dirs().sumOf(::sizeOf)

    /** Удалить сессию [id] целиком. false — нет такой, она закреплена или удалить не удалось. */
    fun delete(id: String): Boolean {
        if (id in pinned) return false
        val d = dirOf(id) ?: return false
        return d.deleteRecursively()
    }

    /** Удалить все незакреплённые сессии. Результат — сколько удалено. */
    fun deleteAll(): Int = dirs().count { it.name !in pinned && it.deleteRecursively() }

    /**
     * Уборка при запуске: сессии старше [maxAgeMs], у которых каждый кадр уже есть в галерее (DNG или JPEG) или
     * сложение которых закончено, — удаляются. Папки без читаемого session.json (оборванные, битые) — тоже, если стары.
     */
    fun autoClean(nowMs: Long, maxAgeMs: Long = MAX_AGE_MS): Int {
        var n = 0
        for (d in dirs()) {
            if (d.name in pinned) continue
            val info = read(d)
            val started = info?.startedAtMs ?: d.lastModified()
            if (nowMs - started <= maxAgeMs) continue
            val safe = info == null || info.stacked || info.frames.all { it.dngUri != null || it.jpegUri != null }
            if (safe && d.deleteRecursively()) n++
        }
        return n
    }

    /**
     * Сложение сессии [id] закончено: копии кадров (`.raw16` и их `.json`) больше не нужны. Если запись в журнале о
     * сложении есть ([journalEntryExists]) — удаляется вся папка; иначе остаётся session.json (с отметкой «сложено»),
     * чтобы сведения о серии не пропали, — его уберёт [autoClean].
     */
    fun onStacked(id: String, journalEntryExists: Boolean) {
        val d = dirOf(id) ?: return
        if (journalEntryExists) {
            d.deleteRecursively()
            return
        }
        d.listFiles()?.filter { it.name != SESSION_FILE }?.forEach { it.deleteRecursively() }
        val info = read(d) ?: return
        write(d, info.copy(stacked = true))
    }

    private fun dirs(): List<File> = root.listFiles()?.filter { it.isDirectory }.orEmpty()

    /** Папка сессии; id с разделителями пути или «..» не принимается. */
    private fun dirOf(id: String): File? {
        if (id.isBlank() || id == "." || id == ".." || id.contains('/') || id.contains('\\')) return null
        return File(root, id).takeIf { it.isDirectory }
    }

    private fun sizeOf(d: File): Long = d.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun read(d: File): CaptureSessionInfo? =
        runCatching { json.decodeFromString(CaptureSessionInfo.serializer(), File(d, SESSION_FILE).readText()) }.getOrNull()

    private fun write(d: File, info: CaptureSessionInfo) {
        runCatching {
            val tmp = File(d, "$SESSION_FILE.tmp")
            tmp.writeText(json.encodeToString(CaptureSessionInfo.serializer(), info))
            val target = File(d, SESSION_FILE)
            tmp.renameTo(target) || (target.delete() && tmp.renameTo(target))
        }
    }

    companion object {
        const val SESSION_FILE = "session.json"

        /** Срок, после которого уборка при запуске удаляет копии уже сохранённой или сложенной серии: 14 дней. */
        const val MAX_AGE_MS = 14L * 24 * 3600 * 1000

        /** Порог, с которого экран съёмки предлагает удалить копии: 500 МБ. */
        const val WARN_BYTES = 500L * 1024 * 1024
    }
}
