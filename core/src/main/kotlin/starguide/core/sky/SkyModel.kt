package starguide.core.sky

import io.github.cosinekitty.astronomy.Aberration
import io.github.cosinekitty.astronomy.EquatorEpoch
import io.github.cosinekitty.astronomy.Observer
import io.github.cosinekitty.astronomy.Refraction
import io.github.cosinekitty.astronomy.Time
import io.github.cosinekitty.astronomy.equator
import io.github.cosinekitty.astronomy.horizon
import io.github.cosinekitty.astronomy.illumination
import io.github.cosinekitty.astronomy.moonPhase
import io.github.cosinekitty.astronomy.refractionAngle
import starguide.core.math.AltAz
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import java.time.Instant

/** Положение объекта: горизонтальные координаты и экваториальные (для тел — истинные на дату, для звёзд — J2000). */
data class SkyPosition(val altDeg: Double, val azDeg: Double, val raDeg: Double, val decDeg: Double) {
    val enu: Vec3 get() = Spherical.enu(altDeg, azDeg)
}

internal fun Instant.toAeTime(): Time = Time.fromMillisecondsSince1970(toEpochMilli())
internal fun Time.toInstant(): Instant = Instant.ofEpochMilli(toMillisecondsSince1970())

/** Атмосферная рефракция (градусы) для видимой высоты; ниже −1° не применяется. */
internal fun refractionDeg(altDeg: Double): Double = if (altDeg > -1.0) refractionAngle(Refraction.Normal, altDeg) else 0.0

/** Модель неба для места наблюдения. Потокобезопасна (нет изменяемого состояния). */
class SkyModel(val location: GeoLocation) {
    internal val observer = Observer(location.latDeg, location.lonDeg, location.heightM)

    fun body(body: Body, t: Instant, refraction: Boolean = true): SkyPosition {
        val time = t.toAeTime()
        val eq = equator(body.ae, time, observer, EquatorEpoch.OfDate, Aberration.Corrected)
        // рефракцию добавляем сами, как и для звёзд: ниже −1° её нет (модель Refraction.Normal добавила бы ~0,5° и при −18°)
        val hor = horizon(time, observer, eq.ra, eq.dec, Refraction.None)
        val alt = if (refraction) hor.altitude + refractionDeg(hor.altitude) else hor.altitude
        return SkyPosition(alt, hor.azimuth, eq.ra * 15.0, eq.dec)
    }

    fun fixed(raJ2000: Double, decJ2000: Double, t: Instant, refraction: Boolean = true): SkyPosition {
        val aa = frame(t).altAz(raJ2000, decJ2000, refraction)
        return SkyPosition(aa.altDeg, aa.azDeg, raJ2000, decJ2000)
    }

    fun frame(t: Instant): SkyFrame = SkyFrame(t, observer)

    fun sunAltDeg(t: Instant): Double = body(Body.SUN, t).altDeg

    fun moonIllumination(t: Instant): Double = illumination(Body.MOON.ae, t.toAeTime()).phaseFraction

    /** Фаза Луны как разность эклиптических долгот Луны и Солнца: 0 — новолуние, 180 — полнолуние. */
    fun moonPhaseDeg(t: Instant): Double = moonPhase(t.toAeTime())

    fun altAz(body: Body, t: Instant): AltAz = body(body, t).let { AltAz(it.altDeg, it.azDeg) }
}
