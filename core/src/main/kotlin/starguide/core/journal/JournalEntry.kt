package starguide.core.journal

import kotlinx.serialization.Serializable

/**
 * Запись журнала съёмки. Время — epoch ms (UTC). Координаты — только округлённые (приватность).
 * [targetIds]: id DSO («M31», «NGC7000»), созвездий («CON:Ori»), планет («BODY:MARS»), звёзд («HIP:91262»).
 * [source]: manual | capture | stack | solve.
 */
@Serializable
data class JournalEntry(
    val id: String,
    val createdAt: Long,
    val observedAt: Long,
    val title: String,
    val targetIds: List<String>,
    val lensLabel: String? = null,
    val focalMm: Double? = null,
    val exposureS: Double? = null,
    val iso: Int? = null,
    val frames: Int? = null,
    val totalIntegrationS: Double? = null,
    val latRounded: Double? = null,
    val lonRounded: Double? = null,
    val bortle: Int? = null,
    val photoUris: List<String> = emptyList(),
    val annotatedUri: String? = null,
    val solvedRaDeg: Double? = null,
    val solvedDecDeg: Double? = null,
    val solvedFovDeg: Double? = null,
    val notes: String = "",
    val rating: Int = 0,
    val weatherNote: String? = null,
    val source: String = "manual",
)

/** Файл журнала: версия схемы и записи. */
@Serializable
data class JournalFile(val version: Int = 1, val entries: List<JournalEntry> = emptyList())

/** Журнал не читается: битый JSON, неизвестная версия, превышен размер, неверные поля. Сообщение — на языке интерфейса. */
class JournalFormatException(message: String) : Exception(message)

/**
 * Журнал после изменения превысил бы [JournalCodec.MAX_FILE_BYTES]: изменение не записано (на диске и в памяти —
 * прежний журнал). Сообщение — на языке интерфейса.
 */
class JournalTooLargeException(message: String) : java.io.IOException(message)
