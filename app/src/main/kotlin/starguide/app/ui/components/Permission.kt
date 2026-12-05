package starguide.app.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

fun Context.hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Открывает системный экран; false — нет приложения, которое его покажет. */
fun Context.startSafely(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (e: android.content.ActivityNotFoundException) {
    false
} catch (e: SecurityException) {
    false
}

/** Системные настройки этого приложения (разрешения). */
fun Context.openAppSettings(): Boolean =
    startSafely(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

/** Системные настройки геолокации (включить определение местоположения). */
fun Context.openLocationSettings(): Boolean = startSafely(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))

/**
 * Состояние разрешения(ий) с запросом. [granted] обновляется после ответа пользователя и при возврате на экран
 * (например, из системных настроек). [permanentlyDenied] — система больше не показывает запрос (отказ «навсегда»):
 * тогда [request] открывает настройки приложения.
 */
class PermissionState(granted: Boolean, private val launch: () -> Unit, private val settings: () -> Unit) {
    var granted by mutableStateOf(granted)
        internal set
    var permanentlyDenied by mutableStateOf(false)
        internal set

    fun request() = if (permanentlyDenied) settings() else launch()
}

@Composable
fun rememberPermissions(vararg permissions: String, onResult: (Boolean) -> Unit = {}): PermissionState {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val guard = rememberBrightScreenGuard()
    val holder = remember { arrayOfNulls<PermissionState>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.any { it } || permissions.any { context.hasPermission(it) }
        holder[0]?.let { st ->
            st.granted = ok
            // после отказа система спрашивает снова, только пока «объяснение» ещё уместно; иначе — только настройки
            val activity = context.findActivity()
            st.permanentlyDenied = !ok && activity != null && permissions.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }
        }
        callback(ok)
    }
    val state = remember {
        PermissionState(
            permissions.isEmpty() || permissions.any { context.hasPermission(it) },
            launch = { if (permissions.isNotEmpty()) guard.launch { launcher.launch(arrayOf(*permissions)) } },
            settings = { guard.launch { context.openAppSettings() } },
        )
    }
    holder[0] = state
    LifecycleResumeEffect(state) {
        val now = permissions.isEmpty() || permissions.any { context.hasPermission(it) }
        if (now != state.granted) {
            state.granted = now
            if (now) state.permanentlyDenied = false
            callback(now)
        }
        onPauseOrDispose { }
    }
    return state
}
