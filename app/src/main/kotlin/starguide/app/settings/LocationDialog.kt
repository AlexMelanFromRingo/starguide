package starguide.app.settings

import android.Manifest
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import starguide.app.R
import starguide.app.data.Place
import starguide.app.data.PlaceSource
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.components.Muted
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.WarningText
import starguide.app.ui.components.openLocationSettings
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.ui.components.rememberPermissions
import starguide.app.ui.currentLocale
import starguide.app.data.LocationFailure
import androidx.compose.ui.platform.LocalContext
import starguide.app.ui.theme.LocalNightColors
import starguide.core.sky.GeoLocation
import java.util.Locale
import starguide.core.text.truncateSafe

/** Разбор координаты: допускается запятая, пробелы; null — если не число или вне диапазона. */
internal fun parseCoordinate(text: String, limit: Double): Double? {
    val v = text.trim { it.isWhitespace() || it == '\u00A0' }
        .replace(',', '.').replace("°", "")
        // знак минуса из Википедии/GeoHack (U+2212), тире и полноширинный дефис — как обычный минус
        .replace(MINUS_LIKE, "-")
        .toDoubleOrNull() ?: return null
    return if (v.isFinite() && v >= -limit && v <= limit) v else null
}

private val MINUS_LIKE = Regex("[\u2212\u2012\u2013\u2014\uFE63\uFF0D]")

/** Координата для поля ввода: десятичный разделитель языка, до 4 знаков без хвостовых нулей («50,45»). */
internal fun formatCoordinate(v: Double, locale: Locale): String =
    java.text.DecimalFormat("0.####", java.text.DecimalFormatSymbols.getInstance(locale)).format(v)

/** Почему GPS не дал место — для текста на языке интерфейса (не сообщение исключения). */
internal enum class GpsError { PERMISSION, DISABLED, NO_SERVICE, NO_SIGNAL, UNKNOWN }

internal fun gpsErrorOf(e: Throwable): GpsError = when (e) {
    is SecurityException -> GpsError.PERMISSION
    is LocationFailure -> when (e.reason) {
        LocationFailure.Reason.NO_SERVICE -> GpsError.NO_SERVICE
        LocationFailure.Reason.DISABLED -> GpsError.DISABLED
        LocationFailure.Reason.NO_SIGNAL -> GpsError.NO_SIGNAL
    }
    is kotlinx.coroutines.TimeoutCancellationException -> GpsError.NO_SIGNAL
    else -> GpsError.UNKNOWN
}

private fun GpsError.text(): Int = when (this) {
    GpsError.PERMISSION -> R.string.place_err_permission
    GpsError.DISABLED -> R.string.place_err_disabled
    GpsError.NO_SERVICE -> R.string.place_err_no_service
    GpsError.NO_SIGNAL -> R.string.place_err_no_signal
    GpsError.UNKNOWN -> R.string.place_err_unknown
}

@Composable
fun LocationDialog(onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val c = LocalNightColors.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val settingsState by container.settings.settings.collectAsStateWithLifecycle()
    val current = remember { settingsState.place }
    val locale = currentLocale()
    // поле — с разделителем языка (как на панели «50,45°»); разбор принимает и точку, и запятую
    var lat by remember { mutableStateOf(current?.location?.latDeg?.let { formatCoordinate(it, locale) } ?: "") }
    var lon by remember { mutableStateOf(current?.location?.lonDeg?.let { formatCoordinate(it, locale) } ?: "") }
    var name by remember { mutableStateOf(current?.takeIf { it.source == PlaceSource.MANUAL }?.name ?: "") }
    var latErr by remember { mutableStateOf(false) }
    var lonErr by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var gpsError by remember { mutableStateOf<GpsError?>(null) }
    val guard = rememberBrightScreenGuard()

    fun runGps() {
        busy = true
        gpsError = null
        scope.launch {
            val r = container.location.locate()
            busy = false
            r.onSuccess { place ->
                container.settings.update { it.copy(place = place.copy(zoneId = null)) }
                onDismiss()
            }.onFailure { e ->
                gpsError = gpsErrorOf(e)
            }
        }
    }

    val perm = rememberPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) { ok ->
        if (ok) runGps() else gpsError = GpsError.PERMISSION
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.panel,
        titleContentColor = c.ink,
        textContentColor = c.ink,
        title = { Text(stringResource(R.string.place_dialog_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Muted(stringResource(R.string.place_dialog_text))
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    PrimaryButton(stringResource(R.string.place_gps), onClick = { if (perm.granted) runGps() else perm.request() }, enabled = !busy, modifier = Modifier.testTag("gps"))
                    if (busy) CircularProgressIndicator(Modifier.size(24.dp), color = c.accent, strokeWidth = 2.dp)
                }
                gpsError?.let { err ->
                    WarningText(stringResource(err.text()), Modifier.testTag("gpsError"), error = true)
                    when {
                        err == GpsError.DISABLED -> SecondaryButton(
                            stringResource(R.string.place_turn_on_location), { guard.launch { context.openLocationSettings() } },
                            Modifier.testTag("openLocationSettings"),
                        )
                        err == GpsError.PERMISSION && perm.permanentlyDenied -> SecondaryButton(
                            stringResource(R.string.action_open_settings), perm::request, Modifier.testTag("openAppSettings"),
                        )
                    }
                }
                OutlinedTextField(
                    value = lat, onValueChange = { lat = it; latErr = false }, label = { Text(stringResource(R.string.place_lat)) },
                    isError = latErr, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    supportingText = if (latErr) ({ Text(stringResource(R.string.place_err_lat)) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("lat"),
                )
                OutlinedTextField(
                    value = lon, onValueChange = { lon = it; lonErr = false }, label = { Text(stringResource(R.string.place_lon)) },
                    isError = lonErr, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    supportingText = if (lonErr) ({ Text(stringResource(R.string.place_err_lon)) }) else null,
                    modifier = Modifier.fillMaxWidth().testTag("lon"),
                )
                OutlinedTextField(
                    value = name, onValueChange = { name = it.truncateSafe(40) }, label = { Text(stringResource(R.string.place_name)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 4.dp),
                )
            }
        },
        confirmButton = {
            TextButton(modifier = Modifier.testTag("savePlace"), onClick = {
                val la = parseCoordinate(lat, 90.0)
                val lo = parseCoordinate(lon, 180.0)
                latErr = la == null
                lonErr = lo == null
                if (la != null && lo != null) {
                    scope.launch {
                        container.settings.update {
                            val sameSpot = it.place?.let { p -> kotlin.math.abs(p.location.latDeg - la) < 1e-4 && kotlin.math.abs(p.location.lonDeg - lo) < 1e-4 } == true
                            it.copy(place = Place(GeoLocation(la, lo, if (sameSpot) it.place!!.location.heightM else 0.0), name.trim(), PlaceSource.MANUAL, if (sameSpot) it.place!!.zoneId else null))
                        }
                        onDismiss()
                    }
                }
            }) { Text(stringResource(R.string.action_save), color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = c.dim) } },
    )
}
