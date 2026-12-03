package starguide.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import starguide.app.R
import starguide.app.data.Place
import starguide.app.ui.theme.LocalNightColors

@Composable
fun MainTopBar(place: Place?, red: Boolean, onPlace: () -> Unit, onRed: () -> Unit, onSettings: () -> Unit) {
    val c = LocalNightColors.current
    Column(Modifier.statusBarsPadding()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(
                Modifier
                    .weight(1f)
                    .clickable(role = Role.Button, onClickLabel = stringResource(R.string.place_dialog_title), onClick = onPlace),
            ) {
                Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLarge)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Pin, null, Modifier.size(14.dp), tint = c.dim)
                    Spacer(Modifier.width(4.dp))
                    val fmt = rememberFmt(place?.zone() ?: java.time.ZoneId.systemDefault())
                    Text(
                        if (place == null) stringResource(R.string.place_unknown)
                        else stringResource(R.string.place_coords, place.name.ifBlank { stringResource(R.string.place_manual) }, fmt.deg(place.location.latDeg), fmt.deg(place.location.lonDeg)),
                        color = if (place == null) c.accent else c.dim,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            IconButton(onClick = onRed) {
                Icon(AppIcons.Eye, stringResource(R.string.action_red_mode), tint = if (red) c.accent else c.dim)
            }
            IconButton(onClick = onSettings) {
                Icon(AppIcons.Settings, stringResource(R.string.action_settings), tint = c.dim)
            }
        }
        HorizontalDivider(color = c.line)
    }
}

/** Заголовок вложенного экрана со стрелкой «назад». */
@Composable
fun SubTopBar(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    val c = LocalNightColors.current
    Column(Modifier.statusBarsPadding()) {
        Row(Modifier.padding(horizontal = 4.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(AppIcons.Back, stringResource(R.string.action_back), tint = c.ink) }
            Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            actions()
        }
        HorizontalDivider(color = c.line)
    }
}
