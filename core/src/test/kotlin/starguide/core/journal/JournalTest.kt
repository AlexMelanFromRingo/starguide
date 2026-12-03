package starguide.core.journal

import starguide.core.catalog.Catalog
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import java.io.ByteArrayInputStream
import java.io.InputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class JournalTest {
    private fun entry(id: String, createdAt: Long, observedAt: Long, targets: List<String> = listOf("M31"), title: String = id) =
        JournalEntry(id = id, createdAt = createdAt, observedAt = observedAt, title = title, targetIds = targets)

    private val full = JournalEntry(
        id = "e-1",
        createdAt = 1_765_000_000_000,
        observedAt = 1_764_990_000_000,
        title = "M31 — Туманность Андромеды, «первая попытка»\nс новой строкой",
        targetIds = listOf("M31", "M32", "CON:And"),
        lensLabel = "1x",
        focalMm = 6.3,
        exposureS = 10.0,
        iso = 1600,
        frames = 60,
        totalIntegrationS = 600.0,
        latRounded = 50.45,
        lonRounded = 30.52,
        bortle = 4,
        photoUris = listOf("content://media/external/images/media/1", "content://media/external/images/media/2"),
        annotatedUri = "content://media/external/images/media/3",
        solvedRaDeg = 10.68,
        solvedDecDeg = 41.27,
        solvedFovDeg = 72.5,
        notes = "Ветер, роса на объективе",
        rating = 4,
        weatherNote = "ясно, −3 °C",
        source = "stack",
    )

    @Test
    fun encodeDecodeRoundTrip() {
        val f = JournalFile(entries = listOf(full, entry("e-2", 5, 6)))
        val json = JournalCodec.encode(f)
        assertEquals(f, JournalCodec.decode(json))
        assertTrue(json.contains("\"version\":1") || json.contains("\"version\": 1"), "версия пишется всегда: $json")
        assertEquals(JournalFile(), JournalCodec.decode(JournalCodec.encode(JournalFile())))
    }

    @Test
    fun minimalEntryUsesDefaults() {
        val json = """{"version":1,"entries":[{"id":"a","createdAt":1,"observedAt":2,"title":"t","targetIds":[]}]}"""
        val e = JournalCodec.decode(json).entries.single()
        assertEquals("manual", e.source)
        assertEquals(0, e.rating)
        assertEquals("", e.notes)
        assertEquals(emptyList(), e.photoUris)
    }

    @Test
    fun missingVersionMeansOne() {
        assertEquals(1, JournalCodec.decode("""{"entries":[]}""").version)
    }

    @Test
    fun brokenJson() {
        for (bad in listOf("{", "", "   ", "null", "[]", "42", "\"text\"", """{"version":1,"entries":{}}""", """{"version":1,"entries":[{"id":"a"}]}""")) {
            assertFailsWith<JournalFormatException>("вход: $bad") { JournalCodec.decode(bad) }
        }
    }

    @Test
    fun unsupportedVersion() {
        assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":99,"entries":[]}""") }
        assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":0,"entries":[]}""") }
        assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":"x","entries":[]}""") }
    }

    @Test
    fun errorMessagesAreLocalized() {
        val en = L10n.with(Lang.EN) { assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":99}""") }.message }
        val ru = L10n.with(Lang.RU) { assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":99}""") }.message }
        val uk = L10n.with(Lang.UK) { assertFailsWith<JournalFormatException> { JournalCodec.decode("""{"version":99}""") }.message }
        assertTrue(en!!.contains("99") && en.contains("version"), en)
        assertTrue(ru!!.contains("99") && ru.contains("верси"), ru)
        assertTrue(uk!!.contains("99") && uk.contains("версі"), uk)
    }

    @Test
    fun blankIdRejected() {
        val json = """{"version":1,"entries":[{"id":"  ","createdAt":1,"observedAt":2,"title":"t","targetIds":[]}]}"""
        assertFailsWith<JournalFormatException> { JournalCodec.decode(json) }
    }

    @Test
    fun unknownFieldsIgnored() {
        val json = """
            {"version":1,"exportedBy":"future app","entries":[
              {"id":"a","createdAt":1,"observedAt":2,"title":"t","targetIds":["M42"],"newField":{"x":[1,2]},"rating":3}
            ]}
        """.trimIndent()
        val f = JournalCodec.decode(json)
        assertEquals(listOf("M42"), f.entries.single().targetIds)
        assertEquals(3, f.entries.single().rating)
    }

    @Test
    fun tooLarge() {
        val big = """{"version":1,"entries":[],"pad":"""" + "x".repeat(21 * 1024 * 1024) + "\"}"
        val t0 = System.nanoTime()
        assertFailsWith<JournalFormatException> { JournalCodec.decode(big) }
        assertTrue((System.nanoTime() - t0) / 1e6 < 2000, "отказ без разбора")
        // поток: читается не больше лимита
        var read = 0L
        val endless = object : InputStream() {
            override fun read(): Int {
                read++
                return 'x'.code
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                java.util.Arrays.fill(b, off, off + len, 'x'.code.toByte())
                read += len
                return len
            }
        }
        assertFailsWith<JournalFormatException> { JournalCodec.decode(endless) }
        assertTrue(read <= JournalCodec.MAX_BYTES + 64 * 1024, "прочитано $read")
        // многобайтные символы считаются в байтах UTF-8: 7 млн «ж» ≈ 14 МБ проходят по размеру
        val cyr = """{"version":1,"entries":[],"pad":"""" + "ж".repeat(7_000_000) + "\"}"
        assertEquals(1, JournalCodec.decode(cyr).version)
        val cyrBig = """{"version":1,"entries":[],"pad":"""" + "ж".repeat(11_000_000) + "\"}"
        assertFailsWith<JournalFormatException> { JournalCodec.decode(cyrBig) }
    }

    @Test
    fun fileLimitsAreConsistent() {
        // всё, что приложение записывает, оно же читает и импортирует
        assertTrue(JournalCodec.MAX_READ_BYTES >= JournalCodec.MAX_FILE_BYTES)
        val big = JournalFile(entries = (0 until 5).map { JournalEntry("e$it", 1, 1, "t", emptyList(), notes = "x".repeat(7 * 1024 * 1024)) })
        val size = JournalCodec.encode(big).toByteArray().size.toLong()
        assertTrue(size > JournalCodec.MAX_FILE_BYTES && size <= JournalCodec.MAX_READ_BYTES)
        // рост сверх предела запрещён...
        assertFailsWith<JournalTooLargeException> { JournalCodec.encodeForFile(big, currentBytes = 1000) }
        // ...а уменьшение уже большого файла — нет
        assertEquals(size.toInt(), JournalCodec.encodeForFile(big, currentBytes = size + 1).size)
        val bytes = JournalCodec.encodeForFile(big, currentBytes = size)
        assertEquals(5, JournalCodec.decode(bytes.inputStream(), JournalCodec.MAX_READ_BYTES).entries.size)
    }

    @Test
    fun decodeFromStream() {
        val json = JournalCodec.encode(JournalFile(entries = listOf(full)))
        assertEquals(full, JournalCodec.decode(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8))).entries.single())
    }

    @Test
    fun deeplyNestedJsonIsAFormatError() {
        val deep = """{"version":1,"entries":[],"x":""" + "[".repeat(200_000) + "]".repeat(200_000) + "}"
        assertFailsWith<JournalFormatException> { JournalCodec.decode(deep) }
    }

    @Test
    fun mergeByIdNewestWins() {
        val base = JournalFile(entries = listOf(entry("a", 10, 100, title = "a-old"), entry("b", 10, 300)))
        val incoming = JournalFile(entries = listOf(entry("a", 20, 100, title = "a-new"), entry("c", 5, 200), entry("b", 5, 300, title = "b-older")))
        val m = JournalCodec.merge(base, incoming)
        assertEquals(listOf("b", "c", "a"), m.entries.map { it.id }, "по observedAt убыв.")
        assertEquals("a-new", m.entries.first { it.id == "a" }.title)
        assertEquals("b", m.entries.first { it.id == "b" }.title, "у базы createdAt больше")
        assertEquals(m.entries.size, m.entries.map { it.id }.toSet().size, "без дублей")
        assertEquals(JournalFile().version, m.version)
        // повторный импорт ничего не меняет
        assertEquals(m, JournalCodec.merge(m, incoming))
        // при равном createdAt остаётся запись базы
        val tie = JournalCodec.merge(JournalFile(entries = listOf(entry("x", 1, 1, title = "base"))), JournalFile(entries = listOf(entry("x", 1, 1, title = "in"))))
        assertEquals("base", tie.entries.single().title)
    }

    @Test
    fun mergeRemovesDuplicatesInsideOneFile() {
        val dup = JournalFile(entries = listOf(entry("a", 1, 1, title = "1"), entry("a", 3, 1, title = "3"), entry("a", 2, 1, title = "2")))
        val m = JournalCodec.merge(JournalFile(), dup)
        assertEquals(listOf("3"), m.entries.map { it.title })
    }

    @Test
    fun stats() {
        val catalog = Catalog.default
        val entries = listOf(
            entry("1", 1, 1, listOf("M31", "M31")),
            entry("2", 2, 2, listOf("M42", "NGC7000")),
        )
        assertEquals(2, JournalStats.messierDone(entries, catalog))
        // альтернативное обозначение того же объекта не считается дважды
        assertEquals(2, JournalStats.messierDone(entries + entry("3", 3, 3, listOf("NGC224", "m 31")), catalog))
        assertEquals(0, JournalStats.messierDone(emptyList(), catalog))
        assertEquals(setOf("M31", "M42", "NGC7000"), JournalStats.shotIds(entries))

        val cons = listOf(entry("1", 1, 1, listOf("CON:Ori", "CON:Cyg")), entry("2", 2, 2, listOf("CON:Ori", "M42", "BODY:MARS")))
        assertEquals(2, JournalStats.constellationsDone(cons))
        assertEquals(2, JournalStats.constellationsDone(cons + entry("3", 3, 3, listOf("CON:ori"))), "регистр аббревиатуры не важен")
    }
}
