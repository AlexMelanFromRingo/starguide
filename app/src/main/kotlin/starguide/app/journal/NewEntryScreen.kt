package starguide.app.journal

import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TimePickerDefaults
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.ui.AppIcons
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.Muted
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.components.WarningText
import starguide.app.ui.rememberFmt
import starguide.app.ui.currentLocale
import starguide.app.ui.uses24Hour
import starguide.app.ui.theme.LocalNightColors
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Новая ручная запись ([targetId] — объект, с которым открыта форма) или правка записи [editId].
 * Фото выбираются через Photo Picker (без доступа к медиатеке); хранится только ссылка с постоянным правом чтения.
 */
@Composable
fun NewEntryScreen(nav: Nav, targetId: String?, editId: String? = null) {
    val container = LocalAppContainer.current
    val vm: EntryFormViewModel = viewModel {
        EntryFormViewModel(container.journal, container.settings, container.clock, { container.catalog }, editId, targetId)
    }
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val zone = settings.place?.zone() ?: ZoneId.systemDefault()
    val c = LocalNightColors.current
    val save = { vm.save(onSaved = nav::back) }
    var confirmDiscard by rememberSaveable { mutableStateOf(false) }
    val leave = { if (vm.dirty && !vm.saving) confirmDiscard = true else nav.back() }
    BackHandler(enabled = vm.dirty && !vm.saving) { confirmDiscard = true }
    if (confirmDiscard) {
        AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            containerColor = c.panel,
            modifier = Modifier.testTag("entry_discard_dialog"),
            title = { Text(stringResource(R.string.journal_discard_title)) },
            text = { Text(stringResource(R.string.journal_discard_text)) },
            confirmButton = {
                TextButton(onClick = { confirmDiscard = false; nav.back() }, Modifier.testTag("entry_discard")) {
                    Text(stringResource(R.string.journal_discard), color = c.accent)
                }
            },
            dismissButton = { TextButton(onClick = { confirmDiscard = false }) { Text(stringResource(R.string.journal_keep_editing), color = c.ink) } },
        )
    }

    Column(Modifier.fillMaxSize()) {
        SubTopBar(stringResource(if (editId != null) R.string.journal_edit_title else R.string.journal_new), onBack = leave) {
            TextButton(
                onClick = save,
                enabled = vm.ready && !vm.notFound && !vm.saving,
                modifier = Modifier.heightIn(min = 48.dp).testTag("entry_save"),
            ) { Text(stringResource(R.string.action_save), color = if (vm.ready && !vm.saving) c.accent else c.dim, fontWeight = FontWeight.Bold) }
        }
        when {
            vm.notFound -> Box(Modifier.padding(16.dp)) {
                EmptyState(
                    title = stringResource(R.string.journal_entry_not_found_title),
                    text = stringResource(R.string.journal_entry_not_found_text),
                    action = stringResource(R.string.action_back),
                    onAction = nav::back,
                )
            }
            vm.ready -> EntryForm(vm, zone, save)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EntryForm(vm: EntryFormViewModel, zone: ZoneId, onSave: () -> Unit) {
    val c = LocalNightColors.current
    val fmt = rememberFmt(zone)
    var pickDate by rememberSaveable { mutableStateOf(false) }
    var pickTime by rememberSaveable { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .padding(bottom = 24.dp),
    ) {
        // --- объекты ---
        SectionTitle(stringResource(R.string.journal_field_objects))
        if (vm.targets.isNotEmpty()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (t in vm.targets) {
                    val remove = stringResource(R.string.journal_object_remove, t.label)
                    InputChip(
                        selected = true,
                        onClick = { vm.removeTarget(t.id) },
                        label = { Text(t.label) },
                        trailingIcon = { Icon(AppIcons.Close, remove, Modifier.size(18.dp)) },
                        colors = InputChipDefaults.inputChipColors(
                            selectedContainerColor = c.line, selectedLabelColor = c.ink, selectedTrailingIconColor = c.dim,
                        ),
                        modifier = Modifier.testTag("entry_target_${t.id}"),
                    )
                }
            }
        }
        OutlinedTextField(
            value = vm.query,
            onValueChange = vm::onQueryChange,
            modifier = Modifier.fillMaxWidth().testTag("entry_object_search"),
            singleLine = true,
            label = { Text(stringResource(R.string.journal_field_object_search)) },
            leadingIcon = { Icon(Icons.Filled.Search, null, tint = c.dim) },
            isError = FormError.TARGET in vm.errors,
            supportingText = if (FormError.TARGET in vm.errors) ({ Text(stringResource(R.string.journal_err_target)) }) else null,
        )
        if (vm.query.isNotBlank()) {
            if (vm.results.isEmpty() && vm.resultsFor == vm.query) {
                Muted(stringResource(R.string.journal_object_not_found), Modifier.padding(8.dp))
            }
            Column(Modifier.padding(top = 4.dp)) {
                vm.results.forEachIndexed { i, t ->
                    if (i > 0) HorizontalDivider(color = c.line)
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { vm.addTarget(t) }
                            .padding(horizontal = 8.dp, vertical = 8.dp)
                            .testTag("entry_object_result_${t.id}"),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(t.label, style = MaterialTheme.typography.bodyLarge)
                        t.detail?.let { Muted(it, maxLines = 1) }
                    }
                }
            }
        }
        OutlinedTextField(
            value = vm.title,
            onValueChange = vm::onTitleChange,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp).testTag("entry_title"),
            singleLine = true,
            label = { Text(stringResource(R.string.journal_field_title)) },
            placeholder = vm.autoTitle.takeIf { it.isNotEmpty() }?.let { { Text(it, maxLines = 1) } },
            supportingText = { Text(stringResource(R.string.journal_field_title_auto)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )

        // --- когда ---
        SectionTitle(stringResource(R.string.journal_field_when))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PickerButton(fmt.date(vm.observedAt), stringResource(R.string.journal_change_date), { pickDate = true }, Modifier.testTag("entry_date"))
            PickerButton(fmt.time(vm.observedAt), stringResource(R.string.journal_change_time), { pickTime = true }, Modifier.testTag("entry_time"))
        }

        // --- камера и настройки ---
        SectionTitle(stringResource(R.string.journal_section_settings))
        OutlinedTextField(
            value = vm.lens,
            onValueChange = vm::onLensChange,
            modifier = Modifier.fillMaxWidth().testTag("entry_lens"),
            singleLine = true,
            label = { Text(stringResource(R.string.journal_field_lens)) },
            placeholder = { Text(stringResource(R.string.journal_field_lens_hint), maxLines = 1) },
        )
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            NumberField(vm.exposure, vm::onExposureChange, stringResource(R.string.journal_field_exposure), FormError.EXPOSURE in vm.errors, KeyboardType.Decimal, "entry_exposure", Modifier.weight(1.2f))
            NumberField(vm.iso, vm::onIsoChange, stringResource(R.string.journal_field_iso), FormError.ISO in vm.errors, KeyboardType.Number, "entry_iso", Modifier.weight(1f))
            NumberField(vm.frames, vm::onFramesChange, stringResource(R.string.journal_field_frames), FormError.FRAMES in vm.errors, KeyboardType.Number, "entry_frames", Modifier.weight(1f))
        }
        val fieldErrors = buildList {
            if (FormError.EXPOSURE in vm.errors) add(stringResource(R.string.journal_field_exposure) + ": " + stringResource(R.string.journal_err_exposure))
            if (FormError.ISO in vm.errors) add(stringResource(R.string.journal_field_iso) + ": " + stringResource(R.string.journal_err_iso))
            if (FormError.FRAMES in vm.errors) add(stringResource(R.string.journal_field_frames) + ": " + stringResource(R.string.journal_err_frames))
        }
        for (err in fieldErrors) WarningText(err, Modifier.padding(top = 4.dp), error = true)
        vm.integrationPreview()?.let { Muted(stringResource(R.string.journal_total, durationText(it)), Modifier.padding(top = 6.dp)) }

        // --- оценка ---
        SectionTitle(stringResource(R.string.journal_field_rating))
        RatingPicker(vm.rating, vm::onRatingChange)

        // --- фото ---
        SectionTitle(stringResource(R.string.journal_field_photos))
        PhotoPickerRow(vm)

        // --- заметки ---
        SectionTitle(stringResource(R.string.journal_field_notes))
        OutlinedTextField(
            value = vm.notes,
            onValueChange = vm::onNotesChange,
            modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp).testTag("entry_notes"),
            label = { Text(stringResource(R.string.journal_field_notes)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
        )

        if (vm.saveFailed) {
            WarningText(
                stringResource(R.string.journal_save_failed, stringResource(if (vm.saveTooLarge) R.string.journal_too_large else R.string.journal_file_error)),
                Modifier.padding(top = 12.dp), error = true,
            )
        }
        PrimaryButton(
            stringResource(R.string.action_save),
            onClick = onSave,
            enabled = !vm.saving,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).heightIn(min = 48.dp).testTag("entry_save_bottom"),
        )
    }

    if (pickDate) DateDialog(vm.observedAt, zone, onDismiss = { pickDate = false }) { vm.setDate(it, zone) }
    if (pickTime) TimeDialog(vm.observedAt, zone, onDismiss = { pickTime = false }) { h, m -> vm.setTime(h, m, zone) }
}

/** Кнопка со значением (дата, время): озвучивается как «<значение>, кнопка, <действие>». */
@Composable
private fun PickerButton(text: String, actionLabel: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val c = LocalNightColors.current
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(c.panel)
            .border(1.dp, c.line, shape)
            .clickable(role = Role.Button, onClickLabel = actionLabel, onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, color = c.ink, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun NumberField(value: String, onChange: (String) -> Unit, label: String, error: Boolean, type: KeyboardType, tag: String, modifier: Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier.testTag(tag),
        singleLine = true,
        isError = error,
        // длинные подписи («Витримка, с» на узком экране) — в две строки, а не обрезка
        label = { Text(label, maxLines = 2, overflow = TextOverflow.Ellipsis, lineHeight = 14.sp) },
        keyboardOptions = KeyboardOptions(keyboardType = type),
    )
}

@Composable
private fun PhotoPickerRow(vm: EntryFormViewModel) {
    val c = LocalNightColors.current
    val thumbPx = with(LocalDensity.current) { 96.dp.roundToPx() }
    val guard = rememberBrightScreenGuard()
    // Постоянное право чтения берёт журнал при сохранении записи (и отдаёт, когда фото убрано или запись удалена):
    // брошенная форма не тратит права.
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris ->
        vm.addPhotos(uris.map { it.toString() })
    }
    if (vm.photos.isNotEmpty()) {
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
            items(vm.photos, key = { it }) { uri ->
                Box(Modifier.size(96.dp).clip(RoundedCornerShape(10.dp))) {
                    PhotoImage(uri, thumbPx, Modifier.matchParentSize())
                    IconButton(
                        onClick = { vm.removePhoto(uri) },
                        modifier = Modifier.align(Alignment.TopEnd).testTag("entry_photo_remove"),
                    ) {
                        Box(Modifier.size(26.dp).background(c.bg.copy(alpha = 0.75f), CircleShape), contentAlignment = Alignment.Center) {
                            Icon(AppIcons.Close, stringResource(R.string.journal_photo_remove), Modifier.size(16.dp), tint = c.ink)
                        }
                    }
                }
            }
        }
    }
    SecondaryButton(
        stringResource(R.string.journal_add_photos),
        onClick = { guard.launch { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } },
        modifier = Modifier.heightIn(min = 48.dp).testTag("entry_add_photos"),
    )
    Muted(stringResource(R.string.journal_photos_hint), Modifier.padding(top = 6.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DateDialog(at: Instant, zone: ZoneId, onDismiss: () -> Unit, onPick: (LocalDate) -> Unit) {
    val c = LocalNightColors.current
    val local = at.atZone(zone).toLocalDate()
    val state = rememberDatePickerState(initialSelectedDateMillis = local.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onPick(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                onDismiss()
            }) { Text(stringResource(R.string.action_ok), color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = c.dim) } },
    ) {
        DatePicker(state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TimeDialog(at: Instant, zone: ZoneId, onDismiss: () -> Unit, onPick: (Int, Int) -> Unit) {
    val c = LocalNightColors.current
    val context = LocalContext.current
    val t = at.atZone(zone)
    // тот же формат, что в подписях: 24 ч по-русски и по-украински, по-английски — как в телефоне
    val state = rememberTimePickerState(initialHour = t.hour, initialMinute = t.minute, is24Hour = uses24Hour(context, currentLocale()))
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = c.panel,
        // выбранное (час/минута, AM/PM) — заливкой акцента, невыбранное — тусклым текстом без заливки: иначе
        // невыбранный AM выглядел выбранным
        text = {
            TimePicker(
                state,
                colors = TimePickerDefaults.colors(
                    clockDialColor = c.line, clockDialSelectedContentColor = c.onAccent, clockDialContentColor = c.ink,
                    selectorColor = c.accent, containerColor = c.panel,
                    periodSelectorBorderColor = c.dim,
                    periodSelectorSelectedContainerColor = c.accent, periodSelectorContainerColor = Color.Transparent,
                    periodSelectorSelectedContentColor = c.onAccent, periodSelectorContentColor = c.dim,
                    timeSelectorSelectedContainerColor = c.accent, timeSelectorContainerColor = c.line,
                    timeSelectorSelectedContentColor = c.onAccent, timeSelectorContentColor = c.ink,
                ),
            )
        },
        confirmButton = {
            TextButton(onClick = { onPick(state.hour, state.minute); onDismiss() }) { Text(stringResource(R.string.action_ok), color = c.accent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel), color = c.dim) } },
    )
}
