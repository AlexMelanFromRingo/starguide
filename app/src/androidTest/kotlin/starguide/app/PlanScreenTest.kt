package starguide.app

import android.util.Log
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performScrollToNode
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.app.data.Clock
import starguide.app.data.Settings
import starguide.app.data.WeatherState
import java.time.Instant

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class PlanScreenTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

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

    private fun container(weather: FakeWeatherRepository = FakeWeatherRepository()) =
        FakeAppContainer(clock = Clock { NOW }, weather = weather)

    /** Календарь — элемент ленивого списка: прокрутить к нему, дождаться расчёта 42 ночей. */
    private fun scrollToCalendar() {
        compose.onNodeWithTag("planList").performScrollToKey("calendar")
        compose.waitUntilAtLeastOneExists(hasTestTag("calendar"), 30_000)
        compose.onNodeWithTag("planList").performScrollToNode(hasTestTag("calendar"))
    }

    @Test
    fun tonightHeader_calendarOf42Days_andNightCardOpens() {
        val t0 = System.nanoTime()
        val app = launch(container())
        compose.waitUntilExactlyOneExists(hasTestTag("darkHeader"), 30_000)
        Log.i("PlanScreenTest", "tonight shown in ${(System.nanoTime() - t0) / 1_000_000} ms after launch")
        compose.onNodeWithTag("darkHeader").assertIsDisplayed()
        compose.onNodeWithTag("moonLine").assertIsDisplayed()
        compose.onNodeWithTag("nightTitle").assertIsDisplayed()
        assertTrue("прогноз запрошен для места", (app.weather as FakeWeatherRepository).refreshCount >= 1)

        scrollToCalendar()
        Log.i("PlanScreenTest", "calendar shown in ${(System.nanoTime() - t0) / 1_000_000} ms after launch")
        compose.onAllNodesWithTag("calDay").assertCountEquals(42)

        compose.onAllNodesWithTag("calDay")[10].performClick()
        compose.waitUntilExactlyOneExists(hasTestTag("nightCard"), 30_000)
        compose.waitUntilExactlyOneExists(hasTestTag("darkHeader"), 30_000)
        compose.onNodeWithTag("addCalendar").assertIsDisplayed()
    }

    @Test
    fun weatherError_showsForecastUnavailable_andPlanStillWorks() {
        val weather = FakeWeatherRepository(WeatherState.Error("Unable to resolve host", null, R.string.plan_weather_err_offline))
        launch(container(weather))
        compose.waitUntilExactlyOneExists(hasTestTag("weatherError"), 30_000)
        compose.onNodeWithTag("weatherError").assertIsDisplayed()
        compose.waitUntilExactlyOneExists(hasTestTag("darkHeader"), 30_000)
        scrollToCalendar()
        compose.onAllNodesWithTag("calDay").assertCountEquals(42)
    }

    @Test
    fun noPlace_showsChooseLocationCard() {
        launch(FakeAppContainer(settings = FakeSettingsRepository(Settings(loaded = true, place = null)), clock = Clock { NOW }))
        compose.waitUntilExactlyOneExists(hasTestTag("needPlace"), 30_000)
        compose.onNodeWithTag("needPlace").assertIsDisplayed()
    }

    private companion object {
        val NOW: Instant = Instant.parse("2026-12-14T15:00:00Z")
    }
}
