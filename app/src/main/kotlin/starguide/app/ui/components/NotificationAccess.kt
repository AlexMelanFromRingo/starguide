package starguide.app.ui.components

import android.Manifest
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import starguide.app.R

/** Уведомления дойдут: разрешение (Android 13+) есть и уведомления приложения не выключены в системе. */
fun notificationsAllowed(context: Context): Boolean =
    (Build.VERSION.SDK_INT < 33 || context.hasPermission(Manifest.permission.POST_NOTIFICATIONS)) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()

/**
 * Доступ к уведомлениям: [allowed] — уведомления дойдут (обновляется при возврате на экран). [request] на Android 13+
 * спрашивает разрешение (после отказа «навсегда» — настройки приложения), иначе открывает настройки уведомлений.
 */
class NotificationAccess internal constructor(private val perm: PermissionState, private val openSettings: () -> Unit) {
    var allowed by mutableStateOf(false)
        internal set

    fun request() {
        if (Build.VERSION.SDK_INT >= 33 && !perm.granted) perm.request() else openSettings()
    }
}

@Composable
fun rememberNotificationAccess(onResult: (Boolean) -> Unit = {}): NotificationAccess {
    val context = LocalContext.current
    val callback by rememberUpdatedState(onResult)
    val guard = rememberBrightScreenGuard()
    val holder = remember { arrayOfNulls<NotificationAccess>(1) }
    val perm = rememberPermissions(*(if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else emptyArray())) {
        val ok = notificationsAllowed(context)
        holder[0]?.allowed = ok
        callback(ok)
    }
    val access = remember {
        NotificationAccess(perm) {
            guard.launch {
                val i = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (!context.startSafely(i)) context.openAppSettings()
            }
        }.also { it.allowed = notificationsAllowed(context) }
    }
    holder[0] = access
    LifecycleResumeEffect(access) {
        access.allowed = notificationsAllowed(context)
        onPauseOrDispose { }
    }
    return access
}

/** Карточка «Разрешите уведомления…» с кнопкой «Разрешить» и необязательной второй кнопкой. */
@Composable
fun NotificationCard(text: String, access: NotificationAccess, modifier: Modifier = Modifier, secondary: String? = null, onSecondary: (() -> Unit)? = null) {
    Panel(modifier.testTag("notificationCard")) {
        WarningText(text)
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.action_allow), access::request, Modifier.heightIn(min = 48.dp).testTag("allowNotifications"))
            if (secondary != null && onSecondary != null) SecondaryButton(secondary, onSecondary, Modifier.heightIn(min = 48.dp))
        }
    }
}
