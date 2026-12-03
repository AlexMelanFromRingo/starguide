package starguide.core.math

import kotlin.math.cos
import kotlin.math.sin

/** Матрица 3×3, хранится построчно (row-major), 9 элементов. */
class Mat3(val m: DoubleArray) {
    init {
        require(m.size == 9) { "Mat3 требует 9 элементов, получено ${m.size}" }
    }

    operator fun get(row: Int, col: Int) = m[row * 3 + col]

    operator fun times(v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )

    operator fun times(o: Mat3): Mat3 {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += m[i * 3 + k] * o.m[k * 3 + j]
            r[i * 3 + j] = s
        }
        return Mat3(r)
    }

    fun transpose() = Mat3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))

    fun row(i: Int) = Vec3(m[i * 3], m[i * 3 + 1], m[i * 3 + 2])
    fun column(j: Int) = Vec3(m[j], m[3 + j], m[6 + j])

    /** Определитель. */
    fun det(): Double =
        m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6])

    /**
     * Собственный поворот: все элементы конечны, MᵀM ≈ E (каждый элемент — с точностью [tol]) и det ≈ +1.
     * Вырожденная (например, из нулей) или зеркальная матрица поворотом не является.
     */
    fun isProperRotation(tol: Double = 1e-3): Boolean {
        if (!m.all { it.isFinite() }) return false
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += m[k * 3 + i] * m[k * 3 + j]
            if (kotlin.math.abs(s - if (i == j) 1.0 else 0.0) > tol) return false
        }
        return kotlin.math.abs(det() - 1.0) <= tol
    }

    fun toFloatArray() = FloatArray(9) { m[it].toFloat() }
    fun toList(): List<Double> = m.toList()

    override fun equals(other: Any?) = other is Mat3 && other.m.contentEquals(m)
    override fun hashCode() = m.contentHashCode()
    override fun toString() = "Mat3(${m.joinToString()})"

    companion object {
        val IDENTITY = Mat3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        /**
         * Поворот вокруг вертикали (оси z), увеличивающий азимут на [deg] градусов
         * (азимут отсчитывается от севера к востоку): север переходит на восток при +90°.
         */
        fun rotZ(deg: Double): Mat3 {
            val a = Math.toRadians(deg)
            val c = cos(a)
            val s = sin(a)
            // az = atan2(x, y); x' = x·c + y·s, y' = −x·s + y·c
            return Mat3(doubleArrayOf(c, s, 0.0, -s, c, 0.0, 0.0, 0.0, 1.0))
        }

        /** Поворот на угол [deg] вокруг единичной оси [axis] (правило правой руки). */
        fun axisAngle(axis: Vec3, deg: Double): Mat3 {
            val u = axis.normalized()
            val a = Math.toRadians(deg)
            val c = cos(a)
            val s = sin(a)
            val t = 1 - c
            return Mat3(
                doubleArrayOf(
                    t * u.x * u.x + c, t * u.x * u.y - s * u.z, t * u.x * u.z + s * u.y,
                    t * u.x * u.y + s * u.z, t * u.y * u.y + c, t * u.y * u.z - s * u.x,
                    t * u.x * u.z - s * u.y, t * u.y * u.z + s * u.x, t * u.z * u.z + c,
                ),
            )
        }

        fun fromRows(r0: Vec3, r1: Vec3, r2: Vec3) =
            Mat3(doubleArrayOf(r0.x, r0.y, r0.z, r1.x, r1.y, r1.z, r2.x, r2.y, r2.z))

        fun fromColumns(c0: Vec3, c1: Vec3, c2: Vec3) =
            Mat3(doubleArrayOf(c0.x, c1.x, c2.x, c0.y, c1.y, c2.y, c0.z, c1.z, c2.z))

        fun fromFloatArray(a: FloatArray): Mat3 {
            require(a.size >= 9) { "нужно 9 элементов" }
            return Mat3(DoubleArray(9) { a[it].toDouble() })
        }

        fun fromList(l: List<Double>): Mat3? = if (l.size == 9 && l.all { it.isFinite() }) Mat3(l.toDoubleArray()) else null

        /** Матрица поворота из 9 чисел (построчно); null — не 9 чисел или не собственный поворот (см. [isProperRotation]). */
        fun rotationFromList(l: List<Double>, tol: Double = 1e-3): Mat3? = fromList(l)?.takeIf { it.isProperRotation(tol) }
    }
}
