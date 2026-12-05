package starguide.app

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Переходы между вкладками: «Навести» и «Снять» переключают вкладку, а не кладут чужой экран в стек текущей.
 * Раньше после «План → Навести» вкладка «План» показывала «Небо», а после «Небо → Снять» вкладка «Небо» — «Съёмку».
 */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class NavigationTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @After
    fun tearDown() {
        scenario?.close()
        StarGuideApp.overrideContainer = null
    }

    @Test
    fun crossTabButtons_switchTabs_andTabsKeepTheirOwnScreens() {
        StarGuideApp.overrideContainer = FakeAppContainer()
        scenario = ActivityScenario.launch(MainActivity::class.java)
        compose.waitUntilExactlyOneExists(hasTestTag("darkHeader"), 30_000)
        // цели — ниже в ленивом списке: прокручиваем, пока расчёт ночи не покажет их
        compose.waitUntil(30_000) {
            runCatching { compose.onNodeWithTag("planList").performScrollToNode(hasTestTag("targetPoint")) }.isSuccess
        }
        compose.onAllNodesWithTag("targetPoint").onFirst().performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("sky"), 30_000)

        // «План» снова показывает план, а не «Небо»
        compose.onNodeWithTag("tab_plan").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("planList"), 30_000)
        compose.waitUntilDoesNotExist(hasTestTag("sky"), 30_000)

        // «Небо» помнит цель; «Снять» открывает вкладку «Съёмка»
        compose.onNodeWithTag("tab_sky").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("sky"), 30_000)
        compose.waitUntilExactlyOneExists(hasTestTag("skyShoot"), 30_000)
        compose.onNodeWithTag("skyShoot").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("capture"), 30_000)

        // «Небо» снова показывает небо, а не «Съёмку»
        compose.onNodeWithTag("tab_sky").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("sky"), 30_000)
        compose.waitUntilDoesNotExist(hasTestTag("capture"), 30_000)

        // повторное нажатие на текущую вкладку ничего не ломает
        compose.onNodeWithTag("tab_sky").performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("sky"), 30_000)
    }
}
