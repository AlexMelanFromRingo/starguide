package starguide.app.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import starguide.app.R
import starguide.app.ui.theme.LocalNightColors

/**
 * Предупреждение перед ярким системным экраном (выбор фото, сохранение файла, «Поделиться», календарь, запрос
 * разрешения, системные настройки): Android рисует их белыми, и красный режим их не перекрашивает. В красном режиме
 * [launch] сначала спрашивает «Откроется яркий системный экран» — один раз за запуск приложения; в обычном режиме
 * действие выполняется сразу.
 */
class BrightScreenGuard internal constructor(private val red: () -> Boolean) {
    internal var pending by mutableStateOf<(() -> Unit)?>(null)

    fun launch(action: () -> Unit) {
        if (!red() || acknowledged) action() else pending = action
    }

    internal companion object {
        /** Пользователь уже согласился в этом запуске приложения. */
        @Volatile
        var acknowledged = false
    }
}

/** Страж ярких системных экранов для текущего экрана; диалог предупреждения рисуется здесь же. */
@Composable
fun rememberBrightScreenGuard(): BrightScreenGuard {
    val c = LocalNightColors.current
    val red by rememberUpdatedState(c.red)
    val guard = remember { BrightScreenGuard { red } }
    guard.pending?.let { action ->
        AlertDialog(
            onDismissRequest = { guard.pending = null },
            containerColor = c.panel,
            modifier = Modifier.testTag("brightScreenWarning"),
            title = { Text(stringResource(R.string.bright_screen_title)) },
            text = { Text(stringResource(R.string.bright_screen_text)) },
            confirmButton = {
                TextButton(onClick = {
                    BrightScreenGuard.acknowledged = true
                    guard.pending = null
                    action()
                }) { Text(stringResource(R.string.bright_screen_continue), color = c.accent) }
            },
            dismissButton = { TextButton(onClick = { guard.pending = null }) { Text(stringResource(R.string.action_cancel), color = c.ink) } },
        )
    }
    return guard
}
