package starguide.app.atlas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.res.stringResource
import starguide.app.R
import starguide.app.ui.Fmt
import kotlin.math.roundToInt

/** Тип объекта на языке интерфейса: «галактика», «созвездие», «планета», «звезда». */
@Composable
@ReadOnlyComposable
fun typeText(item: AtlasItem): String = when (item.kind) {
    AtlasKind.DSO -> item.dso!!.type.displayName
    AtlasKind.CONSTELLATION -> stringResource(R.string.atlas_type_constellation)
    AtlasKind.PLANET -> stringResource(R.string.atlas_type_planet)
    AtlasKind.MOON -> stringResource(R.string.atlas_type_moon)
    AtlasKind.STAR, AtlasKind.SUN -> stringResource(R.string.atlas_type_star)
}

/** Восемь сторон света на языке интерфейса (С, СВ, В…). */
@Composable
@ReadOnlyComposable
fun directionNames(): List<String> = listOf(
    R.string.sky_dir_n, R.string.sky_dir_ne, R.string.sky_dir_e, R.string.sky_dir_se,
    R.string.sky_dir_s, R.string.sky_dir_sw, R.string.sky_dir_w, R.string.sky_dir_nw,
).map { stringResource(it) }

fun directionOf(azDeg: Double, names: List<String>): String =
    if (azDeg.isNaN()) "—" else names[((azDeg / 45.0).roundToInt() % 8 + 8) % 8]

/** Звёздная величина: «mag 3.4» / «3,4 зв. вел.». */
@Composable
@ReadOnlyComposable
fun magText(mag: Double, fmt: Fmt): String = stringResource(R.string.atlas_mag, signed(fmt.num(mag, 1)))

/** Целые градусы со знаком минус типографским. */
fun degText(x: Double): String = signed(x.roundToInt().toString())

private fun signed(s: String) = if (s.startsWith("-")) "−" + s.drop(1) else s
