package starguide.app.sky

import starguide.core.catalog.Catalog
import starguide.core.catalog.CatalogHit
import starguide.core.catalog.Constellation
import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.Star
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.sky.Body
import starguide.core.sky.SkyModel
import java.time.Instant

/** Цель наведения: объект каталога, звезда, тело Солнечной системы или созвездие (по точке подписи). */
sealed interface SkyTarget {
    val id: String
    val title: String

    data class Dso(val dso: DeepSkyObject) : SkyTarget {
        override val id get() = dso.id
        override val title get() = dso.name
    }

    data class StarT(val star: Star) : SkyTarget {
        override val id get() = star.id
        override val title get() = star.displayName
    }

    data class BodyT(val body: Body) : SkyTarget {
        override val id get() = body.id
        override val title get() = body.displayName
    }

    data class Con(val con: Constellation) : SkyTarget {
        override val id get() = con.id
        override val title get() = con.name
    }

    companion object {
        fun of(hit: CatalogHit): SkyTarget = when (hit) {
            is CatalogHit.DsoHit -> Dso(hit.dso)
            is CatalogHit.StarHit -> StarT(hit.star)
            is CatalogHit.BodyHit -> BodyT(hit.body)
            is CatalogHit.ConstellationHit -> Con(hit.constellation)
        }

        fun resolve(catalog: Catalog, id: String?): SkyTarget? = id?.let { catalog.hit(it) }?.let(::of)
    }
}

/** Направление (ENU, с рефракцией) цели в момент [t]. */
fun SkyTarget.enu(sky: SkyModel, t: Instant): Vec3 = when (this) {
    is SkyTarget.Dso -> sky.frame(t).enu(dso.raDeg, dso.decDeg)
    is SkyTarget.StarT -> sky.frame(t).enu(star.raDeg, star.decDeg)
    is SkyTarget.BodyT -> sky.body(body, t).enu
    is SkyTarget.Con -> sky.frame(t).enu(con.labelRaDeg, con.labelDecDeg)
}

class BodyPoint(val body: Body, val enu: Vec3, val altDeg: Double, val illumination: Double)
class DsoPoint(val dso: DeepSkyObject, val enu: Vec3, val altDeg: Double)
class LabelPoint(val text: String, val enu: Vec3)

/**
 * Небо на момент [time] в мировой системе ENU — заранее посчитанные направления, чтобы кадр отрисовки
 * только проецировал точки. Звёзды хранятся плоским массивом xyz.
 */
class SkySnapshot(
    val time: Instant,
    val starXyz: FloatArray,
    val starMag: FloatArray,
    val starBv: FloatArray,
    val starLabels: List<Pair<Int, String>>,
    val lineXyz: FloatArray,
    val conLabels: List<LabelPoint>,
    val bodies: List<BodyPoint>,
    val dsos: List<DsoPoint>,
) {
    val starCount: Int get() = starMag.size

    companion object {
        const val STAR_MAG_LIMIT = 5.5
        const val LABEL_MAG_LIMIT = 2.6

        fun compute(catalog: Catalog, sky: SkyModel, time: Instant): SkySnapshot {
            val frame = sky.frame(time)
            val stars = catalog.stars.filter { it.mag <= STAR_MAG_LIMIT }
            val xyz = FloatArray(stars.size * 3)
            val mag = FloatArray(stars.size)
            val bv = FloatArray(stars.size)
            val labels = ArrayList<Pair<Int, String>>()
            val enuByHip = HashMap<Int, Vec3>(stars.size * 2)
            stars.forEachIndexed { i, s ->
                val v = frame.enu(s.raDeg, s.decDeg)
                xyz[i * 3] = v.x.toFloat(); xyz[i * 3 + 1] = v.y.toFloat(); xyz[i * 3 + 2] = v.z.toFloat()
                mag[i] = s.mag.toFloat()
                bv[i] = (s.bv ?: 0.6).toFloat()
                enuByHip[s.hip] = v
                if (s.mag <= LABEL_MAG_LIMIT && s.hasProperName) labels += i to s.displayName
            }
            val lines = ArrayList<Float>(4000)
            val conLabels = ArrayList<LabelPoint>(catalog.constellations.size)
            for (c in catalog.constellations) {
                for (poly in c.lines) {
                    for (k in 0 until poly.size - 1) {
                        val a = enuByHip[poly[k]] ?: catalog.star(poly[k])?.let { frame.enu(it.raDeg, it.decDeg) } ?: continue
                        val b = enuByHip[poly[k + 1]] ?: catalog.star(poly[k + 1])?.let { frame.enu(it.raDeg, it.decDeg) } ?: continue
                        lines += a.x.toFloat(); lines += a.y.toFloat(); lines += a.z.toFloat()
                        lines += b.x.toFloat(); lines += b.y.toFloat(); lines += b.z.toFloat()
                    }
                }
                conLabels += LabelPoint(c.name, frame.enu(c.labelRaDeg, c.labelDecDeg))
            }
            val bodies = (listOf(Body.MOON) + Body.PLANETS).map { b ->
                val p = sky.body(b, time)
                BodyPoint(b, p.enu, p.altDeg, if (b == Body.MOON) sky.moonIllumination(time) else 1.0)
            }
            val dsos = catalog.dsos.map { d ->
                val v = frame.enu(d.raDeg, d.decDeg)
                DsoPoint(d, v, Spherical.altAz(v).altDeg)
            }
            return SkySnapshot(time, xyz, mag, bv, labels, lines.toFloatArray(), conLabels, bodies, dsos)
        }
    }
}
