package starguide.app.atlas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import starguide.app.R
import starguide.app.ui.components.Muted
import starguide.app.ui.rememberFmt
import starguide.app.ui.theme.LocalNightColors
import starguide.app.ui.theme.NightColors
import starguide.core.plan.NightBounds
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private const val ALT_MIN = -15.0
private const val ALT_MAX = 90.0

/** Степень темноты по высоте Солнца: 0 — день, 1 — гражданские, 2 — навигационные, 3 — астрономические сумерки, 4 — ночь. */
internal fun darknessLevel(sunAltDeg: Double): Int = when {
    sunAltDeg > -0.833 -> 0
    sunAltDeg > -6.0 -> 1
    sunAltDeg > -12.0 -> 2
    sunAltDeg > -18.0 -> 3
    else -> 4
}

/** Цвет фона для степени темноты: светлее в сумерках, фон приложения — в полной темноте (в красном режиме — оттенки красного). */
internal fun bandColor(level: Int, c: NightColors): Color = if (c.red) {
    // на чёрном смесь с тёмным красным почти неразличима: ступени прозрачности основного красного
    when (level) {
        0 -> c.ink.copy(alpha = 0.34f)
        1 -> c.ink.copy(alpha = 0.23f)
        2 -> c.ink.copy(alpha = 0.14f)
        3 -> c.ink.copy(alpha = 0.07f)
        else -> c.bg
    }
} else when (level) {
    0 -> lerp(c.bg, c.dim, 0.32f)
    1 -> lerp(c.bg, c.dim, 0.22f)
    2 -> lerp(c.bg, c.dim, 0.13f)
    3 -> lerp(c.bg, c.dim, 0.06f)
    else -> c.bg
}

/**
 * График высоты объекта за ночь. Ось X — от [curve].first до [curve].last в часовом поясе [zone] с отметками часов;
 * фон — сумерки и темнота по высоте Солнца [sunCurve] (если пусто — по границам [night]); сплошная линия — высота объекта,
 * пунктир — Луна, линии 0° и 30°, отметки «сейчас» ([now]) и лучшего момента ([best]).
 */
@Composable
fun AltitudeChart(
    curve: List<Pair<Instant, Double>>,
    night: NightBounds,
    moonCurve: List<Pair<Instant, Double>>,
    zone: ZoneId,
    modifier: Modifier = Modifier,
    sunCurve: List<Pair<Instant, Double>> = emptyList(),
    now: Instant? = null,
    best: Instant? = null,
) {
    val c = LocalNightColors.current
    val fmt = rememberFmt(zone)
    val measurer = rememberTextMeasurer()
    val nowLabel = stringResource(R.string.atlas_chart_now)
    val bestLabel = stringResource(R.string.atlas_chart_best)
    val top = curve.maxByOrNull { it.second }
    val description = if (top == null || top.second < 0) {
        stringResource(R.string.atlas_chart_cd_low)
    } else {
        stringResource(R.string.atlas_chart_cd, fmt.time(top.first), degText(top.second))
    }
    val bestText = best?.let { "$bestLabel ${fmt.time(it)}" }
    val labelStyle = TextStyle(color = c.dim, fontSize = 11.sp, fontFeatureSettings = "tnum")
    val markStyle = TextStyle(color = c.ink, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val accentStyle = markStyle.copy(color = c.accent)
    // если Солнце не передано — фон по границам ночи
    val sun = sunCurve.ifEmpty { curve.map { (t, _) -> t to sunAltFromBounds(night, t) } }

    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(210.dp)
                .semantics { contentDescription = description }
                .testTag("altitudeChart"),
        ) {
            if (curve.size < 2) return@Canvas
            val padL = 30.dp.toPx()
            val padR = 6.dp.toPx()
            val padT = 18.dp.toPx()
            val padB = 20.dp.toPx()
            val plotW = size.width - padL - padR
            val plotH = size.height - padT - padB
            if (plotW <= 0f || plotH <= 0f) return@Canvas
            val t0 = curve.first().first.toEpochMilli()
            val t1 = curve.last().first.toEpochMilli()
            if (t1 <= t0) return@Canvas
            fun x(t: Instant): Float = padL + (t.toEpochMilli() - t0).toFloat() / (t1 - t0).toFloat() * plotW
            fun y(alt: Double): Float = padT + ((ALT_MAX - alt.coerceIn(ALT_MIN, ALT_MAX)) / (ALT_MAX - ALT_MIN)).toFloat() * plotH
            val bottom = padT + plotH
            val right = padL + plotW

            // фон: сумерки и темнота
            drawRect(c.bg, Offset(padL, padT), androidx.compose.ui.geometry.Size(plotW, plotH))
            var i = 0
            while (i < sun.size - 1) {
                val level = darknessLevel((sun[i].second + sun[i + 1].second) / 2)
                var j = i + 1
                while (j < sun.size - 1 && darknessLevel((sun[j].second + sun[j + 1].second) / 2) == level) j++
                val xa = x(sun[i].first).coerceIn(padL, right)
                val xb = x(sun[j].first).coerceIn(padL, right)
                if (xb > xa) drawRect(bandColor(level, c), Offset(xa, padT), androidx.compose.ui.geometry.Size(xb - xa, plotH))
                i = j
            }

            // часы
            val hours = (t1 - t0) / 3_600_000.0
            val step = if (hours <= 0 || plotW / hours >= 34.dp.toPx()) 1L else if (plotW / hours >= 18.dp.toPx()) 2L else 3L
            var h = Instant.ofEpochMilli(t0).atZone(zone).truncatedTo(ChronoUnit.HOURS).plusHours(1)
            while (h.toInstant().toEpochMilli() < t1) {
                val hx = x(h.toInstant())
                drawLine(c.line, Offset(hx, padT), Offset(hx, bottom), 1f)
                drawLine(c.dim, Offset(hx, bottom), Offset(hx, bottom + 4.dp.toPx()), 1.dp.toPx())
                if (h.hour % step.toInt() == 0) {
                    val layout = measurer.measure(String.format(java.util.Locale.ROOT, "%02d", h.hour), labelStyle)
                    val lx = hx - layout.size.width / 2f
                    if (lx >= padL - 4.dp.toPx() && lx + layout.size.width <= size.width) drawText(layout, topLeft = Offset(lx, bottom + 5.dp.toPx()))
                }
                h = h.plusHours(1)
            }

            // высоты: 0°, 30°, 60°, 90°
            for (alt in listOf(0.0, 30.0, 60.0, 90.0)) {
                val yy = y(alt)
                when (alt) {
                    0.0 -> drawLine(c.dim, Offset(padL, yy), Offset(right, yy), 1.2.dp.toPx())
                    30.0 -> drawLine(c.dim.copy(alpha = 0.7f), Offset(padL, yy), Offset(right, yy), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())))
                    else -> drawLine(c.line, Offset(padL, yy), Offset(right, yy), 1f)
                }
                val layout = measurer.measure(degText(alt) + "°", labelStyle)
                drawText(layout, topLeft = Offset(padL - 4.dp.toPx() - layout.size.width, yy - layout.size.height / 2f))
            }

            // Луна — пунктир
            if (moonCurve.size >= 2) {
                val moonPath = pathOf(moonCurve, ::x, ::y)
                clipRect(padL, padT, right, bottom) {
                    drawPath(
                        moonPath, c.ink.copy(alpha = 0.6f),
                        style = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round, pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))),
                    )
                }
            }

            // объект: над горизонтом — ярко, под горизонтом — приглушённо
            val path = pathOf(curve, ::x, ::y)
            val y0 = y(0.0)
            clipRect(padL, padT, right, y0) {
                drawPath(path, c.accent, style = Stroke(2.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
            clipRect(padL, y0, right, bottom) {
                drawPath(path, c.accent.copy(alpha = 0.35f), style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }

            // сейчас
            if (now != null && now.toEpochMilli() in t0..t1) {
                val nx = x(now)
                drawLine(c.ink.copy(alpha = 0.75f), Offset(nx, padT), Offset(nx, bottom), 1.5.dp.toPx())
                label(measurer, nowLabel, markStyle, nx, 0f, padL, size.width)
            }

            // лучший момент
            if (best != null && bestText != null && best.toEpochMilli() in t0..t1) {
                val bx = x(best)
                val alt = altAt(curve, best)
                drawLine(c.accent.copy(alpha = 0.6f), Offset(bx, padT), Offset(bx, bottom), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(2.dp.toPx(), 3.dp.toPx())))
                val by = y(alt)
                drawCircle(c.bg, 6.dp.toPx(), Offset(bx, by))
                drawCircle(c.accent, 4.5.dp.toPx(), Offset(bx, by))
                val nowX = now?.takeIf { it.toEpochMilli() in t0..t1 }?.let(::x)
                val labelY = if (nowX != null && kotlin.math.abs(nowX - bx) < 70.dp.toPx()) by - 18.dp.toPx() else 0f
                label(measurer, bestText, accentStyle, bx, labelY.coerceAtLeast(0f), padL, size.width)
            }
        }
        Legend(c)
        Muted(stringResource(R.string.atlas_chart_axis, zone.id), Modifier.padding(top = 2.dp))
    }
}

private fun pathOf(points: List<Pair<Instant, Double>>, x: (Instant) -> Float, y: (Double) -> Float): Path = Path().apply {
    points.forEachIndexed { i, (t, alt) -> if (i == 0) moveTo(x(t), y(alt)) else lineTo(x(t), y(alt)) }
}

/** Подпись по центру [cx], не выходя за края графика. */
private fun DrawScope.label(measurer: TextMeasurer, text: String, style: TextStyle, cx: Float, top: Float, minX: Float, maxX: Float) {
    val layout = measurer.measure(text, style)
    val lx = (cx - layout.size.width / 2f).coerceIn(minX, (maxX - layout.size.width).coerceAtLeast(minX))
    drawText(layout, topLeft = Offset(lx, top))
}

/** Высота по кривой в момент [t] (линейная интерполяция). */
internal fun altAt(curve: List<Pair<Instant, Double>>, t: Instant): Double {
    if (curve.isEmpty()) return 0.0
    val k = curve.indexOfFirst { it.first >= t }
    if (k <= 0) return curve[maxOf(k, 0)].second
    val (ta, a) = curve[k - 1]
    val (tb, b) = curve[k]
    val span = (tb.toEpochMilli() - ta.toEpochMilli()).toDouble()
    return if (span <= 0) b else a + (b - a) * (t.toEpochMilli() - ta.toEpochMilli()) / span
}

/** Условная высота Солнца по границам ночи (если кривая Солнца не передана). */
private fun sunAltFromBounds(n: NightBounds, t: Instant): Double {
    fun inside(a: Instant?, b: Instant?) = a != null && b != null && t >= a && t <= b
    return when {
        inside(n.astroDusk, n.astroDawn) -> -20.0
        inside(n.nauticalDusk, n.nauticalDawn) -> -15.0
        inside(n.civilDusk, n.civilDawn) -> -9.0
        inside(n.sunset, n.sunrise) -> -3.0
        else -> 5.0
    }
}

@Composable
private fun Legend(c: NightColors) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        LegendItem(stringResource(R.string.atlas_chart_object)) { Swatch { drawLine(c.accent, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 3.dp.toPx()) } }
        LegendItem(stringResource(R.string.atlas_chart_moon)) {
            Swatch {
                drawLine(c.ink.copy(alpha = 0.6f), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 3.dp.toPx())))
            }
        }
        LegendItem(stringResource(R.string.atlas_chart_twilight)) { Swatch { drawRect(bandColor(1, c)) } }
        LegendItem(stringResource(R.string.atlas_chart_dark)) { Swatch { drawRect(c.bg); drawRect(c.line, style = Stroke(1f)) } }
    }
}

@Composable
private fun LegendItem(text: String, swatch: @Composable () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        swatch()
        Spacer(Modifier.width(5.dp))
        Text(text, style = MaterialTheme.typography.labelMedium, color = LocalNightColors.current.dim)
    }
}

@Composable
private fun Swatch(draw: DrawScope.() -> Unit) {
    Box(Modifier.size(width = 18.dp, height = 10.dp)) { Canvas(Modifier.size(width = 18.dp, height = 10.dp), onDraw = draw) }
}
