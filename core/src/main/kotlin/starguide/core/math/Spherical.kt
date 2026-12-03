package starguide.core.math

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Высота и азимут (градусы). Азимут от севера к востоку. */
data class AltAz(val altDeg: Double, val azDeg: Double)

object Spherical {
    private val COMPASS = listOf("С", "ССВ", "СВ", "ВСВ", "В", "ВЮВ", "ЮВ", "ЮЮВ", "Ю", "ЮЮЗ", "ЮЗ", "ЗЮЗ", "З", "ЗСЗ", "СЗ", "ССЗ")

    /** Направление в мировой системе ENU по высоте и азимуту. */
    fun enu(altDeg: Double, azDeg: Double): Vec3 {
        val a = Math.toRadians(altDeg)
        val z = Math.toRadians(azDeg)
        return Vec3(sin(z) * cos(a), cos(z) * cos(a), sin(a))
    }

    fun altAz(enu: Vec3): AltAz {
        val n = enu.norm()
        val alt = Math.toDegrees(asin((enu.z / n).coerceIn(-1.0, 1.0)))
        val az = Angles.wrap360(Math.toDegrees(atan2(enu.x, enu.y)))
        return AltAz(alt, az)
    }

    /** Единичный вектор в экваториальной системе J2000 по прямому восхождению и склонению (градусы). */
    fun eqj(raDeg: Double, decDeg: Double): Vec3 {
        val a = Math.toRadians(raDeg)
        val d = Math.toRadians(decDeg)
        return Vec3(cos(d) * cos(a), cos(d) * sin(a), sin(d))
    }

    /** Обратное к [eqj]: (RA, Dec) в градусах, RA в [0, 360). */
    fun raDec(v: Vec3): Pair<Double, Double> {
        val n = v.norm()
        val dec = Math.toDegrees(asin((v.z / n).coerceIn(-1.0, 1.0)))
        val ra = Angles.wrap360(Math.toDegrees(atan2(v.y, v.x)))
        return ra to dec
    }

    fun separationDeg(ra1: Double, dec1: Double, ra2: Double, dec2: Double): Double =
        Angles.separationDeg(eqj(ra1, dec1), eqj(ra2, dec2))

    /** Сторона света по азимуту: «С», «ССВ», …, «ССЗ». */
    fun compassRu(azDeg: Double): String = COMPASS[(Angles.wrap360(azDeg) / 22.5).roundToInt() % 16]
}
