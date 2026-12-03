package starguide.core.sky

import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.RotationMatrix
import io.github.cosinekitty.astronomy.Vector
import io.github.cosinekitty.astronomy.rotationEqjHor
import starguide.core.math.AltAz
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import java.time.Instant
import kotlin.math.asin
import kotlin.math.atan2

/**
 * Снимок поворота J2000 → горизонт на момент [instant] (прецессия, нутация, вращение Земли).
 * Быстро переводит тысячи звёзд без повторного расчёта матрицы.
 */
class SkyFrame internal constructor(val instant: Instant, observer: Observer) {
    private val time = instant.toAeTime()
    private val rot: RotationMatrix = rotationEqjHor(time, observer)

    fun altAz(raJ2000: Double, decJ2000: Double, refraction: Boolean = true): AltAz {
        val v = Spherical.eqj(raJ2000, decJ2000)
        val r = rot.rotate(Vector(v.x, v.y, v.z, time))
        // Система HOR Astronomy Engine: x — север, y — запад, z — зенит.
        var alt = Math.toDegrees(asin(r.z.coerceIn(-1.0, 1.0)))
        if (refraction) alt += refractionDeg(alt)
        val az = Math.toDegrees(atan2(-r.y, r.x)).let { if (it < 0) it + 360.0 else it }
        return AltAz(alt, az)
    }

    fun enu(raJ2000: Double, decJ2000: Double, refraction: Boolean = true): Vec3 {
        val aa = altAz(raJ2000, decJ2000, refraction)
        return Spherical.enu(aa.altDeg, aa.azDeg)
    }
}
