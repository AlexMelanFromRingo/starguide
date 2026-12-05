package starguide.app.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import android.content.Context
import android.text.format.DateFormat
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/**
 * 24-часовой формат: всегда по-русски и по-украински; по-английски — как в настройках телефона.
 * Один и тот же выбор — в подписях времени ([Fmt]) и в выборе времени журнала.
 */
fun uses24Hour(context: Context, locale: Locale): Boolean =
    locale.language == "ru" || locale.language == "uk" || DateFormat.is24HourFormat(context)

@Composable
@ReadOnlyComposable
fun uses24Hour(): Boolean = uses24Hour(LocalContext.current, currentLocale())

/** Форматирование дат и времени по языку интерфейса и часовому поясу места; [use24h] — см. [uses24Hour]. */
class Fmt(val locale: Locale, val zone: ZoneId, val use24h: Boolean = true) {
    private val time = DateTimeFormatter.ofPattern(if (use24h) "HH:mm" else "h:mm a", locale)
    private val dayMonth = DateTimeFormatter.ofPattern(if (locale.language == "en") "MMMM d" else "d MMMM", locale)
    private val weekdayDay = DateTimeFormatter.ofPattern(if (locale.language == "en") "EEE, MMM d" else "EEE, d MMM", locale)
    private val date = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale)

    fun time(t: Instant?): String = t?.atZone(zone)?.format(time) ?: "—"
    fun dayMonth(d: LocalDate): String = d.format(dayMonth)
    fun weekdayDay(t: Instant): String = t.atZone(zone).format(weekdayDay)
    fun weekdayDay(d: LocalDate): String = d.format(weekdayDay)
    fun dateTime(t: Instant): String = t.atZone(zone).format(date) + ", " + time(t)
    fun date(t: Instant): String = t.atZone(zone).format(date)
    fun hour(t: Instant): Int = t.atZone(zone).hour

    /** Число с десятичной запятой/точкой по языку. */
    fun num(x: Double, digits: Int = 0): String = String.format(locale, "%.${digits}f", x)

    /** Координата с градусами: 50.45° / 50,45°. */
    fun deg(x: Double, digits: Int = 2): String = num(x, digits) + "°"
}

@Composable
@ReadOnlyComposable
fun currentLocale(): Locale = LocalConfiguration.current.locales[0]

@Composable
@ReadOnlyComposable
fun rememberFmt(zone: ZoneId): Fmt = Fmt(currentLocale(), zone, uses24Hour())
