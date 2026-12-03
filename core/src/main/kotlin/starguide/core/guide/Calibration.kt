package starguide.core.guide

import starguide.core.math.Mat3
import starguide.core.math.Vec3
import kotlin.math.atan2
import kotlin.math.hypot

/**
 * Калибровка ориентации по звёздам. Возвращаемая матрица C переводит предсказанное направление в наблюдаемое:
 * C·predicted ≈ observed. Для поправки в [Orientation.axes] передавайте `observed` — истинное (каталожное)
 * направление на звезду в ENU, `predicted` — направление оси камеры, которое показывают датчики (с текущей
 * поправкой), когда звезда в прицеле. Новая поправка = C · старая поправка.
 */
object Calibration {
    /** Минимальный синус угла между звёздами для TRIAD (≈ 2°); ближе — только азимут по первой звезде. */
    private const val MIN_SIN_SEPARATION = 0.035

    /** Поворот вокруг вертикали (по азимуту), совмещающий азимут [predicted] с азимутом [observed]. */
    fun yawOnly(observed: Vec3, predicted: Vec3): Mat3 {
        if (hypot(observed.x, observed.y) < 1e-6 || hypot(predicted.x, predicted.y) < 1e-6) return Mat3.IDENTITY
        val azObs = Math.toDegrees(atan2(observed.x, observed.y))
        val azPred = Math.toDegrees(atan2(predicted.x, predicted.y))
        return Mat3.rotZ(azObs - azPred)
    }

    /**
     * Полный поворот по двум звёздам (TRIAD в симметричном виде: опорная ось — биссектриса пары, вторая — нормаль
     * к плоскости пары), так что ошибка отметки делится между звёздами. Если звёзды почти совпадают или
     * противоположны — [yawOnly] по первой.
     */
    fun triad(obs1: Vec3, pred1: Vec3, obs2: Vec3, pred2: Vec3): Mat3 {
        val o1 = obs1.normalized()
        val o2 = obs2.normalized()
        val p1 = pred1.normalized()
        val p2 = pred2.normalized()
        if (o1.cross(o2).norm() < MIN_SIN_SEPARATION || p1.cross(p2).norm() < MIN_SIN_SEPARATION) return yawOnly(obs1, pred1)
        val tObs = frame(o1, o2)
        val tPred = frame(p1, p2)
        return tObs * tPred.transpose()
    }

    /** Ортонормированный базис пары направлений: столбцы — биссектриса, нормаль к плоскости, их произведение. */
    private fun frame(a: Vec3, b: Vec3): Mat3 {
        val t1 = (a + b).normalized()
        val t2 = a.cross(b).normalized()
        val t3 = t1.cross(t2)
        return Mat3.fromColumns(t1, t2, t3)
    }
}
