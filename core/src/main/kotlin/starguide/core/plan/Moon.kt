package starguide.core.plan

import io.github.cosinekitty.astronomy.Direction
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.moonPhase
import io.github.cosinekitty.astronomy.searchRiseSet
import starguide.core.i18n.tr
import starguide.core.math.Angles
import starguide.core.sky.GeoLocation
import starguide.core.sky.toAeTime
import starguide.core.sky.toInstant
import java.time.Instant
import io.github.cosinekitty.astronomy.Body as AeBody

/** Луна на момент: освещённость 0..1, фаза (0 — новолуние, 180 — полнолуние), ближайшие восход и заход. */
data class MoonInfo(val illumination: Double, val phaseDeg: Double, val phaseName: String, val rise: Instant?, val set: Instant?)

object Moon {
    /** Сведения о Луне на момент [from]; восход и заход ищутся в ближайшие 36 часов (null — не будет). */
    fun info(loc: GeoLocation, from: Instant): MoonInfo {
        val observer = Observer(loc.latDeg, loc.lonDeg, loc.heightM)
        val t = from.toAeTime()
        val (illum, phase) = phaseAt(from)
        val rise = Night.safe { searchRiseSet(AeBody.Moon, observer, Direction.Rise, t, 1.5) }?.toInstant()
        val set = Night.safe { searchRiseSet(AeBody.Moon, observer, Direction.Set, t, 1.5) }?.toInstant()
        return MoonInfo(illum, phase, phaseName(phase), rise, set)
    }

    /** Освещённость 0..1 и фаза (градусы) на момент [t]. */
    internal fun phaseAt(t: Instant): Pair<Double, Double> {
        val time = t.toAeTime()
        val illum = Night.safe { illumination(AeBody.Moon, time).phaseFraction }?.coerceIn(0.0, 1.0) ?: 0.0
        val phase = Night.safe { moonPhase(time) } ?: 0.0
        return illum to phase
    }

    /** Название фазы на текущем языке; точные фазы — в пределах ±6° (около полусуток). */
    fun phaseName(phaseDeg: Double): String {
        val p = Angles.wrap360(phaseDeg)
        fun near(x: Double) = kotlin.math.abs(Angles.wrap180(p - x)) <= 6.0
        return when {
            near(0.0) -> tr("New Moon", "Новолуние", "Молодик")
            near(90.0) -> tr("First quarter", "Первая четверть", "Перша чверть")
            near(180.0) -> tr("Full Moon", "Полнолуние", "Повня")
            near(270.0) -> tr("Last quarter", "Последняя четверть", "Остання чверть")
            p < 90.0 -> tr("Waxing crescent", "Растущий серп", "Зростаючий серп")
            p < 180.0 -> tr("Waxing gibbous", "Растущая Луна", "Зростаючий Місяць")
            p < 270.0 -> tr("Waning gibbous", "Убывающая Луна", "Спадний Місяць")
            else -> tr("Waning crescent", "Убывающий серп", "Спадний серп")
        }
    }
}
