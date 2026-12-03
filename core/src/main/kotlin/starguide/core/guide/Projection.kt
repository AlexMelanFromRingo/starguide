package starguide.core.guide

import starguide.core.optics.CameraLens

import starguide.core.math.Vec3
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tan

/** Камера экрана: размер области превью и фокусное расстояние в её пикселях. */
data class ScreenCamera(val widthPx: Float, val heightPx: Float, val focalPx: Float)

/** Точка экрана: x вправо, y вниз, начало — левый верхний угол. */
data class ScreenPoint(val x: Float, val y: Float)

/** Центральная (pinhole) проекция направлений ENU на экран и обратно. */
object Projection {
    /** Минимальная «глубина» (косинус угла к оси камеры), при которой точка проецируется. */
    const val MIN_DEPTH = 0.05

    /**
     * x = W/2 + f·(v·right)/(v·forward), y = H/2 − f·(v·up)/(v·forward).
     * @return null, если направление за камерой или почти перпендикулярно оси (v·forward < [MIN_DEPTH])
     */
    fun project(axes: CameraAxes, cam: ScreenCamera, dir: Vec3): ScreenPoint? {
        val n = dir.norm()
        if (!(n > 0.0) || !n.isFinite()) return null
        val z = dir.dot(axes.forward) / n
        if (z < MIN_DEPTH) return null
        val x = dir.dot(axes.right) / n
        val y = dir.dot(axes.up) / n
        return ScreenPoint(
            (cam.widthPx / 2.0 + cam.focalPx * x / z).toFloat(),
            (cam.heightPx / 2.0 - cam.focalPx * y / z).toFloat(),
        )
    }

    /** Направление (единичный вектор ENU), которое видно в точке экрана [p]. */
    fun unproject(axes: CameraAxes, cam: ScreenCamera, p: ScreenPoint): Vec3 {
        require(cam.focalPx > 0f) { "фокусное расстояние должно быть положительным" }
        val dx = (p.x - cam.widthPx / 2.0) / cam.focalPx
        val dy = -(p.y - cam.heightPx / 2.0) / cam.focalPx
        return (axes.forward + axes.right * dx + axes.up * dy).normalized()
    }

    /** Точка внутри экрана (с запасом [marginPx]; отрицательный запас сужает область). */
    fun isOnScreen(cam: ScreenCamera, p: ScreenPoint, marginPx: Float = 0f): Boolean =
        p.x >= -marginPx && p.x <= cam.widthPx + marginPx && p.y >= -marginPx && p.y <= cam.heightPx + marginPx

    /**
     * Фокусное расстояние в пикселях области превью для CameraX `PreviewView` (FILL_CENTER) в портретном экране:
     * длинная сторона матрицы идёт по вертикали экрана. Кадр в ориентации дисплея имеет ширину ∝ tan(короткое поле/2)
     * и высоту ∝ tan(длинное поле/2); FILL_CENTER масштабирует его так, чтобы покрыть область целиком
     * (лишнее обрезается).
     * @param hFovDeg поле по длинной стороне матрицы (горизонталь в альбомной ориентации сенсора)
     * @param vFovDeg поле по короткой стороне; порядок полей не важен — длинная сторона берётся как большая из двух
     * @param zoom цифровое увеличение превью (делит тангенсы полей)
     * @param fovScale ручная подстройка поля (умножает тангенсы полей)
     */
    fun focalPxForView(hFovDeg: Double, vFovDeg: Double, viewW: Float, viewH: Float, zoom: Double = 1.0, fovScale: Double = 1.0): Float {
        require(hFovDeg > 0 && vFovDeg > 0 && hFovDeg < 180 && vFovDeg < 180) { "поле зрения должно быть в (0°, 180°)" }
        require(viewW > 0f && viewH > 0f) { "размер области превью должен быть положительным" }
        require(zoom > 0 && fovScale > 0) { "zoom и fovScale должны быть положительными" }
        val k = fovScale / zoom
        val tanLong = tan(Math.toRadians(max(hFovDeg, vFovDeg) / 2)) * k
        val tanShort = tan(Math.toRadians(min(hFovDeg, vFovDeg) / 2)) * k
        // ширина кадра на экране — короткая сторона матрицы, высота — длинная; масштаб FILL_CENTER — больший из двух
        return max(viewW / (2 * tanShort), viewH / (2 * tanLong)).toFloat()
    }

    /** То же по характеристикам объектива. */
    fun focalPxForView(lens: CameraLens, viewW: Float, viewH: Float, zoom: Double = 1.0, fovScale: Double = 1.0): Float =
        focalPxForView(lens.hFovDeg, lens.vFovDeg, viewW, viewH, zoom, fovScale)
}
