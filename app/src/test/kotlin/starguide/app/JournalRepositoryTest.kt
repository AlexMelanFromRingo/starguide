package starguide.app

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.data.FileJournalRepository
import starguide.app.data.JournalWarning
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import starguide.core.journal.JournalFormatException
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File

class JournalRepositoryTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun entry(id: String, observedAt: Long, createdAt: Long = observedAt, title: String = id, targets: List<String> = listOf(id)) =
        JournalEntry(id = id, createdAt = createdAt, observedAt = observedAt, title = title, targetIds = targets)

    private fun TestScope.repo(file: File, scope: CoroutineScope = this) =
        FileJournalRepository(file, scope, StandardTestDispatcher(testScheduler), nowMillis = { 1_700_000_000_000L })

    private fun journalFile() = File(tmp.root, "journal.json")

    @Test
    fun `add, update and delete survive a new repository instance`() = runTest {
        val file = journalFile()
        val a = repo(file)
        a.add(entry("e1", observedAt = 1_000))
        a.add(entry("e2", observedAt = 3_000))
        a.add(entry("e3", observedAt = 2_000))
        a.update(entry("e1", observedAt = 1_000, createdAt = 5_000, title = "M31, second night"))
        a.delete("e3")
        assertEquals(listOf("e2", "e1"), a.entries.value.map { it.id })

        val b = repo(file)
        advanceUntilIdle()
        assertTrue(b.loaded.value)
        assertEquals(listOf("e2", "e1"), b.entries.value.map { it.id })
        assertEquals("M31, second night", b.entries.value.last().title)
        assertNull(b.warning.value)
    }

    @Test
    fun `entries are sorted by observation time, newest first, and add replaces the same id`() = runTest {
        val r = repo(journalFile())
        r.add(entry("old", observedAt = 10))
        r.add(entry("new", observedAt = 30))
        r.add(entry("mid", observedAt = 20))
        r.add(entry("old", observedAt = 40, title = "moved"))
        assertEquals(listOf("old", "new", "mid"), r.entries.value.map { it.id })
        assertEquals(3, r.entries.value.size)
    }

    @Test
    fun `missing file is an empty journal without warning`() = runTest {
        val r = repo(journalFile())
        advanceUntilIdle()
        assertTrue(r.loaded.value)
        assertTrue(r.entries.value.isEmpty())
        assertNull(r.warning.value)
    }

    @Test
    fun `corrupted file is moved aside, journal starts empty and a warning is shown`() = runTest {
        val file = journalFile()
        file.writeText("{\"version\":1,\"entries\":[{\"id\":\"x\",")
        val r = repo(file)
        advanceUntilIdle()

        assertTrue(r.loaded.value)
        assertTrue(r.entries.value.isEmpty())
        val broken = tmp.root.listFiles()!!.filter { it.name.startsWith("journal.broken-") && it.name.endsWith(".json") }
        assertEquals(1, broken.size)
        assertEquals("{\"version\":1,\"entries\":[{\"id\":\"x\",", broken.single().readText())
        val w = r.warning.value
        assertTrue(w is JournalWarning.Damaged)
        assertEquals(broken.single().name, (w as JournalWarning.Damaged).backupName)

        // журнал снова пишется, а копия повреждённого файла не тронута
        r.add(entry("e1", observedAt = 1))
        assertEquals(listOf("e1"), repo(file).also { advanceUntilIdle() }.entries.value.map { it.id })
        assertTrue(broken.single().exists())

        r.dismissWarning()
        assertNull(r.warning.value)
    }

    @Test
    fun `unsupported version is treated as damaged`() = runTest {
        val file = journalFile()
        file.writeText("{\"version\":99,\"entries\":[]}")
        val r = repo(file)
        advanceUntilIdle()
        assertTrue(r.warning.value is JournalWarning.Damaged)
        assertFalse(file.exists())
    }

    @Test
    fun `import of garbage fails and keeps the journal`() = runTest {
        val r = repo(journalFile())
        r.add(entry("e1", observedAt = 1))
        for (garbage in listOf("not json at all", "{", "[1,2,3]", "{\"version\":2}", "")) {
            val res = r.importFrom(ByteArrayInputStream(garbage.toByteArray()))
            assertTrue("«$garbage» должен отклоняться", res.isFailure)
            assertTrue(res.exceptionOrNull() is JournalFormatException)
        }
        assertEquals(listOf("e1"), r.entries.value.map { it.id })
    }

    @Test
    fun `import merges by id without duplicates and counts only new entries`() = runTest {
        val file = journalFile()
        val r = repo(file)
        r.add(entry("a", observedAt = 100, createdAt = 100, title = "mine"))
        r.add(entry("b", observedAt = 200, createdAt = 200))

        val incoming = JournalFile(
            entries = listOf(
                entry("a", observedAt = 100, createdAt = 50, title = "older copy"), // старее — не заменяет
                entry("b", observedAt = 200, createdAt = 300, title = "edited elsewhere"), // новее — заменяет
                entry("c", observedAt = 300, createdAt = 300),
                entry("c", observedAt = 300, createdAt = 300),
            ),
        )
        val res = r.importFrom(ByteArrayInputStream(JournalCodec.encode(incoming).toByteArray()))
        assertEquals(1, res.getOrThrow())
        assertEquals(listOf("c", "b", "a"), r.entries.value.map { it.id })
        assertEquals("mine", r.entries.value.first { it.id == "a" }.title)
        assertEquals("edited elsewhere", r.entries.value.first { it.id == "b" }.title)

        // повторный импорт того же файла ничего не добавляет
        assertEquals(0, r.importFrom(ByteArrayInputStream(JournalCodec.encode(incoming).toByteArray())).getOrThrow())

        val reread = repo(file)
        advanceUntilIdle()
        assertEquals(listOf("c", "b", "a"), reread.entries.value.map { it.id })
    }

    @Test
    fun `export writes a journal that decodes to the same entries`() = runTest {
        val r = repo(journalFile())
        r.add(entry("e1", observedAt = 1, targets = listOf("M31", "CON:And")).copy(exposureS = 10.0, frames = 60, photoUris = listOf("content://media/picker/0/1")))
        r.add(entry("e2", observedAt = 2))
        val out = ByteArrayOutputStream()
        r.exportTo(out)
        val decoded = JournalCodec.decode(out.toString(Charsets.UTF_8))
        assertEquals(r.entries.value, decoded.entries)
    }
}
