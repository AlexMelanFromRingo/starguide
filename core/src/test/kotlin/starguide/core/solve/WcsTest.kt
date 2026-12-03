package starguide.core.solve

import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.testing.SyntheticSky
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class WcsTest {
    private fun roundTrip(wcs: Wcs, tolPx: Double = 1e-6) {
        for (fy in listOf(0.0, 0.13, 0.5, 0.77, 1.0)) for (fx in listOf(0.0, 0.21, 0.5, 0.9, 1.0)) {
            val x = fx * (wcs.width - 1)
            val y = fy * (wcs.height - 1)
            val (ra, dec) = wcs.pixelToSky(x, y)
            assertTrue(ra in 0.0..<360.0)
            val p = assertNotNull(wcs.skyToPixel(ra, dec), "($x, $y) → ($ra, $dec)")
            assertTrue(hypot(p.first - x, p.second - y) < tolPx, "($x, $y) → $p")
        }
    }

    @Test
    fun roundTripPlainAndDistorted() {
        roundTrip(Wcs.create(2000, 1500, 83.8, -5.4, 120.0, 23.0))
        roundTrip(SyntheticSky.truthWcs(83.8, -5.4, 23.0, 70.0, 2000, 1500, distortionK1 = -0.03))
        roundTrip(SyntheticSky.truthWcs(10.0, 40.0, -140.0, 110.0, 1600, 1200, distortionK1 = 0.03, mirrored = true))
    }

    @Test
    fun raWrapAndPoles() {
        // центр у RA = 0: левая и правая половины кадра по разные стороны от 0/360
        val w0 = Wcs.create(1000, 800, 0.2, 10.0, 200.0, 0.0)
        roundTrip(w0)
        val left = w0.pixelToSky(0.0, 400.0).first
        val right = w0.pixelToSky(999.0, 400.0).first
        // север сверху, восток слева → слева RA больше (переход через 0 → около 27°), справа — около 333°
        assertTrue(left in 0.0..90.0 && right in 270.0..360.0, "left=$left right=$right")
        // полюс в центре и рядом
        for (dec in listOf(90.0, 89.99, -90.0, -88.0)) {
            val wp = SyntheticSky.truthWcs(123.0, dec, 40.0, 60.0, 1200, 900, distortionK1 = -0.02)
            roundTrip(wp, 1e-5)
            val (ra, d) = wp.pixelToSky(599.5, 449.5)
            assertEquals(dec, d, 1e-6)
            if (abs(dec) < 90.0) assertEquals(0.0, Angles.wrap180(ra - 123.0), 1e-6)
        }
    }

    @Test
    fun behindHemisphereIsNull() {
        val w = Wcs.create(1000, 800, 50.0, 20.0, 300.0, 0.0)
        assertNull(w.skyToPixel(230.0, -20.0))
        assertNull(w.skyToPixel(50.0 + 95.0, 0.0))
        assertNotNull(w.skyToPixel(50.0 + 60.0, 20.0))
    }

    @Test
    fun derivedProperties() {
        for (rot in listOf(0.0, 23.0, 90.0, 181.0, 300.0)) for (mir in listOf(false, true)) {
            val w = Wcs.create(2000, 1500, 200.0, -30.0, 100.0, rot, mir)
            assertEquals(0.0, Angles.wrap180(w.rotationDeg - rot), 1e-9)
            assertEquals(mir, w.mirrored)
            assertEquals(100.0, w.scaleArcsecPerPx, 1e-9)
            assertEquals(200.0, w.centerRaDeg, 1e-9)
            assertEquals(-30.0, w.centerDecDeg, 1e-9)
        }
        // север сверху, без зеркала: точка выше центра — севернее, левее — восточнее (RA больше)
        val w = Wcs.create(1000, 1000, 100.0, 0.0, 36.0, 0.0)
        assertTrue(w.pixelToSky(499.5, 100.0).second > 0)
        assertTrue(w.pixelToSky(100.0, 499.5).first > 100.0)
        // поле по длинной стороне для TAN без дисторсии
        val t = SyntheticSky.truthWcs(0.0, 0.0, 0.0, 70.0, 2000, 1500)
        assertEquals(70.0, t.fovLongDeg, 1e-6)
        assertFalse(t.hasDistortion)
    }

    @Test
    fun syntheticDistortionSeriesMatchesBrownModel() {
        // точные искажённые координаты (модель Брауна) против обратного ряда в истинном WCS
        val k = -0.03
        val w = 2000
        val h = 1500
        val truth = SyntheticSky.truthWcs(83.8, -5.4, 23.0, 70.0, w, h, k)
        val lin = Wcs(w, h, truth.crpixX, truth.crpixY, truth.crvalRaDeg, truth.crvalDecDeg, truth.cd, DoubleArray(0), DoubleArray(0))
        val r2 = (w * w + h * h) / 4.0
        var maxErr = 0.0
        for (fy in 0..10) for (fx in 0..10) {
            val (ra, dec) = lin.pixelToSky(fx * (w - 1) / 10.0 * 1.02 - 20, fy * (h - 1) / 10.0 * 1.02 - 15)
            val p = lin.skyToPixel(ra, dec)!!
            val u = p.first - truth.crpixX
            val v = p.second - truth.crpixY
            val f = 1 + k * (u * u + v * v) / r2
            val q = truth.skyToPixel(ra, dec)!!
            maxErr = maxOf(maxErr, hypot(q.first - (truth.crpixX + u * f), q.second - (truth.crpixY + v * f)))
        }
        assertTrue(maxErr < 0.1, "ошибка ряда $maxErr пикс.")
    }

    @Test
    fun rescaledIsConsistent() {
        val big = SyntheticSky.truthWcs(300.0, 45.0, 10.0, 70.0, 4000, 3000, -0.03)
        val m = 0.5
        val small = big.rescaled(m, 2000, 1500)
        for ((x, y) in listOf(0.0 to 0.0, 1234.0 to 2345.0, 3999.0 to 2999.0, 2000.0 to 1500.0)) {
            val a = big.pixelToSky(x, y)
            val b = small.pixelToSky((x + 0.5) * m - 0.5, (y + 0.5) * m - 0.5)
            assertTrue(Spherical.separationDeg(a.first, a.second, b.first, b.second) < 1e-7)
        }
        assertEquals(big.fovLongDeg, small.fovLongDeg, 1e-6)
    }
}
