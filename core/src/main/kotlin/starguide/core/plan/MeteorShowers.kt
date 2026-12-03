package starguide.core.plan

import io.github.cosinekitty.astronomy.searchSunLongitude
import starguide.core.i18n.LocalizedText
import starguide.core.math.Angles
import starguide.core.sky.toAeTime
import starguide.core.sky.toInstant
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset

/**
 * Метеорный поток: пик и границы активности — по долготе Солнца (J2000, градусы), [zhr] — зенитное часовое число,
 * радиант — RA/Dec J2000. [name] — на текущем языке; [radiantIn] — «в Близнецах» (с предлогом, для текстов событий).
 */
data class MeteorShower(
    val id: String,
    val names: LocalizedText,
    val peakSolarLonDeg: Double,
    val zhr: Int,
    val radiantRaDeg: Double,
    val radiantDecDeg: Double,
    val activeFromSolarLon: Double,
    val activeToSolarLon: Double,
    val radiantIn: LocalizedText,
) {
    val name: String get() = names.get()
}

object MeteorShowers {
    /** 10 основных потоков (рабочий список IMO): долготы пиков — из дизайна 5.5, ZHR и радианты — стандартные. */
    val ALL: List<MeteorShower> = listOf(
        shower("QUA", "Quadrantids", "Квадрантиды", "Квадрантиди", 283.15, 110, 230.0, 49.0, 276.0, 292.0, "in Boötes", "в Волопасе", "у Волопасі"),
        shower("LYR", "Lyrids", "Лириды", "Ліриди", 32.32, 18, 271.0, 34.0, 24.0, 40.0, "in Lyra", "в Лире", "у Лірі"),
        shower("ETA", "Eta Aquariids", "η-Аквариды", "η-Акваріди", 45.5, 50, 338.0, -1.0, 29.0, 67.0, "in Aquarius", "в Водолее", "у Водолії"),
        shower("SDA", "Southern Delta Aquariids", "Южные δ-Аквариды", "Південні δ-Акваріди", 128.0, 25, 340.0, -16.0, 110.0, 150.0, "in Aquarius", "в Водолее", "у Водолії"),
        shower("PER", "Perseids", "Персеиды", "Персеїди", 140.0, 100, 48.0, 58.0, 115.0, 151.0, "in Perseus", "в Персее", "у Персеї"),
        shower("DRA", "Draconids", "Дракониды", "Драконіди", 195.4, 10, 262.0, 54.0, 193.0, 197.0, "in Draco", "в Драконе", "у Драконі"),
        shower("ORI", "Orionids", "Ориониды", "Оріоніди", 208.0, 20, 95.0, 16.0, 189.0, 225.0, "in Orion", "в Орионе", "в Оріоні"),
        shower("LEO", "Leonids", "Леониды", "Леоніди", 235.27, 15, 152.0, 22.0, 224.0, 248.0, "in Leo", "во Льве", "у Леві"),
        shower("GEM", "Geminids", "Геминиды", "Геміниди", 262.2, 150, 112.0, 33.0, 252.0, 268.5, "in Gemini", "в Близнецах", "у Близнюках"),
        shower("URS", "Ursids", "Урсиды", "Урсиди", 270.7, 10, 217.0, 76.0, 265.0, 274.5, "in Ursa Minor", "в Малой Медведице", "у Малій Ведмедиці"),
    )

    /** Момент пика потока [s] в календарном году [year] (UTC) — поиском долготы Солнца. */
    fun peakTime(s: MeteorShower, year: Int): Instant {
        // Первое приближение: от мартовского равноденствия Солнце проходит ~0,9856° в сутки.
        val equinox = Instant.parse("%04d-03-20T12:00:00Z".format(year))
        var approx = equinox.plusSeconds((s.peakSolarLonDeg / 360.0 * 365.2422 * 86400).toLong())
        if (approx.atZone(ZoneOffset.UTC).year > year) approx = approx.minusSeconds((365.2422 * 86400).toLong())
        // Долготы IMO — на эпоху J2000, а Astronomy Engine ищет долготу на равноденствие даты:
        // добавляем общую прецессию по долготе (1,39695° за столетие, ~0,36° ≈ 9 ч в 2026 г.).
        val centuries = (approx.epochSecond - J2000_EPOCH_S) / (36525.0 * 86400.0)
        val target = Angles.wrap360(s.peakSolarLonDeg + 1.39695 * centuries)
        val start = approx.minus(Duration.ofDays(8))
        return Night.safe { searchSunLongitude(target, start.toAeTime(), 16.0) }?.toInstant()
            ?: Night.safe { searchSunLongitude(target, approx.minus(Duration.ofDays(20)).toAeTime(), 40.0) }?.toInstant()
            ?: approx
    }

    private const val J2000_EPOCH_S = 946_728_000L

    private fun shower(
        id: String, en: String, ru: String, uk: String, peak: Double, zhr: Int, ra: Double, dec: Double,
        from: Double, to: Double, inEn: String, inRu: String, inUk: String,
    ) = MeteorShower(id, LocalizedText(en, ru, uk), peak, zhr, ra, dec, from, to, LocalizedText(inEn, inRu, inUk))
}
