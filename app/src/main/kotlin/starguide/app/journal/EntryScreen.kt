package starguide.app.journal

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.camera.exposureText
import starguide.app.settings.bortleText
import starguide.app.ui.AppIcons
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.NewEntryRoute
import starguide.app.ui.ObjectRoute
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.KeyValue
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.journal.JournalEntry
import java.time.Instant
import java.time.ZoneId

/** Карточка записи журнала: фото, объекты, данные съёмки, правка и удаление. */
@Composable
fun EntryScreen(nav: Nav, id: String) {
    val container = LocalAppContainer.current
    val vm: EntryViewModel = viewModel { EntryViewModel(container.journal, { container.catalog }, id) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val fmt = rememberFmt(settings.place?.zone() ?: ZoneId.systemDefault())
    val c = LocalNightColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val entry = ui.entry
    val atlasUnavailable = stringResource(R.string.journal_atlas_unavailable)
    val noViewer = stringResource(R.string.journal_no_viewer)
    val saveFailed = stringResource(R.string.journal_save_failed, stringResource(R.string.journal_file_error))

    val guard = rememberBrightScreenGuard()

    fun openPhoto(uri: String) = guard.launch {
        if (!openInViewer(context, uri, container.uriGrants)) scope.launch { snackbar.showSnackbar(noViewer) }
    }

    fun openAtlas(targetId: String) {
        // Экран объекта регистрирует атлас; пока его нет в графе, navigate бросает IllegalArgumentException.
        try {
            nav.to(ObjectRoute(targetId))
        } catch (e: IllegalArgumentException) {
            scope.launch { snackbar.showSnackbar(atlasUnavailable) }
        }
    }

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SubTopBar(entry?.let { entryTitle(it) } ?: "", onBack = nav::back) {
                if (entry != null && !vm.deleting) {
                    IconButton(onClick = { nav.to(NewEntryRoute(editId = entry.id)) }, modifier = Modifier.testTag("entry_edit")) {
                        Icon(AppIcons.Edit, stringResource(R.string.journal_edit), tint = c.ink)
                    }
                    IconButton(onClick = { confirmDelete = true }, modifier = Modifier.testTag("entry_delete")) {
                        Icon(AppIcons.Trash, stringResource(R.string.action_delete), tint = c.ink)
                    }
                }
            }
            when {
                !ui.loaded || vm.deleting -> Unit
                entry == null -> Box(Modifier.padding(16.dp)) {
                    EmptyState(
                        title = stringResource(R.string.journal_entry_not_found_title),
                        text = stringResource(R.string.journal_entry_not_found_text),
                        action = stringResource(R.string.action_back),
                        onAction = nav::back,
                    )
                }
                else -> EntryDetails(entry, ui.targets, fmt, ::openPhoto, ::openAtlas)
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp)) { data ->
            Snackbar(data, containerColor = c.panel, contentColor = c.ink, actionColor = c.accent)
        }
    }

    LaunchedEffect(vm.failed) {
        if (vm.failed) snackbar.showSnackbar(saveFailed)
    }

    if (confirmDelete && entry != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = c.panel,
            titleContentColor = c.ink,
            textContentColor = c.ink,
            title = { Text(stringResource(R.string.journal_delete_title)) },
            text = { Text(stringResource(R.string.journal_delete_text, entryTitle(entry))) },
            confirmButton = {
                TextButton(
                    onClick = { confirmDelete = false; vm.delete(onDone = nav::back) },
                    modifier = Modifier.testTag("entry_delete_confirm"),
                ) { Text(stringResource(R.string.action_delete), color = c.bad) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(R.string.action_cancel), color = c.dim) } },
        )
    }
}

@Composable
private fun EntryDetails(e: JournalEntry, targets: List<TargetUi>, fmt: Fmt, onPhoto: (String) -> Unit, onAtlas: (String) -> Unit) {
    val c = LocalNightColors.current
    val comma = fmt.locale.language != "en"
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp)) {
        if (e.photoUris.isNotEmpty()) {
            SectionTitle(stringResource(R.string.journal_field_photos))
            PhotoStrip(e.photoUris, onPhoto)
        }
        e.annotatedUri?.let { uri ->
            SectionTitle(stringResource(R.string.journal_entry_annotated))
            PhotoStrip(listOf(uri), onPhoto)
        }

        if (targets.isNotEmpty()) {
            SectionTitle(stringResource(R.string.journal_field_objects))
            Panel {
                targets.forEachIndexed { i, t ->
                    if (i > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = c.line)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(t.label, style = MaterialTheme.typography.titleMedium)
                            t.detail?.let { Muted(it, maxLines = 1) }
                        }
                        SecondaryButton(
                            stringResource(R.string.journal_open_atlas),
                            onClick = { onAtlas(t.id) },
                            modifier = Modifier.testTag("entry_open_atlas_${t.id}"),
                        )
                    }
                }
            }
        }

        SectionTitle(stringResource(R.string.journal_entry_data))
        Panel(Modifier.testTag("entry_details")) {
            KeyValue(stringResource(R.string.journal_entry_date), fmt.dateTime(Instant.ofEpochMilli(e.observedAt)))
            e.lensLabel?.takeIf { it.isNotBlank() }?.let { KeyValue(stringResource(R.string.journal_field_lens), it) }
            e.focalMm?.takeIf { it > 0 }?.let { KeyValue(stringResource(R.string.journal_entry_focal), stringResource(R.string.journal_mm, decimalField(it, comma))) }
            e.exposureS?.takeIf { it > 0 }?.let { KeyValue(stringResource(R.string.journal_entry_exposure), exposureText(it)) }
            e.iso?.let { KeyValue(stringResource(R.string.journal_field_iso), it.toString()) }
            e.frames?.let { KeyValue(stringResource(R.string.journal_entry_frames), it.toString()) }
            e.integrationS()?.takeIf { it > 0 }?.let { KeyValue(stringResource(R.string.journal_entry_integration), durationText(it)) }
            if (e.latRounded != null && e.lonRounded != null) {
                KeyValue(stringResource(R.string.journal_entry_location), "${fmt.deg(e.latRounded!!)}, ${fmt.deg(e.lonRounded!!)}")
            }
            e.bortle?.takeIf { it in 1..9 }?.let { KeyValue(stringResource(R.string.journal_entry_bortle), stringResource(R.string.journal_bortle_value, it, stringResource(bortleText(it)))) }
            if (e.solvedRaDeg != null && e.solvedDecDeg != null) {
                KeyValue(stringResource(R.string.journal_entry_solved), "${raText(e.solvedRaDeg!!)}  ${decText(e.solvedDecDeg!!)}")
            }
            e.solvedFovDeg?.takeIf { it > 0 }?.let { KeyValue(stringResource(R.string.journal_entry_fov), fmt.deg(it, 1)) }
            e.weatherNote?.takeIf { it.isNotBlank() }?.let { KeyValue(stringResource(R.string.journal_entry_weather), it) }
            KeyValue(stringResource(R.string.journal_entry_source), sourceText(e.source))
            if (e.rating > 0) {
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.journal_field_rating), color = c.dim, modifier = Modifier.weight(0.42f), style = MaterialTheme.typography.bodyMedium)
                    Box(Modifier.weight(0.58f)) { RatingStars(e.rating, 18.dp) }
                }
            }
        }

        if (e.notes.isNotBlank()) {
            SectionTitle(stringResource(R.string.journal_field_notes))
            Panel { Text(e.notes, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("entry_notes_text")) }
        }
    }
}

@Composable
private fun PhotoStrip(uris: List<String>, onPhoto: (String) -> Unit) {
    val sizePx = (LocalWindowInfo.current.containerSize.width * 1.2f).toInt().coerceIn(480, 2048)
    val open = stringResource(R.string.journal_photo_open)
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(uris, key = { it }) { uri ->
            PhotoImage(
                uri = uri,
                sizePx = sizePx,
                contentDescription = open,
                modifier = Modifier
                    .fillParentMaxWidth(if (uris.size > 1) 0.86f else 1f)
                    .height(240.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(role = Role.Image, onClickLabel = open) { onPhoto(uri) },
            )
        }
    }
}

/**
 * Открыть фото в просмотрщике телефона. Право чтения передаётся только на свои снимки и снимки с постоянным правом
 * ([starguide.app.data.viewerAccess]); чужая ссылка (например, из импортированного журнала) не открывается.
 * false — некому открыть или нет доступа.
 */
private fun openInViewer(context: Context, uri: String, grants: starguide.app.data.UriGrants): Boolean {
    val intent = starguide.app.data.viewIntent(uri, grants) ?: return false
    return try {
        context.startActivity(intent)
        true
    } catch (e: ActivityNotFoundException) {
        false
    } catch (e: SecurityException) {
        false
    }
}
