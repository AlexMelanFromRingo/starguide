package starguide.app.process

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.ui.AppIcons
import starguide.app.ui.EntryRoute
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.ObjectRoute
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.currentLocale
import starguide.app.ui.theme.LocalNightColors
import starguide.core.solve.SolveFailure

/** Распознавание снимка: выбор фото, прогресс с отменой, подписанный снимок, сводка, объекты, сохранение и журнал. */
@Composable
fun SolveScreen(nav: Nav, uri: String?, entryId: String?) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val app = context.applicationContext
    val vm: SolveViewModel = viewModel { SolveViewModel(container, app, createSavedStateHandle(), uri, entryId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val image by vm.image.collectAsStateWithLifecycle()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { u -> if (u != null) vm.pick(u) }
    val guard = rememberBrightScreenGuard()
    val pick = { guard.launch { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) } }

    LaunchedEffect(ui.message) {
        ui.message?.let {
            Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
            vm.messageShown()
        }
    }

    Column(Modifier.fillMaxSize().testTag("solve")) {
        SubTopBar(stringResource(R.string.proc_solve_title), nav::back)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
            if (ui.stage == SolveUi.Stage.PICK) {
                EmptyState(
                    stringResource(R.string.proc_solve_intro_title), stringResource(R.string.proc_solve_intro),
                    stringResource(R.string.proc_pick_photo), pick, Modifier.testTag("solve_pick"),
                )
                return@Column
            }
            image?.let { ZoomableImage(it, stringResource(R.string.proc_solve_image), Modifier.testTag("solve_image")) }
            when (ui.stage) {
                SolveUi.Stage.LOADING, SolveUi.Stage.WORKING -> Working(ui, vm::cancel)
                SolveUi.Stage.SOLVED -> ui.solved?.let { Solved(ui, it, vm, nav, pick) }
                SolveUi.Stage.FAILED -> ui.failed?.let { Failed(it, vm::retry, pick) }
                SolveUi.Stage.ERROR -> EmptyState(
                    stringResource(R.string.proc_open_failed), ui.loadError.orEmpty(), stringResource(R.string.proc_pick_another), pick,
                    Modifier.padding(top = 12.dp).testTag("solve_error"),
                )
                SolveUi.Stage.PICK -> Unit
            }
            Spacer(Modifier.padding(bottom = 24.dp))
        }
    }
}

@Composable
private fun Working(ui: SolveUi, onCancel: () -> Unit) {
    val c = LocalNightColors.current
    Panel(Modifier.padding(top = 12.dp).testTag("solve_progress")) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(28.dp), color = c.accent, strokeWidth = 3.dp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(
                        when {
                            ui.stage == SolveUi.Stage.LOADING -> R.string.proc_loading
                            ui.phase == SolvePhase.FINDING -> R.string.proc_phase_finding
                            else -> R.string.proc_phase_matching
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
                ui.detected?.let { Muted(pluralStringResource(R.plurals.proc_stars_found, it, it)) }
            }
        }
        Box(Modifier.padding(top = 10.dp)) { SecondaryButton(stringResource(R.string.action_cancel), onCancel, Modifier.testTag("solve_cancel")) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Solved(ui: SolveUi, s: SolveOutcomeUi.Solved, vm: SolveViewModel, nav: Nav, pick: () -> Unit) {
    val c = LocalNightColors.current
    val locale = currentLocale()
    val l = ui.layers
    FlowRow(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        NightChip(stringResource(R.string.proc_layer_constellations), l.constellations) { vm.setLayers(l.copy(constellations = !l.constellations)) }
        NightChip(stringResource(R.string.proc_layer_stars), l.stars) { vm.setLayers(l.copy(stars = !l.stars)) }
        NightChip(stringResource(R.string.proc_layer_objects), l.objects) { vm.setLayers(l.copy(objects = !l.objects)) }
        NightChip(stringResource(R.string.proc_layer_grid), l.grid) { vm.setLayers(l.copy(grid = !l.grid)) }
    }
    Panel(Modifier.padding(top = 8.dp), border = c.good) {
        val fov = SolvePipeline.fovText(s.fovLongDeg, s.fovShortDeg) { x, d -> String.format(locale, "%.${d}f", x) }
        Text(
            stringResource(
                R.string.proc_solve_summary,
                s.centreName ?: "—",
                fov,
                pluralStringResource(R.plurals.proc_stars_identified, s.stars, s.stars),
            ),
            Modifier.testTag("solve_summary"),
            style = MaterialTheme.typography.titleMedium,
        )
        Muted(
            stringResource(
                R.string.proc_solve_coords,
                starguide.app.journal.raText(s.wcs.centerRaDeg),
                starguide.app.journal.decText(s.wcs.centerDecDeg),
            ),
            Modifier.padding(top = 4.dp),
        )
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.proc_save_annotated), vm::saveAnnotated, Modifier.weight(1f).testTag("solve_save"), enabled = !ui.busy)
            PrimaryButton(
                stringResource(if (ui.journalId != null) R.string.proc_journal_done else R.string.proc_add_journal),
                vm::addToJournal, Modifier.weight(1f).testTag("solve_journal"), enabled = !ui.busy && ui.journalId == null,
            )
        }
        ui.journalId?.let { id ->
            Box(Modifier.padding(top = 6.dp)) { SecondaryButton(stringResource(R.string.proc_open_entry), { nav.to(EntryRoute(id)) }) }
        }
    }
    if (s.objects.isNotEmpty()) {
        SectionTitle(stringResource(R.string.proc_objects_title, s.objects.size))
        Panel(padding = androidx.compose.foundation.layout.PaddingValues(vertical = 4.dp)) {
            s.objects.forEachIndexed { i, o ->
                if (i > 0) HorizontalDivider(color = c.line)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button) { nav.to(ObjectRoute(o.id)) }
                        .padding(horizontal = 14.dp, vertical = 8.dp)
                        .testTag("solve_object_${o.id}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(o.label, fontWeight = if (o.kind == FoundObject.Kind.CONSTELLATION) FontWeight.SemiBold else FontWeight.Normal)
                        o.detail?.let { Muted(it) }
                    }
                    Icon(AppIcons.Chevron, null, tint = c.dim)
                }
            }
        }
    }
    Box(Modifier.padding(top = 12.dp)) { SecondaryButton(stringResource(R.string.proc_pick_another), pick) }
}

@Composable
private fun Failed(f: SolveOutcomeUi.Failed, onRetry: () -> Unit, pick: () -> Unit) {
    val c = LocalNightColors.current
    val cancelled = f.kind == SolveFailure.CANCELLED
    Panel(Modifier.padding(top = 12.dp).testTag("solve_failed"), border = if (cancelled) null else c.bad) {
        // заголовок и советы — по виду отказа: при 150 найденных звёздах «снимите хотя бы 10 звёзд» не поможет
        val advice = failureAdvice(f.kind, f.detectedStars)
        Text(
            when {
                cancelled -> f.reason
                advice.title != null -> stringResource(advice.title)
                else -> stringResource(R.string.proc_solve_failed, f.reason)
            },
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("solve_failed_title"),
        )
        if (!cancelled) {
            if (f.detectedStars > 0) Muted(pluralStringResource(R.plurals.proc_stars_found, f.detectedStars, f.detectedStars), Modifier.padding(top = 4.dp))
            advice.text?.let { Text(stringResource(it), Modifier.padding(top = 6.dp)) }
            Text(stringResource(R.string.proc_tips_title), Modifier.padding(top = 10.dp), fontWeight = FontWeight.SemiBold)
            for (tip in advice.tips) {
                Muted("• " + stringResource(tip), Modifier.padding(top = 4.dp))
            }
        }
        Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.action_retry), onRetry, Modifier.testTag("solve_retry"))
            SecondaryButton(stringResource(R.string.proc_pick_another), pick)
        }
    }
}

/** Что сказать при отказе распознавания: заголовок (null — причина из ядра), пояснение и советы. */
internal class FailureAdvice(val title: Int?, val text: Int?, val tips: List<Int>)

/** Звёзд достаточно для распознавания: дело не в их количестве, а в масштабе или кадрировании. */
internal const val ENOUGH_STARS = 20

internal fun failureAdvice(kind: SolveFailure, stars: Int): FailureAdvice {
    val fewTips = listOf(R.string.proc_tip_stars, R.string.proc_tip_light, R.string.proc_tip_focus)
    return when (kind) {
        SolveFailure.NO_MATCH, SolveFailure.TIMEOUT ->
            if (stars >= ENOUGH_STARS) {
                FailureAdvice(R.string.proc_fail_nomatch_title, R.string.proc_fail_nomatch_text, listOf(R.string.proc_tip_fov, R.string.proc_tip_focal, R.string.proc_tip_focus))
            } else {
                FailureAdvice(R.string.proc_fail_few_title, null, fewTips)
            }
        SolveFailure.TOO_FEW_STARS, SolveFailure.EMPTY -> FailureAdvice(R.string.proc_fail_few_title, null, fewTips)
        SolveFailure.OVEREXPOSED -> FailureAdvice(R.string.proc_fail_bright_title, null, listOf(R.string.proc_tip_exposure, R.string.proc_tip_light))
        else -> FailureAdvice(null, null, listOf(R.string.proc_tip_stars, R.string.proc_tip_light, R.string.proc_tip_focal, R.string.proc_tip_focus))
    }
}
