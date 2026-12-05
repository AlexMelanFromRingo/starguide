package starguide.app.plan

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import starguide.app.MainActivity
import starguide.app.R
import starguide.app.StarGuideApp
import starguide.app.data.CameraLenses
import starguide.app.data.forecastOrCached
import starguide.app.data.matches
import starguide.app.syncCoreLanguage
import starguide.core.journal.JournalStats
import starguide.core.optics.CameraLens
import starguide.core.plan.CalendarNight
import starguide.core.plan.Night
import starguide.core.plan.ScoreWindow
import starguide.core.plan.Scoring
import starguide.core.plan.ShootingCalendar
import starguide.core.plan.Target
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Раз в 6 часов (при наличии сети): свежий прогноз → если в ближайшие 30 ч есть окно с оценкой не ниже порога из настроек
 * и длиной от 1,5 ч, о котором ещё не уведомляли, — уведомление «Ясно и темно 22:10–03:40 · облака 5 % · снимайте M31, Плеяды».
 * Без разрешения на уведомления ничего не делает.
 */
class ClearNightWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        syncCoreLanguage(ctx)
        if (!canNotify(ctx)) return Result.success()
        val container = (ctx as? StarGuideApp)?.container ?: return Result.success()
        val settings = withTimeoutOrNull(10_000) { container.settings.settings.first { it.loaded } } ?: return Result.retry()
        if (!settings.notifyEnabled) return Result.success()
        val place = settings.place ?: return Result.success()

        container.weather.refresh(place.location)
        val now = container.clock.now()
        val forecast = container.weather.state.value.forecastOrCached
            ?.takeIf { it.matches(place.location) && Duration.between(it.fetchedAt, now) <= MAX_FORECAST_AGE }
            ?: return Result.retry()
        val zone = place.zoneId?.let(::zoneOrNull) ?: forecast.timezone?.let(::zoneOrNull) ?: ZoneId.systemDefault()

        val lenses = try {
            CameraLenses.lenses(container.cameraHardware.read())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        }.ifEmpty { CameraLens.FALLBACK }
        withTimeoutOrNull(3_000) { container.journal.loaded.first { it } }
        val shot = JournalStats.shotIds(container.journal.entries.value)

        val alert = withContext(Dispatchers.Default) {
            val first = Night.eveningDateOf(now, zone)
            val nights = ShootingCalendar.build(
                place.location, zone, first, 3, forecast, Target.all(container.catalog), lenses,
                skyBrightnessOf(settings.skyBortle), shot, topN = 3,
            )
            ClearNightCheck.find(nights, now, settings.notifyMinScore, settings.lastNotifiedWindow)
                ?.let { it to PlanCalc.tonightDate(place.location, zone, now) }
        } ?: return Result.success()

        // цвет — по текущим настройкам на момент показа: красный режим мог включиться после планирования
        val red = container.settings.settings.value.redMode
        if (notify(ctx, alert.first, alert.second, zone, red)) {
            container.settings.update { it.copy(lastNotifiedWindow = alert.first.window.start.toEpochMilli()) }
        }
        return Result.success()
    }

    companion object {
        const val WORK_NAME = "clear_nights"
        const val CHANNEL_ID = "clear_nights"
        private const val NOTIFICATION_ID = 1001
        private val MAX_FORECAST_AGE: Duration = Duration.ofHours(12)

        /** Периодическая проверка раз в 6 ч с сетью; уже запланированная не перезапускается. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ClearNightWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        fun canNotify(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                return false
            }
            return NotificationManagerCompat.from(context).areNotificationsEnabled()
        }

        /** Канал «Ясные ночи»; название — на текущем языке (пересоздание обновляет его). */
        fun ensureChannel(context: Context) {
            val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_DEFAULT)
                .setName(context.getString(R.string.plan_channel_name))
                .setDescription(context.getString(R.string.plan_channel_desc))
                .build()
            NotificationManagerCompat.from(context).createNotificationChannel(channel)
        }

        @SuppressLint("MissingPermission") // проверено в canNotify
        internal fun notify(context: Context, alert: ClearNightAlert, tonight: LocalDate, zone: ZoneId, red: Boolean = false): Boolean {
            if (!canNotify(context)) return false
            ensureChannel(context)
            val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
            val hm = DateTimeFormatter.ofPattern(if (starguide.app.ui.uses24Hour(context, locale)) "HH:mm" else "h:mm a", locale).withZone(zone)
            val w = alert.window
            val title = context.getString(
                if (alert.night.night.eveningDate == tonight) R.string.plan_notify_tonight else R.string.plan_notify_tomorrow,
                w.maxScore,
            )
            val clouds = context.getString(R.string.plan_pct, w.meanCloud ?: 0)
            var text = context.getString(R.string.plan_notify_text, hm.format(w.start), hm.format(w.end), clouds)
            val names = alert.night.topTargets.take(3).map { shortName(it.target) }
            if (names.isNotEmpty()) text += " · " + context.getString(R.string.plan_notify_targets, names.joinToString(", "))

            val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            val pending = PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val n = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_night)
                .setColor(ContextCompat.getColor(context, if (red) R.color.night_red_dark else R.color.night_accent))
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
                .build()
            return try {
                NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, n)
                true
            } catch (e: SecurityException) {
                false
            }
        }

        /** Короткое имя для уведомления: «Плеяды», а длинное название — обозначением («M31»). */
        private fun shortName(t: Target): String = when (t) {
            is Target.Dso -> t.name.takeIf { it.isNotBlank() && (it.length <= 16 || t.dso.designation.isEmpty()) } ?: t.dso.designation
            is Target.Planet -> t.name
        }
    }
}

/** Окно, о котором стоит уведомить, и его ночь. */
internal data class ClearNightAlert(val night: CalendarNight, val window: ScoreWindow)

/** Выбор окна для уведомления (без Android — проверяется unit-тестом). */
internal object ClearNightCheck {
    val HORIZON: Duration = Duration.ofHours(30)
    val MIN_LENGTH: Duration = Duration.ofMinutes(90)

    /** Об одной ночи уведомляем один раз: окна, начинающиеся ближе 12 ч к уже объявленному, — та же ночь. */
    private val SAME_NIGHT: Duration = Duration.ofHours(12)

    /**
     * Первое по времени окно с оценкой ≥ [minScore] (каждый час окна), которое ещё не закончилось, начинается в ближайшие 30 ч,
     * длится (от текущего момента) не меньше 1,5 ч и относится к ночи с прогнозом погоды. [lastNotifiedMs] — начало окна
     * из прошлого уведомления (0 — не было).
     */
    fun find(nights: List<CalendarNight>, now: Instant, minScore: Int, lastNotifiedMs: Long): ClearNightAlert? {
        for (n in nights) {
            if (!n.hasForecast) continue
            for (w in Scoring.windows(n.hourly, threshold = minScore)) {
                if (w.end <= now || w.start >= now.plus(HORIZON)) continue
                val from = if (w.start > now) w.start else now
                if (Duration.between(from, w.end) < MIN_LENGTH) continue
                if (lastNotifiedMs != 0L && abs(w.start.toEpochMilli() - lastNotifiedMs) < SAME_NIGHT.toMillis()) continue
                return ClearNightAlert(n, w)
            }
        }
        return null
    }
}
