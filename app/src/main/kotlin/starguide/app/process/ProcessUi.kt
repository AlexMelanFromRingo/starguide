package starguide.app.process

import android.content.ActivityNotFoundException
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import starguide.app.R
import starguide.app.ui.theme.LocalNightColors

/** Красный режим для показа снимков: яркость → красный. */
val RedPhotoTint = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.30f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

/**
 * Снимок по ширине экрана с масштабированием двумя пальцами (двойное касание — 1×/2.5×). Пока снимок не увеличен,
 * одиночный жест прокручивает экран. [tint] — красный тон (если снимок уже не перекрашен заранее).
 */
@Composable
fun ZoomableImage(bitmap: ImageBitmap, contentDescription: String?, modifier: Modifier = Modifier, tint: Boolean = false) {
    val c = LocalNightColors.current
    var scale by remember(bitmap) { mutableFloatStateOf(1f) }
    var offset by remember(bitmap) { mutableStateOf(Offset.Zero) }
    val state = rememberTransformableState { zoom, pan, _ ->
        scale = (scale * zoom).coerceIn(1f, 6f)
        offset = if (scale <= 1.01f) Offset.Zero else offset + pan
    }
    Box(
        modifier
            .fillMaxWidth()
            .aspectRatio(bitmap.width.toFloat() / bitmap.height.coerceAtLeast(1))
            .clip(RoundedCornerShape(10.dp))
            .background(c.panel)
            .clipToBounds()
            .transformable(state, canPan = { scale > 1.01f })
            .pointerInput(bitmap) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1.01f) {
                        scale = 1f; offset = Offset.Zero
                    } else {
                        scale = 2.5f
                    }
                })
            },
    ) {
        Image(
            bitmap, contentDescription,
            Modifier.fillMaxWidth().graphicsLayer {
                scaleX = scale; scaleY = scale
                val maxX = size.width * (scale - 1) / 2
                val maxY = size.height * (scale - 1) / 2
                translationX = offset.x.coerceIn(-maxX, maxX)
                translationY = offset.y.coerceIn(-maxY, maxY)
            },
            contentScale = ContentScale.FillWidth,
            colorFilter = if (tint) RedPhotoTint else null,
        )
    }
}

@Composable
fun NightChip(text: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val c = LocalNightColors.current
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(text) }, modifier = modifier,
        colors = FilterChipDefaults.filterChipColors(containerColor = c.panel, labelColor = c.ink, selectedContainerColor = c.accent, selectedLabelColor = c.onAccent),
    )
}

/** Открыть снимок в галерее/просмотрщике (право чтения — только на свои снимки и снимки с постоянным правом). */
fun openImage(context: Context, uri: String, grants: starguide.app.data.UriGrants) {
    val intent = starguide.app.data.viewIntent(uri, grants)
    if (intent == null) {
        Toast.makeText(context, R.string.proc_no_viewer, Toast.LENGTH_SHORT).show()
        return
    }
    try {
        context.startActivity(intent)
    } catch (e: ActivityNotFoundException) {
        Toast.makeText(context, R.string.proc_no_viewer, Toast.LENGTH_SHORT).show()
    } catch (e: SecurityException) {
        Toast.makeText(context, R.string.proc_no_viewer, Toast.LENGTH_SHORT).show()
    }
}
