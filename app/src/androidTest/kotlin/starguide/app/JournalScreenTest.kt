package starguide.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.app.data.JournalWarning
import starguide.core.journal.JournalEntry

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class JournalScreenTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    /** Подменить контейнер и только потом запустить Activity (контейнер берётся в onCreate). */
    private fun launch(container: FakeAppContainer): FakeAppContainer {
        StarGuideApp.overrideContainer = container
        scenario = ActivityScenario.launch(MainActivity::class.java)
        return container
    }

    @After
    fun tearDown() {
        scenario?.close()
        StarGuideApp.overrideContainer = null
    }

    private fun openJournal() {
        compose.waitUntilExactlyOneExists(hasTestTag("tab_journal"), 30_000)
        compose.onNodeWithTag("tab_journal").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("journal_add"), 30_000)
    }

    private fun entry(id: String, target: String, title: String, observedAt: Long) = JournalEntry(
        id = id, createdAt = observedAt, observedAt = observedAt, title = title, targetIds = listOf(target),
        exposureS = 10.0, iso = 1600, frames = 30, rating = 3, notes = "test notes",
    )

    @Test
    fun manualEntryForM31_appearsInListAndCountsTowardsMessier() {
        val app = launch(FakeAppContainer())
        openJournal()
        compose.onNodeWithTag("journal_messier").assertTextEquals("0/110")

        compose.onNodeWithTag("journal_add").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_object_search"), 30_000)
        compose.onNodeWithTag("entry_object_search").performTextInput("M31")
        compose.waitUntilExactlyOneExists(hasTestTag("entry_object_result_M31"), 30_000)
        compose.onNodeWithTag("entry_object_result_M31").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_target_M31"), 30_000)
        compose.onNodeWithTag("entry_save").performClick()

        compose.waitUntilExactlyOneExists(hasTestTag("journal_entry"), 30_000)
        compose.onNodeWithTag("journal_entry").assertTextContains("M31", substring = true)
        compose.onNodeWithTag("journal_messier").assertTextEquals("1/110")

        val saved = app.journal.entries.value.single()
        assertEquals(listOf("M31"), saved.targetIds)
        assertEquals("manual", saved.source)
        assertEquals(FakeAppContainer.NOW.toEpochMilli(), saved.observedAt)
        assertTrue("заголовок по объекту: ${saved.title}", saved.title.startsWith("M31"))
        // координаты места — только округлённые до 0,01°
        assertEquals(50.45, saved.latRounded!!, 1e-9)
        assertEquals(30.52, saved.lonRounded!!, 1e-9)
    }

    @Test
    fun entryCanBeOpenedEditedAndDeleted() {
        val app = launch(FakeAppContainer(journal = FakeJournalRepository(listOf(entry("e1", "M42", "Orion Nebula test", 1_700_000_000_000L)))))
        openJournal()
        compose.waitUntilExactlyOneExists(hasTestTag("journal_entry"), 30_000)
        compose.onNodeWithTag("journal_messier").assertTextEquals("1/110")

        compose.onNodeWithTag("journal_entry").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_details"), 30_000)
        compose.onNodeWithTag("entry_open_atlas_M42").assertExists()
        compose.onNodeWithTag("entry_notes_text").performScrollTo().assertTextEquals("test notes")

        // правка: число кадров
        compose.onNodeWithTag("entry_edit").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_frames"), 30_000)
        compose.onNodeWithTag("entry_frames").performScrollTo().performTextReplacement("45")
        compose.onNodeWithTag("entry_save").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_details"), 30_000)
        compose.waitUntil(30_000) { app.journal.entries.value.single().frames == 45 }
        val edited = app.journal.entries.value.single()
        assertEquals("e1", edited.id)
        assertEquals("Orion Nebula test", edited.title)
        assertEquals(10.0 * 45, edited.totalIntegrationS!!, 1e-9)

        // удаление с подтверждением
        compose.onNodeWithTag("entry_delete").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("entry_delete_confirm"), 30_000)
        compose.onNodeWithTag("entry_delete_confirm").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("journal_add"), 30_000)
        compose.waitUntil(30_000) { app.journal.entries.value.isEmpty() }
        compose.waitUntilDoesNotExist(hasTestTag("journal_entry"), 30_000)
        compose.onNodeWithTag("journal_messier").assertTextEquals("0/110")
    }

    @Test
    fun filterByObjectKeepsOnlyMatchingEntries() {
        launch(
            FakeAppContainer(
                journal = FakeJournalRepository(
                    listOf(entry("a", "M31", "Andromeda", 1_700_000_000_000L), entry("b", "M42", "Orion", 1_700_100_000_000L)),
                ),
            ),
        )
        openJournal()
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("journal_entry")).fetchSemanticsNodes().size == 2 }
        compose.onNodeWithTag("journal_filter").performTextInput("M42")
        compose.waitUntil(30_000) { compose.onAllNodes(hasTestTag("journal_entry")).fetchSemanticsNodes().size == 1 }
        compose.onNodeWithTag("journal_entry").assertTextContains("Orion", substring = true)
    }

    @Test
    fun damagedJournalWarningIsShownAndCanBeDismissed() {
        launch(FakeAppContainer(journal = FakeJournalRepository(warning = JournalWarning.Damaged("journal.broken-1700000000000.json"))))
        openJournal()
        compose.waitUntilExactlyOneExists(hasTestTag("journal_warning"), 30_000)
        compose.onNodeWithTag("journal_warning").assertTextContains("journal.broken-1700000000000.json", substring = true)
        compose.onNodeWithTag("journal_warning_dismiss").performClick()
        compose.waitUntilDoesNotExist(hasTestTag("journal_warning"), 30_000)
    }
}
