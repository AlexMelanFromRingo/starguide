package starguide.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.size
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import starguide.app.ui.AppIcons
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import starguide.app.ui.theme.LocalNightColors

@Composable
fun Panel(modifier: Modifier = Modifier, padding: PaddingValues = PaddingValues(14.dp), border: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = LocalNightColors.current
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = c.panel, contentColor = c.ink),
        border = BorderStroke(1.dp, border ?: c.line),
    ) {
        Column(Modifier.padding(padding), content = content)
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier = modifier.padding(top = 18.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = LocalNightColors.current.dim,
    )
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier = modifier, color = LocalNightColors.current.dim, style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

@Composable
fun Tag(text: String, color: Color? = null, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(99.dp),
        color = Color.Transparent,
        border = BorderStroke(1.dp, color ?: c.line),
        contentColor = color ?: c.ink,
    ) {
        Text(text, Modifier.padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 12.sp, maxLines = 1)
    }
}

@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, maxLines: Int = Int.MAX_VALUE) {
    val c = LocalNightColors.current
    Button(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        colors = ButtonDefaults.buttonColors(containerColor = c.accent, contentColor = c.onAccent, disabledContainerColor = c.line, disabledContentColor = c.dim),
    ) { Text(text, fontWeight = FontWeight.Bold, maxLines = maxLines, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun SecondaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, maxLines: Int = Int.MAX_VALUE) {
    val c = LocalNightColors.current
    OutlinedButton(
        onClick = onClick,
        modifier = modifier,
        enabled = enabled,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, c.line),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = c.panel, contentColor = c.ink),
    ) { Text(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis) }
}

@Composable
fun KeyValue(key: String, value: String, modifier: Modifier = Modifier, valueColor: Color? = null) {
    val c = LocalNightColors.current
    Row(modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(key, color = c.dim, modifier = Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium)
        Text(value, color = valueColor ?: c.ink, modifier = Modifier.weight(0.58f), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun SpacedRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically, content = content)
}

/**
 * Предупреждение или ошибка: значок и текст цвета [NightColors.warn]/[NightColors.error]. В красном режиме это яркость
 * основного текста, поэтому предупреждение не теряется среди обычных строк.
 */
@Composable
fun WarningText(
    text: String,
    modifier: Modifier = Modifier,
    error: Boolean = false,
    style: TextStyle = MaterialTheme.typography.bodyMedium,
    maxLines: Int = Int.MAX_VALUE,
) {
    val c = LocalNightColors.current
    val color = if (error) c.error else c.warn
    Row(modifier, verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val iconSize = with(LocalDensity.current) { (style.fontSize.takeIf { it.isSp } ?: 14.sp).toDp() }
        Icon(AppIcons.Warning, null, tint = color, modifier = Modifier.padding(top = 2.dp).size(iconSize + 2.dp))
        Text(text, color = color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

/** Пустое состояние / ошибка с пояснением и необязательным действием. */
@Composable
fun EmptyState(title: String, text: String, action: String? = null, onAction: (() -> Unit)? = null, modifier: Modifier = Modifier) {
    Panel(modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Muted(text, Modifier.padding(top = 4.dp))
        if (action != null && onAction != null) {
            Box(Modifier.padding(top = 10.dp)) { PrimaryButton(action, onAction) }
        }
    }
}
