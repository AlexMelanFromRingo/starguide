package starguide.app.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ExifInterface
import android.media.Image
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import starguide.app.data.CameraHardware
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Заголовок копии RAW-кадра для сложения (рядом с файлом .raw16). */
@Serializable
data class Raw16Header(
    val width: Int,
    val height: Int,
    val cfa: Int,
    val blackLevel: List<Float>,
    val whiteLevel: Float,
    val wbGains: List<Float>,
    val exposureNs: Long?,
    val iso: Int?,
)

interface ManualCamera {
    val state: StateFlow<CamState>

    /** Открыть камеру [hw] (для физической — через её логическую [CameraHardware.physicalOf]) и запустить превью на [preview]. */
    suspend fun open(hw: CameraHardware, preview: Surface?, previewSize: Size?, settings: CaptureSettings, mainEquivMm: Double?)

    /** Снять [count] кадров с текущими настройками. Кадры сохраняются в галерею и (RAW) в [sessionDir]. */
    suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit)

    fun close()
}

class Camera2ManualCamera(private val context: Context) : ManualCamera {
    private val _state = MutableStateFlow<CamState>(CamState.Closed)
    override val state: StateFlow<CamState> = _state
    private val cm = context.getSystemService(CameraManager::class.java)
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var jpegReader: ImageReader? = null
    private var rawReader: ImageReader? = null
    private var previewSurface: Surface? = null
    private var hw: CameraHardware? = null
    private var physicalId: String? = null
    private var zoomRatio: Float? = null
    private var chars: CameraCharacteristics? = null
    private val json = Json { encodeDefaults = true }

    private val executor = Executor { r -> handler?.post(r) ?: r.run() }

    @SuppressLint("MissingPermission")
    override suspend fun open(hw: CameraHardware, preview: Surface?, previewSize: Size?, settings: CaptureSettings, mainEquivMm: Double?) {
        close()
        _state.value = CamState.Opening
        val t = HandlerThread("manual-camera").apply { start() }
        thread = t
        handler = Handler(t.looper)
        this.hw = hw
        previewSurface = preview
        try {
            val parent = hw.physicalOf
            // 1) физическая камера через логическую; 2) если не вышло — логическая с зумом
            if (parent != null) {
                val ok = runCatching { openSession(parent, hw.id, settings) }.isSuccess
                if (ok) {
                    _state.value = CamState.Ready(usingPhysical = true, zoomFallback = false)
                } else {
                    closeDevice()
                    val ratio = if (mainEquivMm != null && hw.equiv35mm != null) (hw.equiv35mm!! / mainEquivMm).toFloat() else null
                    zoomRatio = ratio
                    openSession(parent, null, settings)
                    _state.value = CamState.Ready(usingPhysical = false, zoomFallback = true)
                }
            } else {
                openSession(hw.id, null, settings)
                _state.value = CamState.Ready(usingPhysical = false, zoomFallback = false)
            }
            startPreview(settings)
        } catch (e: Exception) {
            _state.value = CamState.Error(e.message ?: e.javaClass.simpleName)
            close()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun openSession(openId: String, physical: String?, settings: CaptureSettings) {
        val d = suspendCancellableCoroutine<CameraDevice> { cont ->
            cm.openCamera(openId, executor, object : CameraDevice.StateCallback() {
                override fun onOpened(cd: CameraDevice) { if (cont.isActive) cont.resume(cd) else cd.close() }
                override fun onDisconnected(cd: CameraDevice) {
                    cd.close()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("camera disconnected")) else _state.value = CamState.Error("camera disconnected")
                }
                override fun onError(cd: CameraDevice, error: Int) {
                    cd.close()
                    if (cont.isActive) cont.resumeWithException(IllegalStateException("camera error $error")) else _state.value = CamState.Error("camera error $error")
                }
            })
        }
        device = d
        physicalId = physical
        val c = cm.getCameraCharacteristics(physical ?: openId)
        chars = c
        val map = c.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP) ?: error("no stream configuration")
        val outputs = ArrayList<OutputConfiguration>()
        fun cfg(s: Surface) = OutputConfiguration(s).apply { if (physical != null) setPhysicalCameraId(physical) }
        previewSurface?.let { outputs += cfg(it) }
        if (settings.jpeg || !settings.raw) {
            val size = map.getOutputSizes(ImageFormat.JPEG)?.maxByOrNull { it.width.toLong() * it.height } ?: error("no JPEG sizes")
            jpegReader = ImageReader.newInstance(size.width, size.height, ImageFormat.JPEG, 2).also { outputs += cfg(it.surface) }
        }
        val rawOk = c.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES)?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
        if (settings.raw && rawOk) {
            val size = map.getOutputSizes(ImageFormat.RAW_SENSOR)?.maxByOrNull { it.width.toLong() * it.height }
            if (size != null) rawReader = ImageReader.newInstance(size.width, size.height, ImageFormat.RAW_SENSOR, 2).also { outputs += cfg(it.surface) }
        }
        val s = suspendCancellableCoroutine<CameraCaptureSession> { cont ->
            val sc = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, outputs, executor, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(cs: CameraCaptureSession) { if (cont.isActive) cont.resume(cs) }
                override fun onConfigureFailed(cs: CameraCaptureSession) { if (cont.isActive) cont.resumeWithException(IllegalStateException("session configuration failed")) }
            })
            if (physical != null && Build.VERSION.SDK_INT >= 29 && runCatching { d.isSessionConfigurationSupported(sc) }.getOrDefault(true) == false) {
                cont.resumeWithException(IllegalStateException("physical stream not supported"))
                return@suspendCancellableCoroutine
            }
            d.createCaptureSession(sc)
        }
        session = s
    }

    private fun startPreview(settings: CaptureSettings) {
        val d = device ?: return
        val s = session ?: return
        val surface = previewSurface ?: return
        val b = request(d, CameraDevice.TEMPLATE_PREVIEW)
        b.addTarget(surface)
        applyFocusAndZoom(b, settings)
        runCatching { s.setRepeatingRequest(b.build(), null, handler) }
    }

    private fun request(d: CameraDevice, template: Int): CaptureRequest.Builder =
        physicalId?.let { d.createCaptureRequest(template, setOf(it)) } ?: d.createCaptureRequest(template)

    private fun <T> CaptureRequest.Builder.both(key: CaptureRequest.Key<T>, value: T) {
        set(key, value)
        physicalId?.let { runCatching { setPhysicalCameraKey(key, value, it) } }
    }

    private fun applyFocusAndZoom(b: CaptureRequest.Builder, settings: CaptureSettings) {
        val minFocus = chars?.get(CameraCharacteristics.LENS_INFO_MINIMUM_FOCUS_DISTANCE) ?: 0f
        if (minFocus > 0f) {
            b.both(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_OFF)
            b.both(CaptureRequest.LENS_FOCUS_DISTANCE, if (settings.focusInfinity) 0f else (settings.focusDiopters ?: 0f).coerceIn(0f, minFocus))
        }
        val z = settings.zoomRatio ?: zoomRatio
        if (z != null && Build.VERSION.SDK_INT >= 30) b.set(CaptureRequest.CONTROL_ZOOM_RATIO, z)
    }

    fun updatePreview(settings: CaptureSettings) = startPreview(settings)

    override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
        val d = device ?: error("camera is not open")
        val s = session ?: error("camera is not open")
        val c = chars ?: error("camera is not open")
        val h = hw ?: error("camera is not open")
        val manual = h.manualSensor
        val expRange = c.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
        val isoRange = c.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
        val expNs = (settings.exposureS * 1e9).toLong().let { v -> expRange?.let { v.coerceIn(it.lower, it.upper) } ?: v }
        val iso = isoRange?.let { settings.iso.coerceIn(it.lower, it.upper) } ?: settings.iso
        val nrModes = c.get(CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES)?.toSet().orEmpty()
        val sensorOrientation = c.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
        sessionDir.mkdirs()
        runCatching { s.stopRepeating() }
        try {
            if (startIndex == 0 && settings.delayS > 0 && !dark) {
                for (left in settings.delayS downTo 1) {
                    if (isCancelled()) return
                    _state.value = CamState.Capturing(1, count, dark, CamState.Phase.DELAY, left)
                    delay(1000)
                }
            }
            for (k in 0 until count) {
                if (isCancelled()) return
                val index = startIndex + k
                _state.value = CamState.Capturing(k + 1, count, dark, CamState.Phase.EXPOSING, (expNs / 1_000_000_000L).toInt())
                val b = request(d, if (manual) CameraDevice.TEMPLATE_MANUAL else CameraDevice.TEMPLATE_STILL_CAPTURE)
                jpegReader?.let { b.addTarget(it.surface) }
                rawReader?.let { b.addTarget(it.surface) }
                b.both(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                b.both(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
                b.both(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_DAYLIGHT)
                b.both(CaptureRequest.SENSOR_EXPOSURE_TIME, expNs)
                b.both(CaptureRequest.SENSOR_SENSITIVITY, iso)
                b.both(CaptureRequest.SENSOR_FRAME_DURATION, expNs)
                if (CameraMetadata.NOISE_REDUCTION_MODE_OFF in nrModes) b.both(CaptureRequest.NOISE_REDUCTION_MODE, CameraMetadata.NOISE_REDUCTION_MODE_OFF)
                b.both(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_OFF)
                b.both(CaptureRequest.HOT_PIXEL_MODE, CameraMetadata.HOT_PIXEL_MODE_FAST)
                b.both(CaptureRequest.LENS_OPTICAL_STABILIZATION_MODE, CameraMetadata.LENS_OPTICAL_STABILIZATION_MODE_OFF)
                b.set(CaptureRequest.JPEG_QUALITY, 95.toByte())
                b.set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation)
                applyFocusAndZoom(b, settings)

                val jpegImg = jpegReader?.let { r -> CompletableDeferred<Image>().also { def -> r.setOnImageAvailableListener({ rr -> rr.acquireNextImage()?.let(def::complete) }, handler) } }
                val rawImg = rawReader?.let { r -> CompletableDeferred<Image>().also { def -> r.setOnImageAvailableListener({ rr -> rr.acquireNextImage()?.let(def::complete) }, handler) } }
                val result = CompletableDeferred<TotalCaptureResult>()
                s.capture(b.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(cs: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) { result.complete(res) }
                    override fun onCaptureFailed(cs: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) { result.completeExceptionally(IllegalStateException("capture failed (${f.reason})")) }
                }, handler)
                val timeout = expNs / 1_000_000 + 15_000
                val res = withTimeout(timeout) { result.await() }
                val phys = physicalId?.let { if (Build.VERSION.SDK_INT >= 31) res.physicalCameraTotalResults[it] else null }
                val meta: CaptureResult = phys ?: res
                _state.value = CamState.Capturing(k + 1, count, dark, CamState.Phase.SAVING, 0)
                val folder = sessionId
                val base = "SG_${sessionId}_${if (dark) "dark" else "light"}_${"%03d".format(index + 1)}"
                var dngUri: String? = null
                var jpegUri: String? = null
                var rawFile: String? = null
                rawImg?.let { def ->
                    val img = withTimeout(10_000) { def.await() }
                    img.use { im ->
                        dngUri = MediaSaver.save(context, folder, "$base.dng", "image/x-adobe-dng") { out ->
                            DngCreator(c, res).use { dng ->
                                dng.setOrientation(orientationExif(sensorOrientation))
                                dng.writeImage(out, im)
                            }
                        }.toString()
                        rawFile = writeRaw16(im, meta, c, File(sessionDir, "$base.raw16")).name
                    }
                }
                jpegImg?.let { def ->
                    val img = withTimeout(10_000) { def.await() }
                    img.use { im ->
                        val buf = im.planes[0].buffer
                        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
                        jpegUri = MediaSaver.save(context, folder, "$base.jpg", "image/jpeg") { it.write(bytes) }.toString()
                    }
                }
                onFrame(
                    CapturedFrame(
                        index = index, dark = dark, timeMs = System.currentTimeMillis(),
                        exposureNs = meta.get(CaptureResult.SENSOR_EXPOSURE_TIME), iso = meta.get(CaptureResult.SENSOR_SENSITIVITY),
                        dngUri = dngUri, jpegUri = jpegUri, rawFile = rawFile,
                    ),
                )
                if (settings.intervalS > 0 && k < count - 1) {
                    _state.value = CamState.Capturing(k + 1, count, dark, CamState.Phase.WAITING, settings.intervalS.toInt())
                    delay((settings.intervalS * 1000).toLong())
                }
            }
        } finally {
            _state.value = CamState.Ready(physicalId != null, zoomRatio != null)
            startPreview(settings)
        }
    }

    private fun orientationExif(sensorOrientation: Int) = when ((sensorOrientation % 360 + 360) % 360) {
        90 -> ExifInterface.ORIENTATION_ROTATE_90
        180 -> ExifInterface.ORIENTATION_ROTATE_180
        270 -> ExifInterface.ORIENTATION_ROTATE_270
        else -> ExifInterface.ORIENTATION_NORMAL
    }

    /** Копия Bayer-данных (16 бит, построчно без выравнивания) + JSON-заголовок рядом. */
    private fun writeRaw16(img: Image, meta: CaptureResult, c: CameraCharacteristics, file: File): File {
        val plane = img.planes[0]
        val w = img.width
        val h = img.height
        val rowStride = plane.rowStride
        val buf = plane.buffer.duplicate()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(0)
            val ch = raf.channel
            if (rowStride == w * 2) {
                buf.position(0)
                buf.limit(w * 2 * h)
                while (buf.hasRemaining()) ch.write(buf)
            } else {
                for (y in 0 until h) {
                    buf.limit(y * rowStride + w * 2)
                    buf.position(y * rowStride)
                    while (buf.hasRemaining()) ch.write(buf)
                    buf.limit(buf.capacity())
                }
            }
            ch.force(false)
        }
        val black = (if (Build.VERSION.SDK_INT >= 28) meta.get(CaptureResult.SENSOR_DYNAMIC_BLACK_LEVEL)?.toList() else null)
            ?: c.get(CameraCharacteristics.SENSOR_BLACK_LEVEL_PATTERN)?.let { p -> listOf(p.getOffsetForIndex(0, 0), p.getOffsetForIndex(1, 0), p.getOffsetForIndex(0, 1), p.getOffsetForIndex(1, 1)).map { it.toFloat() } }
            ?: listOf(64f, 64f, 64f, 64f)
        val white = (if (Build.VERSION.SDK_INT >= 28) meta.get(CaptureResult.SENSOR_DYNAMIC_WHITE_LEVEL)?.toFloat() else null)
            ?: c.get(CameraCharacteristics.SENSOR_INFO_WHITE_LEVEL)?.toFloat() ?: 1023f
        val gains = meta.get(CaptureResult.COLOR_CORRECTION_GAINS)?.let { listOf(it.red, it.greenEven, it.greenOdd, it.blue) } ?: listOf(2f, 1f, 1f, 1.6f)
        val header = Raw16Header(w, h, c.get(CameraCharacteristics.SENSOR_INFO_COLOR_FILTER_ARRANGEMENT) ?: 0, black, white, gains, meta.get(CaptureResult.SENSOR_EXPOSURE_TIME), meta.get(CaptureResult.SENSOR_SENSITIVITY))
        FileOutputStream(File(file.parentFile, file.nameWithoutExtension + ".json")).use { it.write(json.encodeToString(Raw16Header.serializer(), header).toByteArray()) }
        return file
    }

    private fun closeDevice() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { jpegReader?.close() }
        runCatching { rawReader?.close() }
        session = null
        device = null
        jpegReader = null
        rawReader = null
    }

    override fun close() {
        closeDevice()
        thread?.quitSafely()
        thread = null
        handler = null
        physicalId = null
        zoomRatio = null
        if (_state.value !is CamState.Error) _state.value = CamState.Closed
    }
}
