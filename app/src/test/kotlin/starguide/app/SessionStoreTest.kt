package starguide.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CaptureViewModel
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ManualCamera
import starguide.app.camera.SeriesState
import starguide.app.data.CameraHardwareSource
import starguide.app.data.SessionStore
import java.io.File

/** Временные копии RAW: размер, удаление, уборка при запуске, удаление после сложения. */
class SessionStoreTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val json = Json { encodeDefaults = true }
    private val day = 24L * 3600 * 1000
    private val now = 1_800_000_000_000L

    private fun settings() = CaptureSettings("0", 10.0, 1600, 3)

    /** Сессия [id] с [frames] кадрами: копия RAW по [rawBytes] байт; [inGallery] — у кадров есть DNG/JPEG в галерее. */
    private fun session(root: File, id: String, ageDays: Long, frames: Int = 3, rawBytes: Int = 1000, inGallery: Boolean = true, stacked: Boolean = false): File {
        val d = File(root, id).apply { mkdirs() }
        val list = (0 until frames).map { i ->
            File(d, "f$i.raw16").writeBytes(ByteArray(rawBytes))
            File(d, "f$i.json").writeText("{}")
            CapturedFrame(i, false, 0L, 10_000_000_000L, 1600, dngUri = if (inGallery) "content://media/external/images/media/$i" else null, rawFile = "f$i.raw16")
        }
        val info = CaptureSessionInfo(id, now - ageDays * day, settings(), frames = list, completed = true, stacked = stacked)
        File(d, "session.json").writeText(json.encodeToString(CaptureSessionInfo.serializer(), info))
        return d
    }

    @Test
    fun listsSizesAndDeletesExceptPinned() {
        val root = tmp.newFolder("sessions")
        session(root, "a", 1, frames = 2, rawBytes = 5000)
        session(root, "b", 2, frames = 1, rawBytes = 7000)
        val store = SessionStore(root)
        val list = store.list()
        assertEquals(listOf("a", "b"), list.map { it.id })
        assertTrue(list[0].bytes >= 10_000 && list[1].bytes >= 7000)
        assertEquals(list.sumOf { it.bytes }, store.totalBytes())

        store.pin("a")
        assertFalse("закреплённую (снимаемую) не удалить", store.delete("a"))
        assertEquals(1, store.deleteAll())
        assertEquals(listOf("a"), store.list().map { it.id })
        store.unpin("a")
        assertTrue(store.delete("a"))
        assertEquals(0L, store.totalBytes())
        assertFalse("путь вне папки сессий", store.delete(".."))
    }

    @Test
    fun autoCleanRemovesOnlyOldSessionsThatAreSafeToDrop() {
        val root = tmp.newFolder("sessions")
        session(root, "old-saved", 15)
        session(root, "old-stacked", 20, inGallery = false, stacked = true)
        session(root, "old-raw-only", 30, inGallery = false)
        session(root, "fresh", 3)
        File(root, "broken").apply { mkdirs(); setLastModified(now - 40 * day) }
        val store = SessionStore(root)
        store.pin("old-saved")
        assertEquals(2, store.autoClean(now))
        assertEquals(
            "закреплённая, свежая и единственная копия кадров (нет в галерее) остаются",
            setOf("old-saved", "old-raw-only", "fresh"), store.list().map { it.id }.toSet(),
        )
        store.unpin("old-saved")
        assertEquals(1, store.autoClean(now))
    }

    @Test
    fun afterAStackRawCopiesGoAndTheFolderGoesOnceTheJournalHasTheEntry() {
        val root = tmp.newFolder("sessions")
        val d = session(root, "s1", 0)
        val store = SessionStore(root)
        store.onStacked("s1", journalEntryExists = false)
        assertEquals("остался только session.json", listOf("session.json"), d.list()!!.toList())
        val info = Json { ignoreUnknownKeys = true }.decodeFromString(CaptureSessionInfo.serializer(), File(d, "session.json").readText())
        assertTrue("отмечена как сложенная", info.stacked)
        assertEquals(3, info.frames.size)

        val d2 = session(root, "s2", 0)
        store.onStacked("s2", journalEntryExists = true)
        assertFalse("запись в журнале есть — папки нет", d2.exists())
    }
}

/** Экран съёмки: размер копий RAW и удаление (снимаемая сессия закреплена). */
@OptIn(ExperimentalCoroutinesApi::class)
class CaptureRawCopiesTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private val dispatcher = StandardTestDispatcher()

    @org.junit.Before fun setUp() = Dispatchers.setMain(dispatcher)

    @org.junit.After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun captureScreenShowsRawCopiesSizeAndDeletesThem() = runTest(dispatcher) {
        val c = object : TestContainer(tmp = tmp.root) {
            override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
                override suspend fun read() = listOf(hw("0", 5.0f))
            }
        }
        File(c.sessionsDir, "old").mkdirs()
        File(c.sessionsDir, "old/f.raw16").writeBytes(ByteArray(600_000))
        val vm = CaptureViewModel(c, null, c.sessionsDir)
        advanceUntilIdle()
        assertTrue(vm.ui.value.rawCopiesBytes >= 600_000)
        vm.deleteRawCopies()
        advanceUntilIdle()
        assertEquals(0L, vm.ui.value.rawCopiesBytes)
        assertFalse(File(c.sessionsDir, "old").exists())
    }

    @Test
    fun theSessionBeingShotIsPinnedUntilTheSeriesEnds() = runTest(dispatcher) {
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val c = object : TestContainer(tmp = tmp.root) {
            override val cameraHardware: CameraHardwareSource = object : CameraHardwareSource {
                override suspend fun read() = listOf(hw("0", 5.0f))
            }
            override fun newManualCamera(): ManualCamera = object : ManualCamera by super.newManualCamera() {
                override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
                    sessionDir.mkdirs()
                    File(sessionDir, "f.raw16").writeBytes(ByteArray(1000))
                    onFrame(CapturedFrame(startIndex, dark, 0L, null, null, rawFile = "f.raw16"))
                    gate.await()
                }
            }
        }
        val vm = CaptureViewModel(c, null, c.sessionsDir)
        advanceUntilIdle()
        vm.selectLens(lens("0", 5.0, 1.0))
        vm.update { it.copy(frames = 1, darkFrames = 0, delayS = 0) }
        vm.start(null)
        advanceUntilIdle()
        assertTrue(vm.ui.value.series is SeriesState.Running)
        assertEquals("снимаемая сессия не удаляется", 0, c.sessions.deleteAll())
        gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(vm.ui.value.series is SeriesState.Done)
        assertEquals("после серии — можно", 1, c.sessions.deleteAll())
    }
}
