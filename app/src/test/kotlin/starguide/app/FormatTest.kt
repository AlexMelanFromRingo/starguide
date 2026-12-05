package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import starguide.app.data.CameraLenses
import starguide.app.ui.Fmt
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

class FormatTest {
    private val t = Instant.parse("2026-12-03T17:39:00Z")
    private val kyiv = ZoneId.of("Europe/Kyiv")

    @Test
    fun timeAndDateTimeUseTheSameClockFormat() {
        val ru = Fmt(Locale.forLanguageTag("ru"), kyiv, use24h = true)
        assertEquals("19:39", ru.time(t))
        assertTrue(ru.dateTime(t), ru.dateTime(t).endsWith(", 19:39"))
        val en12 = Fmt(Locale.ENGLISH, kyiv, use24h = false)
        assertEquals("7:39 PM", en12.time(t).replace(' ', ' '))
        assertTrue(en12.dateTime(t), en12.dateTime(t).replace(' ', ' ').endsWith(", 7:39 PM"))
        // английский с 24-часовым телефоном — 24 часа и в дате со временем (раньше журнал показывал «7:39 PM»)
        val en24 = Fmt(Locale.ENGLISH, kyiv, use24h = true)
        assertTrue(en24.dateTime(t), en24.dateTime(t).endsWith(", 19:39"))
    }

    @Test
    fun lensLabelsFollowTheLanguage() {
        val old = L10n.lang
        try {
            L10n.lang = Lang.RU
            assertEquals("0,6x · 13 мм f/1,9", CameraLenses.label(0.6, 13.2, 1.9))
            L10n.lang = Lang.UK
            assertEquals("1x · 14 мм f/1,4", CameraLenses.label(1.0, 14.0, 1.4))
            L10n.lang = Lang.EN
            assertEquals("3x · 69 mm f/2", CameraLenses.label(3.0, 69.0, 2.0))
        } finally {
            L10n.lang = old
        }
    }
}
