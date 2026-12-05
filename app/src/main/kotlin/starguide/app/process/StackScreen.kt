package starguide.app.process

import android.annotation.SuppressLint
import android.os.Build
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.work.WorkManager
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.journal.PhotoImage
import starguide.app.ui.JournalRoute
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.SolveRoute
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.NotificationCard
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.rememberNotificationAccess
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.theme.LocalNightColors
import starguide.core.stack.StackMethod

/** Сколько снимков системный Photo Picker разрешает выбрать за раз (обычно 100); остальные — «Добавить ещё». */
@SuppressLint("NewApi") // getPickImagesMaxLimit доступен на 33+ и на 30–32 с расширением SDK R ≥ 2 — проверено ниже
fun pickLimit(): Int {
    val system = Build.VERSION.SDK_INT >= 33 ||
        (Build.VERSION.SDK_INT >= 30 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2)
    val limit = if (system) runCatching { MediaStore.getPickImagesMaxLimit() }.getOrDefault(100) else StackViewModel.MAX_FRAMES
    return limit.coerceIn(2, StackViewModel.MAX_FRAMES)
}

/** Сложение: источник кадров (сессия или галерея), тёмные кадры, метод, прогресс фоновой работы, результат. */
@Composable
fun StackScreen(nav: Nav, sessionId: String?) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val app = context.applicationContext
    val vm: StackViewModel = viewModel { StackViewModel(container, app, createSavedStateHandle(), sessionId, WorkManager.getInstance(app)) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val preview by vm.preview.collectAsStateWithLifecycle()
    val limit = remember { pickLimit() }
    val guard = rememberBrightScreenGuard()
    val lightsPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(limit)) { vm.addLights(it) }
    val darksPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(limit)) { vm.addDarks(it) }
    val images = PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)

    LaunchedEffect(ui.message) {
        ui.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.messageShown()
        }
    }

    Column(Modifier.fillMaxSize().testTag("stack")) {
        SubTopBar(stringResource(R.string.proc_stack_title), nav::back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            when (val run = ui.run) {
                is StackRun.Idle -> Setup(ui, vm, limit, { guard.launch { lightsPicker.launch(images) } }, { guard.launch { darksPicker.launch(images) } })
                is StackRun.Running -> Running(run, vm::cancel)
                is StackRun.Done -> Done(run.result, preview, nav, vm::reset)
                is StackRun.Failed -> Ended(stringResource(R.string.proc_stack_failed), run.message, vm::reset)
                is StackRun.Cancelled -> Ended(stringResource(R.string.proc_stack_cancelled), null, vm::reset)
            }
            Spacer(Modifier.padding(bottom = 24.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Setup(ui: StackUi, vm: StackViewModel, limit: Int, pickLights: () -> Unit, pickDarks: () -> Unit) {
    Muted(stringResource(R.string.proc_stack_intro))
    SectionTitle(stringResource(R.string.proc_source_title))
    if (ui.sessionId != null) {
        val s = ui.session
        SourceOption(
            selected = ui.useSession,
            enabled = s?.available == true,
            title = stringResource(R.string.proc_source_session),
            text = when {
                s == null -> "…"
                !s.available -> stringResource(R.string.proc_session_missing)
                else -> listOfNotNull(
                    pluralStringResource(R.plurals.proc_session_lights, s.lights, s.lights),
                    s.darks.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.proc_session_darks, it, it) },
                    stringResource(if (s.raw) R.string.proc_session_raw else R.string.proc_session_jpeg),
                ).joinToString(" · ")
            },
            tag = "stack_source_session",
        ) { vm.useSession(true) }
        Spacer(Modifier.padding(top = 6.dp))
        SourceOption(
            selected = !ui.useSession,
            enabled = true,
            title = stringResource(R.string.proc_source_gallery),
            text = if (ui.lights.isEmpty()) stringResource(R.string.proc_pick_range, limit) else pluralStringResource(R.plurals.proc_picked, ui.lights.size, ui.lights.size),
            tag = "stack_source_gallery",
        ) { vm.useSession(false) }
    }
    if (!ui.useSession) {
        Panel(Modifier.padding(top = if (ui.sessionId != null) 8.dp else 0.dp)) {
            Text(
                if (ui.lights.isEmpty()) stringResource(R.string.proc_no_photos) else pluralStringResource(R.plurals.proc_picked, ui.lights.size, ui.lights.size),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.testTag("stack_count"),
            )
            if (ui.sessionId == null) Muted(stringResource(R.string.proc_pick_range, limit), Modifier.padding(top = 2.dp))
            Thumbs(ui.lights)
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(
                    stringResource(if (ui.lights.isEmpty()) R.string.proc_pick_photos else R.string.proc_add_photos), pickLights,
                    Modifier.testTag("stack_pick"), enabled = ui.lights.size < StackViewModel.MAX_FRAMES,
                )
                if (ui.lights.isNotEmpty()) SecondaryButton(stringResource(R.string.proc_clear), vm::clearLights)
            }
        }
        SectionTitle(stringResource(R.string.proc_darks_title))
        Panel {
            Muted(stringResource(R.string.proc_darks_hint))
            if (ui.darks.isNotEmpty()) {
                Text(pluralStringResource(R.plurals.proc_darks_picked, ui.darks.size, ui.darks.size), Modifier.padding(top = 6.dp), fontWeight = FontWeight.SemiBold)
                Thumbs(ui.darks)
            }
            Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(stringResource(if (ui.darks.isEmpty()) R.string.proc_pick_darks else R.string.proc_add_photos), pickDarks, Modifier.testTag("stack_pick_darks"))
                if (ui.darks.isNotEmpty()) SecondaryButton(stringResource(R.string.proc_clear), vm::clearDarks)
            }
        }
    }
    SectionTitle(stringResource(R.string.proc_method_title))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for ((m, label) in listOf(
            StackMethod.AUTO to R.string.proc_method_auto,
            StackMethod.KAPPA_SIGMA to R.string.proc_method_kappa,
            StackMethod.MEDIAN to R.string.proc_method_median,
        )) {
            NightChip(stringResource(label), ui.method == m, Modifier.testTag("stack_method_${m.name}")) { vm.setMethod(m) }
        }
    }
    Muted(
        stringResource(
            when (ui.method) {
                StackMethod.KAPPA_SIGMA -> R.string.proc_method_hint_kappa
                StackMethod.MEDIAN -> R.string.proc_method_hint_median
                else -> R.string.proc_method_hint_auto
            },
        ),
        Modifier.padding(top = 4.dp),
    )
    val notif = rememberNotificationAccess()
    if (!notif.allowed) NotificationCard(stringResource(R.string.notify_allow_stack), notif, Modifier.padding(top = 16.dp))
    PrimaryButton(stringResource(R.string.proc_stack_start), vm::start, Modifier.padding(top = 16.dp).fillMaxWidth().testTag("stack_start"), enabled = ui.canStart)
    if (!ui.canStart) Muted(stringResource(R.string.proc_stack_need), Modifier.padding(top = 4.dp))
}

@Composable
private fun SourceOption(selected: Boolean, enabled: Boolean, title: String, text: String, tag: String, onClick: () -> Unit) {
    val c = LocalNightColors.current
    Panel(
        Modifier
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .testTag(tag),
        border = if (selected) c.accent else null,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = null, enabled = enabled, colors = RadioButtonDefaults.colors(selectedColor = c.accent, unselectedColor = c.dim))
            Column(Modifier.padding(start = 10.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, color = if (enabled) c.ink else c.dim)
                Muted(text)
            }
        }
    }
}

@Composable
private fun Thumbs(uris: List<String>) {
    if (uris.isEmpty()) return
    LazyRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        items(uris.take(30), key = { it }) { u ->
            PhotoImage(u, 160, Modifier.size(56.dp).clip(RoundedCornerShape(6.dp)))
        }
    }
}

@Composable
private fun Running(run: StackRun.Running, onCancel: () -> Unit) {
    val c = LocalNightColors.current
    Panel(Modifier.testTag("stack_running")) {
        Text(
            when (run.phase) {
                null -> stringResource(R.string.proc_phase_queued)
                StackPhase.READING -> stringResource(R.string.proc_phase_reading, (run.done + 1).coerceAtMost(run.count.coerceAtLeast(1)), run.count)
                StackPhase.STACKING -> stringResource(R.string.proc_phase_aligning)
                StackPhase.SAVING -> stringResource(R.string.proc_phase_saving)
            },
            style = MaterialTheme.typography.titleMedium,
        )
        LinearProgressIndicator(
            progress = { run.fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            color = c.accent,
            trackColor = c.line,
        )
        Text(stringResource(R.string.plan_pct, (run.fraction * 100).toInt().coerceIn(0, 100)), Modifier.padding(top = 4.dp), color = c.dim)
        Muted(stringResource(R.string.proc_stack_background), Modifier.padding(top = 8.dp))
        Box(Modifier.padding(top = 10.dp)) { SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.testTag("stack_cancel")) }
    }
}

@Composable
private fun Done(r: StackResultUi, preview: androidx.compose.ui.graphics.ImageBitmap?, nav: Nav, onAgain: () -> Unit) {
    val c = LocalNightColors.current
    val context = LocalContext.current
    val guard = rememberBrightScreenGuard()
    val grants = LocalAppContainer.current.uriGrants
    if (preview != null) {
        ZoomableImage(preview, stringResource(R.string.proc_stack_result), Modifier.testTag("stack_preview"), tint = c.red)
    }
    Panel(Modifier.padding(top = 12.dp).testTag("stack_done"), border = c.good) {
        Text(
            pluralStringResource(R.plurals.proc_stack_report, r.total, r.used, r.total),
            Modifier.testTag("stack_report"),
            style = MaterialTheme.typography.titleMedium,
        )
        if (r.rejected.isNotEmpty()) {
            val shown = r.rejected.take(MAX_REJECTED_SHOWN).map { stringResource(R.string.proc_rejected_item, it.index, it.reason) }.joinToString("\n")
            Text(stringResource(R.string.proc_rejected_title), Modifier.padding(top = 8.dp), fontWeight = FontWeight.SemiBold)
            Muted(shown, Modifier.padding(top = 2.dp))
            val more = (r.total - r.used) - minOf(MAX_REJECTED_SHOWN, r.rejected.size)
            if (more > 0) Muted(pluralStringResource(R.plurals.proc_rejected_more, more, more))
        }
        if (r.tiffUri != null) Muted(stringResource(R.string.proc_tiff_saved), Modifier.padding(top = 8.dp))
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.proc_recognise), { nav.to(SolveRoute(r.jpegUri)) }, Modifier.weight(1f).testTag("stack_solve"))
            SecondaryButton(stringResource(R.string.proc_open_gallery), { guard.launch { openImage(context, r.jpegUri, grants) } }, Modifier.weight(1f))
        }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(
                stringResource(R.string.proc_to_journal),
                { nav.tab(JournalRoute) },
                Modifier.weight(1f),
            )
            SecondaryButton(stringResource(R.string.proc_stack_again), onAgain, Modifier.weight(1f))
        }
    }
}

@Composable
private fun Ended(title: String, message: String?, onAgain: () -> Unit) {
    val c = LocalNightColors.current
    Panel(Modifier.testTag("stack_ended"), border = if (message != null) c.bad else null) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        message?.let { Muted(it, Modifier.padding(top = 4.dp)) }
        Box(Modifier.padding(top = 10.dp)) { PrimaryButton(stringResource(R.string.proc_stack_again), onAgain) }
    }
}

private const val MAX_REJECTED_SHOWN = 20
