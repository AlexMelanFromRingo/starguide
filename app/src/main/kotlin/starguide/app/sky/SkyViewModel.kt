package starguide.app.sky

import android.hardware.GeomagneticField
import android.hardware.SensorManager
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import starguide.app.AppContainer
import starguide.app.data.CameraHardware
import starguide.app.data.OrientationSource
import starguide.core.guide.CameraAxes
import starguide.core.guide.Calibration
import starguide.core.guide.Guidance
import starguide.core.guide.GuidanceState
import starguide.core.guide.Guide
import starguide.core.guide.Orientation
import starguide.core.guide.OrientationSmoother
import starguide.core.guide.Projection
import starguide.core.guide.ScreenCamera
import starguide.core.math.Angles
import starguide.core.math.Mat3
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import starguide.core.sky.Body
import starguide.core.sky.SkyModel
import java.time.Duration
import java.time.Instant
import kotlin.math.atan
import kotlin.math.hypot

enum class SkyMode { CAMERA, MAP }

/** Объектив для рамки кадра: поле зрения по длинной/короткой стороне, подпись «3x · 69 мм». */
data class FrameLens(val id: String, val label: String, val longFovDeg: Double, val shortFovDeg: Double, val equivMm: Double)

/** Кандидат для калибровки компаса. */
data class CalibrationCandidate(val id: String, val title: String, val enu: Vec3, val altDeg: Double, val azDeg: Double, val offsetDeg: Double)

/**
 * Предлагаемая поправка компаса по объекту [candidate], снятая в момент выбора: поворот на [deg]°.
 * Поправку больше [SkyViewModel.MAX_CALIBRATION_DEG] не применяем — скорее всего, в прицеле другой объект.
 */
class CalibrationProposal internal constructor(
    val candidate: CalibrationCandidate,
    val deg: Double,
    internal val delta: Mat3,
    internal val predicted: Vec3,
) {
    val tooLarge: Boolean get() = !(deg <= SkyViewModel.MAX_CALIBRATION_DEG)
}

/** Медленно меняющееся состояние экрана. */
data class SkyUi(
    val target: SkyTarget? = null,
    val timeOffsetMin: Int = 0,
    val time: Instant = Instant.now(),
    val mode: SkyMode = SkyMode.CAMERA,
    val sensorAvailable: Boolean = true,
    val hasCompass: Boolean = true,
    val compassWarning: Boolean = false,
    val headingAccuracyDeg: Float? = null,
    val declinationDeg: Double = 0.0,
    val needPlace: Boolean = false,
    val previewFov: Pair<Double, Double> = DEFAULT_FOV,
    val frameLenses: List<FrameLens> = emptyList(),
    val frameLens: FrameLens? = null,
    val fovScale: Double = 1.0,
    val calibrated: Boolean = false,
    val calibrationSteps: Int = 0,
    /** Есть предыдущая поправка, к которой можно вернуться. */
    val canUndoCalibration: Boolean = false,
    /** Ближайший восход цели (если сейчас под горизонтом); null — над горизонтом или не взойдёт за сутки. */
    val targetRise: Instant? = null,
    val targetBelow: Boolean = false,
) {
    val isLive: Boolean get() = timeOffsetMin == 0

    companion object {
        /** Основная камера ~24 мм экв., 4:3: 71,6° × 56,8°. */
        val DEFAULT_FOV = 71.6 to 56.8
    }
}

/** Быстро меняющееся состояние (каждый отсчёт датчика): оси камеры, подсказка, фокус проекции. */
data class SkyLive(val axes: CameraAxes?, val guidance: Guidance?, val cam: ScreenCamera?, val targetEnu: Vec3?)

sealed interface SkyEvent {
    data object EnteredTarget : SkyEvent
    data class Speak(val guidance: Guidance) : SkyEvent
}

class SkyViewModel(
    private val container: AppContainer,
    private val orientation: OrientationSource,
    initialTarget: String?,
    /** Однопоточный диспетчер расчётов: всё изменяемое состояние модели трогается только в нём. */
    private val compute: CoroutineDispatcher = Dispatchers.Default.limitedParallelism(1),
    /** Период пересчёта неба в реальном времени; 0 — выключено (для тестов). */
    private val refreshMs: Long = 2_000,
) : ViewModel() {
    private val catalog = container.catalog
    private val _ui = MutableStateFlow(SkyUi(time = container.clock.now(), sensorAvailable = orientation.available, hasCompass = orientation.hasCompass, mode = if (orientation.available) SkyMode.CAMERA else SkyMode.MAP))
    val ui: StateFlow<SkyUi> = _ui
    private val _live = MutableStateFlow(SkyLive(null, null, null, null))
    val live: StateFlow<SkyLive> = _live
    private val _snapshot = MutableStateFlow<SkySnapshot?>(null)
    val snapshot: StateFlow<SkySnapshot?> = _snapshot
    private val _events = MutableSharedFlow<SkyEvent>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val events: SharedFlow<SkyEvent> = _events

    private var sky: SkyModel? = null
    private val smoother = OrientationSmoother(0.25)
    private var rotation: FloatArray? = null
    private var manualAlt = 30.0
    private var manualAz = 180.0
    private var viewW = 0f
    private var viewH = 0f

    /** Поворот дисплея (Display.getRotation в градусах) и альбомный ли он: на экранах ≥ 600 dp портрет не держится. */
    private var displayRotation = 0
    private var landscapeDisplay = false
    private var wasOnTarget = false
    private var lastTurnRight: Boolean? = null
    private var lastSpoken = 0L
    private var lastSpokenState: GuidanceState? = null
    private var correction: Mat3 = Mat3.IDENTITY

    /** Поправка текущего включения датчика (для телефонов без компаса). */
    private var sessionCorrection: Mat3 = Mat3.IDENTITY
    private var lastCalibration: Pair<Vec3, Vec3>? = null

    /** Состояние калибровки до шага — для «Отменить последнюю калибровку». */
    private class CalibrationState(val correction: Mat3, val last: Pair<Vec3, Vec3>?, val steps: Int, val calibrated: Boolean)
    private val calibrationHistory = ArrayDeque<CalibrationState>()
    private var sensorJob: Job? = null
    private var targetEnu: Vec3? = null
    private var lastRecomputeNs = 0L
    private var lastForward: Vec3? = null

    private fun post(block: () -> Unit) {
        viewModelScope.launch(compute) { block() }
    }

    init {
        _ui.update { it.copy(target = SkyTarget.resolve(catalog, initialTarget)) }
        viewModelScope.launch(compute) {
            container.settings.settings.distinctUntilChangedBy { Triple(it.place, it.compassCorrection, it.fovScale) }.collect { s ->
                val place = s.place
                sky = place?.let { SkyModel(it.location) }
                // без компаса «север» датчика произволен и меняется при каждом включении — сохранённая поправка не годится
                // поправка — только настоящий поворот: из нулей или искажённая матрица молча выключила бы AR
                val stored = Mat3.rotationFromList(s.compassCorrection)
                correction = if (orientation.hasCompass) stored ?: Mat3.IDENTITY else sessionCorrection
                val decl = place?.let {
                    GeomagneticField(it.location.latDeg.toFloat(), it.location.lonDeg.toFloat(), it.location.heightM.toFloat(), System.currentTimeMillis()).declination.toDouble()
                } ?: 0.0
                _ui.update { it.copy(needPlace = place == null, declinationDeg = decl, fovScale = sanitizeFovScale(s.fovScale), calibrated = if (orientation.hasCompass) stored != null else sessionCorrection != Mat3.IDENTITY) }
                refreshSnapshot()
            }
        }
        viewModelScope.launch {
            val hw = runCatching { container.cameraHardware.read() }.getOrDefault(emptyList())
            // камеры с нулевым фокусным или матрицей 0×0 (внешние, виртуальные) не годятся: поле зрения не определено
            val back = hw.filter { it.facingBack && fovOf(it) != null }
            val main = back.filter { it.physicalOf == null }.minByOrNull { kotlin.math.abs((it.equiv35mm ?: 24.0) - 24.0) }
                ?: back.minByOrNull { kotlin.math.abs((it.equiv35mm ?: 24.0) - 24.0) }
            val lenses = back.mapNotNull(::frameLens).distinctBy { Math.round(it.equivMm) }.sortedBy { it.equivMm }
            _ui.update { u ->
                u.copy(
                    previewFov = main?.let(::fovOf) ?: SkyUi.DEFAULT_FOV,
                    frameLenses = lenses,
                    frameLens = u.frameLens ?: lenses.firstOrNull { it.equivMm > 50 } ?: lenses.firstOrNull(),
                )
            }
        }
        if (refreshMs > 0) {
            viewModelScope.launch {
                while (true) {
                    delay(refreshMs)
                    if (_ui.value.isLive) refreshSnapshot()
                }
            }
        }
        if (!orientation.available) post { recompute() }
    }

    /** Подписка на датчик — пока экран виден (вызывать из LifecycleStartEffect). */
    fun startSensors() {
        if (sensorJob != null || !orientation.available) return
        if (!orientation.hasCompass) post {
            sessionCorrection = Mat3.IDENTITY
            correction = Mat3.IDENTITY
            lastCalibration = null
            calibrationHistory.clear()
            _ui.update { it.copy(calibrated = false, calibrationSteps = 0, canUndoCalibration = false) }
        }
        sensorJob = viewModelScope.launch(compute) {
            orientation.samples().collect { s ->
                rotation = smoother.update(s.rotation)
                val warn = s.accuracy <= SensorManager.SENSOR_STATUS_ACCURACY_LOW || (s.headingAccuracyDeg ?: 0f) > 20f
                val acc = s.headingAccuracyDeg?.let { Math.round(it / 5f) * 5f }
                if (warn != _ui.value.compassWarning || acc != _ui.value.headingAccuracyDeg) {
                    _ui.update { it.copy(compassWarning = warn, headingAccuracyDeg = acc) }
                }
                // не чаще ~30 раз в секунду и только при заметном повороте
                val now = System.nanoTime()
                if (now - lastRecomputeNs >= 33_000_000L) recompute(onlyIfMoved = true)
            }
        }
    }

    fun stopSensors() {
        sensorJob?.cancel()
        sensorJob = null
        post { smoother.reset() }
    }

    fun setViewport(w: Float, h: Float) = post {
        if (w != viewW || h != viewH) {
            viewW = w
            viewH = h
            recompute()
        }
    }

    /**
     * Поворот дисплея [deg] (0/90/180/270, как Display.getRotation): оси камеры считаются относительно экрана, а не
     * естественной ориентации телефона. [landscape] — дисплей сейчас альбомный (кадр превью лежит длинной стороной
     * по горизонтали); у телефонов это повороты 90° и 270°.
     */
    fun setDisplayRotation(deg: Int, landscape: Boolean = Math.floorMod(deg, 180) == 90) = post {
        val d = Math.floorMod(deg, 360)
        if (d != displayRotation || landscape != landscapeDisplay) {
            displayRotation = d
            landscapeDisplay = landscape
            lastForward = null
            recompute()
        }
    }

    fun setTarget(id: String?) = post {
        _ui.update { it.copy(target = SkyTarget.resolve(catalog, id)) }
        wasOnTarget = false
        updateTargetEnu()
        recompute()
    }

    fun setTimeOffsetMinutes(m: Int) {
        _ui.update { it.copy(timeOffsetMin = m.coerceIn(-12 * 60, 24 * 60)) }
        refreshSnapshot()
    }

    fun setMode(mode: SkyMode) = _ui.update { it.copy(mode = mode) }

    fun setFrameLens(lens: FrameLens?) = post {
        _ui.update { it.copy(frameLens = lens) }
        recompute()
    }

    fun setFovScale(v: Double) {
        viewModelScope.launch { container.settings.update { it.copy(fovScale = v.coerceIn(0.8, 1.25)) } }
    }

    /** Перетаскивание в режиме «Карта» без датчика: сдвиг направления взгляда. */
    fun drag(dxPx: Float, dyPx: Float) = post {
        val f = _live.value.cam?.focalPx
        if (!(orientation.available && sensorJob != null) && f != null) {
            manualAz = Angles.wrap360(manualAz - Math.toDegrees(atan(dxPx / f.toDouble())))
            manualAlt = (manualAlt + Math.toDegrees(atan(dyPx / f.toDouble()))).coerceIn(-89.0, 89.0)
            recompute()
        }
    }

    /** Переход к лучшему времени для цели этой ночью (наибольшая высота при Солнце ниже −12°). */
    fun jumpToBestTime() {
        val target = _ui.value.target ?: return
        val model = sky ?: return
        viewModelScope.launch {
            val now = container.clock.now()
            val best = withContext(Dispatchers.Default) {
                var bestT: Instant? = null
                var bestAlt = -90.0
                var t = now
                val end = now.plus(Duration.ofHours(18))
                while (t.isBefore(end)) {
                    if (model.sunAltDeg(t) < -12) {
                        val alt = Spherical.altAz(target.enu(model, t)).altDeg
                        if (alt > bestAlt) { bestAlt = alt; bestT = t }
                    }
                    t = t.plus(Duration.ofMinutes(10))
                }
                bestT
            }
            if (best != null) setTimeOffsetMinutes(Duration.between(now, best).toMinutes().toInt())
        }
    }

    /** Яркие объекты над горизонтом (Солнце, Луна, планеты, звёзды ярче 1,6m), ближайшие к прицелу — первыми. */
    fun brightObjects(): List<CalibrationCandidate> {
        val snap = _snapshot.value ?: return emptyList()
        val fwd = _live.value.axes?.forward
        val out = ArrayList<CalibrationCandidate>()
        for (b in snap.bodies) if (b.altDeg > 3 && b.body != Body.URANUS && b.body != Body.NEPTUNE) {
            val aa = Spherical.altAz(b.enu)
            out += CalibrationCandidate(b.body.id, b.body.displayName, b.enu, aa.altDeg, aa.azDeg, fwd?.let { Angles.separationDeg(it, b.enu) } ?: 0.0)
        }
        for ((i, name) in snap.starLabels) {
            if (snap.starMag[i] > 1.6) continue
            val v = Vec3(snap.starXyz[i * 3].toDouble(), snap.starXyz[i * 3 + 1].toDouble(), snap.starXyz[i * 3 + 2].toDouble())
            val aa = Spherical.altAz(v)
            if (aa.altDeg < 8) continue
            out += CalibrationCandidate("STAR:$i", name, v, aa.altDeg, aa.azDeg, fwd?.let { Angles.separationDeg(it, v) } ?: 0.0)
        }
        return out.sortedBy { it.offsetDeg }
    }

    /**
     * Кандидаты для калибровки: яркие объекты не дальше [CALIBRATION_RADIUS_DEG] от прицела, ближайшие — первыми.
     * Дальний объект почти наверняка не тот, что в прицеле: поправка по нему развернула бы небо на десятки градусов.
     */
    fun calibrationCandidates(): List<CalibrationCandidate> {
        if (_live.value.axes == null) return emptyList()
        // у зенита поправка по одной звезде гасится в Calibration.yawOnly — такие объекты тоже годятся (для второго шага)
        return brightObjects().filter { it.offsetDeg <= CALIBRATION_RADIUS_DEG }
    }

    /**
     * Поправка по объекту [c], который сейчас в прицеле: поворот считается по текущему положению телефона, чтобы
     * подтверждение («Исправить компас на 7°?») не зависело от того, как телефон сдвинулся, пока нажимали кнопку.
     * Первый объект исправляет азимут, второй (≥ 20° от первого) — полный поворот. Null — не в реальном времени или
     * положение камеры неизвестно.
     */
    fun proposeCalibration(c: CalibrationCandidate): CalibrationProposal? {
        if (!_ui.value.isLive) return null
        val axes = _live.value.axes ?: return null
        val predicted = axes.forward
        val prev = lastCalibration
        val delta = if (prev != null && Angles.separationDeg(prev.first, c.enu) > 20) {
            // предсказание первой звезды — с учётом уже применённой поправки
            Calibration.triad(c.enu, predicted, prev.first, prev.second)
        } else {
            Calibration.yawOnly(c.enu, predicted)
        }
        return CalibrationProposal(c, rotationAngleDeg(delta), delta, predicted)
    }

    /** Применяет поправку [p]; слишком крупную ([CalibrationProposal.tooLarge]) отклоняет. */
    fun applyCalibration(p: CalibrationProposal): Boolean {
        if (p.tooLarge || !_ui.value.isLive) return false
        post {
            calibrationHistory.addLast(CalibrationState(correction, lastCalibration, _ui.value.calibrationSteps, _ui.value.calibrated))
            val next = p.delta * correction
            // пара (наблюдение, предсказание уже с новой поправкой) — для следующего шага TRIAD
            lastCalibration = p.candidate.enu to (p.delta * p.predicted)
            setCorrection(next, calibrated = true, steps = _ui.value.calibrationSteps + 1)
        }
        return true
    }

    /**
     * Калибровка: объект [c] сейчас в прицеле. Работает только в реальном времени (смещение времени = 0);
     * поправку больше [MAX_CALIBRATION_DEG] не применяет.
     */
    fun calibrateWith(c: CalibrationCandidate): Boolean = proposeCalibration(c)?.let(::applyCalibration) ?: false

    /** Возврат к поправке до последней калибровки (или сброса). */
    fun undoCalibration() = post {
        val s = calibrationHistory.removeLastOrNull() ?: return@post
        lastCalibration = s.last
        setCorrection(s.correction, s.calibrated, s.steps)
    }

    fun resetCalibration() = post {
        calibrationHistory.addLast(CalibrationState(correction, lastCalibration, _ui.value.calibrationSteps, _ui.value.calibrated))
        lastCalibration = null
        setCorrection(Mat3.IDENTITY, calibrated = false, steps = 0)
    }

    /** Новая поправка: в памяти, в настройках (если есть компас) и на экране. Только из [compute]. */
    private fun setCorrection(next: Mat3, calibrated: Boolean, steps: Int) {
        correction = next
        if (!orientation.hasCompass) sessionCorrection = next
        _ui.update { it.copy(calibrated = calibrated, calibrationSteps = steps, canUndoCalibration = calibrationHistory.isNotEmpty()) }
        if (orientation.hasCompass) {
            val stored = if (calibrated) next.toList() else emptyList()
            viewModelScope.launch { container.settings.update { it.copy(compassCorrection = stored) } }
        }
        recompute()
    }

    private fun refreshSnapshot() {
        val model = sky ?: return
        val t = container.clock.now().plus(Duration.ofMinutes(_ui.value.timeOffsetMin.toLong()))
        _ui.update { it.copy(time = t) }
        viewModelScope.launch(Dispatchers.Default) {
            val snap = SkySnapshot.compute(catalog, model, t)
            _snapshot.value = snap
            post {
                updateTargetEnu()
                recompute()
            }
        }
    }

    private var riseKey: Pair<String, Long>? = null

    private fun updateTargetEnu() {
        val model = sky
        val target = _ui.value.target
        val t = _ui.value.time
        targetEnu = if (model != null && target != null) target.enu(model, t) else null
        val enu = targetEnu
        if (model == null || target == null || enu == null) return
        val below = Spherical.altAz(enu).altDeg < 0
        // восход ищем не чаще раза в 10 минут модельного времени
        val key = target.id to t.epochSecond / 600
        if (below && key != riseKey) {
            riseKey = key
            var rise: Instant? = null
            var tt = t
            val end = t.plus(Duration.ofHours(24))
            while (tt.isBefore(end)) {
                tt = tt.plus(Duration.ofMinutes(5))
                if (Spherical.altAz(target.enu(model, tt)).altDeg >= 0) { rise = tt; break }
            }
            _ui.update { it.copy(targetBelow = true, targetRise = rise) }
        } else if (!below && _ui.value.targetBelow) {
            riseKey = null
            _ui.update { it.copy(targetBelow = false, targetRise = null) }
        }
    }

    private fun currentAxes(): CameraAxes? {
        val r = rotation
            ?: if (!orientation.available || sensorJob == null) Orientation.rotationLookingAt(manualAlt, manualAz, displayRotationDeg = displayRotation) else return null
        val corr = if (rotation == null) Mat3.IDENTITY else correction
        val decl = if (rotation == null || !orientation.hasCompass) 0.0 else _ui.value.declinationDeg
        return runCatching { Orientation.axes(r, displayRotation, decl, corr) }.getOrNull()
    }

    /**
     * Пересчёт осей, проекции и подсказки. Вызывается на каждый отсчёт датчика, поэтому не бросает: при любой ошибке
     * в расчёте остаётся последнее удачное состояние.
     */
    private fun recompute(onlyIfMoved: Boolean = false) {
        try {
            recomputeUnsafe(onlyIfMoved)
        } catch (e: RuntimeException) {
            // последнее удачное состояние [_live] остаётся на экране
        }
    }

    /** Камера экрана: поле основной камеры, при негодном поле — поле по умолчанию; null — размер области ещё неизвестен. */
    private fun screenCamera(u: SkyUi): ScreenCamera? {
        if (!(viewW > 0f && viewH > 0f)) return null
        val scale = sanitizeFovScale(u.fovScale)
        val f = runCatching { Projection.focalPxForView(u.previewFov.first, u.previewFov.second, viewW, viewH, 1.0, scale, landscapeDisplay) }.getOrNull()
            ?.takeIf { it.isFinite() && it > 0f }
            ?: Projection.focalPxForView(SkyUi.DEFAULT_FOV.first, SkyUi.DEFAULT_FOV.second, viewW, viewH, 1.0, scale, landscapeDisplay)
        return ScreenCamera(viewW, viewH, f)
    }

    private fun recomputeUnsafe(onlyIfMoved: Boolean) {
        val axes = currentAxes()
        if (onlyIfMoved && axes != null) {
            val prev = lastForward
            if (prev != null && Angles.separationDeg(prev, axes.forward) < 0.03 && _live.value.axes?.up?.let { Angles.separationDeg(it, axes.up) < 0.05 } == true) return
            lastForward = axes.forward
        }
        lastRecomputeNs = System.nanoTime()
        val u = _ui.value
        val cam = screenCamera(u)
        val t = targetEnu
        val g = if (axes != null && cam != null && t != null) {
            val thr = Guide.onTargetThresholdDeg(u.frameLens?.shortFovDeg?.takeIf { validFov(it) } ?: u.previewFov.second)
            Guide.compute(axes, t, cam, thr, wasOnTarget, turnRightHint = lastTurnRight)
        } else {
            null
        }
        lastTurnRight = g?.turnRight
        if (g != null && u.isLive) {
            val on = g.state == GuidanceState.ON_TARGET
            if (on && !wasOnTarget) _events.tryEmit(SkyEvent.EnteredTarget)
            val now = System.currentTimeMillis()
            if (g.state != lastSpokenState || now - lastSpoken > 3_500) {
                if (g.state != lastSpokenState || !on) {
                    _events.tryEmit(SkyEvent.Speak(g))
                    lastSpoken = now
                    lastSpokenState = g.state
                }
            }
            wasOnTarget = on
        }
        _live.value = SkyLive(axes, g, cam, t)
    }

    companion object {
        /** Калибруем только по объектам не дальше этого от прицела. */
        const val CALIBRATION_RADIUS_DEG = 15.0

        /** Крупнее поправку не применяем: скорее всего, выбран не тот объект. */
        const val MAX_CALIBRATION_DEG = 30.0

        /** Угол поворота матрицы [r] в градусах. */
        internal fun rotationAngleDeg(r: Mat3): Double = Angles.clampedAcosDeg((r[0, 0] + r[1, 1] + r[2, 2] - 1.0) / 2.0)

        /** Поле зрения, с которым работает центральная проекция: конечное, строго между 0° и 180°. */
        internal fun validFov(deg: Double): Boolean = deg.isFinite() && deg > 0.0 && deg < 180.0

        /** Подстройка поля из настроек: не число или вне 0,7…1,3 — без подстройки/к ближайшей границе. */
        internal fun sanitizeFovScale(v: Double): Double = if (v.isFinite() && v > 0.0) v.coerceIn(0.7, 1.3) else 1.0

        /**
         * Поле зрения камеры по длинной и короткой стороне матрицы. Null — оптика не описана (фокусное или размер
         * матрицы отсутствуют, нулевые, не числа): такой камерой AR не пользуется.
         */
        fun fovOf(h: CameraHardware): Pair<Double, Double>? {
            val f = h.focalMm ?: return null
            val (w, hh) = h.sensorMm ?: return null
            val long = Math.toDegrees(2 * atan(maxOf(w, hh) / (2 * f)))
            val short = Math.toDegrees(2 * atan(minOf(w, hh) / (2 * f)))
            return if (validFov(long) && validFov(short)) long to short else null
        }

        fun frameLens(h: CameraHardware): FrameLens? {
            val (long, short) = fovOf(h) ?: return null
            val eq = h.equiv35mm ?: (43.27 / (2 * Math.tan(Math.toRadians(hypot(long, short) / 2))))
            if (!(eq.isFinite() && eq > 0.0)) return null
            return FrameLens(h.id, "", long, short, eq)
        }
    }
}
