package starguide.core.plan

import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.weather.Forecast
import starguide.core.weather.WeatherHour
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ScoringTest {
    private val zone = ZoneId.of("Europe/Kyiv")
    private val kyiv = GeoLocation(50.45, 30.52, 180.0)
    private val sky = SkyModel(kyiv)
    private val t2300 = LocalDateTime.parse("2026-12-09T23:00").atZone(zone).toInstant()

    private fun clear(t: Instant, low: Int = 0, mid: Int = 0, high: Int = 0) = WeatherHour(
        time = t, cloudTotal = maxOf(low, mid, high), cloudLow = low, cloudMid = mid, cloudHigh = high,
        humidity = 70, dewPointC = -8.0, temperatureC = -2.0, windKmh = 8.0, gustKmh = 15.0, visibilityM = 30000.0, precipProb = 0,
    )

    @Test
    fun darknessCurve() {
        assertEquals(1.0, Scoring.darkness(-20.0))
        assertEquals(1.0, Scoring.darkness(-18.0))
        assertEquals(0.0, Scoring.darkness(-3.0))
        assertEquals(0.0, Scoring.darkness(30.0))
        assertEquals(0.6, Scoring.darkness(-12.0), 1e-9)
        assertEquals(0.8, Scoring.darkness(-15.0), 1e-9)
        assertEquals(0.15, Scoring.darkness(-6.0), 1e-9)
        assertEquals(0.375, Scoring.darkness(-9.0), 1e-9)
        val alts = (-30..10).map { it.toDouble() }
        assertTrue(alts.zipWithNext().all { (a, b) -> Scoring.darkness(a) >= Scoring.darkness(b) })
    }

    @Test
    fun cloudAndMoonFactors() {
        val t = Instant.EPOCH
        assertEquals(1.0, Scoring.cloudFactor(clear(t)), 1e-12)
        assertEquals(0.0, Scoring.cloudFactor(clear(t, low = 100)), 1e-12)
        assertEquals(0.0, Scoring.cloudFactor(clear(t, mid = 100)), 1e-12)
        assertEquals(0.5.pow(1.5), Scoring.cloudFactor(clear(t, high = 100)), 1e-12)
        assertEquals(0.0, Scoring.moonPenalty(-5.0, 1.0))
        assertEquals(1.0, Scoring.moonPenalty(90.0, 1.0), 1e-12)
        assertEquals(0.2, Scoring.moonPenalty(0.0, 0.5), 1e-12)
        assertTrue(Scoring.moonPenalty(30.0, 0.9) > Scoring.moonPenalty(10.0, 0.9))
    }

    @Test
    fun clearMoonlessHourScoresHigh() {
        assertTrue(sky.body(Body.MOON, t2300).altDeg < 0.0, "Луна должна быть под горизонтом")
        val h = Scoring.hour(sky, t2300, clear(t2300))
        assertTrue(h.score >= 90, "score=${h.score}")
        assertEquals(1.0, h.darkness)
        assertEquals(1.0, h.cloudFactor)
        assertEquals(0.0, h.moonPenalty)
        val overcast = Scoring.hour(sky, t2300, clear(t2300, low = 100))
        assertTrue(overcast.score <= 5, "score=${overcast.score}")
        // без погоды — только астрономия
        val astro = Scoring.hour(sky, t2300, null)
        assertNull(astro.cloudFactor)
        assertNull(astro.weather)
        assertEquals(100, astro.score)
        // днём — ноль
        assertEquals(0, Scoring.hour(sky, Instant.parse("2026-12-09T10:00:00Z"), null).score)
    }

    @Test
    fun scoreIsMonotoneInClouds() {
        for (layer in listOf("low", "mid", "high")) {
            val scores = (0..100 step 20).map { c ->
                val w = when (layer) {
                    "low" -> clear(t2300, low = c)
                    "mid" -> clear(t2300, mid = c)
                    else -> clear(t2300, high = c)
                }
                Scoring.hour(sky, t2300, w).score
            }
            assertTrue(scores.zipWithNext().all { (a, b) -> a >= b }, "$layer: $scores")
            assertTrue(scores.first() > scores.last(), "$layer: $scores")
        }
    }

    @Test
    fun weatherModifiers() {
        val base = Scoring.hour(sky, t2300, clear(t2300)).score
        fun s(w: WeatherHour) = Scoring.hour(sky, t2300, w)
        assertEquals((base * 0.7).toInt().toDouble(), s(clear(t2300).copy(gustKmh = 30.0)).score.toDouble(), 1.0)
        assertEquals((base * 0.4).toInt().toDouble(), s(clear(t2300).copy(windKmh = 45.0, gustKmh = 60.0)).score.toDouble(), 1.0)
        assertEquals((base * 0.6).toInt().toDouble(), s(clear(t2300).copy(visibilityM = 3000.0)).score.toDouble(), 1.0)
        assertEquals((base * 0.3).toInt().toDouble(), s(clear(t2300).copy(precipProb = 50)).score.toDouble(), 1.0)
        val humid = s(clear(t2300).copy(humidity = 95, temperatureC = 1.0, dewPointC = 0.2))
        assertEquals((base * 0.8).toInt().toDouble(), humid.score.toDouble(), 1.0)
        assertTrue(humid.dewRisk)
        assertTrue(!s(clear(t2300)).dewRisk)
        L10n.with(Lang.RU) {
            val notes = Scoring.hour(sky, t2300, clear(t2300).copy(humidity = 95, temperatureC = 1.0, dewPointC = 0.2)).notes
            assertTrue(notes.any { "рос" in it }, notes.toString())
        }
        L10n.with(Lang.EN) {
            val notes = Scoring.hour(sky, t2300, clear(t2300).copy(humidity = 95, temperatureC = 1.0, dewPointC = 0.2)).notes
            assertTrue(notes.any { "dew" in it.lowercase() }, notes.toString())
        }
    }

    @Test
    fun hourlyIsAlignedAndUsesForecast() {
        val from = Instant.parse("2026-12-09T14:23:10Z")
        val to = Instant.parse("2026-12-10T05:41:00Z")
        val hours = (0..30).map { clear(Instant.parse("2026-12-09T12:00:00Z").plus(Duration.ofHours(it.toLong()))) }
        val fc = Forecast(Instant.parse("2026-12-09T10:00:00Z"), 50.45, 30.52, "Europe/Kyiv", hours)
        val list = Scoring.hourly(sky, from, to, fc)
        assertEquals(Instant.parse("2026-12-09T15:00:00Z"), list.first().time)
        assertEquals(Instant.parse("2026-12-10T05:00:00Z"), list.last().time)
        assertEquals(15, list.size)
        assertTrue(list.zipWithNext().all { (a, b) -> Duration.between(a.time, b.time) == Duration.ofHours(1) })
        assertTrue(list.all { it.weather != null && it.cloudFactor != null })
        assertTrue(Scoring.hourly(sky, from, to, null).all { it.weather == null && it.cloudFactor == null })
        assertTrue(Scoring.hourly(sky, to, from, null).isEmpty())
        val fine = Scoring.hourly(sky, from, to, null, stepMin = 20)
        assertEquals(Instant.parse("2026-12-09T14:40:00Z"), fine.first().time)
    }

    @Test
    fun windowsMergeConsecutiveGoodHours() {
        val t0 = Instant.parse("2026-12-09T15:00:00Z")
        fun hs(i: Int, score: Int, cloud: Int? = null) = HourScore(
            t0.plus(Duration.ofHours(i.toLong())), score, 1.0, null, 0.0,
            cloud?.let { clear(t0, low = it) }, false, emptyList(),
        )
        val scores = listOf(hs(0, 10), hs(1, 50, 20), hs(2, 60, 10), hs(3, 70, 0), hs(4, 30), hs(5, 80), hs(6, 90), hs(7, 20), hs(8, 45))
        val w = Scoring.windows(scores)
        assertEquals(3, w.size)
        assertEquals(t0.plus(Duration.ofHours(1)), w[0].start)
        assertEquals(t0.plus(Duration.ofHours(4)), w[0].end)
        assertEquals(70, w[0].maxScore)
        assertEquals(60, w[0].meanScore)
        assertEquals(10, w[0].meanCloud)
        assertEquals(90, w[1].maxScore)
        assertEquals(85, w[1].meanScore)
        assertNull(w[1].meanCloud)
        assertEquals(t0.plus(Duration.ofHours(8)), w[2].start)
        assertEquals(t0.plus(Duration.ofHours(9)), w[2].end)
        assertTrue(Scoring.windows(emptyList()).isEmpty())
        assertTrue(Scoring.windows(scores, threshold = 95).isEmpty())
        // разрыв во времени разделяет окна
        val gap = listOf(hs(0, 80), hs(1, 80), hs(5, 80))
        assertEquals(2, Scoring.windows(gap).size)
    }
}
