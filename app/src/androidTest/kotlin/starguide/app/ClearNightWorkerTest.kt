package starguide.app

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.rule.GrantPermissionRule
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import starguide.app.data.Clock
import starguide.app.data.WeatherState
import starguide.app.plan.ClearNightWorker
import starguide.core.weather.Forecast
import starguide.core.weather.WeatherHour
import java.time.Duration
import java.time.Instant

@RunWith(AndroidJUnit4::class)
class ClearNightWorkerTest {
    @get:Rule
    val permission: GrantPermissionRule =
        if (Build.VERSION.SDK_INT >= 33) GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS) else GrantPermissionRule.grant()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val manager = context.getSystemService(NotificationManager::class.java)

    // 8 декабря 2026, 14:00 по Киеву; 9-го новолуние — ночь тёмная, всё решают облака
    private val now = Instant.parse("2026-12-08T12:00:00Z")

    @After
    fun tearDown() {
        manager.cancelAll()
        StarGuideApp.overrideContainer = null
    }

    /** Почасовой прогноз: облачность [cloud] этой ночью, дальше — сплошные облака. */
    private fun forecast(cloud: Int): Forecast {
        val start = now.minus(Duration.ofHours(12))
        val cloudyFrom = now.plus(Duration.ofHours(24))
        val hours = (0 until 24 * 4).map { i ->
            val t = start.plus(Duration.ofHours(i.toLong()))
            val c = if (t < cloudyFrom) cloud else 100
            WeatherHour(t, c, c, 0, 0, 60, -8.0, 0.0, 5.0, 10.0, 20000.0, 0)
        }
        return Forecast(now, FakeAppContainer.KYIV.location.latDeg, FakeAppContainer.KYIV.location.lonDeg, "Europe/Kyiv", hours)
    }

    private fun container(cloud: Int) =
        FakeAppContainer(clock = Clock { now }, weather = FakeWeatherRepository(WeatherState.Ready(forecast(cloud), stale = false)))

    private fun runWorker(): ListenableWorker.Result = runBlocking {
        TestListenableWorkerBuilder<ClearNightWorker>(context).build().doWork()
    }

    /**
     * Есть ли уведомление канала. Система добавляет его асинхронно, поэтому ждём до [timeoutMs]
     * (для проверки отсутствия — ждём весь срок, чтобы запоздалое уведомление не проскочило).
     */
    private fun posted(timeoutMs: Long = 5_000): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (true) {
            if (manager.activeNotifications.any { it.notification.channelId == ClearNightWorker.CHANNEL_ID }) return true
            if (System.currentTimeMillis() >= end) return false
            Thread.sleep(100)
        }
    }

    @Test
    fun clearNightAhead_notifiesOnce_andRemembersWindow() {
        val c = container(cloud = 0)
        StarGuideApp.overrideContainer = c

        assertEquals(ListenableWorker.Result.success(), runWorker())
        val last = c.settings.settings.value.lastNotifiedWindow
        assertTrue("окно запомнено", last > 0)
        assertTrue("уведомление показано", posted())

        manager.cancelAll()
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertFalse("о той же ночи второй раз не уведомляем", posted(timeoutMs = 1_500))
    }

    @Test
    fun cloudyNights_noNotification() {
        val c = container(cloud = 100)
        StarGuideApp.overrideContainer = c
        assertEquals(ListenableWorker.Result.success(), runWorker())
        assertEquals(0L, c.settings.settings.value.lastNotifiedWindow)
        assertFalse(posted(timeoutMs = 1_500))
    }
}
