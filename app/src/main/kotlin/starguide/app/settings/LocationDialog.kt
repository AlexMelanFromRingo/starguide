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
import starguide.app.ui.components.rememberPermissions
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

@Composable
fun LocationDialog(onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val c = LocalNightColors.current
    val scope = rememberCoroutineScope()
    val settingsState by container.settings.settings.collectAsStateWithLifecycle()
    val current = remember { settingsState.place }
    var lat by remember { mutableStateOf(current?.location?.latDeg?.let { String.format(Locale.ROOT, "%.4f", it) } ?: "") }
    var lon by remember { mutableStateOf(current?.location?.lonDeg?.let { String.format(Locale.ROOT, "%.4f", it) } ?: "") }
    var name by remember { mutableStateOf(current?.takeIf { it.source == PlaceSource.MANUAL }?.name ?: "") }
    var latErr by remember { mutableStateOf(false) }
    var lonErr by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var gpsError by remember { mutableStateOf<String?>(null) }
    val permissionError = stringResource(R.string.place_err_permission)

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
                gpsError = if (e is SecurityException) permissionError else (e.message ?: e.toString())
            }
        }
    }

    val perm = rememberPermissions(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION) { ok ->
        if (ok) runGps() else gpsError = permissionError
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
                gpsError?.let { Text(stringResource(R.string.place_err_gps, it), color = c.bad) }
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
