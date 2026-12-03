package starguide.core.math

import kotlin.math.sqrt

/** Трёхмерный вектор. В мировой системе ENU: x — восток, y — север, z — вверх. */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3) = Vec3(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3) = Vec3(x - o.x, y - o.y, z - o.z)
    operator fun times(k: Double) = Vec3(x * k, y * k, z * k)
    operator fun unaryMinus() = Vec3(-x, -y, -z)
    fun dot(o: Vec3) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3) = Vec3(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun norm() = sqrt(x * x + y * y + z * z)
    fun normalized(): Vec3 {
        val n = norm()
        require(n > 0.0) { "нулевой вектор нельзя нормировать" }
        return Vec3(x / n, y / n, z / n)
    }

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
        val EAST = Vec3(1.0, 0.0, 0.0)
        val NORTH = Vec3(0.0, 1.0, 0.0)
        val UP = Vec3(0.0, 0.0, 1.0)
    }
}
