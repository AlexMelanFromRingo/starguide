package starguide.core.guide

import starguide.core.i18n.tr
import starguide.core.math.Angles
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

enum class GuidanceState { ON_TARGET, IN_VIEW, OFF_VIEW, BEHIND, BELOW_HORIZON }

/**
 * Подсказка наведения.
 * @property separationDeg угол между осью камеры и целью
 * @property deltaAzDeg на сколько повернуться по азимуту (+ вправо, к востоку от направления камеры), −180…180
 * @property deltaAltDeg на сколько изменить высоту (+ поднять)
 * @property rollDeg крен камеры (см. [CameraAxes.rollDeg])
 * @property arrowAngleRad направление стрелки на экране из центра к цели: atan2(dy, dx), x вправо, y ВНИЗ
 * @property text подсказка на текущем языке (`L10n.lang`)
 * @property level подсказка выровнять горизонт или null
 * @property turnRight для цели за спиной — разворот вправо (true) или влево (false); иначе null
 */
data class Guidance(
    val state: GuidanceState,
    val separationDeg: Double,
    val deltaAzDeg: Double,
    val deltaAltDeg: Double,
    val rollDeg: Double,
    val arrowAngleRad: Double,
    val text: String,
    val level: String?,
    val turnRight: Boolean? = null,
)

object Guide {
    /** Выше этой |высоты камеры| азимут неустойчив: только «ведите по стрелке». */
    const val ZENITH_ALT_DEG = 80.0

    /** Уровень горизонта показывается при |высоте камеры| ниже этой. */
    const val LEVEL_MAX_ALT_DEG = 75.0

    /** Крен, начиная с которого просим выровнять. */
    const val LEVEL_MIN_ROLL_DEG = 1.5

    /** «За спиной»: цель не проецируется и отстоит по азимуту больше чем на столько. */
    const val BEHIND_AZ_DEG = 135.0

    /**
     * Около 180° сторона разворота держится, пока цель не уйдёт от «прямо за спиной» дальше этого: иначе стрелка
     * прыгает влево-вправо от дрожания датчика.
     */
    const val TURN_HYSTERESIS_DEG = 20.0

    /** Порог «в цели» по дизайну: max(1°, 5 % короткой стороны поля камеры съёмки). */
    fun onTargetThresholdDeg(captureShortSideFovDeg: Double): Double = max(1.0, 0.05 * captureShortSideFovDeg)

    /**
     * @param target направление на цель в истинной ENU (не обязательно единичное)
     * @param onTargetDeg порог «в цели» (см. [onTargetThresholdDeg])
     * @param wasOnTarget был ли предыдущий кадр «в цели»: тогда порог выхода больше на [hysteresisDeg],
     * чтобы вибрация и голос не дребезжали на границе
     * @param turnRightHint сторона разворота в прошлом кадре (см. [Guidance.turnRight]): рядом со 180° она сохраняется
     */
    fun compute(
        axes: CameraAxes,
        target: Vec3,
        cam: ScreenCamera,
        onTargetDeg: Double,
        wasOnTarget: Boolean = false,
        hysteresisDeg: Double = 0.5,
        turnRightHint: Boolean? = null,
    ): Guidance {
        val t = target.normalized()
        val camAa = axes.altAz
        val tgtAa = Spherical.altAz(t)
        val separation = Angles.separationDeg(axes.forward, t)
        val dAz = Angles.wrap180(tgtAa.azDeg - camAa.azDeg)
        val dAlt = tgtAa.altDeg - camAa.altDeg
        val roll = axes.rollDeg
        val nearZenith = abs(camAa.altDeg) > ZENITH_ALT_DEG

        val depth = t.dot(axes.forward)
        val point = Projection.project(axes, cam, t)
        val threshold = onTargetDeg + if (wasOnTarget) hysteresisDeg else 0.0
        val state = when {
            tgtAa.altDeg < 0.0 -> GuidanceState.BELOW_HORIZON
            separation < threshold -> GuidanceState.ON_TARGET
            !nearZenith && depth < Projection.MIN_DEPTH && abs(dAz) > BEHIND_AZ_DEG -> GuidanceState.BEHIND
            point != null && Projection.isOnScreen(cam, point) -> GuidanceState.IN_VIEW
            else -> GuidanceState.OFF_VIEW
        }

        val turnRight = if (state != GuidanceState.BEHIND) {
            null
        } else if (turnRightHint != null && abs(dAz) > 180.0 - TURN_HYSTERESIS_DEG) {
            turnRightHint
        } else {
            dAz >= 0
        }
        val arrow = if (turnRight != null) turnArrow(axes, turnRight) else projectedArrow(axes, t, dAz)

        val text = when (state) {
            GuidanceState.BELOW_HORIZON -> tr("Target is below the horizon", "Цель под горизонтом", "Ціль під горизонтом")
            GuidanceState.ON_TARGET -> tr("On target — lock the tripod", "В цели — зафиксируйте штатив", "У цілі — зафіксуйте штатив")
            GuidanceState.BEHIND -> tr("Target is behind you — turn around", "Цель за спиной — развернитесь", "Ціль позаду — розверніться")
            else -> if (nearZenith) followArrow(separation) else moveText(dAz, dAlt)
        }
        return Guidance(state, separation, dAz, dAlt, roll, arrow, text, levelText(roll, camAa.altDeg), turnRight)
    }

    /** Стрелка — проекция цели на плоскость изображения (верна и для цели за камерой). */
    private fun projectedArrow(axes: CameraAxes, t: Vec3, dAz: Double): Double {
        val cx = t.dot(axes.right)
        val cy = t.dot(axes.up)
        return if (hypot(cx, cy) < 1e-9) turnArrow(axes, dAz >= 0) else atan2(-cy, cx)
    }

    /** Стрелка в сторону поворота по азимуту (для цели за спиной): проекция горизонтального направления поворота. */
    private fun turnArrow(axes: CameraAxes, right: Boolean): Double {
        val toRight = Spherical.enu(0.0, axes.altAz.azDeg + 90.0) * (if (right) 1.0 else -1.0)
        val sx = toRight.dot(axes.right)
        val sy = toRight.dot(axes.up)
        return if (hypot(sx, sy) < 1e-9) (if (right) 0.0 else Math.PI) else atan2(-sy, sx)
    }

    private fun deg(x: Double): Int = abs(x).roundToInt()

    private fun followArrow(separation: Double): String {
        val n = max(1, deg(separation))
        return tr("Follow the arrow, $n° to go", "Ведите по стрелке, ещё $n°", "Ведіть за стрілкою, ще $n°")
    }

    /** «Поверните вправо на 19°, поднимите на 12°»; хотя бы одно действие, даже если оба меньше 0.5°. */
    private fun moveText(dAz: Double, dAlt: Double): String {
        var az = deg(dAz)
        var alt = deg(dAlt)
        if (az == 0 && alt == 0) {
            if (abs(dAz) >= abs(dAlt)) az = 1 else alt = 1
        }
        val turn = if (az == 0) null else if (dAz > 0) {
            tr("Turn right $az°", "Поверните вправо на $az°", "Поверніть праворуч на $az°")
        } else {
            tr("Turn left $az°", "Поверните влево на $az°", "Поверніть ліворуч на $az°")
        }
        if (alt == 0) return turn!!
        val tilt = if (dAlt > 0) {
            tr("raise $alt°", "поднимите на $alt°", "підніміть на $alt°")
        } else {
            tr("lower $alt°", "опустите на $alt°", "опустіть на $alt°")
        }
        return if (turn == null) tilt.replaceFirstChar { it.uppercaseChar() } else "$turn, $tilt"
    }

    private fun levelText(roll: Double, camAltDeg: Double): String? {
        if (abs(camAltDeg) >= LEVEL_MAX_ALT_DEG || abs(roll) <= LEVEL_MIN_ROLL_DEG) return null
        val n = deg(roll)
        // положительный крен — телефон повёрнут против часовой (правый край выше): выравнивать по часовой
        return if (roll > 0) {
            tr("Level the phone: rotate clockwise $n°", "Выровняйте: поверните по часовой на $n°", "Вирівняйте: поверніть за годинниковою на $n°")
        } else {
            tr(
                "Level the phone: rotate counterclockwise $n°",
                "Выровняйте: поверните против часовой на $n°",
                "Вирівняйте: поверніть проти годинникової на $n°",
            )
        }
    }
}
