package starguide.app

import android.content.Context
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.Configuration
import androidx.work.testing.WorkManagerTestInitHelper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.core.catalog.Catalog
import java.io.File

/**
 * Сложение: 6 синтетических PNG одного поля со сдвигами в MediaStore → «Съёмка» → «Сложить из галереи» → выбор
 * (подмена Photo Picker) → «Сложить» → фоновая работа (WorkManager для тестов) → отчёт «использовано ≥ 5 из 6»,
 * JPEG результата читается, запись журнала, временные кадры удалены.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class StackFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: PickerStub? = null
    private val created = ArrayList<String?>()

    @Before
    fun setUp() {
        WorkManagerTestInitHelper.initializeTestWorkManager(
            context,
            Configuration.Builder().setMinimumLoggingLevel(Log.INFO).build(),
            WorkManagerTestInitHelper.ExecutorsMode.PRESERVE_EXECUTORS,
        )
        val frames = SynthSky.frames(Catalog.default, 83.8, -5.4, 30.0, 800, 600, 6, maxShiftPx = 12.0, maxRotationDeg = 0.4, noise = 0.04, snrMag = 5.5, seed = 3)
        val uris = frames.mapIndexed { i, f -> TestMedia.insertPng(context, "sg_test_frame_${i}_${System.nanoTime()}.png", f) }
        created += uris.map { it.toString() }
        stub = PickerStub(uris).also { instrumentation.addMonitor(it) }
    }

    @After
    fun tearDown() {
        scenario?.close()
        stub?.let { instrumentation.removeMonitor(it) }
        StarGuideApp.overrideContainer = null
        TestMedia.delete(context, created)
    }

    @Test
    fun sixShiftedFramesAreStackedInTheBackground() {
        val app = FakeAppContainer()
        StarGuideApp.overrideContainer = app
        scenario = ActivityScenario.launch(MainActivity::class.java)

        compose.waitUntilExactlyOneExists(hasTestTag("tab_capture"), 30_000)
        compose.onNodeWithTag("tab_capture").performClick()
        val stackGallery = context.getString(R.string.cap_stack_gallery)
        compose.waitUntilAtLeastOneExists(hasText(stackGallery), 30_000)
        // кнопка есть и вверху, и внизу экрана съёмки (камер нет) — берём первую
        compose.onAllNodesWithText(stackGallery)[0].performScrollTo().performClick()

        compose.waitUntilExactlyOneExists(hasTestTag("stack_pick"), 30_000)
        compose.onNodeWithTag("stack_pick").performClick()
        val picked = context.resources.getQuantityString(R.plurals.proc_picked, 6, 6)
        compose.waitUntilExactlyOneExists(hasText(picked), 30_000)

        val t0 = System.nanoTime()
        compose.onNodeWithTag("stack_start").performScrollTo().performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("stack_report"), 120_000)
        Log.i("StackFlowTest", "сложено за ${(System.nanoTime() - t0) / 1_000_000} мс")

        val report = compose.onNodeWithTag("stack_report").fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
        val used = Regex("\\d+").find(report)!!.value.toInt()
        assertTrue("отчёт: $report", used >= 5)

        // запись журнала: JPEG результата существует и читается
        compose.waitUntil(30_000) { app.journal.entries.value.isNotEmpty() }
        val e = app.journal.entries.value.single()
        val jpeg = e.photoUris.single()
        created += jpeg
        assertEquals("stack", e.source)
        assertEquals(used, e.frames)
        assertTrue("JPEG результата читается: $jpeg", TestMedia.readable(context, jpeg))
        compose.waitUntilExactlyOneExists(hasTestTag("stack_preview"), 30_000)
        // TIFF рядом (по имени файла) — удалить вместе с JPEG
        created += findSibling(jpeg)
        // временные кадры удалены
        val tmp = File(context.cacheDir, "stack")
        assertTrue("временные кадры: ${tmp.walkTopDown().filter { it.isFile }.toList()}", tmp.walkTopDown().none { it.isFile && it.name.endsWith(".sgf") })
    }

    /** TIFF из той же папки результата (ссылка по имени). */
    private fun findSibling(jpegUri: String): String? = runCatching {
        val r = context.contentResolver
        val name = r.query(android.net.Uri.parse(jpegUri), arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        } ?: return null
        val tif = name.substringBeforeLast('.') + ".tif"
        val coll = android.provider.MediaStore.Images.Media.getContentUri(android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY)
        r.query(coll, arrayOf(android.provider.MediaStore.MediaColumns._ID), "${android.provider.MediaStore.MediaColumns.DISPLAY_NAME}=?", arrayOf(tif), null)?.use { c ->
            if (c.moveToFirst()) android.content.ContentUris.withAppendedId(coll, c.getLong(0)).toString() else null
        }
    }.getOrNull()
}
