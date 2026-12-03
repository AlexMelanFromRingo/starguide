package starguide.core.journal

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import starguide.core.i18n.tr
import java.io.ByteArrayOutputStream
import java.io.InputStream

/** Сериализация журнала в JSON, проверка при чтении/импорте и слияние. */
object JournalCodec {
    /** Текущая (и единственная поддерживаемая) версия схемы. */
    const val CURRENT_VERSION = 1

    /** Предел по умолчанию для [decode] файла неизвестного происхождения (UTF-8). */
    const val MAX_BYTES = 20 * 1024 * 1024

    /**
     * Предел файла журнала, который записывает приложение (UTF-8): журнал, выросший бы больше, не сохраняется
     * ([encodeForFile] бросает [JournalTooLargeException]); уменьшать журнал можно всегда.
     */
    const val MAX_FILE_BYTES = 32 * 1024 * 1024

    /**
     * Предел чтения своего файла и импорта. Не меньше [MAX_FILE_BYTES] (с запасом на файлы старых версий и
     * переформатированные в редакторе): всё, что приложение записало или экспортировало, читается и импортируется обратно.
     */
    const val MAX_READ_BYTES = 40 * 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(f: JournalFile): String = json.encodeToString(JournalFile.serializer(), f)

    /**
     * Байты файла журнала (UTF-8) для записи на диск. Бросает [JournalTooLargeException], если файл больше
     * [MAX_FILE_BYTES] и при этом больше [currentBytes] (нынешнего файла): рост сверх предела запрещён, уменьшение — нет.
     */
    fun encodeForFile(f: JournalFile, currentBytes: Long = 0L): ByteArray {
        val bytes = encode(f).toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES && bytes.size > currentBytes) {
            val mb = MAX_FILE_BYTES / (1024 * 1024)
            throw JournalTooLargeException(
                tr(
                    "The journal would grow beyond $mb MB. Export it and delete old entries.",
                    "Журнал стал бы больше $mb МБ. Экспортируйте его и удалите старые записи.",
                    "Журнал став би більшим за $mb МБ. Експортуйте його та видаліть старі записи.",
                ),
            )
        }
        return bytes
    }

    /**
     * Разбор журнала. Неизвестные поля игнорируются; отсутствующая версия считается 1; метка порядка байтов (BOM,
     * её добавляют текстовые редакторы Windows) в начале пропускается.
     * @throws JournalFormatException если больше [maxBytes], версия не поддерживается, JSON битый
     * или у записи нет обязательных полей / пустой id
     */
    fun decode(json: String, maxBytes: Int = MAX_BYTES): JournalFile {
        if (json.length > maxBytes || utf8Length(json, maxBytes.toLong()) > maxBytes) throw tooLarge(maxBytes)
        val text = json.removePrefix("\uFEFF")
        val root = try {
            this.json.parseToJsonElement(text)
        } catch (e: SerializationException) {
            throw broken()
        } catch (e: IllegalArgumentException) {
            throw broken()
        } catch (e: StackOverflowError) {
            throw broken()
        }
        if (root !is JsonObject) throw broken()
        val v = root["version"]
        val version = when {
            v == null -> CURRENT_VERSION
            v is JsonPrimitive && !v.isString -> v.intOrNull
            else -> null
        }
        if (version != CURRENT_VERSION) {
            val shown = (v as? JsonPrimitive)?.content ?: v.toString()
            throw JournalFormatException(
                tr(
                    "Unsupported journal version: $shown",
                    "Неподдерживаемая версия журнала: $shown",
                    "Непідтримувана версія журналу: $shown",
                ),
            )
        }
        val file = try {
            this.json.decodeFromJsonElement(JournalFile.serializer(), root)
        } catch (e: SerializationException) {
            throw broken()
        } catch (e: IllegalArgumentException) {
            throw broken()
        }
        if (file.entries.any { it.id.isBlank() }) {
            throw JournalFormatException(tr("Journal entry without an id", "Запись журнала без id", "Запис журналу без id"))
        }
        return file
    }

    /** Разбор из потока (импорт, чтение своего файла): читает не больше [maxBytes] + 1 байт, поток не закрывает. */
    fun decode(input: InputStream, maxBytes: Int = MAX_BYTES): JournalFile {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val toRead = minOf(buf.size.toLong(), maxBytes + 1L - total).toInt()
            if (toRead <= 0) throw tooLarge(maxBytes)
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return decode(out.toString(Charsets.UTF_8), maxBytes)
    }

    /**
     * Слияние при импорте: по id, побеждает запись с большим createdAt (при равенстве — из [base]);
     * дубли внутри каждого файла тоже схлопываются. Порядок — по observedAt убыв. (затем createdAt убыв., id).
     */
    fun merge(base: JournalFile, incoming: JournalFile): JournalFile {
        val byId = LinkedHashMap<String, JournalEntry>()
        for (e in base.entries + incoming.entries) {
            val old = byId[e.id]
            if (old == null || e.createdAt > old.createdAt) byId[e.id] = e
        }
        val sorted = byId.values.sortedWith(
            compareByDescending<JournalEntry> { it.observedAt }.thenByDescending { it.createdAt }.thenBy { it.id },
        )
        return JournalFile(CURRENT_VERSION, sorted)
    }

    private fun broken() = JournalFormatException(
        tr("The journal file is damaged or is not a journal", "Файл журнала повреждён или это не журнал", "Файл журналу пошкоджено або це не журнал"),
    )

    private fun tooLarge(maxBytes: Int): JournalFormatException {
        val mb = maxBytes / (1024 * 1024)
        return JournalFormatException(tr("The journal file is larger than $mb MB", "Файл журнала больше $mb МБ", "Файл журналу більший за $mb МБ"))
    }

    /** Длина строки в UTF-8; считает до [limit] + 1 и останавливается. */
    private fun utf8Length(s: String, limit: Long): Long {
        var n = 0L
        var i = 0
        while (i < s.length) {
            val c = s[i]
            n += when {
                c.code < 0x80 -> 1
                c.code < 0x800 -> 2
                Character.isHighSurrogate(c) && i + 1 < s.length && Character.isLowSurrogate(s[i + 1]) -> {
                    i++
                    4
                }
                else -> 3
            }
            if (n > limit) return n
            i++
        }
        return n
    }
}
