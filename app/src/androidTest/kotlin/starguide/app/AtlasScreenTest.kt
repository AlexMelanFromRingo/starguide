package starguide.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.app.data.Clock
import starguide.app.data.Settings
import starguide.core.catalog.Catalog
import starguide.core.journal.JournalEntry
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class AtlasScreenTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    /** Киев, 14 декабря 2026, 17:00 местного времени. */
    private val clock = Clock { Instant.parse("2026-12-14T15:00:00Z") }

    private fun launch(container: FakeAppContainer = FakeAppContainer(clock = clock)): FakeAppContainer {
        StarGuideApp.overrideContainer = container
        scenario = ActivityScenario.launch(MainActivity::class.java)
        return container
    }

    @After
    fun tearDown() {
        scenario?.close()
        StarGuideApp.overrideContainer = null
    }

    private fun openAtlas() {
        compose.waitUntilExactlyOneExists(hasTestTag("tab_atlas"), 30_000)
        compose.onNodeWithTag("tab_atlas").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("atlas_search"), 30_000)
    }

    private fun searchAndOpenM42() {
        compose.onNodeWithTag("atlas_search").performTextInput("M42")
        compose.waitUntilExactlyOneExists(hasTestTag("atlas_row_M42"), 30_000)
        compose.onNodeWithTag("atlas_row_M42").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("object_screen"), 30_000)
    }

    @Test
    fun searchM42_opensCardWithTitleAndAltitudeChart() {
        launch()
        openAtlas()
        searchAndOpenM42()
        // название — на языке устройства (его выставляет Activity), как в каталоге
        val title = Catalog.default.dso("M42")!!.name
        compose.waitUntilExactlyOneExists(hasText(title), 30_000)
        compose.onNode(hasText(title)).assertIsDisplayed()

        // видимость этой ночью считается в фоне, затем появляется график
        // на маленьком экране график ниже видимой области ленивого списка и не создан, пока до него не прокрутили
        compose.waitUntilExactlyOneExists(hasTestTag("object_screen"), 30_000)
        compose.waitUntil(45_000) {
            runCatching { compose.onNodeWithTag("object_screen").performScrollToNode(hasTestTag("altitudeChart")) }.isSuccess
        }
        compose.onNodeWithTag("altitudeChart").assertIsDisplayed()
    }

    @Test
    fun pointButton_navigatesToSkyTab() {
        launch()
        openAtlas()
        searchAndOpenM42()
        compose.waitUntilExactlyOneExists(hasTestTag("object_point"), 30_000)
        compose.onNodeWithTag("object_point").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("sky"), 30_000)
        compose.onNodeWithTag("tab_sky").assertIsSelected()
    }

    @Test
    fun shotObjectIsMarkedInTheList() {
        val entry = JournalEntry(id = "e1", createdAt = 1L, observedAt = 1L, title = "Orion", targetIds = listOf("NGC1976"))
        launch(FakeAppContainer(clock = clock, journal = FakeJournalRepository(listOf(entry))))
        openAtlas()
        compose.onNodeWithTag("atlas_search").performTextInput("M42")
        compose.waitUntilExactlyOneExists(hasTestTag("atlas_row_M42"), 30_000)
        // отметка внутри нажимаемой строки — её семантика слита со строкой, ищем в несклеенном дереве
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("atlas_shot_M42"), useUnmergedTree = true).fetchSemanticsNodes().size == 1 }
        // для TalkBack отметка читается вместе со строкой
        val shot = InstrumentationRegistry.getInstrumentation().targetContext.getString(R.string.atlas_shot)
        compose.onNode(hasAnyAncestor(hasTestTag("atlas_row_M42")) and hasContentDescription(shot)).assertExists()
    }

    @Test
    fun withoutPlace_listShowsHintAndRows() {
        launch(FakeAppContainer(clock = clock, settings = FakeSettingsRepository(Settings(loaded = true, place = null))))
        openAtlas()
        compose.waitUntilExactlyOneExists(hasTestTag("atlas_place_hint"), 30_000)
        compose.waitUntilExactlyOneExists(hasTestTag("atlas_row_M1"), 30_000)
    }
}
