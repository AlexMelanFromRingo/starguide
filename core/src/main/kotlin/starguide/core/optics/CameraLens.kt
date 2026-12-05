package starguide.core.optics

import starguide.core.i18n.tr
import kotlin.math.atan
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Объектив (камера) телефона с характеристиками из Camera2.
 *
 * [focalMm] — фактическое фокусное расстояние, [aperture] — диафрагменное число N,
 * [sensorWidthMm]×[sensorHeightMm] — физический размер активной области матрицы,
 * [pixelsW]×[pixelsH] — эффективное разрешение вывода (после бининга), [zoomFactor] — кратность
 * относительно основной камеры (как подписано в приложении камеры: 0.6x, 1x, 3x…).
 */
data class CameraLens(
    val id: String,
    val label: String,
    val focalMm: Double,
    val aperture: Double,
    val sensorWidthMm: Double,
    val sensorHeightMm: Double,
    val pixelsW: Int,
    val pixelsH: Int,
    val isoMin: Int,
    val isoMax: Int,
    val exposureMinS: Double,
    val exposureMaxS: Double,
    val supportsRaw: Boolean,
    val supportsManual: Boolean,
    val zoomFactor: Double,
    val physicalId: String? = null,
) {
    /** Шаг пикселя (мкм) при эффективном разрешении вывода. */
    val pixelPitchUm: Double get() = sensorWidthMm * 1000.0 / pixelsW

    val hFovDeg: Double get() = fov(sensorWidthMm)
    val vFovDeg: Double get() = fov(sensorHeightMm)
    val diagFovDeg: Double get() = fov(sensorDiagonalMm)

    /** Эквивалентное фокусное расстояние для кадра 36×24 мм (по диагонали). */
    val equiv35mm: Double get() = focalMm * FULL_FRAME_DIAGONAL_MM / sensorDiagonalMm

    /** Масштаб изображения: угловые секунды на пиксель. */
    val arcsecPerPixel: Double get() = 206.264806 * pixelPitchUm / focalMm

    /** Поле по короткой стороне кадра (градусы). */
    val shortSideFovDeg: Double get() = minOf(hFovDeg, vFovDeg)

    private val sensorDiagonalMm: Double get() = hypot(sensorWidthMm, sensorHeightMm)

    private fun fov(sizeMm: Double) = Math.toDegrees(2.0 * atan(sizeMm / (2.0 * focalMm)))

    companion object {
        const val FULL_FRAME_DIAGONAL_MM = 43.2666

        /**
         * Объективы Galaxy S26 Ultra (как в веб-версии) — на случай, если Camera2 недоступна.
         * Матрица 4:3; её размер выводится из ЭФР: диагональ = 43,27 мм · f / ЭФР.
         * Подписи — на текущем языке (список строится при каждом обращении).
         */
        val FALLBACK: List<CameraLens>
            get() = listOf(
                fallback("1x", 6.5, 1.4, 2.4, 23.0, 1.0) { tr("Main 1x (23 mm, f/1.4)", "Основная 1x (23 мм, f/1,4)", "Основна 1x (23 мм, f/1,4)") },
                fallback("0.6x", 1.9, 1.9, 1.4, 13.0, 0.6) { tr("Ultra-wide 0.6x (13 mm, f/1.9)", "Широкая 0,6x (13 мм, f/1,9)", "Ширококутна 0,6x (13 мм, f/1,9)") },
                fallback("3x", 6.5, 2.4, 1.0, 69.0, 3.0) { tr("Telephoto 3x (69 mm, f/2.4)", "Теле 3x (69 мм, f/2,4)", "Теле 3x (69 мм, f/2,4)") },
                fallback("5x", 16.9, 2.9, 1.4, 115.0, 5.0) { tr("Telephoto 5x (115 mm, f/2.9)", "Теле 5x (115 мм, f/2,9)", "Теле 5x (115 мм, f/2,9)") },
            )

        private fun fallback(id: String, f: Double, n: Double, pitchUm: Double, eq: Double, zoom: Double, label: () -> String): CameraLens {
            val diag = FULL_FRAME_DIAGONAL_MM * f / eq
            val w = diag * 0.8
            val h = diag * 0.6
            val pw = (w * 1000.0 / pitchUm).roundToInt()
            val ph = (h * 1000.0 / pitchUm).roundToInt()
            return CameraLens(
                id = id, label = label(), focalMm = f, aperture = n, sensorWidthMm = w, sensorHeightMm = h,
                pixelsW = pw, pixelsH = ph, isoMin = 50, isoMax = 3200, exposureMinS = 1.0 / 8000, exposureMaxS = 30.0,
                supportsRaw = true, supportsManual = true, zoomFactor = zoom,
            )
        }
    }
}
