package starguide.app.ui.components

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import starguide.app.R
import starguide.app.ui.theme.LocalNightColors

/**
 * «Временные копии RAW: 2,3 ГБ — Удалить» с подтверждением. [bytes] = 0 — копий нет, кнопка неактивна;
 * [hint] — показать пояснение (что удаляется и что остаётся).
 */
@Composable
fun RawCopiesRow(bytes: Long, onDelete: () -> Unit, modifier: Modifier = Modifier, hint: Boolean = false) {
    val context = LocalContext.current
    val c = LocalNightColors.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (bytes > 0) stringResource(R.string.plat_raw_copies, Formatter.formatShortFileSize(context, bytes)) else stringResource(R.string.plat_raw_none),
                Modifier.weight(1f).testTag("rawCopies"),
            )
            SecondaryButton(stringResource(R.string.action_delete), { confirm = true }, Modifier.testTag("deleteRawCopies"), enabled = bytes > 0)
        }
        if (hint) Muted(stringResource(R.string.plat_raw_copies_hint))
    }
    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false }, containerColor = c.panel,
            title = { Text(stringResource(R.string.plat_raw_delete_title)) },
            text = { Text(stringResource(R.string.plat_raw_delete_text)) },
            confirmButton = {
                TextButton(onClick = { confirm = false; onDelete() }, Modifier.testTag("confirmDeleteRawCopies")) { Text(stringResource(R.string.action_delete), color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.action_cancel), color = c.dim) } },
        )
    }
}
