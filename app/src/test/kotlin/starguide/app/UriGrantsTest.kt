package starguide.app

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.data.FileJournalRepository
import starguide.app.data.UriGrants
import starguide.app.data.ViewerAccess
import starguide.app.data.journalUris
import starguide.app.data.releaseUnused
import starguide.app.data.viewerAccess
import starguide.core.journal.JournalCodec
import starguide.core.journal.JournalEntry
import starguide.core.journal.JournalFile
import java.io.File

/** Права, которые ведёт тест: что взято и что отдано. */
class FakeGrants(private val ownMedia: Set<String> = emptySet()) : UriGrants {
    val held = LinkedHashSet<String>()
    val taken = ArrayList<String>()
    val released = ArrayList<String>()

    override fun take(uri: String): Boolean {
        taken += uri
        held += uri
        return true
    }

    override fun release(uri: String) {
        released += uri
        held -= uri
    }

    override fun persisted(): Set<String> = held.toSet()
    override fun isOwnMedia(uri: String) = uri in ownMedia
}

/** Постоянные права на снимки (их 128–512 на приложение) и передача права просмотрщику. */
class UriGrantsTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val picked = "content://media/picker/0/com.android.providers.media.photopicker/media/1000000034"
    private val picked2 = "content://media/picker/0/com.android.providers.media.photopicker/media/1000000035"

    private fun entry(id: String, photos: List<String>, annotated: String? = null) =
        JournalEntry(id = id, createdAt = 1, observedAt = 1, title = id, targetIds = listOf("M31"), photoUris = photos, annotatedUri = annotated)

    @Test
    fun journalTakesGrantsForNewPhotosAndReleasesThemWhenNoEntryNeedsThem() = runTest {
        val grants = FakeGrants()
        val repo = FileJournalRepository(File(tmp.root, "journal.json"), this, StandardTestDispatcher(testScheduler), grants = grants)
        repo.add(entry("a", listOf(picked, picked2)))
        assertEquals("фото попали в журнал — право взято", setOf(picked, picked2), grants.held)
        repo.add(entry("b", listOf(picked)))
        // фото убрано из записи a, но его держит запись b
        repo.update(entry("a", listOf(picked2)))
        assertEquals(emptyList<String>(), grants.released)
        repo.update(entry("a", emptyList()))
        assertEquals("фото убрано и больше нигде не нужно — право отдано", listOf(picked2), grants.released)
        repo.delete("b")
        assertEquals("запись удалена — право отдано", listOf(picked2, picked), grants.released)
        assertTrue(grants.held.isEmpty())
    }

    @Test
    fun importedEntriesWithForeignUrisDoNotBreakTheJournal() = runTest {
        val grants = object : UriGrants by FakeGrants() {
            override fun take(uri: String): Boolean = throw SecurityException("no grant to persist")
        }
        val repo = FileJournalRepository(File(tmp.root, "journal.json"), this, StandardTestDispatcher(testScheduler), grants = grants)
        val incoming = JournalCodec.encode(JournalFile(JournalCodec.CURRENT_VERSION, listOf(entry("x", listOf("content://io.github.alexmelanfromringo.starguide.files/cache/journal.json")))))
        assertTrue(repo.importFrom(incoming.byteInputStream()).isSuccess)
        assertEquals(1, repo.entries.value.size)
    }

    @Test
    fun releaseKeepsUrisStillInUse() {
        val g = FakeGrants().apply { held += listOf(picked, picked2) }
        val keep = journalUris(listOf(entry("a", listOf(picked2)), entry("b", emptyList(), annotated = "content://media/external/images/media/9")))
        assertEquals(setOf(picked2, "content://media/external/images/media/9"), keep)
        g.releaseUnused(listOf(picked, picked2, picked), keep)
        assertEquals("отдано однажды и только ненужное", listOf(picked), g.released)
    }

    @Test
    fun viewerGetsAReadGrantOnlyForOwnMediaOrPersistedUris() {
        val own = "content://media/external_primary/images/media/42"
        val othersGallery = "content://media/external/images/media/7"
        val ownFiles = "content://io.github.alexmelanfromringo.starguide.files/cache/journal.json"
        val foreign = "content://com.evil.provider/secret"
        val isOwn = { u: String -> u == own }
        assertEquals(ViewerAccess.WITH_GRANT, viewerAccess(own, emptySet(), isOwn))
        assertEquals(ViewerAccess.WITH_GRANT, viewerAccess(picked, setOf(picked), isOwn))
        assertEquals("чужой снимок галереи — без права, просмотрщик читает сам", ViewerAccess.WITHOUT_GRANT, viewerAccess(othersGallery, emptySet(), isOwn))
        assertEquals("Photo Picker без постоянного права — без права", ViewerAccess.WITHOUT_GRANT, viewerAccess(picked2, setOf(picked), isOwn))
        assertEquals("свой FileProvider из импортированного журнала — не открывать", ViewerAccess.REFUSE, viewerAccess(ownFiles, emptySet(), isOwn))
        assertEquals(ViewerAccess.REFUSE, viewerAccess(foreign, emptySet(), isOwn))
        assertEquals(ViewerAccess.REFUSE, viewerAccess("file:///data/data/io.github.alexmelanfromringo.starguide/files/journal.json", emptySet(), isOwn))
        assertEquals(ViewerAccess.REFUSE, viewerAccess("not a uri at all %%%", emptySet(), isOwn))
        assertEquals("проверка владельца упала — права нет", ViewerAccess.WITHOUT_GRANT, viewerAccess(othersGallery, emptySet()) { throw SecurityException() })
    }
}
