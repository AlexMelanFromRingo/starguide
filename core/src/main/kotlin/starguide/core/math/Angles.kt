package starguide.core.math

import kotlin.math.acos
import kotlin.math.atan2

object Angles {
    /** Приводит угол к диапазону [0, 360). */
    fun wrap360(deg: Double): Double {
        val r = deg % 360.0
        return if (r < 0) r + 360.0 else r
    }

    /** Приводит угол к диапазону [−180, 180). */
    fun wrap180(deg: Double): Double {
        val r = wrap360(deg + 180.0) - 180.0
        return r
    }

    /** Угол между векторами (градусы); устойчив для малых углов. */
    fun separationDeg(a: Vec3, b: Vec3): Double {
        val c = a.cross(b).norm()
        val d = a.dot(b)
        return Math.toDegrees(atan2(c, d))
    }

    fun clampedAcosDeg(x: Double) = Math.toDegrees(acos(x.coerceIn(-1.0, 1.0)))
}
