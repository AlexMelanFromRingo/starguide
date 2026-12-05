package starguide.app.sky

import android.Manifest
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.foundation.layout.BoxScope
import androidx.activity.compose.BackHandler
import androidx.compose.material3.OutlinedIconButton
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.layout.boundsInParent
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import starguide.app.ui.AppIcons
import starguide.app.ui.components.Panel
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import starguide.app.R
import starguide.app.settings.AppSlider
import starguide.app.ui.CaptureRoute
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.components.Muted
import starguide.app.ui.components.PrimaryButton
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.WarningText
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.ui.components.startSafely
import starguide.app.ui.components.rememberPermissions
import starguide.app.ui.currentLocale
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.core.guide.Guidance
import starguide.core.guide.GuidanceState
import starguide.core.math.Spherical
import kotlin.math.abs
import kotlin.math.roundToInt
import starguide.core.text.truncateSafe

@Composable
fun SkyScreen(nav: Nav, targetId: String?, onPlace: () -> Unit) {
    val container = LocalAppContainer.current
    val vm: SkyViewModel = viewModel { SkyViewModel(container, container.orientation, targetId) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val live by vm.live.collectAsStateWithLifecycle()
    val snap by vm.snapshot.collectAsStateWithLifecycle()
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val c = LocalNightColors.current
    val context = LocalContext.current
    val density = LocalDensity.current.density
    val painter = remember(density) { SkyPainter(density) }
    val camPerm = rememberPermissions(Manifest.permission.CAMERA)
    val locale = currentLocale()
    val fmt = rememberFmt(settings.place?.zone() ?: java.time.ZoneId.systemDefault())
    var picker by rememberSaveable { mutableStateOf(false) }
    var calib by rememberSaveable { mutableStateOf(false) }
    var fovPanel by rememberSaveable { mutableStateOf(false) }
    var timePanel by rememberSaveable { mutableStateOf(false) }
    var more by rememberSaveable { mutableStateOf(false) }
    // нижняя граница подсказки и верх панели кнопок (px): подписи неба туда не рисуются
    var hudBottom by remember { mutableFloatStateOf(0f) }
    var controlsTop by remember { mutableFloatStateOf(Float.MAX_VALUE) }

    LaunchedEffect(targetId) { if (targetId != null && targetId != ui.target?.id) vm.setTarget(targetId) }
    LifecycleStartEffect(Unit) {
        vm.startSensors()
        onStopOrDispose { vm.stopSensors() }
    }
    val view = LocalView.current
    DisposableEffect(Unit) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }
    // Поворот дисплея: на Android 16 экраны ≥ 600 dp не держат портрет. Читается при смене конфигурации и через
    // DisplayListener (поворот на 180° конфигурацию не меняет); оси AR и масштаб превью считаются от него.
    val configuration = LocalConfiguration.current
    var displayRotation by remember { mutableIntStateOf(displayRotationDeg(view)) }
    DisposableEffect(view) {
        val dm = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayChanged(displayId: Int) {
                if (displayId == view.display?.displayId) displayRotation = displayRotationDeg(view)
            }
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
        }
        dm?.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
        onDispose { dm?.unregisterDisplayListener(listener) }
    }
    LaunchedEffect(configuration) { displayRotation = displayRotationDeg(view) }
    val landscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    LaunchedEffect(displayRotation, landscape) { vm.setDisplayRotation(displayRotation, landscape) }

    // вибрация и голос
    val voiceWords = VoiceWords(
        stringResource(R.string.sky_voice_left), stringResource(R.string.sky_voice_right), stringResource(R.string.sky_voice_up),
        stringResource(R.string.sky_voice_down), stringResource(R.string.sky_voice_on_target), stringResource(R.string.sky_voice_behind),
        stringResource(R.string.sky_voice_below),
    )
    val haptics by rememberUpdatedState(settings.haptics)
    val voiceOn by rememberUpdatedState(settings.voiceGuide)
    val voice = remember(settings.voiceGuide, locale) { if (settings.voiceGuide) VoiceGuide(context, locale) else null }
    DisposableEffect(voice) { onDispose { voice?.shutdown() } }
    // вернулись из установки голосовых данных — проверить язык снова
    androidx.lifecycle.compose.LifecycleResumeEffect(voice) {
        voice?.recheck()
        onPauseOrDispose { }
    }
    val guard = rememberBrightScreenGuard()
    LaunchedEffect(vm) {
        vm.events.collect { e ->
            when (e) {
                SkyEvent.EnteredTarget -> if (haptics) vibrate(context)
                is SkyEvent.Speak -> if (voiceOn) voice?.say(voiceWords.wordFor(e.guidance))
            }
        }
    }

    val directions = listOf(R.string.sky_dir_n, R.string.sky_dir_ne, R.string.sky_dir_e, R.string.sky_dir_se, R.string.sky_dir_s, R.string.sky_dir_sw, R.string.sky_dir_w, R.string.sky_dir_nw).map { stringResource(it) }
    val lensLabel = ui.frameLens?.let { stringResource(R.string.sky_lens_mm, it.equivMm.roundToInt().toString()) }
    val texts = remember(directions, lensLabel) { OverlayTexts(directions, lensLabel) }
    val showCamera = ui.mode == SkyMode.CAMERA && camPerm.granted

    Box(Modifier.fillMaxSize().background(Color.Black).testTag("sky")) {
        if (showCamera) CameraPreview(red = c.red, modifier = Modifier.fillMaxSize())
        Canvas(
            Modifier
                .fillMaxSize()
                .onSizeChanged { vm.setViewport(it.width.toFloat(), it.height.toFloat()) }
                .pointerInput(ui.sensorAvailable) {
                    if (!ui.sensorAvailable) detectDragGestures { ch, d -> ch.consume(); vm.drag(d.x, d.y) }
                },
        ) {
            val axes = live.axes
            val cam = live.cam
            if (axes != null && cam != null) {
                val reserved = listOf(
                    androidx.compose.ui.geometry.Rect(0f, 0f, size.width, hudBottom),
                    androidx.compose.ui.geometry.Rect(0f, controlsTop.coerceAtMost(size.height), size.width, size.height),
                )
                with(painter) {
                    draw(snap, axes, cam, c, texts, ui.target, live.targetEnu, live.guidance?.state, live.guidance?.arrowAngleRad, ui.frameLens, reserved = reserved)
                }
            }
        }

        // верхняя подсказка
        Column(
            Modifier.fillMaxWidth()
                .onGloballyPositioned { hudBottom = it.boundsInParent().bottom }
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.75f), Color.Transparent)))
                .statusBarsPadding()
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            val g = live.guidance
            val title = when {
                ui.needPlace -> stringResource(R.string.sky_need_place)
                ui.target == null -> stringResource(R.string.sky_no_target)
                g == null -> "…"
                else -> g.text
            }
            Text(title, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = if (g?.state == GuidanceState.ON_TARGET) c.good else c.ink, modifier = Modifier.testTag("guidance"))
            val lines = buildList {
                if (!ui.isLive) add(stringResource(R.string.sky_position_at, fmt.time(ui.time)))
                if (ui.targetBelow) add(ui.targetRise?.let { stringResource(R.string.sky_rises_at, fmt.time(it)) } ?: stringResource(R.string.sky_not_rising))
                ui.target?.let { t ->
                    live.targetEnu?.let { v ->
                        val aa = Spherical.altAz(v)
                        add(stringResource(R.string.sky_target_line, t.title, aa.altDeg.roundToInt().toString(), directionText(aa.azDeg, directions)))
                    }
                }
                live.axes?.let { a ->
                    val aa = a.altAz
                    add(stringResource(R.string.sky_camera_line, aa.altDeg.roundToInt().toString(), directionText(aa.azDeg, directions), aa.azDeg.roundToInt().toString()))
                }
                g?.level?.let { add(it) }
                if (!ui.sensorAvailable) add(stringResource(R.string.sky_no_sensor))
                if (ui.calibrated) add(stringResource(R.string.sky_calibrated, ui.calibrationSteps))
            }
            for (l in lines) Text(l, fontSize = 14.sp, color = c.ink.copy(alpha = 0.85f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            val compassHint = when {
                !ui.sensorAvailable || ui.calibrated -> null
                !ui.hasCompass -> stringResource(R.string.sky_no_compass)
                ui.compassWarning -> stringResource(R.string.sky_compass_warning)
                else -> null
            }
            compassHint?.let { h ->
                WarningText(
                    h, Modifier.padding(top = 2.dp).clickable(role = Role.Button, onClickLabel = stringResource(R.string.sky_calibrate)) { calib = true },
                    style = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), maxLines = 3,
                )
            }
            if (ui.needPlace) SecondaryButton(stringResource(R.string.settings_change_place), onPlace, Modifier.padding(top = 6.dp))
            // голос включён, но молчит: нет движка или голосовых данных для языка
            voice?.problem?.let { problem ->
                Row(Modifier.padding(top = 4.dp).testTag("voiceProblem"), verticalAlignment = Alignment.CenterVertically) {
                    WarningText(
                        stringResource(if (problem == VoiceProblem.NO_ENGINE) R.string.sky_voice_no_engine else R.string.sky_voice_no_data, locale.getDisplayLanguage(locale)),
                        Modifier.weight(1f), style = androidx.compose.ui.text.TextStyle(fontSize = 14.sp), maxLines = 3,
                    )
                    TextButton(onClick = {
                        guard.launch {
                            val install = android.content.Intent(android.speech.tts.TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA)
                                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                            context.startSafely(install)
                        }
                    }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.sky_voice_install), color = c.accent) }
                }
            }
            if (ui.mode == SkyMode.CAMERA && !camPerm.granted) {
                Muted(stringResource(R.string.sky_need_camera), Modifier.padding(top = 6.dp))
                PrimaryButton(stringResource(if (camPerm.permanentlyDenied) R.string.action_open_settings else R.string.action_allow), camPerm::request, Modifier.padding(top = 4.dp).testTag("skyAllowCamera"))
            }
        }

        // нижние элементы управления: одна строка главных действий, остальное — в «Ещё»
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .onGloballyPositioned { controlsTop = it.boundsInParent().top }
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.8f))))
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (fovPanel) FovCard(ui.fovScale, vm::setFovScale, onDismiss = { fovPanel = false })
            if (timePanel) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (ui.isLive) stringResource(R.string.sky_now) else stringResource(R.string.sky_position_at, fmt.time(ui.time)), color = c.ink, modifier = Modifier.weight(1f))
                    IconButton(onClick = { timePanel = false }) { Icon(AppIcons.Close, stringResource(R.string.action_close), tint = c.dim) }
                }
                AppSlider(ui.timeOffsetMin.toFloat(), -120f..720f, 0, { vm.setTimeOffsetMinutes((it / 10).roundToInt() * 10) }, {}, Modifier.testTag("timeSlider"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(stringResource(R.string.sky_now), { vm.setTimeOffsetMinutes(0) })
                    SecondaryButton(stringResource(R.string.sky_best_time), vm::jumpToBestTime, enabled = ui.target != null)
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                PrimaryButton(
                    ui.target?.title?.truncateSafe(22) ?: stringResource(R.string.sky_target), { picker = true },
                    Modifier.weight(1f).heightIn(min = 48.dp).testTag("pickTarget"), maxLines = 1,
                )
                if (ui.target != null) {
                    SecondaryButton(stringResource(R.string.sky_capture), { nav.tab(CaptureRoute(ui.target?.id)) }, Modifier.heightIn(min = 48.dp).testTag("skyShoot"), maxLines = 1)
                }
                OutlinedIconButton(
                    onClick = { more = true }, modifier = Modifier.size(48.dp).testTag("skyMore"),
                    border = androidx.compose.foundation.BorderStroke(1.dp, c.line),
                    colors = IconButtonDefaults.outlinedIconButtonColors(containerColor = c.panel, contentColor = c.ink),
                ) { Icon(AppIcons.More, stringResource(R.string.sky_more)) }
            }
        }

        if (more) {
            MoreSheet(
                ui, onDismiss = { more = false },
                onCalibrate = { calib = true }, onTime = { timePanel = !timePanel }, onFov = { fovPanel = true },
                onMode = { vm.setMode(if (ui.mode == SkyMode.CAMERA) SkyMode.MAP else SkyMode.CAMERA) },
                onLens = vm::setFrameLens,
            )
        }
    }
    if (picker) TargetPicker(vm, onDismiss = { picker = false })
    if (calib) CalibrationDialog(vm, ui, directions, onDismiss = { calib = false })
}

private class VoiceWords(val left: String, val right: String, val up: String, val down: String, val on: String, val behind: String, val below: String) {
    fun wordFor(g: Guidance): String = when (g.state) {
        GuidanceState.ON_TARGET -> on
        GuidanceState.BEHIND -> behind
        GuidanceState.BELOW_HORIZON -> below
        else -> if (abs(g.deltaAzDeg) >= abs(g.deltaAltDeg)) (if (g.deltaAzDeg > 0) right else left) else (if (g.deltaAltDeg > 0) up else down)
    }
}

private fun directionText(azDeg: Double, names: List<String>): String = names[((azDeg / 45.0).roundToInt() % 8 + 8) % 8]

private fun vibrate(context: android.content.Context) {
    val v: Vibrator? = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator else context.getSystemService(Vibrator::class.java)
    runCatching { v?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 70, 60, 70), -1)) }
}

@Composable
private fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    val c = LocalNightColors.current
    FilterChip(
        selected = selected, onClick = onClick, label = { Text(text) },
        colors = FilterChipDefaults.filterChipColors(containerColor = c.panel, labelColor = c.ink, selectedContainerColor = c.accent, selectedLabelColor = c.onAccent),
    )
}

@Composable
private fun TargetPicker(vm: SkyViewModel, onDismiss: () -> Unit) {
    val container = LocalAppContainer.current
    val c = LocalNightColors.current
    var q by rememberSaveable { mutableStateOf("") }
    val hits = remember(q) { if (q.isBlank()) emptyList() else container.catalog.search(q, 40) }
    val suggestions = remember { vm.brightObjects().filter { !it.id.startsWith("STAR:") }.take(8) }
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.panel,
        title = { Text(stringResource(R.string.sky_target)) },
        text = {
            Column {
                OutlinedTextField(q, { q = it }, Modifier.fillMaxWidth().testTag("targetSearch"), placeholder = { Text(stringResource(R.string.sky_search_hint)) }, singleLine = true)
                LazyColumn(Modifier.heightIn(max = 360.dp).padding(top = 8.dp)) {
                    if (q.isBlank()) {
                        item { Muted(stringResource(R.string.sky_suggested)) }
                        items(suggestions) { s -> PickRow(s.title) { vm.setTarget(s.id); onDismiss() } }
                    }
                    items(hits, key = { it.id }) { h -> PickRow(h.title + "  ·  " + h.id.removePrefix("CON:").removePrefix("BODY:").removePrefix("HIP:")) { vm.setTarget(h.id); onDismiss() } }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close), color = c.accent) } },
    )
}

@Composable
private fun PickRow(text: String, maxLines: Int = 1, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun CalibrationDialog(vm: SkyViewModel, ui: SkyUi, directions: List<String>, onDismiss: () -> Unit) {
    val c = LocalNightColors.current
    val list = remember { vm.calibrationCandidates().take(12) }
    var proposal by remember { mutableStateOf<CalibrationProposal?>(null) }
    val radius = SkyViewModel.CALIBRATION_RADIUS_DEG.roundToInt().toString()
    AlertDialog(
        onDismissRequest = onDismiss, containerColor = c.panel,
        title = { Text(stringResource(R.string.sky_calibrate_title)) },
        text = {
            Column {
                Muted(stringResource(R.string.sky_calibrate_text))
                if (!ui.isLive) WarningText(stringResource(R.string.sky_calibrate_live_only), Modifier.padding(top = 6.dp))
                if (list.isEmpty()) Text(stringResource(R.string.sky_calibrate_none_near, radius), Modifier.padding(top = 8.dp))
                LazyColumn(Modifier.heightIn(max = 320.dp).padding(top = 8.dp).testTag("calibrationList")) {
                    items(list) { cand ->
                        PickRow(stringResource(R.string.sky_calibrate_item, cand.title, cand.altDeg.roundToInt().toString(), directionText(cand.azDeg, directions), cand.offsetDeg.roundToInt().toString()), maxLines = 2) {
                            proposal = vm.proposeCalibration(cand)
                        }
                    }
                }
                if (ui.canUndoCalibration) {
                    TextButton(onClick = { vm.undoCalibration(); onDismiss() }, Modifier.heightIn(min = 48.dp).testTag("calibrationUndo")) {
                        Text(stringResource(R.string.sky_calibrate_undo), color = c.accent)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close), color = c.accent) } },
        dismissButton = { if (ui.calibrated) TextButton(onClick = { vm.resetCalibration(); onDismiss() }) { Text(stringResource(R.string.sky_calibrate_reset), color = c.ink) } },
    )
    proposal?.let { p ->
        val deg = if (p.deg < 0.95) String.format(currentLocale(), "%.1f", p.deg) else p.deg.roundToInt().toString()
        if (p.tooLarge) {
            AlertDialog(
                onDismissRequest = { proposal = null }, containerColor = c.panel,
                title = { Text(stringResource(R.string.sky_calibrate_too_large_title)) },
                text = { Text(stringResource(R.string.sky_calibrate_too_large_text, p.candidate.title, deg, SkyViewModel.MAX_CALIBRATION_DEG.roundToInt().toString())) },
                confirmButton = { TextButton(onClick = { proposal = null }) { Text(stringResource(R.string.action_ok), color = c.accent) } },
            )
        } else {
            AlertDialog(
                onDismissRequest = { proposal = null }, containerColor = c.panel,
                title = { Text(stringResource(R.string.sky_calibrate_confirm_title, deg)) },
                text = { Text(stringResource(R.string.sky_calibrate_confirm_text, p.candidate.title, deg)) },
                confirmButton = {
                    TextButton(onClick = { proposal = null; if (vm.applyCalibration(p)) onDismiss() }, Modifier.testTag("calibrationApply")) {
                        Text(stringResource(R.string.sky_calibrate_apply), color = c.accent)
                    }
                },
                dismissButton = { TextButton(onClick = { proposal = null }) { Text(stringResource(R.string.action_cancel), color = c.ink) } },
            )
        }
    }
}

/** Подстройка поля зрения — маленькая карточка внизу: небо и подписи остаются видны, чтобы совмещать их. */
@Composable
private fun FovCard(value: Double, onChange: (Double) -> Unit, onDismiss: () -> Unit) {
    val c = LocalNightColors.current
    var v by remember { mutableFloatStateOf(value.toFloat()) }
    Panel(Modifier.testTag("fovCard"), padding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sky_fov_title) + " ×" + String.format(currentLocale(), "%.2f", v), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            TextButton(onClick = { onChange(v.toDouble()); onDismiss() }, Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.action_ok), color = c.accent) }
        }
        Muted(stringResource(R.string.sky_fov_text), maxLines = 2)
        AppSlider(v, 0.8f..1.25f, 0, { v = it }, { onChange(v.toDouble()) })
    }
}

/**
 * «Ещё»: калибровка, время, карта/камера, поле зрения, рамка кадра. Нижний лист в том же окне, что и небо: отдельное
 * полноэкранное окно (ModalBottomSheet) в красном режиме показывало белые системные панели.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.MoreSheet(
    ui: SkyUi,
    onDismiss: () -> Unit,
    onCalibrate: () -> Unit,
    onTime: () -> Unit,
    onFov: () -> Unit,
    onMode: () -> Unit,
    onLens: (FrameLens?) -> Unit,
) {
    val c = LocalNightColors.current
    BackHandler(onBack = onDismiss)
    Box(
        Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.4f))
            .clickable(interactionSource = null, indication = null, onClickLabel = stringResource(R.string.action_close), onClick = onDismiss),
    )
    Surface(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
        color = c.panel, contentColor = c.ink,
        border = androidx.compose.foundation.BorderStroke(1.dp, c.line),
    ) {
        Column(Modifier.padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 12.dp).testTag("skyMoreSheet")) {
            SheetRow(stringResource(R.string.sky_calibrate)) { onDismiss(); onCalibrate() }
            SheetRow(stringResource(R.string.sky_time)) { onDismiss(); onTime() }
            SheetRow(stringResource(if (ui.mode == SkyMode.CAMERA) R.string.sky_mode_map else R.string.sky_mode_camera)) { onDismiss(); onMode() }
            SheetRow(stringResource(R.string.sky_fov_title)) { onDismiss(); onFov() }
            if (ui.frameLenses.isNotEmpty()) {
                Text(stringResource(R.string.sky_frame), color = c.dim, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp, bottom = 4.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chip(stringResource(R.string.sky_frame_none), ui.frameLens == null) { onLens(null) }
                    for (l in ui.frameLenses) Chip(stringResource(R.string.sky_lens_mm, l.equivMm.roundToInt().toString()), ui.frameLens?.id == l.id) { onLens(l) }
                }
            }
        }
    }
}

@Composable
private fun SheetRow(text: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
        Text(text, style = androidx.compose.material3.MaterialTheme.typography.bodyLarge)
    }
}

/** Поворот дисплея окна в градусах (Display.getRotation: 0/90/180/270). */
private fun displayRotationDeg(view: android.view.View): Int = when (view.display?.rotation) {
    android.view.Surface.ROTATION_90 -> 90
    android.view.Surface.ROTATION_180 -> 180
    android.view.Surface.ROTATION_270 -> 270
    else -> 0
}
