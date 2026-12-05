package starguide.app

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import starguide.app.camera.awaitDevice
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Резервная копия, ExposureProbe. */
class PlatformHardeningTest {
    private fun includes(file: String, section: String? = null): List<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file"))
        val root = if (section == null) doc.documentElement else doc.getElementsByTagName(section).item(0) as org.w3c.dom.Element
        val nodes = root.getElementsByTagName("include")
        return (0 until nodes.length).map { (nodes.item(it) as org.w3c.dom.Element).getAttribute("path") }
    }

    /** Точные координаты и калибровка конкретного телефона (datastore/) не уходят ни в облако, ни на новый телефон. */
    @Test
    fun backupCarriesOnlyTheJournal() {
        assertEquals(listOf("journal.json"), includes("backup_rules.xml"))
        assertEquals(listOf("journal.json"), includes("data_extraction_rules.xml", "cloud-backup"))
        assertEquals(listOf("journal.json"), includes("data_extraction_rules.xml", "device-transfer"))
        for (f in listOf("backup_rules.xml", "data_extraction_rules.xml")) {
            assertFalse(f, File("src/main/res/xml/$f").readText().contains("<include domain=\"file\" path=\"datastore"))
        }
    }

    private class Device : AutoCloseable {
        var closed = 0
        override fun close() { closed++ }
    }

    /** onOpened после отмены (уход с экрана посреди проверки выдержки) — устройство закрывается, камера не остаётся открытой. */
    @Test
    fun deviceOpenedAfterCancellationIsClosed() = runBlocking {
        var opened: ((Device) -> Unit)? = null
        val job = launch(start = CoroutineStart.UNDISPATCHED) { awaitDevice<Device> { o, _ -> opened = o } }
        job.cancelAndJoin()
        val d = Device()
        opened!!(d)
        assertEquals(1, d.closed)
    }

    @Test
    fun openedDeviceIsReturnedAndFailureIsThrown() = runBlocking {
        val d = Device()
        assertTrue(awaitDevice<Device> { o, _ -> o(d) } === d)
        assertEquals(0, d.closed)
        val r = runCatching { awaitDevice<Device> { _, f -> f(IllegalStateException("camera error 3")) } }
        assertEquals("camera error 3", r.exceptionOrNull()?.message)
    }
}
