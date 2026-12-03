package starguide.core.stack

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Аффинное преобразование плоскости: x' = a·x + b·y + tx, y' = c·x + d·y + ty
 * (координаты пикселей, центр пикселя (i, j) — точка (i, j)).
 */
data class Transform2D(val a: Double, val b: Double, val c: Double, val d: Double, val tx: Double, val ty: Double) {
    fun apply(x: Double, y: Double): Pair<Double, Double> = (a * x + b * y + tx) to (c * x + d * y + ty)

    fun inverse(): Transform2D {
        val det = a * d - b * c
        require(det != 0.0 && det.isFinite()) { "преобразование вырождено" }
        val ia = d / det
        val ib = -b / det
        val ic = -c / det
        val id = a / det
        return Transform2D(ia, ib, ic, id, -(ia * tx + ib * ty), -(ic * tx + id * ty))
    }

    /** Композиция: сначала this, затем [next]. */
    fun then(next: Transform2D): Transform2D = Transform2D(
        next.a * a + next.b * c, next.a * b + next.b * d,
        next.c * a + next.d * c, next.c * b + next.d * d,
        next.a * tx + next.b * ty + next.tx, next.c * tx + next.d * ty + next.ty,
    )

    /** Средний масштаб (√|det|). */
    val scale: Double get() = sqrt(kotlin.math.abs(a * d - b * c))

    /** Угол поворота (градусы, от +x к +y). */
    val rotationDeg: Double get() = Math.toDegrees(atan2(c - b, a + d))

    companion object {
        val IDENTITY = Transform2D(1.0, 0.0, 0.0, 1.0, 0.0, 0.0)

        /** Подобие: масштаб, поворот на [angleDeg] (от +x к +y), затем сдвиг. */
        fun similarity(scale: Double, angleDeg: Double, tx: Double, ty: Double): Transform2D {
            val t = Math.toRadians(angleDeg)
            val ct = scale * cos(t)
            val st = scale * sin(t)
            return Transform2D(ct, -st, st, ct, tx, ty)
        }
    }
}
