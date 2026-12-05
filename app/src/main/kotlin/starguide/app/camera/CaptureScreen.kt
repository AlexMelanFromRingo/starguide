package starguide.app.camera

import android.Manifest
import android.app.Activity
import android.graphics.SurfaceTexture
import android.text.format.Formatter
import android.view.Surface
import android.view.TextureView
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import starguide.app.R
import starguide.app.settings.AppSlider
import starguide.app.settings.SwitchRow
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.SolveRoute
import starguide.app.ui.StackRoute
import starguide.app.ui.components.EmptyState
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.SectionTitle
import starguide.app.ui.components.rememberPermissions
import starguide.app.ui.theme.HugeNumber
import starguide.app.ui.theme.LocalNightColors
import starguide.core.optics.ExposureAdvisor
import kotlin.math.roundToInt

private val ISO_STEPS = listOf(50, 100, 200, 400, 800, 1600, 3200, 6400, 12800)
private val DELAYS = listOf(0, 2, 5, 10)
private val DARKS = listOf(0, 5, 10, 20)

@Composable
fun CaptureScreen(nav: Nav, targetId: String?) {
    val container = LocalAppContainer.current
    val context = LocalContext.current
    val vm: CaptureViewModel = viewModel { CaptureViewModel(container, targetId, container.sessionsDir) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val cam by vm.camera.state.collectAsStateWithLifecycle()
    val c = LocalNightColors.current
    val perm = rememberPermissions(Manifest.permission.CAMERA)
    val running = ui.series is SeriesState.Running
    val live = ui.series as? SeriesState.Live
    val busy = running || live != null || ui.series is SeriesState.AwaitDarks
    var stopDialog by rememberSaveable { mutableStateOf(false) }
    var liveDialog by rememberSaveable { mutableStateOf(false) }

    // во время съёмки нижней панели нет: случайное касание не уводит с экрана
    DisposableEffect(busy) {
        container.uiBusy.value = busy
        onDispose { container.uiBusy.value = false }
    }
    // «Назад» во время серии или живого сложения — только через подтверждение
    BackHandler(enabled = running) { stopDialog = true }
    BackHandler(enabled = live != null && !live.live.saving) { liveDialog = true }

    // экран не гаснет; во время серии — притушен
    val view = LocalView.current
    DisposableEffect(running) {
        view.keepScreenOn = true
        val w = (context as? Activity)?.window
        w?.attributes = w?.attributes?.apply { screenBrightness = if (running) 0.05f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        onDispose {
            view.keepScreenOn = false
            w?.attributes = w?.attributes?.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }

    Box(Modifier.fillMaxSize().testTag("capture")) {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
            Text(stringResource(R.string.cap_title), style = MaterialTheme.typography.headlineSmall)
            ui.target?.let { Muted(stringResource(R.string.cap_target, it.title)) }
            if (!ui.loading && ui.lens?.supportsManual != true) AltPath(nav, primary = true)
            if (!perm.granted) {
                EmptyState(stringResource(R.string.cap_title), stringResource(R.string.cap_need_camera), stringResource(R.string.action_allow), perm::request, Modifier.padding(top = 10.dp))
            } else if (ui.lens != null) {
                Box(Modifier.padding(top = 10.dp).fillMaxWidth(0.75f).aspectRatio(3f / 4f).align(Alignment.CenterHorizontally).background(Color.Black)) {
                    AndroidView(factory = { ctx ->
                        TextureView(ctx).apply {
                            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                                    st.setDefaultBufferSize(1440, 1080)
                                    vm.onSurface(Surface(st))
                                }
                                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
                                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean { vm.onSurface(null); return true }
                                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
                            }
                        }
                    }, modifier = Modifier.fillMaxSize(), update = { v -> starguide.app.sky.applyRedPreview(v, c.red) })
                    when (val s = cam) {
                        is CamState.Opening -> CircularProgressIndicator(Modifier.align(Alignment.Center), color = c.accent)
                        is CamState.Error -> Text(stringResource(R.string.cap_error, s.message), Modifier.align(Alignment.Center).padding(12.dp), color = c.bad)
                        else -> {}
                    }
                    // красный монохром как в «Небе»; без RenderEffect (Android 10–11) — плотная тёмно-красная вуаль
                    if (c.red && starguide.app.sky.redPreviewNeedsOverlay) Box(Modifier.fillMaxSize().background(Color(0xD9300000)))
                }
                if ((cam as? CamState.Ready)?.zoomFallback == true) Muted(stringResource(R.string.cap_zoom_fallback), Modifier.padding(top = 6.dp))
                Settings(vm, ui)
                val lowSpace = ui.freeBytes < 2_000_000_000L
                if (lowSpace) Text(stringResource(R.string.cap_space_low, Formatter.formatShortFileSize(context, ui.freeBytes)), color = c.mid, modifier = Modifier.padding(top = 8.dp))
                // копии RAW прошлых серий: при нехватке места или больше 500 МБ — предложить удалить
                if (ui.rawCopiesBytes > starguide.app.data.SessionStore.WARN_BYTES || (lowSpace && ui.rawCopiesBytes > 0)) {
                    starguide.app.ui.components.RawCopiesRow(ui.rawCopiesBytes, vm::deleteRawCopies, Modifier.padding(top = 6.dp))
                }
                Muted(stringResource(R.string.cap_tripod), Modifier.padding(top = 8.dp))
                val isLive = ui.settings?.mode == CaptureMode.LIVE
                PrimaryButton(
                    stringResource(if (isLive) R.string.cap_live_start else R.string.cap_start),
                    { if (isLive) vm.startLive() else vm.start(null) },
                    Modifier.padding(top = 8.dp).fillMaxWidth().testTag(if (isLive) "startLive" else "startSeries"),
                    enabled = cam is CamState.Ready && ui.lens?.supportsManual == true,
                )
            }
            when (val s = ui.series) {
                is SeriesState.Done -> Panel(Modifier.padding(top = 12.dp), border = c.good) {
                    val n = s.info.frames.count { !it.dark }
                    Text(stringResource(if (s.cancelled) R.string.cap_cancelled else R.string.cap_done, n), fontWeight = FontWeight.Bold)
                    if (s.journalFailed) Text(stringResource(R.string.cap_journal_failed), Modifier.padding(top = 6.dp), color = c.mid)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(stringResource(R.string.cap_stack), { nav.to(StackRoute(s.info.id)) }, enabled = n >= 2)
                        val first = s.info.frames.firstOrNull { !it.dark }
                        SecondaryButton(stringResource(R.string.cap_solve), { nav.to(SolveRoute(first?.jpegUri ?: first?.dngUri)) }, enabled = first != null)
                    }
                }
                is SeriesState.LiveDone -> Panel(Modifier.padding(top = 12.dp), border = c.good) {
                    Text(stringResource(R.string.cap_live_done, s.frames, exposureText(s.exposureS)), fontWeight = FontWeight.Bold)
                    if (s.journalFailed) Text(stringResource(R.string.cap_journal_failed), Modifier.padding(top = 6.dp), color = c.mid)
                    Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrimaryButton(stringResource(R.string.cap_solve), { nav.to(SolveRoute(s.jpegUri)) }, enabled = s.jpegUri != null)
                        SecondaryButton(stringResource(R.string.tab_journal), { nav.tab(starguide.app.ui.JournalRoute) })
                    }
                }
                is SeriesState.Failed -> Text(
                    if (s.message == CaptureViewModel.NOTHING_STACKED) stringResource(R.string.cap_live_nothing) else stringResource(R.string.cap_error, s.message),
                    Modifier.padding(top = 12.dp), color = c.bad,
                )
                else -> {}
            }
            if (ui.lens?.supportsManual != false) AltPath(nav, primary = false)
        }
        if (running) RunningOverlay(cam, vm::cancel)
        if (live != null) LiveOverlay(live.live, onSave = { vm.stopLive(true) }, onDiscard = { vm.stopLive(false) })
        if (stopDialog && running) {
            AlertDialog(
                onDismissRequest = { stopDialog = false }, containerColor = c.panel,
                title = { Text(stringResource(R.string.plat_stop_series_title)) },
                text = { Text(stringResource(R.string.plat_stop_series_text)) },
                confirmButton = {
                    TextButton(onClick = { stopDialog = false; vm.cancel() }, Modifier.testTag("confirmStopSeries")) { Text(stringResource(R.string.cap_cancel), color = c.accent) }
                },
                dismissButton = { TextButton(onClick = { stopDialog = false }) { Text(stringResource(R.string.plat_keep_shooting), color = c.dim) } },
            )
        }
        if (liveDialog && live != null && !live.live.saving) {
            AlertDialog(
                onDismissRequest = { liveDialog = false }, containerColor = c.panel,
                title = { Text(stringResource(R.string.plat_live_stop_title)) },
                text = { Text(stringResource(R.string.plat_live_stop_text)) },
                confirmButton = {
                    TextButton(onClick = { liveDialog = false; vm.stopLive(true) }) { Text(stringResource(R.string.action_save), color = c.accent) }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = { liveDialog = false; vm.stopLive(false) }) { Text(stringResource(R.string.cap_live_discard), color = c.bad) }
                        TextButton(onClick = { liveDialog = false }) { Text(stringResource(R.string.plat_keep_shooting), color = c.dim) }
                    }
                },
            )
        }
        (ui.series as? SeriesState.AwaitDarks)?.let {
            AlertDialog(
                onDismissRequest = {}, containerColor = c.panel,
                title = { Text(stringResource(R.string.cap_cover_title)) },
                text = { Text(stringResource(R.string.cap_cover_text)) },
                confirmButton = { TextButton(onClick = vm::captureDarks) { Text(stringResource(R.string.cap_continue), color = c.accent) } },
                dismissButton = { TextButton(onClick = vm::skipDarks) { Text(stringResource(R.string.cap_skip_darks), color = c.dim) } },
            )
        }
    }
}

@Composable
private fun Settings(vm: CaptureViewModel, ui: CaptureUi) {
    val s = ui.settings ?: return
    val lens = ui.lens ?: return
    val c = LocalNightColors.current
    SectionTitle(stringResource(R.string.cap_lens))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (l in ui.lenses) Chip(l.label.substringBefore(" · ") + " · " + stringResource(R.string.sky_lens_mm, l.equiv35mm.roundToInt().toString()), l.id == lens.id) { vm.selectLens(l) }
    }
    if (!lens.supportsManual) {
        // без ручного режима настройки живого режима и серии ни на что не влияют: «Старт» всё равно недоступен
        Text(stringResource(R.string.cap_lens_no_manual), color = c.mid, modifier = Modifier.padding(top = 4.dp))
        return
    }
    if (lens.supportsManual) {
        Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(stringResource(R.string.cap_mode_live), s.mode == CaptureMode.LIVE) { vm.update { it.copy(mode = CaptureMode.LIVE, raw = lens.supportsRaw, jpeg = !lens.supportsRaw) } }
            Chip(stringResource(R.string.cap_mode_series), s.mode == CaptureMode.SERIES) { vm.update { it.copy(mode = CaptureMode.SERIES, jpeg = true) } }
        }
        if (s.mode == CaptureMode.LIVE) Muted(stringResource(R.string.cap_live_hint), Modifier.padding(top = 4.dp))
    }
    Panel(Modifier.padding(top = 10.dp)) {
        SecondaryButton(stringResource(R.string.cap_recommend), vm::recommend)
        ui.plan?.let { p -> Muted(stringResource(R.string.cap_recommend_done, exposureText(p.npfStrictS), p.tips.firstOrNull() ?: ""), Modifier.padding(top = 6.dp)) }
        // выдержка — стандартные ступени в пределах камеры
        val steps = (ExposureAdvisor.STANDARD_STEPS + listOf(1.0 / 4, 1.0 / 8, 1.0 / 15, 1.0 / 30, 1.0 / 60, 1.0 / 125, 1.0 / 250, 1.0 / 500))
            .filter { it in lens.exposureMinS..lens.exposureMaxS }.distinct().sorted().ifEmpty { listOf(lens.exposureMaxS) }
        val idx = steps.indexOfFirst { it >= s.exposureS - 1e-6 }.let { if (it < 0) steps.lastIndex else it }
        Text(stringResource(R.string.cap_exposure, exposureText(s.exposureS)), Modifier.padding(top = 10.dp))
        AppSlider(idx.toFloat(), 0f..steps.lastIndex.coerceAtLeast(1).toFloat(), (steps.size - 2).coerceAtLeast(0), { i -> vm.update { it.copy(exposureS = steps[i.roundToInt().coerceIn(0, steps.lastIndex)]) } }, {})
        if (lens.exposureMaxS < (ui.plan?.npfStrictS ?: 0.0)) Text(stringResource(R.string.cap_exposure_limited, exposureText(lens.exposureMaxS)), color = c.mid)
        Text(stringResource(R.string.cap_iso))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (iso in ISO_STEPS.filter { it in lens.isoMin..lens.isoMax }) Chip("$iso", iso == s.iso) { vm.update { it.copy(iso = iso) } }
        }
        val total = s.exposureS * s.frames
        val series = s.mode == CaptureMode.SERIES
        if (series) Text(stringResource(R.string.cap_frames, s.frames, formatDuration(total)), Modifier.padding(top = 8.dp))
        if (series) {
        AppSlider(s.frames.toFloat(), 1f..300f, 0, { v -> vm.update { it.copy(frames = v.roundToInt().coerceIn(1, 300)) } }, {})
        Text(stringResource(R.string.cap_interval, exposureText(s.intervalS)))
        AppSlider(s.intervalS.toFloat(), 0f..30f, 29, { v -> vm.update { it.copy(intervalS = v.roundToInt().toDouble()) } }, {})
        Text(stringResource(R.string.cap_delay))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (d in DELAYS) Chip("${d}s", d == s.delayS) { vm.update { it.copy(delayS = d) } } }
        Text(stringResource(R.string.cap_format), Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (lens.supportsRaw) {
                Chip(stringResource(R.string.cap_format_raw), s.raw && !s.jpeg) { vm.update { it.copy(raw = true, jpeg = false) } }
                Chip(stringResource(R.string.cap_format_both), s.raw && s.jpeg) { vm.update { it.copy(raw = true, jpeg = true) } }
            }
            Chip(stringResource(R.string.cap_format_jpeg), !s.raw && s.jpeg) { vm.update { it.copy(raw = false, jpeg = true) } }
        }
        Text(stringResource(R.string.cap_darks, s.darkFrames), Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { for (d in DARKS) Chip("$d", d == s.darkFrames) { vm.update { it.copy(darkFrames = d) } } }
        }
        SwitchRow(stringResource(R.string.cap_focus_inf), null, s.focusInfinity && !s.afLock, Modifier.padding(top = 8.dp)) { on -> vm.update { it.copy(focusInfinity = on, afLock = false) } }
        Muted(stringResource(R.string.cap_af_hint))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton(stringResource(R.string.cap_af_lock), vm::lockFocus, enabled = ui.focusLock != FocusLockState.RUNNING)
            when (ui.focusLock) {
                FocusLockState.RUNNING -> CircularProgressIndicator(color = c.accent)
                FocusLockState.LOCKED -> Text(stringResource(R.string.cap_af_locked), color = c.good)
                FocusLockState.FAILED -> Text(stringResource(R.string.cap_af_failed), color = c.mid)
                FocusLockState.NONE -> {}
            }
        }
        if (!s.focusInfinity) {
            val d = s.focusDiopters ?: 0f
            Text(stringResource(R.string.cap_focus_manual, String.format("%.2f D", d)))
            AppSlider(d, 0f..2f, 0, { v -> vm.update { it.copy(focusDiopters = v) } }, {})
        }
    }
}

@Composable
private fun AltPath(nav: Nav, primary: Boolean) {
    val c = LocalNightColors.current
    SectionTitle(stringResource(R.string.cap_alt_title))
    Panel(border = if (primary) c.accent else null) {
        Text(stringResource(R.string.cap_alt_text))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (primary) PrimaryButton(stringResource(R.string.cap_stack_gallery), { nav.to(StackRoute(null)) })
            else SecondaryButton(stringResource(R.string.cap_stack_gallery), { nav.to(StackRoute(null)) })
            SecondaryButton(stringResource(R.string.cap_solve_gallery), { nav.to(SolveRoute(null)) })
        }
    }
}

/** Затемнение во время съёмки забирает все касания: под ним — настройки, которых в темноте не видно. */
private fun Modifier.consumeAllPointerInput(): Modifier = pointerInput(Unit) {
    awaitPointerEventScope {
        while (true) awaitPointerEvent().changes.forEach { it.consume() }
    }
}

@Composable
private fun RunningOverlay(cam: CamState, onCancel: () -> Unit) {
    val c = LocalNightColors.current
    Box(Modifier.fillMaxSize().consumeAllPointerInput().background(Color.Black.copy(alpha = 0.92f)).testTag("runningOverlay"), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val s = cam as? CamState.Capturing
            if (s != null) {
                if (s.dark) Text(stringResource(R.string.cap_dark_label), color = c.dim)
                Text("${s.frame} / ${s.total}", style = HugeNumber, color = c.ink)
                Text(
                    when (s.phase) {
                        CamState.Phase.DELAY -> stringResource(R.string.cap_phase_delay, s.secondsLeft)
                        CamState.Phase.EXPOSING -> stringResource(R.string.cap_phase_exposing, s.frame, s.total)
                        CamState.Phase.SAVING -> stringResource(R.string.cap_phase_saving, s.frame, s.total)
                        CamState.Phase.WAITING -> stringResource(R.string.cap_phase_waiting, s.frame, s.total)
                    },
                    color = c.dim, fontSize = 16.sp,
                )
            } else {
                CircularProgressIndicator(color = c.accent)
            }
            SecondaryButton(stringResource(R.string.cap_cancel), onCancel, Modifier.testTag("stopSeries"))
        }
    }
}

@Composable
private fun LiveOverlay(live: LiveUi, onSave: () -> Unit, onDiscard: () -> Unit) {
    val c = LocalNightColors.current
    Box(Modifier.fillMaxSize().consumeAllPointerInput().background(Color.Black).statusBarsPadding().testTag("liveOverlay")) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val bmp = androidx.compose.runtime.remember(live.preview) {
                live.preview?.let { android.graphics.Bitmap.createBitmap(it, live.previewW, live.previewH, android.graphics.Bitmap.Config.ARGB_8888).asImageBitmap() }
            }
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (bmp != null) {
                    androidx.compose.foundation.Image(
                        bmp, null, Modifier.fillMaxSize(),
                        colorFilter = if (c.red) androidx.compose.ui.graphics.ColorFilter.tint(c.ink, androidx.compose.ui.graphics.BlendMode.Modulate) else null,
                    )
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = c.accent)
                        Muted(stringResource(R.string.cap_live_waiting), Modifier.padding(top = 8.dp))
                    }
                }
            }
            Text(stringResource(R.string.cap_live_stats, live.accepted, exposureText(live.exposureS), live.rejected), color = c.ink, fontSize = 16.sp, modifier = Modifier.testTag("liveStats"))
            live.lastReject?.let { Muted(stringResource(R.string.cap_live_last_reject, it)) }
            if (live.saving) {
                Muted(stringResource(R.string.cap_live_saving))
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(stringResource(R.string.cap_live_stop_save), onSave, Modifier.testTag("liveSave"))
                    SecondaryButton(stringResource(R.string.cap_live_discard), onDiscard)
                }
            }
        }
    }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalNightColors.current
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(text) },
        colors = FilterChipDefaults.filterChipColors(containerColor = c.panel, labelColor = c.ink, selectedContainerColor = c.accent, selectedLabelColor = c.onAccent),
    )
}

/** «12 мин 30 с» → компактно через выдержку/минуты. */
@Composable
private fun formatDuration(seconds: Double): String =
    if (seconds < 120) exposureText(seconds) else "${(seconds / 60).roundToInt()} min"
