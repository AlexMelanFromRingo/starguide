package starguide.core.plan

import starguide.core.i18n.L10n
import starguide.core.i18n.tr
import starguide.core.optics.ExposureAdvisor
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** Экспорт хороших ночей календаря в iCalendar (RFC 5545). */
object Ics {
    private val UTC_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    /**
     * VCALENDAR с событием на каждую ночь с оценкой ≥ [minScore]: время — лучшее окно (или тёмное время) в UTC,
     * UID — «дата вечера@starguide», DTSTAMP — [now]; местное время в описании — в поясе [zone].
     * Строки — CRLF, сгиб по 75 октетов UTF-8 (без разрыва символов), текст экранирован. Язык — текущий.
     */
    fun export(nights: List<CalendarNight>, zone: ZoneId, minScore: Int = 60, now: Instant): String {
        val sb = StringBuilder()
        fun line(s: String) {
            sb.append(fold(s)).append("\r\n")
        }
        line("BEGIN:VCALENDAR")
        line("VERSION:2.0")
        line("PRODID:-//Star Guide//Star Guide Android//EN")
        line("CALSCALE:GREGORIAN")
        line("METHOD:PUBLISH")
        line("X-WR-CALNAME:" + escape(tr("Star Guide: astrophotography nights", "Звёздный гид: ночи для съёмки", "Зоряний гід: ночі для зйомки")))
        line("X-WR-TIMEZONE:" + zone.id)
        for (n in nights) {
            if (n.score < minScore) continue
            var (start, end) = ShootingCalendar.interval(n)
            if (end <= start) end = start.plusSeconds(3600)
            line("BEGIN:VEVENT")
            line("UID:${n.night.eveningDate}@starguide")
            line("DTSTAMP:${UTC_FORMAT.format(now)}")
            line("DTSTART:${UTC_FORMAT.format(start)}")
            line("DTEND:${UTC_FORMAT.format(end)}")
            line("SUMMARY:" + escape(summary(n)))
            line("DESCRIPTION:" + escape(description(n, zone)))
            line("TRANSP:TRANSPARENT")
            line("END:VEVENT")
        }
        line("END:VCALENDAR")
        return sb.toString()
    }

    private fun summary(n: CalendarNight): String {
        val s = n.score
        val head = tr("Astro night: score $s", "Ночь для съёмки: оценка $s", "Ніч для зйомки: оцінка $s")
        val names = n.topTargets.joinToString(", ") { it.target.name }
        return if (names.isEmpty()) head else "$head — $names"
    }

    private fun description(n: CalendarNight, zone: ZoneId): String {
        val lines = ArrayList<String>()
        val nb = n.night
        if (nb.kind != NightKind.NORMAL) lines += nb.kind.description
        val ds = nb.darkStart
        val de = nb.darkEnd
        if (ds != null && de != null) {
            val a = hhmm(ds, zone)
            val b = hhmm(de, zone)
            lines += tr("Darkness: $a–$b", "Темнота: $a–$b", "Темрява: $a–$b")
        }
        n.bestWindow?.let { w ->
            val a = hhmm(w.start, zone)
            val b = hhmm(w.end, zone)
            lines += if (n.hasForecast) {
                val c = w.meanCloud?.let { Scoring.pct(it / 100.0) } ?: "—"
                tr("Clear window: $a–$b, clouds about $c", "Ясное окно: $a–$b, облачность около $c", "Ясне вікно: $a–$b, хмарність близько $c")
            } else {
                tr("Best time: $a–$b (no weather forecast yet)", "Лучшее время: $a–$b (прогноза погоды пока нет)", "Найкращий час: $a–$b (прогнозу погоди ще немає)")
            }
        }
        val phase = Moon.phaseName(n.moon.phaseDeg)
        val lit = Scoring.pct(n.moon.illumination)
        lines += tr("Moon: $phase, $lit lit", "Луна: $phase, освещена на $lit", "Місяць: $phase, освітлений на $lit")
        val h = L10n.num(n.moonlessDarkHours, 1)
        lines += tr("Dark moonless hours: $h", "Тёмных безлунных часов: $h", "Темних безмісячних годин: $h")
        if (n.topTargets.isNotEmpty()) {
            lines += tr("Targets:", "Цели:", "Цілі:")
            for (r in n.topTargets) {
                val name = r.target.name
                val time = r.visibility.best?.let { hhmm(it, zone) } ?: "—"
                val lens = r.lens?.id
                val e = r.exposure
                lines += when {
                    lens != null && e != null -> {
                        val s = ExposureAdvisor.formatExposure(e.recommendedS)
                        val f = e.frames
                        val iso = e.iso
                        tr("• $name — $time, lens $lens, $s s × $f, ISO $iso", "• $name — $time, объектив $lens, $s с × $f, ISO $iso", "• $name — $time, об'єктив $lens, $s с × $f, ISO $iso")
                    }
                    lens != null -> tr("• $name — $time, lens $lens", "• $name — $time, объектив $lens", "• $name — $time, об'єктив $lens")
                    else -> "• $name — $time"
                }
            }
        }
        for (e in n.events) lines += "★ " + e.title
        return lines.joinToString("\n")
    }

    /** Экранирование TEXT по RFC 5545: \ ; , и перевод строки. */
    internal fun escape(text: String): String {
        val sb = StringBuilder(text.length + 16)
        var i = 0
        while (i < text.length) {
            when (val c = text[i]) {
                '\\' -> sb.append("\\\\")
                ';' -> sb.append("\\;")
                ',' -> sb.append("\\,")
                '\r' -> {
                    sb.append("\\n")
                    if (i + 1 < text.length && text[i + 1] == '\n') i++
                }
                '\n' -> sb.append("\\n")
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    /** Сгиб строки: не больше 75 октетов UTF-8 в физической строке (включая ведущий пробел продолжения), символы не режутся. */
    internal fun fold(line: String): String {
        if (utf8Length(line) <= 75) return line
        val sb = StringBuilder(line.length + line.length / 30 * 3)
        var used = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val b = utf8Length(cp)
            if (used + b > 75) {
                sb.append("\r\n ")
                used = 1
            }
            sb.appendCodePoint(cp)
            used += b
            i += Character.charCount(cp)
        }
        return sb.toString()
    }

    private fun utf8Length(s: String): Int {
        var n = 0
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            n += utf8Length(cp)
            i += Character.charCount(cp)
        }
        return n
    }

    private fun utf8Length(cp: Int): Int = when {
        cp < 0x80 -> 1
        cp < 0x800 -> 2
        cp < 0x10000 -> 3
        else -> 4
    }
}
