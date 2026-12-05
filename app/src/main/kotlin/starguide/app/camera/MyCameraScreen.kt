package starguide.app.camera

import android.Manifest
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import starguide.app.ui.components.rememberBrightScreenGuard
import starguide.app.R
import starguide.app.data.CameraHardware
import starguide.app.data.CameraHardwareSource
import starguide.app.data.hardwareReport
import starguide.app.ui.LocalAppContainer
import starguide.app.ui.Nav
import starguide.app.ui.SubTopBar
import starguide.app.ui.components.KeyValue
import starguide.app.ui.components.Muted
import starguide.app.ui.components.Panel
import starguide.app.ui.components.SecondaryButton
import starguide.app.ui.components.rememberPermissions
import starguide.app.ui.currentLocale
import starguide.app.ui.theme.LocalNightColors
import java.util.Locale
import kotlin.math.roundToInt

sealed interface ProbeState {
    data class Running(val exposureNs: Long) : ProbeState
    data class Done(val result: ProbeResult) : ProbeState
}

data class MyCameraUi(val loading: Boolean = true, val cameras: List<CameraHardware> = emptyList(), val probes: Map<String, ProbeState> = emptyMap())

class MyCameraViewModel(private val source: CameraHardwareSource, private val tester: ExposureTester) : ViewModel() {
    private val _ui = MutableStateFlow(MyCameraUi())
    val ui: StateFlow<MyCameraUi> = _ui

    init {
        viewModelScope.launch {
            val list = runCatching { source.read() }.getOrDefault(emptyList())
            // задние камеры первыми, логические раньше своих физических
            val sorted = list.sortedWith(compareBy<CameraHardware>({ !it.facingBack }, { it.physicalOf ?: it.id }, { it.physicalOf != null }))
            _ui.update { it.copy(loading = false, cameras = sorted) }
        }
    }

    fun probe(h: CameraHardware) {
        if (_ui.value.probes.values.any { it is ProbeState.Running }) return
        val ns = (h.exposureMaxNs ?: 1_000_000_000L).coerceAtMost(30_000_000_000L)
        val iso = (h.isoMin ?: 100).coerceAtLeast(100).coerceAtMost(h.isoMax ?: 800).coerceAtMost(800)
        _ui.update { it.copy(probes = it.probes + (h.id to ProbeState.Running(ns))) }
        viewModelScope.launch {
            val r = tester.run(h, ns, iso)
            _ui.update { it.copy(probes = it.probes + (h.id to ProbeState.Done(r))) }
        }
    }

    fun report(): String = hardwareReport(_ui.value.cameras, _ui.value.probes.mapNotNull { (k, v) -> (v as? ProbeState.Done)?.let { k to it.result.summary() } }.toMap())
}

/** Выдержка: «30 с», «0,5 с», «1/8000 с». */
@Composable
fun exposureText(seconds: Double): String {
    val locale = currentLocale()
    val v = when {
        seconds >= 10 -> seconds.roundToInt().toString()
        seconds >= 0.3 -> String.format(locale, "%.1f", seconds).removeSuffix(",0").removeSuffix(".0")
        seconds > 0 -> "1/" + (1 / seconds).roundToInt()
        else -> "0"
    }
    return stringResource(R.string.unit_seconds, v)
}

@Composable
fun MyCameraScreen(nav: Nav) {
    val container = LocalAppContainer.current
    val vm: MyCameraViewModel = viewModel { MyCameraViewModel(container.cameraHardware, container.exposureTester) }
    val ui by vm.ui.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val pending = remember { mutableStateOf<CameraHardware?>(null) }
    val perm = rememberPermissions(Manifest.permission.CAMERA) { ok -> if (ok) pending.value?.let(vm::probe) }

    val guard = rememberBrightScreenGuard()
    Column(Modifier.fillMaxSize()) {
        SubTopBar(stringResource(R.string.mycam_title), onBack = nav::back)
        LazyColumn(Modifier.fillMaxSize().testTag("mycam"), contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                Muted(stringResource(R.string.mycam_intro))
                SecondaryButton(stringResource(R.string.mycam_share), {
                    guard.launch {
                        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, vm.report())
                        context.startActivity(Intent.createChooser(send, null))
                    }
                }, Modifier.padding(top = 8.dp), enabled = !ui.loading)
            }
            if (!ui.loading) item { ExposureCalculator(ui.cameras) }
            if (ui.loading) item { Muted(stringResource(R.string.mycam_loading)) }
            else if (ui.cameras.isEmpty()) item { Muted(stringResource(R.string.mycam_none)) }
            items(ui.cameras, key = { it.id }) { h ->
                CameraCard(h, ui.probes[h.id]) {
                    if (perm.granted) vm.probe(h) else { pending.value = h; perm.request() }
                }
            }
        }
    }
}

@Composable
private fun CameraCard(h: CameraHardware, probe: ProbeState?, onProbe: () -> Unit) {
    val c = LocalNightColors.current
    val locale = currentLocale()
    fun n(x: Double, d: Int = 1) = String.format(locale, "%.${d}f", x)
    Panel {
        Text(stringResource(R.string.mycam_camera, h.id), style = MaterialTheme.typography.titleMedium)
        val kind = buildList {
            if (!h.facingBack) add(stringResource(R.string.mycam_front))
            if (h.logicalMulti) add(stringResource(R.string.mycam_logical))
            h.physicalOf?.let { add(stringResource(R.string.mycam_physical, it)) }
            if (!h.openable) add(stringResource(R.string.mycam_not_openable))
        }
        if (kind.isNotEmpty()) Muted(kind.joinToString(" · "))
        Column(Modifier.padding(top = 6.dp)) {
            h.focalLengthsMm.firstOrNull()?.let { f ->
                KeyValue(stringResource(R.string.mycam_focal), stringResource(R.string.mycam_focal_value, h.focalLengthsMm.joinToString { n(it.toDouble(), 2) }, h.equiv35mm?.let { n(it, 0) } ?: "?"))
            }
            if (h.apertures.isNotEmpty()) KeyValue(stringResource(R.string.mycam_aperture), h.apertures.joinToString { "f/" + n(it.toDouble()) })
            val w = h.sensorWidthMm
            val hh = h.sensorHeightMm
            val out = h.jpegMax ?: h.yuvMax
            if (w != null && hh != null) {
                val pitch = out?.let { w * 1000.0 / maxOf(it.width, it.height) } ?: 0.0
                KeyValue(stringResource(R.string.mycam_sensor), stringResource(R.string.mycam_sensor_value, n(w.toDouble(), 2), n(hh.toDouble(), 2), n(pitch, 2)))
            }
            out?.let { KeyValue(stringResource(R.string.mycam_resolution), "${it.width} × ${it.height} (${n(it.width.toDouble() * it.height / 1e6, 1)} MP)") }
            if (h.isoMin != null) KeyValue(stringResource(R.string.mycam_iso), "${h.isoMin}–${h.isoMax}")
            if (h.exposureMinNs != null && h.exposureMaxNs != null) {
                KeyValue(stringResource(R.string.mycam_exposure), exposureText(h.exposureMinNs / 1e9) + " – " + exposureText(h.exposureMaxNs / 1e9))
            }
            KeyValue(stringResource(R.string.mycam_manual), stringResource(if (h.manualSensor) R.string.mycam_yes else R.string.mycam_no))
            KeyValue(stringResource(R.string.mycam_raw), stringResource(if (h.raw) R.string.mycam_yes else R.string.mycam_no))
            if (h.zoomRatioMin != null) KeyValue(stringResource(R.string.mycam_zoom), "${n(h.zoomRatioMin.toDouble())}× – ${n(h.zoomRatioMax!!.toDouble())}×")
        }
        if (h.facingBack) {
            val maxS = (h.exposureMaxNs ?: 0L) / 1e9
            val verdict = when {
                !h.manualSensor -> stringResource(R.string.mycam_verdict_nomanual)
                maxS < 8 -> stringResource(R.string.mycam_verdict_short, exposureText(maxS))
                else -> stringResource(R.string.mycam_verdict_good, exposureText(maxS))
            }
            Text(verdict, Modifier.padding(top = 8.dp), color = if (h.manualSensor && maxS >= 8) c.good else c.mid)
            if (h.manualSensor) {
                when (probe) {
                    is ProbeState.Running -> Column(Modifier.padding(top = 8.dp)) {
                        CircularProgressIndicator(color = c.accent)
                        Muted(stringResource(R.string.mycam_probe_running, exposureText(probe.exposureNs / 1e9)))
                    }
                    is ProbeState.Done -> {
                        val r = probe.result
                        Text(
                            if (r.ok) stringResource(R.string.mycam_probe_ok, exposureText(r.requestedNs / 1e9), exposureText((r.actualNs ?: 0L) / 1e9), r.iso?.toString() ?: "?")
                            else stringResource(R.string.mycam_probe_fail, r.message),
                            Modifier.padding(top = 8.dp),
                            color = if (r.ok && (r.actualNs ?: 0L) >= r.requestedNs * 0.9) c.good else c.bad,
                        )
                        SecondaryButton(stringResource(R.string.mycam_probe), onProbe, Modifier.padding(top = 6.dp))
                    }
                    null -> SecondaryButton(stringResource(R.string.mycam_probe), onProbe, Modifier.padding(top = 8.dp).testTag("probe_${h.id}"))
                }
            }
        }
    }
}

@Composable
private fun ExposureCalculator(cameras: List<CameraHardware>) {
    val container = LocalAppContainer.current
    val settings by container.settings.settings.collectAsStateWithLifecycle()
    val c = LocalNightColors.current
    val locale = currentLocale()
    val fromCamera2 = remember(cameras) { starguide.app.data.CameraLenses.lenses(cameras) }
    val lenses = fromCamera2.ifEmpty { starguide.core.optics.CameraLens.FALLBACK }
    var lensId by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(lenses.firstOrNull { kotlin.math.abs(it.zoomFactor - 1.0) < 0.2 }?.id ?: lenses.first().id) }
    var dec by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(0f) }
    var total by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(10f) }
    val lens = lenses.firstOrNull { it.id == lensId } ?: lenses.first()
    val sky = starguide.core.optics.SkyBrightness.entries.minBy { kotlin.math.abs(it.bortle - settings.skyBortle) }
    val plan = remember(lens, dec, total, sky) { starguide.core.optics.ExposureAdvisor.plan(lens, dec.toDouble(), sky, total.toDouble()) }
    fun n(x: Double, d: Int = 1) = String.format(locale, "%.${d}f", x)
    Panel {
        Text(stringResource(R.string.calc_title), style = MaterialTheme.typography.titleMedium)
        Muted(stringResource(if (fromCamera2.isNotEmpty()) R.string.calc_source_camera2 else R.string.calc_source_presets))
        androidx.compose.foundation.layout.Row(Modifier.padding(top = 6.dp).horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for (l in lenses) androidx.compose.material3.FilterChip(
                selected = l.id == lens.id, onClick = { lensId = l.id },
                label = { Text(l.label.substringBefore(" · ") + " · " + stringResource(R.string.sky_lens_mm, Math.round(l.equiv35mm).toString())) },
                colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(containerColor = c.panel, labelColor = c.ink, selectedContainerColor = c.accent, selectedLabelColor = c.onAccent),
            )
        }
        Muted(stringResource(R.string.calc_fov, n(lens.hFovDeg), n(lens.vFovDeg), n(lens.arcsecPerPixel)))
        Text(stringResource(R.string.calc_dec, dec.toInt().toString()), Modifier.padding(top = 8.dp))
        starguide.app.settings.AppSlider(dec, -30f..89f, 0, { dec = Math.round(it).toFloat() }, {})
        Text(stringResource(R.string.calc_total, total.toInt()))
        starguide.app.settings.AppSlider(total, 2f..60f, 0, { total = Math.round(it).toFloat() }, {})
        Muted(stringResource(R.string.calc_npf), Modifier.padding(top = 8.dp))
        Text(exposureText(plan.npfStrictS), style = starguide.app.ui.theme.HugeNumber, color = c.ink, modifier = Modifier.testTag("npf"))
        Muted(stringResource(R.string.calc_relaxed, exposureText(plan.npfRelaxedS), exposureText(plan.rule500S)))
        Text(stringResource(R.string.calc_recommended, exposureText(plan.recommendedS), plan.frames, plan.iso), Modifier.padding(top = 6.dp), fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
        if (plan.limitedByCamera) Text(stringResource(R.string.calc_limited, exposureText(lens.exposureMaxS)), color = c.mid)
        for (tip in plan.tips) Muted("• $tip")
    }
}
