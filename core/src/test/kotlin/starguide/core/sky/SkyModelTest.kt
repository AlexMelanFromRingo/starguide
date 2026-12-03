package starguide.core.sky

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import starguide.core.math.Angles
import starguide.core.testing.Fixtures
import java.time.Duration
import java.time.Instant
import kotlin.math.abs
import kotlin.math.cos
import kotlin.test.Test
import kotlin.test.assertTrue

class SkyModelTest {
    private val root = Fixtures.element("sky_positions.json").jsonObject
    private val places = root["places"]!!.jsonObject.mapValues { (_, v) ->
        val o = v.jsonObject
        GeoLocation(o["lat"]!!.jsonPrimitive.double, o["lon"]!!.jsonPrimitive.double, o["h"]!!.jsonPrimitive.double)
    }
    private val rows = root["rows"]!!.jsonArray.map { it.jsonObject }

    private fun JsonObject.s(k: String) = this[k]!!.jsonPrimitive.content
    private fun JsonObject.d(k: String) = this[k]!!.jsonPrimitive.double

    @Test
    fun bodiesMatchSkyfield() {
        var checked = 0
        var worst = 0.0
        for (r in rows.filter { it.s("kind") == "body" }) {
            val alt = r.d("alt")
            if (alt < 3.0) continue
            val sky = SkyModel(places.getValue(r.s("place")))
            val p = sky.body(Body.valueOf(r.s("id")), Instant.parse(r.s("time")))
            val dAlt = abs(p.altDeg - alt)
            val dAz = abs(Angles.wrap180(p.azDeg - r.d("az"))) * cos(Math.toRadians(alt))
            worst = maxOf(worst, dAlt, dAz)
            assertTrue(dAlt < 0.05 && dAz < 0.05, "${r.s("id")} ${r.s("place")} ${r.s("time")}: Δalt=$dAlt Δaz·cos=$dAz")
            checked++
        }
        assertTrue(checked > 100, "проверено мало строк: $checked")
        println("bodies: checked=$checked worst=$worst°")
    }

    @Test
    fun starsMatchSkyfield() {
        var checked = 0
        for (r in rows.filter { it.s("kind") == "star" }) {
            val alt = r.d("alt")
            if (alt < 3.0) continue
            val sky = SkyModel(places.getValue(r.s("place")))
            val p = sky.fixed(r.d("ra"), r.d("dec"), Instant.parse(r.s("time")))
            val dAlt = abs(p.altDeg - alt)
            val dAz = abs(Angles.wrap180(p.azDeg - r.d("az"))) * cos(Math.toRadians(alt))
            assertTrue(dAlt < 0.05 && dAz < 0.05, "HIP ${r.s("id")} ${r.s("place")} ${r.s("time")}: Δalt=$dAlt Δaz·cos=$dAz")
            checked++
        }
        assertTrue(checked > 300, "проверено мало строк: $checked")
    }

    @Test
    fun geometricAltitudeWithoutRefraction() {
        for (r in rows.filter { it.s("kind") == "star" }.take(200)) {
            val sky = SkyModel(places.getValue(r.s("place")))
            val p = sky.fixed(r.d("ra"), r.d("dec"), Instant.parse(r.s("time")), refraction = false)
            assertTrue(abs(p.altDeg - r.d("altGeom")) < 0.02, "HIP ${r.s("id")}: ${p.altDeg} vs ${r.d("altGeom")}")
        }
    }

    @Test
    fun polarisAltitudeEqualsLatitude() {
        val kyiv = GeoLocation(50.45, 30.52)
        val p = SkyModel(kyiv).fixed(37.95, 89.26, Instant.parse("2026-12-14T20:00:00Z"))
        assertTrue(abs(p.altDeg - 50.45) < 1.0, "Полярная: ${p.altDeg}")
    }

    @Test
    fun moonPhasesMatchSkyfield() {
        val phases = Fixtures.element("moon_phases.json").jsonArray.map { it.jsonObject }
        val sky = SkyModel(GeoLocation(0.0, 0.0))
        for (ph in phases) {
            val t = Instant.parse(ph["time"]!!.jsonPrimitive.content)
            val target = ph["quarter"]!!.jsonPrimitive.content.toInt() * 90.0
            // фаза за минуту до и после должна пересечь целевое значение
            val before = Angles.wrap180(sky.moonPhaseDeg(t.minus(Duration.ofMinutes(2))) - target)
            val after = Angles.wrap180(sky.moonPhaseDeg(t.plus(Duration.ofMinutes(2))) - target)
            assertTrue(before < 0 && after > 0, "фаза $target в $t: до=$before после=$after")
        }
    }

    @Test
    fun moonIlluminationRange() {
        val sky = SkyModel(GeoLocation(50.45, 30.52))
        val full = sky.moonIllumination(Instant.parse("2026-12-24T01:28:14Z"))
        val newM = sky.moonIllumination(Instant.parse("2026-12-09T00:51:51Z"))
        assertTrue(full > 0.98, "полнолуние: $full")
        assertTrue(newM < 0.02, "новолуние: $newM")
    }
}
