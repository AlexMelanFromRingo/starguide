package starguide.app.data

import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR
import android.hardware.camera2.CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES_RAW
import android.hardware.camera2.CameraManager
import android.os.Build
import android.util.Size
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Всё, что Camera2 сообщает о камере, важное для астросъёмки. Без интерпретации — сырые данные. */
data class CameraHardware(
    val id: String,
    /** Id логической камеры, если это её физическая подкамера. */
    val physicalOf: String?,
    /** Есть ли id в [CameraManager.getCameraIdList] (можно открыть напрямую). */
    val openable: Boolean,
    val facingBack: Boolean,
    val hardwareLevel: String,
    val focalLengthsMm: List<Float>,
    val apertures: List<Float>,
    val sensorWidthMm: Float?,
    val sensorHeightMm: Float?,
    val pixelArray: Size?,
    val pixelArrayMaxRes: Size?,
    val jpegMax: Size?,
    val yuvMax: Size?,
    val rawMax: Size?,
    val isoMin: Int?,
    val isoMax: Int?,
    val maxAnalogIso: Int?,
    val exposureMinNs: Long?,
    val exposureMaxNs: Long?,
    val maxFrameDurationNs: Long?,
    val manualSensor: Boolean,
    val raw: Boolean,
    val manualPostProcessing: Boolean,
    val burst: Boolean,
    val logicalMulti: Boolean,
    val physicalIds: List<String>,
    val zoomRatioMin: Float?,
    val zoomRatioMax: Float?,
    val minFocusDistanceDiopters: Float?,
    val hyperfocalDiopters: Float?,
    val focusCalibration: String?,
    val noiseReductionOff: Boolean,
    val oisAvailable: Boolean,
    val cfa: Int?,
    val whiteLevel: Int?,
) {
    /** Основное фокусное расстояние (мм), если это конечное положительное число (у внешних/виртуальных камер бывает 0). */
    val focalMm: Double? get() = focalLengthsMm.firstOrNull()?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }

    /** Ширина и высота матрицы (мм), если обе — конечные положительные числа (бывает 0×0). */
    val sensorMm: Pair<Double, Double>?
        get() {
            val w = sensorWidthMm?.toDouble()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            val h = sensorHeightMm?.toDouble()?.takeIf { it.isFinite() && it > 0.0 } ?: return null
            return w to h
        }

    /**
     * Эквивалентное фокусное (35 мм) основного фокусного расстояния. Null, если оптика камеры не описана
     * (нет фокусного или размера матрицы, они нулевые/не числа) — такую камеру нельзя использовать для расчётов поля.
     */
    val equiv35mm: Double?
        get() {
            val f = focalMm ?: return null
            val (w, h) = sensorMm ?: return null
            return (f * 43.27 / Math.hypot(w, h)).takeIf { it.isFinite() && it > 0.0 }
        }
}

/** Источник характеристик камер (подменяется в тестах). */
interface CameraHardwareSource {
    suspend fun read(): List<CameraHardware>
}

/** Чтение характеристик всех камер через Camera2. */
class CameraHardwareReader(private val context: Context) : CameraHardwareSource {
    override suspend fun read(): List<CameraHardware> = withContext(Dispatchers.IO) {
        val cm = context.getSystemService(CameraManager::class.java) ?: return@withContext emptyList()
        val listed = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        val result = LinkedHashMap<String, CameraHardware>()
        for (id in listed) {
            val ch = runCatching { cm.getCameraCharacteristics(id) }.getOrNull() ?: continue
            val hw = describe(id, null, true, ch)
            result[id] = hw
            for (pid in hw.physicalIds) {
                if (pid in result || pid in listed) continue
                val pch = runCatching { cm.getCameraCharacteristics(pid) }.getOrNull() ?: continue
                result[pid] = describe(pid, id, false, pch)
            }
        }
        result.values.toList()
    }

    private fun describe(id: String, physicalOf: String?, openable: Boolean, ch: CameraCharacteristics): CameraHardware {
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.toSet().orEmpty()
        val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        fun maxOf(fmt: Int): Size? = runCatching { map?.getOutputSizes(fmt)?.maxByOrNull { it.width.toLong() * it.height } }.getOrNull()
        val iso = ch.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val exp = ch.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val size = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val zoom = if (Build.VERSION.SDK_INT >= 30) ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) else null
        val level = when (ch.get(CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL)) {
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LEGACY -> "LEGACY"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_LIMITED -> "LIMITED"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_FULL -> "FULL"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_3 -> "LEVEL_3"
            CameraCharacteristics.INFO_SUPPORTED_HARDWARE_LEVEL_EXTERNAL -> "EXTERNAL"
            else -> "?"
        }
        val calib = when (ch.get(CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION)) {
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_UNCALIBRATED -> "UNCALIBRATED"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_APPROXIMATE -> "APPROXIMATE"
            CameraCharacteristics.LENS_INFO_FOCUS_DISTANCE_CALIBRATION_CALIBRATED -> "CALIBRATED"
            else -> null
        }
        return CameraHardware(
            id = id,
            physicalOf = physicalOf,
            openable = openable,
            facingBack = ch.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK,
            hardwareLevel = level,
            focalLengthsMm = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.toList().orEmpty(),
            apertures = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.toList().orEmpty(),
            sensorWidthMm = size?.width,
            sensorHeightMm = size?.height,
            pixelArray = ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE),
            pixelArrayMaxRes = if (Build.VERSION.SDK_INT >= 31) ch.get(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE_MAXIMUM_RESOLUTION) else null,
            jpegMax = maxOf(ImageFormat.JPEG),
            yuvMax = maxOf(ImageFormat.YUV_420_888),
            rawMax = maxOf(ImageFormat.RAW_SENSOR),
            isoMin = iso?.lower,
            isoMax = iso?.upper,
            maxAnalogIso = ch.get(CameraCharacteristics.SENSOR_MAX_ANALOG_SENSITIVITY),
            exposureMinNs = exp?.lower,
            exposureMaxNs = exp?.upper,
            maxFrameDurationNs = ch.get(CameraCharacteristics.SENSOR_INFO_MAX_FRAME_DURATION),
            manualSensor = REQUEST_AVAILABLE_CAPABILITIES_MANUAL_SENSOR in caps,
            raw = REQUEST_AVAILABLE_CAPABILITIES_RAW in caps,
            manualPostProcessing = REQUEST_AVAILABLE_CAPABILITIES_MANUAL_POST_PROCESSING in caps,
            burst = REQUEST_AVAILABLE_CAPABILITIES_BURST_CAPTURE in caps,
            logicalMulti = REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps,
            physicalIds = if (REQUEST_AVAILABLE_CAPABILITIES_LOGICAL_MULTI_CAMERA in caps) ch.physicalCameraIds.toList() else emptyList(),
            zoomRatioMin = zoom?.lower,
            zoomRatioMax = zoom?.upper,
            minFocusDistanceDiopters = ch.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE),
            hyperfocalDiopters = ch.get(CameraCharacteristics.LENS_INFO_HYPERFOCAL_DISTANCE),
            focusCalibration = calib,
            noiseReductionOff = ch.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.contains(0) == true,
            oisAvailable = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_OPTICAL_STABILIZATION)?.any { it != 0 } == true,
            cfa = ch.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT),
            whiteLevel = ch.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL),
        )
    }
}

/** Текстовый отчёт (на английском — для отправки разработчику, не для интерфейса). */
fun hardwareReport(list: List<CameraHardware>, probes: Map<String, String>): String = buildString {
    appendLine("Star Guide camera report")
    appendLine("Device: ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}), Android ${Build.VERSION.RELEASE} / API ${Build.VERSION.SDK_INT}")
    for (h in list) {
        appendLine()
        appendLine("Camera ${h.id}" + (h.physicalOf?.let { " (physical of $it)" } ?: "") + if (h.openable) " [openable]" else " [not directly openable]")
        appendLine("  facing=${if (h.facingBack) "back" else "front/other"} level=${h.hardwareLevel} logical=${h.logicalMulti} physical=${h.physicalIds}")
        appendLine("  focal=${h.focalLengthsMm} mm aperture=${h.apertures} sensor=${h.sensorWidthMm}x${h.sensorHeightMm} mm eq35=${h.equiv35mm?.let { "%.1f".format(it) }}")
        appendLine("  pixelArray=${h.pixelArray} maxRes=${h.pixelArrayMaxRes} jpegMax=${h.jpegMax} yuvMax=${h.yuvMax} rawMax=${h.rawMax}")
        appendLine("  iso=${h.isoMin}..${h.isoMax} analogMax=${h.maxAnalogIso} exposure=${h.exposureMinNs}..${h.exposureMaxNs} ns maxFrame=${h.maxFrameDurationNs} ns")
        appendLine("  manualSensor=${h.manualSensor} raw=${h.raw} manualPost=${h.manualPostProcessing} burst=${h.burst} nrOff=${h.noiseReductionOff} ois=${h.oisAvailable}")
        appendLine("  zoom=${h.zoomRatioMin}..${h.zoomRatioMax} minFocus=${h.minFocusDistanceDiopters} D hyperfocal=${h.hyperfocalDiopters} D calib=${h.focusCalibration} cfa=${h.cfa} white=${h.whiteLevel}")
        probes[h.id]?.let { appendLine("  probe: $it") }
    }
}
