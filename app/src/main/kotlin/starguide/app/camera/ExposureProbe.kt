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
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import starguide.app.data.CameraHardware
import java.util.concurrent.Executor
import kotlin.coroutines.resumeWithException

data class ProbeResult(val ok: Boolean, val requestedNs: Long, val actualNs: Long?, val iso: Int?, val elapsedMs: Long, val message: String) {
    fun summary(): String = if (ok) {
        "requested ${requestedNs / 1e9}s, got ${actualNs?.let { it / 1e9 }}s, ISO $iso, ${elapsedMs} ms"
    } else {
        "failed: $message"
    }
}

/**
 * Проверка: делает один кадр с ручной выдержкой и сообщает, какую выдержку камера применила на самом деле.
 * Для физической камеры открывает логическую [CameraHardware.physicalOf] и направляет поток на физическую.
 */
interface ExposureTester {
    suspend fun run(target: CameraHardware, exposureNs: Long, iso: Int): ProbeResult
}

/**
 * Ждать устройство из обратного вызова открытия. Отменённое ожидание не теряет устройство: пришедшее после отмены
 * (в том числе между проверкой и resume) закрывается.
 */
internal suspend fun <D : AutoCloseable> awaitDevice(open: (opened: (D) -> Unit, failed: (Throwable) -> Unit) -> Unit): D =
    suspendCancellableCoroutine { cont ->
        open(
            { d -> if (cont.isActive) cont.resume(d) { _, value, _ -> runCatching { value.close() } } else runCatching { d.close() } },
            { e -> if (cont.isActive) cont.resumeWithException(e) },
        )
    }

class ExposureProbe(private val context: Context) : ExposureTester {
    /**
     * Отмена (уход с экрана) пробрасывается, а не превращается в «неудачу»; тайм-ауты — обычная неудача. Поток камеры
     * останавливается только после закрытия сессии и устройства, а поздние обратные вызовы (onOpened после отмены)
     * выполняются на месте ([fallbackExecutor]) — устройство закрывается, камера не остаётся открытой.
     */
    @SuppressLint("MissingPermission")
    override suspend fun run(target: CameraHardware, exposureNs: Long, iso: Int): ProbeResult {
        val cm = context.getSystemService(CameraManager::class.java)
        val openId = target.physicalOf ?: target.id
        val physical = target.physicalOf != null
        val thread = HandlerThread("probe").apply { start() }
        val handler = Handler(thread.looper)
        val executor = fallbackExecutor { handler.post(it) }
        var device: CameraDevice? = null
        var session: CameraCaptureSession? = null
        var reader: ImageReader? = null
        val t0 = System.nanoTime()
        fun failed(message: String) = ProbeResult(false, exposureNs, null, null, (System.nanoTime() - t0) / 1_000_000, message)
        return try {
            device = withTimeoutOrNull(OPEN_TIMEOUT_MS) { open(cm, openId, executor) } ?: return failed("camera open timed out")
            val ch = cm.getCameraCharacteristics(target.id)
            val sizes = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(ImageFormat.YUV_420_888).orEmpty()
            val size = sizes.filter { it.width <= 1280 }.maxByOrNull { it.width * it.height } ?: sizes.minByOrNull { it.width * it.height }
                ?: return ProbeResult(false, exposureNs, null, null, 0, "no YUV output sizes")
            reader = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 2)
            val imageArrived = CompletableDeferred<Unit>()
            reader.setOnImageAvailableListener({ r ->
                // никогда не бросает в потоке камеры
                runCatching { r.acquireLatestImage()?.close() }
                imageArrived.complete(Unit)
            }, handler)
            val out = OutputConfiguration(reader.surface).apply { if (physical) setPhysicalCameraId(target.id) }
            session = withTimeoutOrNull(OPEN_TIMEOUT_MS) { createSession(device, out, executor) } ?: return failed("session configuration timed out")
            val template = if (target.manualSensor) CameraDevice.TEMPLATE_MANUAL else CameraDevice.TEMPLATE_STILL_CAPTURE
            val builder = if (physical) device.createCaptureRequest(template, setOf(target.id)) else device.createCaptureRequest(template)
            builder.addTarget(reader.surface)
            fun <T> both(key: CaptureRequest.Key<T>, value: T) {
                builder.set(key, value)
                if (physical) runCatching { builder.setPhysicalCameraKey(key, value, target.id) }
            }
            both(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_OFF)
            both(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_OFF)
            both(CaptureRequest.SENSOR_EXPOSURE_TIME, exposureNs)
            both(CaptureRequest.SENSOR_SENSITIVITY, iso)
            both(CaptureRequest.SENSOR_FRAME_DURATION, exposureNs)
            val result = CompletableDeferred<TotalCaptureResult>()
            session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) { result.complete(res) }
                override fun onCaptureFailed(s: CameraCaptureSession, r: CaptureRequest, f: CaptureFailure) {
                    result.completeExceptionally(IllegalStateException("capture failed, reason ${f.reason}"))
                }
            }, handler)
            val timeoutMs = exposureNs / 1_000_000 + 10_000
            val res = withTimeoutOrNull(timeoutMs) { result.await() } ?: return failed("capture timed out")
            withTimeoutOrNull(5_000) { imageArrived.await() } ?: return failed("image timed out")
            val phys: CaptureResult? = if (physical) {
                if (Build.VERSION.SDK_INT >= 31) res.physicalCameraTotalResults[target.id] else null
            } else {
                null
            }
            val src = phys ?: res
            ProbeResult(true, exposureNs, src.get(CaptureResult.SENSOR_EXPOSURE_TIME), src.get(CaptureResult.SENSOR_SENSITIVITY), (System.nanoTime() - t0) / 1_000_000, "")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed(e.message ?: e.javaClass.simpleName)
        } finally {
            runCatching { session?.close() }
            runCatching { device?.close() }
            runCatching { reader?.close() }
            // после закрытия устройства; поздние обратные вызовы выполнит fallbackExecutor
            thread.quitSafely()
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun open(cm: CameraManager, id: String, executor: Executor): CameraDevice = awaitDevice { opened, failed ->
        cm.openCamera(id, executor, object : CameraDevice.StateCallback() {
            override fun onOpened(d: CameraDevice) = opened(d)
            override fun onDisconnected(d: CameraDevice) {
                runCatching { d.close() }
                failed(IllegalStateException("camera disconnected"))
            }
            override fun onError(d: CameraDevice, error: Int) {
                runCatching { d.close() }
                failed(IllegalStateException("camera error $error"))
            }
        })
    }

    private suspend fun createSession(device: CameraDevice, out: OutputConfiguration, executor: Executor): CameraCaptureSession =
        suspendCancellableCoroutine { cont ->
            val cfg = SessionConfiguration(SessionConfiguration.SESSION_REGULAR, listOf(out), executor, object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(s: CameraCaptureSession) {
                    if (cont.isActive) cont.resume(s) { _, value, _ -> runCatching { value.close() } } else runCatching { s.close() }
                }
                override fun onConfigureFailed(s: CameraCaptureSession) { if (cont.isActive) cont.resumeWithException(IllegalStateException("session configuration failed")) }
            })
            device.createCaptureSession(cfg)
        }

    private companion object {
        const val OPEN_TIMEOUT_MS = 10_000L
    }
}
