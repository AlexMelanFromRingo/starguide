package starguide.core.guide

import starguide.core.math.Mat3
import kotlin.math.acos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Сглаживание матриц ориентации: экспоненциальное slerp кватернионов, `alpha` — доля нового образца (0 < alpha ≤ 1).
 * Первый образец (и первый после [reset]) возвращается без изменений; знак кватерниона выбирается по ближайшему,
 * поэтому нет скачков при переходе через север и при поворотах около 180°. Образцы с NaN или вырожденные
 * пропускаются. Детерминирован, не потокобезопасен (один экземпляр на поток датчика).
 */
class OrientationSmoother(private val alpha: Double = 0.2) {
    init {
        require(alpha > 0.0 && alpha <= 1.0) { "alpha должна быть в (0, 1]" }
    }

    private var state: Quat? = null

    /** @param r матрица device→мир построчно, 9 или 16 элементов. @return сглаженная матрица 3×3 построчно (9). */
    fun update(r: FloatArray): FloatArray {
        val m = Orientation.rotation3(r)
        val q = Quat.fromMatrix(m)
        val prev = state
        val next = when {
            q == null -> prev ?: return m.toFloatArray() // истории нет — отдаём как есть, решает вызывающий

            prev == null -> q
            else -> Quat.slerp(prev, q, alpha)
        }
        state = next
        return next.toMatrix().toFloatArray()
    }

    fun reset() {
        state = null
    }
}

/** Единичный кватернион поворота (w, x, y, z). */
internal data class Quat(val w: Double, val x: Double, val y: Double, val z: Double) {
    fun dot(o: Quat) = w * o.w + x * o.x + y * o.y + z * o.z

    fun toMatrix(): Mat3 = Mat3(
        doubleArrayOf(
            1 - 2 * (y * y + z * z), 2 * (x * y - z * w), 2 * (x * z + y * w),
            2 * (x * y + z * w), 1 - 2 * (x * x + z * z), 2 * (y * z - x * w),
            2 * (x * z - y * w), 2 * (y * z + x * w), 1 - 2 * (x * x + y * y),
        ),
    )

    private fun normalized(): Quat? {
        val n = sqrt(dot(this))
        return if (n > 1e-9 && n.isFinite()) Quat(w / n, x / n, y / n, z / n) else null
    }

    companion object {
        /** Кватернион из (почти) ортонормированной матрицы поворота (метод Шеппарда); null — если матрица негодна. */
        fun fromMatrix(m: Mat3): Quat? {
            if (!m.m.all { it.isFinite() }) return null
            // проверка, что это поворот, а не нули/мусор: строки примерно единичные
            for (i in 0..2) if (kotlin.math.abs(m.row(i).norm() - 1.0) > 0.1) return null
            val m00 = m[0, 0]; val m11 = m[1, 1]; val m22 = m[2, 2]
            val trace = m00 + m11 + m22
            val q = when {
                trace > 0 -> {
                    val s = sqrt(trace + 1.0) * 2
                    Quat(0.25 * s, (m[2, 1] - m[1, 2]) / s, (m[0, 2] - m[2, 0]) / s, (m[1, 0] - m[0, 1]) / s)
                }
                m00 > m11 && m00 > m22 -> {
                    val s = sqrt(1.0 + m00 - m11 - m22) * 2
                    Quat((m[2, 1] - m[1, 2]) / s, 0.25 * s, (m[0, 1] + m[1, 0]) / s, (m[0, 2] + m[2, 0]) / s)
                }
                m11 > m22 -> {
                    val s = sqrt(1.0 + m11 - m00 - m22) * 2
                    Quat((m[0, 2] - m[2, 0]) / s, (m[0, 1] + m[1, 0]) / s, 0.25 * s, (m[1, 2] + m[2, 1]) / s)
                }
                else -> {
                    val s = sqrt(1.0 + m22 - m00 - m11) * 2
                    Quat((m[1, 0] - m[0, 1]) / s, (m[0, 2] + m[2, 0]) / s, (m[1, 2] + m[2, 1]) / s, 0.25 * s)
                }
            }
            return q.normalized()
        }

        /** Сферическая интерполяция от [a] к [b] на долю [t] по кратчайшей дуге. */
        fun slerp(a: Quat, b0: Quat, t: Double): Quat {
            var b = b0
            var d = a.dot(b)
            if (d < 0) {
                b = Quat(-b.w, -b.x, -b.y, -b.z)
                d = -d
            }
            if (d > 0.9995) {
                return Quat(a.w + (b.w - a.w) * t, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t).normalized() ?: b
            }
            val theta = acos(d.coerceAtMost(1.0))
            val s = sin(theta)
            val ka = sin((1 - t) * theta) / s
            val kb = sin(t * theta) / s
            return Quat(ka * a.w + kb * b.w, ka * a.x + kb * b.x, ka * a.y + kb * b.y, ka * a.z + kb * b.z).normalized() ?: b
        }
    }
}
