package starguide.app.ui.components

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat

fun Context.hasPermission(p: String) = ContextCompat.checkSelfPermission(this, p) == PackageManager.PERMISSION_GRANTED

/** Состояние разрешения(ий) с запросом. [granted] обновляется после ответа пользователя. */
class PermissionState(granted: Boolean, private val launch: () -> Unit) {
    var granted by mutableStateOf(granted)
        internal set
    fun request() = launch()
}

@Composable
fun rememberPermissions(vararg permissions: String, onResult: (Boolean) -> Unit = {}): PermissionState {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val holder = remember { arrayOfNulls<PermissionState>(1) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val ok = res.values.any { it } || permissions.any { context.hasPermission(it) }
        holder[0]?.granted = ok
        callback(ok)
    }
    val state = remember {
        PermissionState(permissions.any { context.hasPermission(it) }) { launcher.launch(arrayOf(*permissions)) }
    }
    holder[0] = state
    return state
}
