package starguide.core.guide

import starguide.core.math.AltAz
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.atan2

/**
 * Оси камеры в мировой системе ENU (единичные, правая тройка: right × up = −forward, «на зрителя»).
 * [up] и [right] — верх и право экрана (с учётом поворота дисплея), [forward] — направление съёмки.
 */
data class CameraAxes(val forward: Vec3, val up: Vec3, val right: Vec3) {
    /** Куда смотрит камера: высота и истинный азимут. */
    val altAz: AltAz = Spherical.altAz(forward)

    /**
     * Крен — угол поворота экрана вокруг оси съёмки относительно горизонта, градусы (−180…180]:
     * atan2(right.z, up.z). Положительный — телефон повёрнут против часовой стрелки (если смотреть на экран),
     * правый край выше; чтобы выровнять, его поворачивают по часовой. Около зенита/надира не определён (≈ 0).
     */
    val rollDeg: Double = Math.toDegrees(atan2(right.z, up.z))
}
