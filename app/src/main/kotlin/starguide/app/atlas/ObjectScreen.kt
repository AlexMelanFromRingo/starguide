package starguide.app.atlas

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import starguide.app.journal.quickMarkShot
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.delay
import starguide.app.R
import starguide.app.camera.exposureText
import starguide.app.data.CameraLenses
import starguide.app.journal.decText
import starguide.app.journal.durationText
import starguide.app.journal.entryTitle
import starguide.app.journal.raText
import starguide.app.ui.AppIcons
import starguide.app.ui.CaptureRoute
import starguide.app.ui.EntryRoute
import starguide.app.ui.Fmt
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.NewEntryRoute
import starguide.app.ui.ObjectRoute
import starguide.app.ui.SkyRoute
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.WarningText
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.KeyValue
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.Tag
import starguide.app.ui.currentLocale
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.i18n.Lang
import starguide.core.journal.JournalEntry
import starguide.core.plan.Moon
import java.time.Instant
import kotlin.math.roundToInt

/** Карточка объекта атласа (DSO, планета, Луна, созвездие, звезда). */
@Composable
fun ObjectScreen(nav: Nav, id: String, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: ObjectViewModel = viewModel {
        ObjectViewModel(
            id = id,
            catalog = container.catalog,
            settings = container.settings.settings,
            journal = container.journal.entries,
            clock = container.clock,
            lenses = { CameraLenses.lenses(container.cameraHardware.read()) },
        )
    }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val locale = currentLocale()
    LaunchedEffect(locale) { vm.onLanguage(Lang.fromTag(locale.language)) }
    LaunchedEffect(vm) {
        while (true) {
            delay(60_000)
            vm.refreshNow()
        }
    }
    val fmt = rememberFmt(ui.zone)
    val item = ui.item
    val c = LocalNightColors.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }
    val marked = stringResource(R.string.atlas_marked)
    val editLabel = stringResource(R.string.atlas_marked_edit)
    val markFailed = stringResource(R.string.journal_save_failed, stringResource(R.string.journal_file_error))

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            SubTopBar(item?.title ?: stringResource(R.string.atlas_object), onBack = nav::back)
            if (item == null) {
                EmptyState(
                    title = stringResource(R.string.atlas_unknown_title),
                    text = stringResource(R.string.atlas_unknown_text, id),
                    modifier = Modifier.padding(16.dp).testTag("object_unknown"),
                )
                return@Column
            }
            LazyColumn(
                Modifier.fillMaxSize().testTag("object_screen"),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "header") { Header(item, ui, fmt) { nav.to(ObjectRoute(it)) } }
                item(key = "actions") {
                    Actions(
                        onPoint = { nav.tab(SkyRoute(item.id)) },
                        onShoot = { nav.tab(CaptureRoute(item.id)) },
                        onMark = {
                            scope.launch {
                                val id = runCatching {
                                    quickMarkShot(container.journal, container.settings.settings.value, container.clock, container.catalog, item.id)
                                }.getOrNull()
                                if (id == null) {
                                    snackbar.showSnackbar(markFailed)
                                } else if (snackbar.showSnackbar(marked, actionLabel = editLabel, duration = SnackbarDuration.Long) == SnackbarResult.ActionPerformed) {
                                    nav.to(NewEntryRoute(editId = id))
                                }
                            }
                        },
                    )
                }
                if (item.kind == AtlasKind.SUN) {
                    item(key = "sun") { Panel(border = LocalNightColors.current.error) { WarningText(stringResource(R.string.atlas_sun_warning), error = true) } }
                }
                val description = item.dso?.description.orEmpty()
                if (description.isNotBlank()) {
                    item(key = "about") {
                        Panel {
                            Text(stringResource(R.string.atlas_about), style = MaterialTheme.typography.titleMedium)
                            Text(description, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
                if (ui.place == null) {
                    item(key = "place") {
                        EmptyState(
                            title = stringResource(R.string.atlas_place_title),
                            text = stringResource(R.string.atlas_place_text_card),
                            action = stringResource(R.string.atlas_place_action),
                            onAction = onPlace,
                            modifier = Modifier.testTag("object_place_hint"),
                        )
                    }
                } else {
                    item(key = "tonight") { TonightPanel(ui, fmt) }
                }
                item(key = "lens") { LensPanel(item, ui.lens) }
                if (ui.place != null && item.kind != AtlasKind.MOON && item.kind != AtlasKind.SUN) {
                    item(key = "best_nights") { BestNightsPanel(ui.bestNights, fmt) }
                }
                if (item.kind == AtlasKind.CONSTELLATION) {
                    item(key = "con_dsos") {
                        ObjectList(stringResource(R.string.atlas_con_dsos), ui.conDsos, fmt, stringResource(R.string.atlas_con_no_dsos)) { nav.to(ObjectRoute(it)) }
                    }
                    if (ui.conStars.isNotEmpty()) {
                        item(key = "con_stars") { ObjectList(stringResource(R.string.atlas_con_stars), ui.conStars, fmt, null) { nav.to(ObjectRoute(it)) } }
                    }
                }
                item(key = "journal") { JournalPanel(ui.entries, fmt) { nav.to(EntryRoute(it)) } }
            }
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(16.dp)) { data ->
            Snackbar(data, containerColor = c.panel, contentColor = c.ink, actionColor = c.accent, modifier = Modifier.testTag("object_snackbar"))
        }
    }
}

@Composable
private fun Header(item: AtlasItem, ui: ObjectUi, fmt: Fmt, onOpen: (String) -> Unit) {
    val c = LocalNightColors.current
    val container = LocalAppContainer.current
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                listOfNotNull(item.designation, typeText(item)).joinToString(" · "),
                style = MaterialTheme.typography.titleMedium,
                color = c.dim,
                modifier = Modifier.weight(1f).testTag("object_subtitle"),
            )
            if (ui.entries.isNotEmpty()) Tag(stringResource(R.string.atlas_shot), c.good, Modifier.testTag("object_shot"))
        }
        Column(Modifier.padding(top = 6.dp)) {
            val conAbbr = item.dso?.con ?: item.star?.con
            val con = conAbbr?.let { container.catalog.constellation(it) }
            if (con != null) {
                KeyValue(
                    stringResource(R.string.atlas_k_constellation), con.name,
                    Modifier
                        .heightIn(min = 48.dp)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.atlas_open_card)) { onOpen(con.id) }
                        .testTag("object_constellation"),
                    valueColor = c.accent,
                )
            }
            (ui.position?.mag ?: item.catalogMag)?.let { KeyValue(stringResource(R.string.atlas_k_mag), signedNum(fmt.num(it, 1))) }
            sizeText(item, ui, fmt)?.let { KeyValue(stringResource(R.string.atlas_k_size), it) }
            ui.position?.illumination?.let { KeyValue(stringResource(R.string.atlas_k_illum), stringResource(R.string.atlas_percent, (it * 100).roundToInt().toString())) }
            ui.position?.moonPhaseDeg?.let { KeyValue(stringResource(R.string.atlas_k_phase), Moon.phaseName(it)) }
            item.raDec?.takeIf { item.kind != AtlasKind.CONSTELLATION }?.let { (ra, dec) ->
                KeyValue(stringResource(R.string.atlas_k_coords), raText(ra) + "\n" + decText(dec))
            }
            item.dso?.difficulty?.let { d ->
                val text = when (d) {
                    1 -> R.string.atlas_diff_1
                    2 -> R.string.atlas_diff_2
                    else -> R.string.atlas_diff_3
                }
                KeyValue(stringResource(R.string.atlas_k_difficulty), stringResource(text))
            }
        }
    }
}

@Composable
private fun sizeText(item: AtlasItem, ui: ObjectUi, fmt: Fmt): String? {
    item.dso?.let { d ->
        val maj = d.sizeMajArcmin ?: return null
        val min = d.sizeMinArcmin
        fun n(x: Double) = if (x >= 10) x.roundToInt().toString() else fmt.num(x, 1)
        return if (min != null && min > 0 && kotlin.math.abs(min - maj) > 1e-6) stringResource(R.string.atlas_size_two, n(maj), n(min)) else stringResource(R.string.atlas_size_one, n(maj))
    }
    if (item.kind == AtlasKind.CONSTELLATION) return ui.extentDeg?.let { stringResource(R.string.atlas_size_deg, it.roundToInt().toString()) }
    return null
}

@Composable
private fun Actions(onPoint: () -> Unit, onShoot: () -> Unit, onMark: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(stringResource(R.string.atlas_point), onPoint, Modifier.weight(1f).heightIn(min = 48.dp).testTag("object_point"))
            SecondaryButton(stringResource(R.string.atlas_shoot), onShoot, Modifier.weight(1f).heightIn(min = 48.dp).testTag("object_shoot"))
        }
        SecondaryButton(stringResource(R.string.atlas_mark_shot), onMark, Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("object_mark"))
    }
}

@Composable
private fun TonightPanel(ui: ObjectUi, fmt: Fmt) {
    val c = LocalNightColors.current
    val directions = directionNames()
    val t = ui.tonight
    Panel(Modifier.testTag("object_tonight")) {
        val date = t?.night?.eveningDate ?: ui.now.atZone(ui.zone).toLocalDate()
        Text(stringResource(R.string.atlas_tonight, fmt.weekdayDay(date)), style = MaterialTheme.typography.titleMedium)
        Column(Modifier.padding(top = 6.dp)) {
            val pos = ui.position
            if (pos?.altDeg != null) {
                KeyValue(
                    stringResource(R.string.atlas_k_now),
                    if (pos.altDeg >= 0) stringResource(R.string.atlas_alt_dir, degText(pos.altDeg), directionOf(pos.azDeg ?: Double.NaN, directions))
                    else stringResource(R.string.atlas_below_horizon),
                )
            }
            if (t != null) TonightDetails(t, fmt, directions)
            else if (ui.tonightLoading) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), color = c.accent)
        }
        if (t != null) {
            Text(stringResource(R.string.atlas_chart_title), style = MaterialTheme.typography.titleSmall, color = c.dim, modifier = Modifier.padding(top = 12.dp, bottom = 6.dp))
            AltitudeChart(
                curve = t.vis.curve,
                night = t.night,
                moonCurve = t.moonCurve,
                zone = ui.zone,
                sunCurve = t.sunCurve,
                now = ui.now,
                best = t.vis.best,
            )
        }
    }
}

@Composable
private fun TonightDetails(t: ObjectTonight, fmt: Fmt, directions: List<String>) {
    val c = LocalNightColors.current
    val v = t.vis
    if (v.rise != null || v.transit != null || v.set != null) {
        v.rise?.let { KeyValue(stringResource(R.string.atlas_k_rise), fmt.time(it)) }
        v.transit?.let { KeyValue(stringResource(R.string.atlas_k_transit), fmt.time(it) + " · " + degText(altAt(v.curve, it)) + "°") }
        v.set?.let { KeyValue(stringResource(R.string.atlas_k_set), fmt.time(it)) }
    } else {
        val up = v.curve.isNotEmpty() && v.curve.all { it.second >= 0 }
        Muted(stringResource(if (up) R.string.atlas_up_all_night else R.string.atlas_down_all_night), Modifier.padding(vertical = 3.dp))
    }
    val minAlt = AtlasViewModel.MIN_ALT_DEG.roundToInt().toString()
    val ws = v.windowStart
    val we = v.windowEnd
    if (ws != null && we != null) {
        KeyValue(stringResource(R.string.atlas_k_window), stringResource(R.string.atlas_time_range, fmt.time(ws), fmt.time(we)), valueColor = c.good)
        Muted(stringResource(R.string.atlas_window_note, minAlt))
        v.best?.let {
            KeyValue(
                stringResource(R.string.atlas_k_best),
                stringResource(R.string.atlas_best_value, fmt.time(it), degText(v.bestAltDeg), directionOf(v.bestAzDeg, directions)),
                valueColor = c.accent,
            )
            Muted(stringResource(R.string.atlas_best_note))
        }
    } else {
        Text(stringResource(R.string.atlas_no_window, minAlt), color = c.mid, modifier = Modifier.padding(vertical = 3.dp))
    }
    v.moonSeparationDeg?.let { sep ->
        KeyValue(stringResource(R.string.atlas_k_moon), stringResource(R.string.atlas_moon_value, sep.roundToInt().toString(), (t.moonIllumination * 100).roundToInt().toString()))
    }
    val ds = t.night.darkStart
    val de = t.night.darkEnd
    KeyValue(
        stringResource(R.string.atlas_k_darkness),
        if (ds != null && de != null) stringResource(R.string.atlas_time_range, fmt.time(ds), fmt.time(de)) else t.night.kind.description,
    )
}

@Composable
private fun LensPanel(item: AtlasItem, advice: LensAdvice?) {
    val c = LocalNightColors.current
    Panel(Modifier.testTag("object_lens")) {
        Text(stringResource(R.string.atlas_lens_title), style = MaterialTheme.typography.titleMedium)
        if (advice == null) CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), color = c.accent)
        else Column(Modifier.padding(top = 6.dp)) {
            KeyValue(stringResource(R.string.atlas_k_lens), advice.lens.label)
            val plan = advice.plan
            if (plan != null) {
                KeyValue(stringResource(R.string.atlas_k_exposure), exposureText(plan.recommendedS), valueColor = c.accent)
                KeyValue(stringResource(R.string.atlas_k_iso), plan.iso.toString())
                KeyValue(stringResource(R.string.atlas_k_frames), stringResource(R.string.atlas_frames_value, plan.frames, durationText(plan.totalS)))
                KeyValue(stringResource(R.string.atlas_k_npf), exposureText(plan.npfStrictS))
                KeyValue(stringResource(R.string.atlas_k_sky), stringResource(R.string.atlas_sky_value, advice.bortle, advice.sky.displayName))
                Muted(stringResource(R.string.atlas_plan_note), Modifier.padding(top = 4.dp))
            } else if (item.kind == AtlasKind.MOON) {
                Muted(stringResource(R.string.atlas_moon_hint), Modifier.padding(top = 4.dp))
            }
            advice.framing?.let { f ->
                Text(f.verdict, color = if (f.fits) c.good else c.mid, modifier = Modifier.padding(top = 8.dp).testTag("object_framing"))
            }
            plan?.tips?.take(3)?.forEach { tip -> Muted("• $tip", Modifier.padding(top = 4.dp)) }
        }
    }
}

@Composable
private fun BestNightsPanel(result: BestNightsResult?, fmt: Fmt) {
    val c = LocalNightColors.current
    Panel(Modifier.testTag("object_best_nights")) {
        Text(stringResource(R.string.atlas_best_nights), style = MaterialTheme.typography.titleMedium)
        if (result == null) {
            Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = c.accent, strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
                Muted(stringResource(R.string.atlas_best_nights_loading))
            }
        } else {
            Muted(stringResource(R.string.atlas_best_nights_note, degText(result.minAltDeg)), Modifier.padding(top = 2.dp))
            if (result.lowered) Muted(stringResource(R.string.atlas_best_nights_lowered, degText(result.culminationDeg)), Modifier.padding(top = 2.dp))
            Spacer(Modifier.size(6.dp))
            if (result.nights.isEmpty()) {
                Text(stringResource(R.string.atlas_best_nights_none), color = c.mid)
            } else {
                result.nights.forEach { n ->
                    KeyValue(
                        fmt.weekdayDay(n.evening),
                        stringResource(R.string.atlas_best_night_value, fmt.time(n.start), fmt.time(n.end), degText(n.maxAltDeg)),
                        valueColor = c.good,
                    )
                }
            }
        }
    }
}

@Composable
private fun ObjectList(title: String, items: List<AtlasItem>, fmt: Fmt, emptyText: String?, onOpen: (String) -> Unit) {
    val c = LocalNightColors.current
    Panel(padding = PaddingValues(top = 14.dp, bottom = 6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 14.dp))
        if (items.isEmpty() && emptyText != null) Muted(emptyText, Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        items.forEachIndexed { i, it ->
            if (i > 0) HorizontalDivider(color = c.line, modifier = Modifier.padding(horizontal = 14.dp))
            LinkRow(
                title = it.title,
                detail = listOfNotNull(it.designation, typeText(it), it.catalogMag?.let { m -> magText(m, fmt) }).joinToString(" · "),
                tag = "object_link_${it.id}",
            ) { onOpen(it.id) }
        }
    }
}

@Composable
private fun JournalPanel(entries: List<JournalEntry>, fmt: Fmt, onOpen: (String) -> Unit) {
    val c = LocalNightColors.current
    Panel(padding = PaddingValues(top = 14.dp, bottom = 6.dp), modifier = Modifier.testTag("object_journal")) {
        Text(stringResource(R.string.atlas_journal), style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 14.dp))
        if (entries.isEmpty()) Muted(stringResource(R.string.atlas_journal_none), Modifier.padding(horizontal = 14.dp, vertical = 6.dp))
        entries.forEachIndexed { i, e ->
            if (i > 0) HorizontalDivider(color = c.line, modifier = Modifier.padding(horizontal = 14.dp))
            LinkRow(entryTitle(e), fmt.dateTime(Instant.ofEpochMilli(e.observedAt)), "object_entry_${e.id}") { onOpen(e.id) }
        }
    }
}

@Composable
private fun LinkRow(title: String, detail: String, tag: String, onClick: () -> Unit) {
    val c = LocalNightColors.current
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail.isNotBlank()) Muted(detail, maxLines = 1)
        }
        Icon(AppIcons.Chevron, null, Modifier.size(20.dp), tint = c.dim)
    }
}

private fun signedNum(s: String) = if (s.startsWith("-")) "−" + s.drop(1) else s
