package starguide.app.plan

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import starguide.app.R
import starguide.core.optics.ExposureAdvisor
import starguide.core.plan.CalendarNight
import starguide.core.plan.NightKind
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/** Итог экспорта — для короткого сообщения на экране. */
enum class ExportResult { DONE, NO_CALENDAR, NO_NIGHTS, NO_APP }

/**
 * Экспорт ночей во внешний календарь: вставка одной ночи через системный экран календаря (Intent, без разрешений)
 * и общий файл .ics через FileProvider (`cache/share/`).
 */
object CalendarExport {
    private const val ICS_NAME = "starguide-nights.ics"

    /** Время события: лучшее окно, иначе тёмное время, иначе от заката до восхода. */
    fun interval(n: CalendarNight): Pair<Instant, Instant> {
        n.bestWindow?.let { if (it.end > it.start) return it.start to it.end }
        val ds = n.night.darkStart
        val de = n.night.darkEnd
        if (ds != null && de != null && de > ds) return ds to de
        return n.night.windowStart to n.night.windowEnd
    }

    /** Событие «ночь для съёмки» в приложении календаря (ACTION_INSERT — разрешение на календарь не нужно). */
    fun insertIntent(n: CalendarNight, title: String, description: String): Intent {
        val (start, end) = interval(n)
        return Intent(Intent.ACTION_INSERT)
            .setData(CalendarContract.Events.CONTENT_URI)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start.toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, end.toEpochMilli())
            .putExtra(CalendarContract.Events.TITLE, title)
            .putExtra(CalendarContract.Events.DESCRIPTION, description)
            .putExtra(CalendarContract.Events.AVAILABILITY, CalendarContract.Events.AVAILABILITY_FREE)
    }

    /** Открыть экран добавления события в приложении календаря. */
    fun addToCalendar(context: Context, n: CalendarNight, zone: ZoneId): ExportResult = try {
        context.startActivity(insertIntent(n, title(context, n), description(context, n, zone)))
        ExportResult.DONE
    } catch (e: ActivityNotFoundException) {
        ExportResult.NO_CALENDAR
    }

    /** Отправить .ics с хорошими ночами через системное «Поделиться». */
    suspend fun shareIcs(context: Context, ex: IcsExport?): ExportResult = when {
        ex == null -> ExportResult.DONE
        ex.nights == 0 -> ExportResult.NO_NIGHTS
        else -> try {
            context.startActivity(shareIntent(context, icsUri(context, ex.text)))
            ExportResult.DONE
        } catch (e: ActivityNotFoundException) {
            ExportResult.NO_APP
        }
    }

    /** Записать .ics в `cache/share/` и отдать content:// для отправки. */
    suspend fun icsUri(context: Context, text: String): Uri = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "share").apply { mkdirs() }
        val file = File(dir, ICS_NAME)
        file.writeText(text, Charsets.UTF_8)
        FileProvider.getUriForFile(context, context.packageName + ".files", file)
    }

    /** Поделиться файлом .ics (text/calendar) с правом чтения для получателя. */
    fun shareIntent(context: Context, uri: Uri): Intent {
        val send = Intent(Intent.ACTION_SEND)
            .setType("text/calendar")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.plan_ics_subject))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(ICS_NAME, uri)
        return Intent.createChooser(send, context.getString(R.string.plan_share_ics)).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    fun title(context: Context, n: CalendarNight): String {
        val head = context.getString(R.string.plan_event_title, n.score)
        val names = n.topTargets.take(3).joinToString(", ") { it.target.name }
        return if (names.isEmpty()) head else "$head — $names"
    }

    fun description(context: Context, n: CalendarNight, zone: ZoneId): String {
        val locale = context.resources.configuration.locales[0] ?: Locale.getDefault()
        val hm = DateTimeFormatter.ofPattern(if (starguide.app.ui.uses24Hour(context, locale)) "HH:mm" else "h:mm a", locale).withZone(zone)
        fun t(i: Instant?) = i?.let(hm::format) ?: "—"
        val lines = ArrayList<String>()
        val nb = n.night
        if (nb.kind != NightKind.NORMAL) lines += nb.kind.description
        if (nb.darkStart != null && nb.darkEnd != null) lines += context.getString(R.string.plan_desc_dark, t(nb.darkStart), t(nb.darkEnd))
        n.bestWindow?.let { w ->
            lines += if (n.hasForecast) {
                context.getString(R.string.plan_desc_window, t(w.start), t(w.end), w.meanCloud?.let { pct(context, it) } ?: "—")
            } else {
                context.getString(R.string.plan_desc_window_astro, t(w.start), t(w.end))
            }
        }
        lines += context.getString(R.string.plan_desc_moon, n.moon.phaseName, pct(context, (n.moon.illumination * 100).roundToInt()))
        if (n.topTargets.isNotEmpty()) {
            lines += context.getString(R.string.plan_targets_title) + ":"
            for (r in n.topTargets) {
                val e = r.exposure
                val lens = r.lens
                lines += buildString {
                    append("• ").append(r.target.name).append(" — ").append(t(r.visibility.best))
                    if (lens != null) append(", ").append(lens.label)
                    if (e != null) append(", ").append(context.getString(R.string.plan_exposure_line, ExposureAdvisor.formatExposure(e.recommendedS), e.frames, e.iso))
                }
            }
        }
        for (ev in n.events) lines += "★ " + ev.title
        lines += context.getString(R.string.plan_desc_footer)
        return lines.joinToString("\n")
    }

    private fun pct(context: Context, v: Int) = context.getString(R.string.plan_pct, v)
}
