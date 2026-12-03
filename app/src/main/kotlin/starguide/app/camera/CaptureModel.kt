package starguide.app.camera

import kotlinx.serialization.Serializable

/** Настройки серии. [lensId] — id камеры Camera2 (логической или физической). */
@Serializable
data class CaptureSettings(
    val lensId: String,
    val exposureS: Double,
    val iso: Int,
    val frames: Int,
    val intervalS: Double = 0.0,
    val delayS: Int = 3,
    val raw: Boolean = true,
    val jpeg: Boolean = true,
    val darkFrames: Int = 0,
    val focusInfinity: Boolean = true,
    val focusDiopters: Float? = null,
    val zoomRatio: Float? = null,
    /** Фокус автофокусом с блокировкой (если ручной фокус камера не даёт). */
    val afLock: Boolean = false,
    val mode: CaptureMode = CaptureMode.SERIES,
)

/** SERIES — каждый кадр в галерею (длинные выдержки); LIVE — короткие кадры складываются на лету, сохраняется итог. */
@Serializable
enum class CaptureMode { SERIES, LIVE }

/** Метаданные кадра живого сложения. */
data class LiveMeta(val exposureNs: Long?, val iso: Int?, val focusDistance: Float?, val timestampNs: Long, val dropped: Int)

/** Метаданные одного снятого кадра. [rawFile] — копия Bayer-данных в кэше для сложения (если снимали RAW). */
@Serializable
data class CapturedFrame(
    val index: Int,
    val dark: Boolean,
    val timeMs: Long,
    val exposureNs: Long?,
    val iso: Int?,
    val dngUri: String? = null,
    val jpegUri: String? = null,
    val rawFile: String? = null,
)

/** Сессия съёмки (сохраняется как session.json в папке сессии в кэше). */
@Serializable
data class CaptureSessionInfo(
    val id: String,
    val startedAtMs: Long,
    val settings: CaptureSettings,
    val targetId: String? = null,
    val lensLabel: String = "",
    val focalMm: Double? = null,
    val latRounded: Double? = null,
    val lonRounded: Double? = null,
    /** Матрица ориентации (9 чисел, устройство → мир) в момент старта — подсказка для распознавания. */
    val orientation: List<Float> = emptyList(),
    val frames: List<CapturedFrame> = emptyList(),
    val completed: Boolean = false,
    val cancelled: Boolean = false,
    val error: String? = null,
    /** Сложение этой серии закончено, копии RAW удалены (см. [starguide.app.data.SessionStore.onStacked]). */
    val stacked: Boolean = false,
)

/** Состояние камеры для экрана. */
sealed interface CamState {
    data object Closed : CamState
    data object Opening : CamState
    data class Ready(val usingPhysical: Boolean, val zoomFallback: Boolean) : CamState
    data class Capturing(val frame: Int, val total: Int, val dark: Boolean, val phase: Phase, val secondsLeft: Int) : CamState
    data class Error(val message: String) : CamState

    enum class Phase { DELAY, EXPOSING, SAVING, WAITING }
}
