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

    /** Предел размера файла журнала (UTF-8). */
    const val MAX_BYTES = 20 * 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(f: JournalFile): String = json.encodeToString(JournalFile.serializer(), f)

    /**
     * Разбор журнала. Неизвестные поля игнорируются; отсутствующая версия считается 1.
     * @throws JournalFormatException если больше [MAX_BYTES], версия не поддерживается, JSON битый
     * или у записи нет обязательных полей / пустой id
     */
    fun decode(json: String): JournalFile {
        if (json.length > MAX_BYTES || utf8Length(json, MAX_BYTES.toLong()) > MAX_BYTES) throw tooLarge()
        val root = try {
            this.json.parseToJsonElement(json)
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

    /** Разбор из потока (импорт): читает не больше [MAX_BYTES] + 1 байт, поток не закрывает. */
    fun decode(input: InputStream): JournalFile {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            val toRead = minOf(buf.size.toLong(), MAX_BYTES + 1L - total).toInt()
            if (toRead <= 0) throw tooLarge()
            val n = input.read(buf, 0, toRead)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return decode(out.toString(Charsets.UTF_8))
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

    private fun tooLarge() = JournalFormatException(
        tr("The journal file is larger than 20 MB", "Файл журнала больше 20 МБ", "Файл журналу більший за 20 МБ"),
    )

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
