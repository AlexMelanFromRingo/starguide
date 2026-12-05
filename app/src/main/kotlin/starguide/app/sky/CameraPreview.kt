package starguide.app.sky

import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.RenderEffect
import android.os.Build
import androidx.camera.core.CameraSelector
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner

/** Превью основной задней камеры (4:3, FILL_CENTER). В красном режиме — красный монохром через RenderEffect. */
@Composable
fun CameraPreview(red: Boolean, modifier: Modifier = Modifier, onError: (String) -> Unit = {}) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }
    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(context)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder()
                    .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                    .build()
                    .also { it.surfaceProvider = view.surfaceProvider }
                p.unbindAll()
                p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview)
            } catch (e: Exception) {
                onError(e.message ?: e.javaClass.simpleName)
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose { runCatching { provider?.unbindAll() } }
    }
    AndroidView(factory = { view }, modifier = modifier, update = { v -> applyRedPreview(v, red) })
}

/** Яркость → только красный канал (оттенки красного на чёрном). */
private val RED_MONOCHROME = floatArrayOf(0.25f, 0.55f, 0.1f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)

/** Красный режим нужен поверх превью: RenderEffect есть только с Android 12 — ниже экран кладёт тёмно-красную вуаль. */
val redPreviewNeedsOverlay: Boolean get() = Build.VERSION.SDK_INT < 31

/**
 * Красный монохром живого превью камеры (PreviewView «Неба», TextureView «Съёмки»): на Android 12+ — RenderEffect,
 * плюс притушение. Ниже 12 только притушение — экран добавляет вуаль (см. [redPreviewNeedsOverlay]).
 */
fun applyRedPreview(v: android.view.View, red: Boolean) {
    if (Build.VERSION.SDK_INT >= 31) {
        v.setRenderEffect(if (red) RenderEffect.createColorFilterEffect(ColorMatrixColorFilter(ColorMatrix(RED_MONOCHROME))) else null)
    }
    v.alpha = if (red) 0.75f else 1f
}
