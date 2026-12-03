package starguide.app

import android.util.Size
import android.view.Surface
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import starguide.app.camera.CamState
import starguide.app.camera.CaptureSettings
import starguide.app.camera.CapturedFrame
import starguide.app.camera.ManualCamera
import starguide.app.data.CameraHardware
import starguide.app.data.OrientationSample
import starguide.app.data.OrientationSource
import java.io.File

/** Датчик ориентации под управлением теста: [emit] — матрица устройство → мир. */
class FakeOrientationSource(override val available: Boolean = true, override val hasCompass: Boolean = true) : OrientationSource {
    private val flow = MutableSharedFlow<OrientationSample>(replay = 1, extraBufferCapacity = 64)
    override fun samples(): Flow<OrientationSample> = flow
    fun emit(r: FloatArray) = flow.tryEmit(OrientationSample(r, 3, null, System.nanoTime()))
}

/** Камера-заглушка: «снимает» мгновенно, ничего не сохраняет. */
class FakeManualCamera : ManualCamera {
    private val s = MutableStateFlow<CamState>(CamState.Closed)
    override val state: StateFlow<CamState> = s
    override suspend fun open(hw: CameraHardware, preview: Surface?, previewSize: Size?, settings: CaptureSettings, mainEquivMm: Double?) {
        s.value = CamState.Ready(usingPhysical = false, zoomFallback = false)
    }
    override suspend fun capture(settings: CaptureSettings, sessionId: String, sessionDir: File, startIndex: Int, count: Int, dark: Boolean, isCancelled: () -> Boolean, onFrame: (CapturedFrame) -> Unit) {
        for (k in 0 until count) {
            if (isCancelled()) return
            onFrame(CapturedFrame(startIndex + k, dark, System.currentTimeMillis(), (settings.exposureS * 1e9).toLong(), settings.iso))
        }
    }
    override fun close() { s.value = CamState.Closed }
}

/** Сохранение в «галерею» в памяти: запоминает имена, возвращает фиктивные URI. */
class FakeMediaSink : starguide.app.data.MediaSink {
    val saved = java.util.concurrent.CopyOnWriteArrayList<String>()
    override suspend fun saveTiff(folder: String, name: String, linear: starguide.core.image.FloatImage): String = "content://fake/$folder/$name.tif".also { saved += it }
    override suspend fun saveStretchedJpeg(folder: String, name: String, linear: starguide.core.image.FloatImage): String = "content://fake/$folder/$name.jpg".also { saved += it }
}
