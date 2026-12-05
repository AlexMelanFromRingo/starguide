package starguide.app

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.core.catalog.Catalog

/**
 * Распознавание: синтетический снимок Ориона (PNG 1600×1200, поле 70°, без EXIF) в MediaStore → «Съёмка» →
 * «Распознать фото» → выбор фото (подмена Photo Picker) → сводка с созвездием Орион → запись в журнал.
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class SolveFlowTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private var scenario: ActivityScenario<MainActivity>? = null
    private var stub: PickerStub? = null
    private val created = ArrayList<String?>()

    @Before
    fun setUp() {
        val img = SynthSky.render(Catalog.default, 83.8, -5.4, 23.0, 70.0, 1600, 1200, seed = 5)
        val uri: Uri = TestMedia.insertPng(context, "sg_test_orion_${System.nanoTime()}.png", img)
        created += uri.toString()
        stub = PickerStub(listOf(uri)).also { instrumentation.addMonitor(it) }
    }

    @After
    fun tearDown() {
        scenario?.close()
        stub?.let { instrumentation.removeMonitor(it) }
        StarGuideApp.overrideContainer = null
        TestMedia.delete(context, created)
    }

    @Test
    fun pickedOrionPhotoIsRecognisedAndAddedToJournal() {
        val app = FakeAppContainer()
        StarGuideApp.overrideContainer = app
        scenario = ActivityScenario.launch(MainActivity::class.java)

        compose.waitUntilExactlyOneExists(hasTestTag("tab_capture"), 30_000)
        compose.onNodeWithTag("tab_capture").performClick()
        val solveGallery = context.getString(R.string.cap_solve_gallery)
        compose.waitUntilAtLeastOneExists(hasText(solveGallery), 30_000)
        // кнопка есть и вверху, и внизу экрана съёмки (камер нет) — берём первую
        compose.onAllNodesWithText(solveGallery)[0].performScrollTo().performClick()

        val pick = context.getString(R.string.proc_pick_photo)
        compose.waitUntilExactlyOneExists(hasText(pick), 30_000)
        val t0 = System.nanoTime()
        compose.onNodeWithText(pick).performClick()

        compose.waitUntilExactlyOneExists(hasTestTag("solve_summary"), 30_000)
        Log.i("SolveFlowTest", "распознано за ${(System.nanoTime() - t0) / 1_000_000} мс")
        assertEquals(1, stub!!.launches)
        val orion = Catalog.default.constellation("Ori")!!.name
        compose.onNodeWithTag("solve_summary").assertTextContains(orion, substring = true)
        compose.onNodeWithTag("solve_image").assertExists()
        compose.onNodeWithTag("solve_object_M42").assertExists()
        compose.onNodeWithTag("solve_object_CON:Ori").assertExists()

        // в журнал: объекты кадра, исходное фото и подписанный снимок
        compose.onNodeWithTag("solve_journal").performScrollTo().performClick()
        compose.waitUntil(30_000) { app.journal.entries.value.isNotEmpty() }
        val e = app.journal.entries.value.single()
        created += e.annotatedUri
        assertEquals("solve", e.source)
        assertTrue(e.targetIds.toString(), "M42" in e.targetIds && "CON:Ori" in e.targetIds)
        assertEquals(listOf(created.first()), e.photoUris)
        assertTrue("подписанный снимок сохранён: ${e.annotatedUri}", e.annotatedUri != null && TestMedia.readable(context, e.annotatedUri!!))
        assertEquals(83.8, e.solvedRaDeg!!, 1.0)
        assertEquals(-5.4, e.solvedDecDeg!!, 1.0)
        assertEquals(70.0, e.solvedFovDeg!!, 3.0)
    }
}
