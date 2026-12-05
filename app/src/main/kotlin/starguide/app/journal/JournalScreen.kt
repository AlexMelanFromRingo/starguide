package starguide.app.journal

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.data.JournalWarning
import starguide.app.ui.AppIcons
import starguide.app.ui.EntryRoute
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.NewEntryRoute
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.journal.JournalEntry
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Вкладка «Журнал»: прогресс, фильтр по объекту, список записей, экспорт/импорт. */
@Composable
fun JournalScreen(nav: Nav) {
    val container = LocalAppContainer.current
    val vm: JournalViewModel = viewModel { JournalViewModel(container.journal) { container.catalog } }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val warning by vm.warning.collectAsStateWithLifecycle()
    val message by vm.message.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val zone = settings.place?.zone() ?: ZoneId.systemDefault()
    val fmt = rememberFmt(zone)
    val c = LocalNightColors.current
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }

    val guard = rememberBrightScreenGuard()
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) vm.export { context.contentResolver.openOutputStream(uri, "wt") }
    }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) vm.import { context.contentResolver.openInputStream(uri) }
    }

    val text = message?.let { messageText(it) }
    LaunchedEffect(message) {
        if (text != null) {
            snackbar.showSnackbar(text)
            vm.messageShown()
        }
    }

    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            Modifier.fillMaxSize().testTag("journal_list"),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item(key = "header") {
                Header(
                    onExport = { guard.launch { exportLauncher.launch("starguide-journal-${LocalDate.now(zone)}.json") } },
                    onImport = { guard.launch { importLauncher.launch(arrayOf("application/json", "text/json", "text/plain", "application/octet-stream")) } },
                )
            }
            warning?.let { w -> item(key = "warning") { WarningPanel(w, vm::dismissWarning) } }
            item(key = "progress") { ProgressPanel(ui.progress, fmt) }
            if (ui.total > 0 || vm.query.isNotEmpty()) item(key = "filter") { FilterField(vm.query, vm::onQueryChange) }
            when {
                !ui.loaded -> item(key = "loading") { Muted(stringResource(R.string.journal_loading), Modifier.padding(8.dp)) }
                ui.total == 0 -> item(key = "empty") {
                    EmptyState(
                        title = stringResource(R.string.journal_empty_title),
                        text = stringResource(R.string.journal_empty_text),
                        action = stringResource(R.string.journal_new),
                        onAction = { nav.to(NewEntryRoute()) },
                    )
                }
                ui.entries.isEmpty() -> item(key = "nothing") { Muted(stringResource(R.string.journal_filter_empty, vm.query), Modifier.padding(8.dp)) }
                else -> {
                    item(key = "count") { Muted(pluralStringResource(R.plurals.journal_count, ui.entries.size, ui.entries.size), Modifier.padding(start = 4.dp)) }
                    items(ui.entries, key = { it.id }) { e -> EntryRow(e, fmt) { nav.to(EntryRoute(e.id)) } }
                }
            }
        }
        FloatingActionButton(
            onClick = { nav.to(NewEntryRoute()) },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).testTag("journal_add"),
            containerColor = c.accent,
            contentColor = c.onAccent,
        ) { Icon(AppIcons.Plus, stringResource(R.string.journal_new)) }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 88.dp, bottom = 16.dp)) { data ->
            Snackbar(data, containerColor = c.panel, contentColor = c.ink, actionColor = c.accent, modifier = Modifier.testTag("journal_snackbar"))
        }
    }
}

@Composable
private fun messageText(m: JournalMessage): String = when (m) {
    JournalMessage.Exported -> stringResource(R.string.journal_exported)
    JournalMessage.ExportFailed -> stringResource(R.string.journal_export_failed, stringResource(R.string.journal_file_error))
    is JournalMessage.Imported ->
        if (m.added == 0) stringResource(R.string.journal_imported_none) else pluralStringResource(R.plurals.journal_imported, m.added, m.added)
    is JournalMessage.ImportFailed -> stringResource(R.string.journal_import_failed, m.reason ?: stringResource(R.string.journal_file_error))
}

@Composable
private fun Header(onExport: () -> Unit, onImport: () -> Unit) {
    val c = LocalNightColors.current
    var menu by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.journal_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        Box {
            IconButton(onClick = { menu = true }, modifier = Modifier.testTag("journal_menu")) {
                Icon(Icons.Filled.MoreVert, stringResource(R.string.journal_menu), tint = c.ink)
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }, containerColor = c.panel, border = BorderStroke(1.dp, c.line)) {
                val colors = MenuDefaults.itemColors(textColor = c.ink, leadingIconColor = c.dim)
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.journal_export)) },
                    leadingIcon = { Icon(AppIcons.Share, null) },
                    onClick = { menu = false; onExport() },
                    colors = colors,
                    modifier = Modifier.testTag("journal_export"),
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.journal_import)) },
                    leadingIcon = { Icon(ImportIcon, null) },
                    onClick = { menu = false; onImport() },
                    colors = colors,
                    modifier = Modifier.testTag("journal_import"),
                )
            }
        }
    }
}

@Composable
private fun WarningPanel(w: JournalWarning, onDismiss: () -> Unit) {
    val c = LocalNightColors.current
    Panel(border = c.bad) {
        Row(verticalAlignment = Alignment.Top) {
            Text(
                when (w) {
                    is JournalWarning.Damaged ->
                        if (w.backupName != null) stringResource(R.string.journal_damaged, w.backupName) else stringResource(R.string.journal_damaged_unsaved)
                    JournalWarning.Unreadable -> stringResource(R.string.journal_unreadable)
                },
                color = c.ink,
                modifier = Modifier.weight(1f).testTag("journal_warning"),
            )
            IconButton(onClick = onDismiss, modifier = Modifier.testTag("journal_warning_dismiss")) {
                Icon(AppIcons.Close, stringResource(R.string.action_close), tint = c.dim)
            }
        }
    }
}

@Composable
private fun ProgressPanel(p: JournalProgress, fmt: Fmt) {
    val comma = fmt.locale.language != "en"
    Panel(Modifier.testTag("journal_progress")) {
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Stat(
                stringResource(R.string.journal_progress_messier),
                stringResource(R.string.journal_progress_value, p.messier, p.messierTotal),
                fraction(p.messier, p.messierTotal), "journal_messier", Modifier.weight(1f),
            )
            Stat(
                stringResource(R.string.journal_progress_constellations),
                stringResource(R.string.journal_progress_value, p.constellations, p.constellationsTotal),
                fraction(p.constellations, p.constellationsTotal), "journal_constellations", Modifier.weight(1f),
            )
            Stat(
                stringResource(R.string.journal_progress_hours),
                stringResource(R.string.journal_hours_value, hoursNumber(p.integrationS, comma)),
                null, "journal_hours", Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun Stat(label: String, value: String, progress: Float?, tag: String, modifier: Modifier) {
    val c = LocalNightColors.current
    Column(modifier) {
        Text(
            value,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
            color = c.ink,
            maxLines = 1,
            modifier = Modifier.testTag(tag),
        )
        Muted(label, maxLines = 1)
        if (progress != null) {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                color = c.accent,
                trackColor = c.line,
            )
        }
    }
}

@Composable
private fun FilterField(query: String, onChange: (String) -> Unit) {
    val c = LocalNightColors.current
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth().testTag("journal_filter"),
        singleLine = true,
        label = { Text(stringResource(R.string.journal_filter_hint)) },
        leadingIcon = { Icon(Icons.Filled.Search, null, tint = c.dim) },
        trailingIcon = if (query.isEmpty()) null else {
            { IconButton(onClick = { onChange("") }) { Icon(AppIcons.Close, stringResource(R.string.journal_filter_clear), tint = c.dim) } }
        },
    )
}

@Composable
private fun EntryRow(e: JournalEntry, fmt: Fmt, onClick: () -> Unit) {
    val c = LocalNightColors.current
    val thumbPx = with(LocalDensity.current) { 72.dp.roundToPx() }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().testTag("journal_entry"),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = c.panel, contentColor = c.ink),
        border = BorderStroke(1.dp, c.line),
    ) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            PhotoImage(
                uri = e.photoUris.firstOrNull() ?: e.annotatedUri,
                sizePx = thumbPx,
                modifier = Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)),
            )
            Column(Modifier.weight(1f)) {
                Text(entryTitle(e), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Muted(fmt.dateTime(Instant.ofEpochMilli(e.observedAt)), maxLines = 1)
                val shots = listOfNotNull(e.lensLabel?.takeIf { it.isNotBlank() }, exposureFramesText(e.exposureS, e.frames), e.iso?.let { "ISO $it" })
                if (shots.isNotEmpty()) Muted(shots.joinToString(" · "), maxLines = 2)
                if (e.rating > 0) RatingStars(e.rating, 14.dp, Modifier.padding(top = 3.dp))
            }
        }
    }
}
