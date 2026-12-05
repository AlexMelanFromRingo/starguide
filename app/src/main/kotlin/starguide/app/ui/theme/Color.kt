package starguide.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color

/** Палитра «ночного прибора». Красный режим перекрашивает всё в тёмно-красное, чтобы не сбивать ночное зрение. */
@Immutable
data class NightColors(
    val bg: Color,
    val panel: Color,
    val line: Color,
    val ink: Color,
    val dim: Color,
    val accent: Color,
    val onAccent: Color,
    val good: Color,
    val mid: Color,
    val bad: Color,
    val poor: Color,
    val skyLine: Color,
    val horizon: Color,
    val red: Boolean,
    /** Средняя ступень шкалы оценки (45–69). В обычном режиме совпадает с [mid]. */
    val midScore: Color = mid,
) {
    /** Предупреждение (внимание). В красном режиме [mid] — яркость основного текста: отличается значком, а не яркостью. */
    val warn: Color get() = mid

    /** Ошибка. В красном режиме [bad] — тоже яркость основного текста (самый тёмный красный на чёрном не читается). */
    val error: Color get() = bad

    /** Заливка плашки оценки: в красном режиме не плотнее 35 % — крупные ярко-красные плашки слепили бы. */
    fun scoreFill(s: Int): Color = if (red) score(s).copy(alpha = 0.35f) else score(s)

    /** Текст на плашке оценки. */
    fun onScore(s: Int): Color = if (red || s < 20) ink else bg

    /** Цвет оценки 0–100: зелёный — отлично, жёлтый — годится, бурый — так себе, тёмный — плохо. */
    fun score(s: Int): Color = when {
        s >= 70 -> good
        s >= 45 -> midScore
        s >= 20 -> poor
        else -> line
    }

    companion object {
        val Night = NightColors(
            bg = Color(0xFF05070D), panel = Color(0xFF0D1220), line = Color(0xFF1C2438), ink = Color(0xFFE9EEF7),
            dim = Color(0xFF8B96AD), accent = Color(0xFFFFB547), onAccent = Color(0xFF140C00), good = Color(0xFF58D68D),
            mid = Color(0xFFF4D03F), bad = Color(0xFFEC7063), poor = Color(0xFFC0703A), skyLine = Color(0x9996AAD2),
            horizon = Color(0xFF58D68D), red = false,
        )
        val Red = NightColors(
            bg = Color(0xFF000000), panel = Color(0xFF120000), line = Color(0xFF2A0606), ink = Color(0xFFFF4A3A),
            dim = Color(0xFFA8281E), accent = Color(0xFFFF2D1A), onAccent = Color(0xFF000000), good = Color(0xFFFF4A3A),
            // предупреждения и ошибки — не темнее основного текста (раньше самые тёмные красные — самые важные строки)
            mid = Color(0xFFFF4A3A), bad = Color(0xFFFF4A3A), poor = Color(0xFF8E2014), skyLine = Color(0x99A8281E),
            horizon = Color(0xFFA8281E), red = true, midScore = Color(0xFFC8321F),
        )
    }
}
