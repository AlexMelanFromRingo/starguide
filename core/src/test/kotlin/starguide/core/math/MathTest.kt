package starguide.core.math

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MathTest {
    private fun near(a: Double, b: Double, eps: Double = 1e-9) = assertTrue(abs(a - b) < eps, "$a != $b")

    @Test
    fun wrap() {
        assertEquals(-170.0, Angles.wrap180(190.0), 1e-12)
        assertEquals(-180.0, Angles.wrap180(180.0), 1e-12)
        assertEquals(350.0, Angles.wrap360(-10.0), 1e-12)
        assertEquals(0.0, Angles.wrap360(720.0), 1e-12)
    }

    @Test
    fun enuConventions() {
        val east = Spherical.enu(0.0, 90.0)
        near(east.x, 1.0); near(east.y, 0.0); near(east.z, 0.0)
        val north = Spherical.enu(0.0, 0.0)
        near(north.y, 1.0)
        near(Spherical.enu(90.0, 123.0).z, 1.0)
    }

    @Test
    fun altAzRoundTrip() {
        for (alt in listOf(-30.0, 0.0, 37.0, 89.0)) for (az in listOf(0.0, 45.0, 180.0, 251.0, 359.5)) {
            val r = Spherical.altAz(Spherical.enu(alt, az))
            near(r.altDeg, alt, 1e-9)
            near(Angles.wrap180(r.azDeg - az), 0.0, 1e-7)
        }
    }

    @Test
    fun compass() {
        assertEquals("С", Spherical.compassRu(359.0))
        assertEquals("С", Spherical.compassRu(5.0))
        assertEquals("ЮВ", Spherical.compassRu(135.0))
        assertEquals("З", Spherical.compassRu(270.0))
        assertEquals("ССЗ", Spherical.compassRu(337.5))
    }

    @Test
    fun rotZIncreasesAzimuth() {
        val v = Mat3.rotZ(90.0) * Spherical.enu(10.0, 0.0)
        val aa = Spherical.altAz(v)
        near(aa.azDeg, 90.0, 1e-9)
        near(aa.altDeg, 10.0, 1e-9)
        // восток → юг
        val s = Spherical.altAz(Mat3.rotZ(90.0) * Vec3.EAST)
        near(s.azDeg, 180.0, 1e-9)
    }

    @Test
    fun matrixAlgebra() {
        val r = Mat3.axisAngle(Vec3(1.0, 2.0, 3.0), 33.0)
        val i = r * r.transpose()
        for (k in 0..8) near(i.m[k], Mat3.IDENTITY.m[k], 1e-12)
        val v = Vec3(0.3, -0.2, 0.9)
        val w = Mat3.fromColumns(r.column(0), r.column(1), r.column(2)) * v
        val w2 = r * v
        near(w.x, w2.x); near(w.y, w2.y); near(w.z, w2.z)
    }

    @Test
    fun properRotationCheck() {
        val r = Mat3.axisAngle(Vec3(1.0, 2.0, 3.0), 33.0) * Mat3.rotZ(40.0)
        assertTrue(r.isProperRotation())
        assertEquals(r, Mat3.rotationFromList(r.toList()))
        assertEquals(null, Mat3.rotationFromList(List(9) { 0.0 }), "нули")
        assertEquals(null, Mat3.rotationFromList(listOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, -1.0)), "зеркало, det = −1")
        assertEquals(null, Mat3.rotationFromList(listOf(2.0, 0.0, 0.0, 0.0, 2.0, 0.0, 0.0, 0.0, 2.0)), "масштаб")
        assertEquals(null, Mat3.rotationFromList(List(9) { Double.NaN }), "NaN")
        assertEquals(null, Mat3.rotationFromList(listOf(1.0, 0.0, 0.0)), "не 9 чисел")
    }

    @Test
    fun raDecRoundTripAndSeparation() {
        val (ra, dec) = Spherical.raDec(Spherical.eqj(279.23, 38.78))
        near(ra, 279.23, 1e-9); near(dec, 38.78, 1e-9)
        near(Spherical.separationDeg(10.0, 0.0, 20.0, 0.0), 10.0, 1e-9)
        near(Angles.separationDeg(Vec3.EAST, Vec3.NORTH), 90.0, 1e-9)
        near(Angles.separationDeg(Vec3.EAST, Vec3(1.0, 1e-9, 0.0)), Math.toDegrees(1e-9), 1e-15)
    }
}
