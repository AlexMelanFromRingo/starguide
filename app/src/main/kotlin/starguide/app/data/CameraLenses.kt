package starguide.app.data

import starguide.core.i18n.L10n
import starguide.core.optics.CameraLens
import kotlin.math.abs
import kotlin.math.roundToInt

/** Объективы телефона для расчётов и съёмки: задние камеры Camera2, при неудаче — пресеты. */
object CameraLenses {
    /** Основная камера — с ЭФР, ближайшим к 24 мм, среди логических/открываемых. Камеры без описанной оптики не годятся. */
    fun main(hw: List<CameraHardware>): CameraHardware? =
        hw.filter { it.facingBack && it.equiv35mm != null && it.physicalOf == null }.minByOrNull { abs(it.equiv35mm!! - 24.0) }
            ?: hw.filter { it.facingBack && it.equiv35mm != null }.minByOrNull { abs(it.equiv35mm!! - 24.0) }

    /**
     * Объектив по характеристикам камеры; null — камера для расчётов непригодна (нет или нулевые фокусное/матрица,
     * нет размера вывода, неверная основная камера).
     */
    fun toLens(h: CameraHardware, mainEquiv: Double): CameraLens? {
        if (!(mainEquiv.isFinite() && mainEquiv > 0.0)) return null
        val f = h.focalMm ?: return null
        val (w, hh) = h.sensorMm ?: return null
        val out = h.jpegMax ?: h.yuvMax ?: return null
        val eq = h.equiv35mm ?: return null
        val zoom = (eq / mainEquiv).takeIf { it.isFinite() && it > 0.0 } ?: return null
        val aperture = h.apertures.firstOrNull()?.takeIf { it.isFinite() && it > 0f }
        return CameraLens(
            id = h.id,
            label = label(zoom, eq, aperture?.toDouble()),
            focalMm = f, aperture = (aperture ?: 2f).toDouble(),
            sensorWidthMm = w, sensorHeightMm = hh,
            pixelsW = maxOf(out.width, out.height), pixelsH = minOf(out.width, out.height),
            isoMin = h.isoMin ?: 100, isoMax = h.isoMax ?: 3200,
            exposureMinS = (h.exposureMinNs ?: 100_000L) / 1e9, exposureMaxS = (h.exposureMaxNs ?: 1_000_000_000L) / 1e9,
            supportsRaw = h.raw, supportsManual = h.manualSensor, zoomFactor = zoom,
            physicalId = h.physicalOf?.let { h.id },
        )
    }

    /**
     * Подпись объектива на текущем языке `core`: «1x · 14 mm f/1.4», «0,6x · 13 мм f/1,9» — десятичный разделитель
     * и «мм» по языку, как у выдержки рядом («0,5 с»).
     */
    internal fun label(zoom: Double, equivMm: Double, aperture: Double?): String {
        val zoomLabel = if (zoom < 0.95) L10n.num(zoom, 1) + "x" else "${zoom.roundToInt()}x"
        val mm = L10n.tr("mm", "мм", "мм")
        val f = aperture?.let { a -> if (abs(a - a.roundToInt()) < 0.05) a.roundToInt().toString() else L10n.num(a, 1) } ?: "?"
        return "$zoomLabel · ${equivMm.roundToInt()}\u00a0$mm f/$f"
    }

    /**
     * Задние объективы без дублей. При одинаковом ЭФР (±1 мм) оставляем камеру с ручным режимом и самой длинной
     * выдержкой: у Samsung физическая основная камера даёт 0,255 с, а логическая — только 0,176 с.
     */
    fun lenses(hw: List<CameraHardware>): List<CameraLens> {
        val mainEq = main(hw)?.equiv35mm ?: return emptyList()
        return hw.filter { it.facingBack }
            .sortedWith(compareBy({ !it.manualSensor }, { -(it.exposureMaxNs ?: 0L) }, { it.physicalOf != null }))
            // странная камера не должна ронять список остальных
            .mapNotNull { runCatching { toLens(it, mainEq) }.getOrNull() }
            .filter { it.equiv35mm.isFinite() && it.hFovDeg.isFinite() && it.vFovDeg.isFinite() }
            .distinctBy { it.equiv35mm.roundToInt() }
            .sortedBy { it.equiv35mm }
    }
}
