package starguide.app.journal

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import androidx.core.net.toUri
import android.util.LruCache
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import starguide.app.R
import starguide.app.camera.exposureText
import starguide.app.ui.AppIcons
import starguide.app.ui.theme.LocalNightColors
import starguide.core.catalog.Catalog
import starguide.core.catalog.CatalogHit
import starguide.core.journal.JournalEntry
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong

/** Значок «импорт» (стрелка в лоток) в стиле [AppIcons]; держим здесь, чтобы не трогать общий набор. */
val ImportIcon: ImageVector by lazy {
    val b = ImageVector.Builder("import", 24.dp, 24.dp, 24f, 24f)
    for (d in listOf("M12,3 v12", "M7,10 l5,5 l5,-5", "M5,13 v7 h14 v-7")) {
        b.addPath(
            PathParser().parsePathString(d).toNodes(),
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        )
    }
    b.build()
}

/** Объект журнала для показа: id каталога, подпись и уточнение (обозначение, тип). */
data class TargetUi(val id: String, val label: String, val detail: String?)

/** Подпись цели на текущем языке: «M31 — Туманность Андромеды», «Орион», «Марс». Неизвестный id — как есть. */
fun targetUi(catalog: Catalog, id: String): TargetUi = catalog.hit(id)?.let(::targetUi) ?: TargetUi(id, id, null)

fun targetUi(hit: CatalogHit): TargetUi = when (hit) {
    is CatalogHit.DsoHit -> {
        val d = hit.dso
        val name = d.name.trim()
        val label = when {
            name.isEmpty() -> d.designation.ifEmpty { d.nameEn.ifBlank { d.nameRu } }
            d.designation.isEmpty() -> name
            // имя уже содержит обозначение: «M1 — остаток сверхновой», «NGC 7000»
            name.replace(" ", "").startsWith(d.designation.replace(" ", ""), ignoreCase = true) -> name
            else -> "${d.designation} — $name"
        }
        TargetUi(hit.id, label, d.type.displayName)
    }
    is CatalogHit.ConstellationHit -> TargetUi(hit.id, hit.title, hit.constellation.latin.takeIf { it != hit.title })
    is CatalogHit.StarHit -> TargetUi(hit.id, hit.title.ifBlank { hit.id }, hit.star.designation?.takeIf { it != hit.title })
    is CatalogHit.BodyHit -> TargetUi(hit.id, hit.title, null)
}

/** Общее накопление записи, с: явное или выдержка × кадры. */
fun JournalEntry.integrationS(): Double? = totalIntegrationS ?: if (exposureS != null && frames != null) exposureS!! * frames!! else null

@Composable
fun entryTitle(e: JournalEntry): String = e.title.ifBlank { stringResource(R.string.journal_untitled) }

/** «30 с × 60 кадров», «30 с», «60 кадров» или null. */
@Composable
fun exposureFramesText(exposureS: Double?, frames: Int?): String? {
    val exp = exposureS?.takeIf { it > 0 }?.let { exposureText(it) }
    val fr = frames?.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.journal_frames, it, it) }
    return when {
        exp != null && fr != null -> stringResource(R.string.journal_exposure_frames, exp, fr)
        else -> exp ?: fr
    }
}

/** Длительность: «45 с», «12 мин», «2 ч 05 мин». */
@Composable
fun durationText(seconds: Double): String {
    if (seconds < 59.5) return exposureText(seconds)
    val minutes = (seconds / 60).roundToLong()
    return if (minutes < 60) {
        stringResource(R.string.journal_duration_min, minutes.toInt())
    } else {
        stringResource(R.string.journal_duration_h_min, (minutes / 60).toInt(), (minutes % 60).toInt())
    }
}

@Composable
fun sourceText(source: String): String = stringResource(
    when (source) {
        "capture" -> R.string.journal_source_capture
        "stack" -> R.string.journal_source_stack
        "solve" -> R.string.journal_source_solve
        else -> R.string.journal_source_manual
    },
)

/** Прямое восхождение «00h 42m 44s». */
fun raText(deg: Double): String {
    val totalS = (((deg % 360) + 360) % 360 / 15.0 * 3600).roundToLong() % (24 * 3600)
    return String.format(Locale.ROOT, "%02dh %02dm %02ds", totalS / 3600, totalS / 60 % 60, totalS % 60)
}

/** Склонение «+41° 16′». */
fun decText(deg: Double): String {
    val totalM = (abs(deg) * 60).roundToLong()
    return String.format(Locale.ROOT, "%s%d° %02d′", if (deg < 0) "−" else "+", totalM / 60, totalM % 60)
}

/** Число для поля ввода: без лишних нулей, с десятичной запятой для ru/uk. */
fun decimalField(x: Double, comma: Boolean): String {
    val s = java.math.BigDecimal.valueOf(x).stripTrailingZeros().toPlainString()
    return if (comma) s.replace('.', ',') else s
}

/** Разбор числа из поля: запятая и точка, пробелы допустимы. */
fun parseDecimal(text: String): Double? = text.trim().replace(" ", "").replace(" ", "").replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() }

fun parseWhole(text: String): Int? = text.trim().replace(" ", "").replace(" ", "").toIntOrNull()

// ---------- Оценка звёздами ----------

@Composable
fun RatingStars(rating: Int, size: Dp, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    val cd = stringResource(R.string.journal_rating_value, rating.coerceIn(0, 5))
    Row(modifier.clearAndSetSemantics { contentDescription = cd }) {
        for (i in 1..5) Icon(Icons.Filled.Star, null, Modifier.size(size), tint = if (i <= rating) c.accent else c.line)
    }
}

/** Выбор оценки 0–5: нажатие на выбранную звезду снимает оценку. Каждая звезда — кнопка 48 dp. */
@Composable
fun RatingPicker(rating: Int, onChange: (Int) -> Unit, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    Row(modifier) {
        for (i in 1..5) {
            val cd = stringResource(R.string.journal_rating_set, i)
            IconButton(
                onClick = { onChange(if (rating == i) 0 else i) },
                modifier = Modifier.testTag("entry_rating_$i").semantics { contentDescription = cd; selected = i <= rating },
            ) {
                Icon(Icons.Filled.Star, null, Modifier.size(30.dp), tint = if (i <= rating) c.accent else c.line)
            }
        }
    }
}

// ---------- Фото ----------

/** Красный режим: фото — в оттенках красного, чтобы яркий снимок не сбивал ночное зрение. */
private val RedTint = ColorFilter.colorMatrix(
    ColorMatrix(
        floatArrayOf(
            0.30f, 0.59f, 0.11f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        ),
    ),
)

private object PhotoCache {
    private val cache = object : LruCache<String, ImageBitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
    }

    fun get(key: String): ImageBitmap? = cache.get(key)
    fun put(key: String, value: ImageBitmap) {
        cache.put(key, value)
    }
}

/**
 * Уменьшенная копия снимка по content://-ссылке (Photo Picker, MediaStore, SAF): сначала `loadThumbnail`,
 * при отказе — `ImageDecoder` с уменьшением. Другие схемы (file:// из чужого журнала) не открываются. null — недоступно.
 */
suspend fun loadPhoto(context: Context, uri: String, sizePx: Int): ImageBitmap? = withContext(Dispatchers.IO) {
    val key = "$sizePx|$uri"
    PhotoCache.get(key)?.let { return@withContext it }
    val u = runCatching { uri.toUri() }.getOrNull()
    if (u?.scheme != ContentResolver.SCHEME_CONTENT) return@withContext null
    val bmp: Bitmap? = try {
        context.contentResolver.loadThumbnail(u, Size(sizePx, sizePx), null)
    } catch (e: Exception) {
        try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, u)) { decoder, info, _ ->
                val w = info.size.width
                val h = info.size.height
                val scale = minOf(1.0, sizePx.toDouble() / max(w, h))
                decoder.setTargetSize(max(1, (w * scale).toInt()), max(1, (h * scale).toInt()))
            }
        } catch (e2: Exception) {
            null
        }
    }
    bmp?.asImageBitmap()?.also { PhotoCache.put(key, it) }
}

private sealed interface PhotoState {
    data object Loading : PhotoState
    data object Missing : PhotoState
    data class Ready(val bitmap: ImageBitmap) : PhotoState
}

/** Снимок или заглушка, если ссылки нет или доступ к фото потерян. */
@Composable
fun PhotoImage(
    uri: String?,
    sizePx: Int,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
) {
    val context = LocalContext.current
    val c = LocalNightColors.current
    val state by produceState<PhotoState>(PhotoState.Loading, uri, sizePx) {
        value = uri?.let { loadPhoto(context, it, sizePx) }?.let { PhotoState.Ready(it) } ?: PhotoState.Missing
    }
    Box(modifier.background(c.line), contentAlignment = Alignment.Center) {
        when (val s = state) {
            is PhotoState.Ready -> Image(
                s.bitmap, contentDescription, Modifier.matchParentSize(), contentScale = contentScale,
                colorFilter = if (c.red) RedTint else null,
            )
            PhotoState.Missing -> Icon(
                if (uri == null) AppIcons.Sky else AppIcons.Capture,
                if (uri == null) null else stringResource(R.string.journal_photo_unavailable),
                tint = c.dim,
            )
            PhotoState.Loading -> Unit
        }
    }
}

/** Безопасное деление для прогресса. */
fun fraction(n: Int, total: Int): Float = if (total <= 0) 0f else (n.toFloat() / total).coerceIn(0f, 1f)

/** Часы накопления: «0», «2,5», «37». */
fun hoursNumber(seconds: Double, comma: Boolean): String {
    val h = seconds / 3600
    val s = when {
        h <= 0 -> "0"
        h < 9.95 -> String.format(Locale.ROOT, "%.1f", maxOf(0.1, h)).removeSuffix(".0")
        else -> h.roundToLong().toString()
    }
    return if (comma) s.replace('.', ',') else s
}
