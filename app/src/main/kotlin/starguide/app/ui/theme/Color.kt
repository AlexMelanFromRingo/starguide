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
) {
    /** Предупреждение (внимание): в красном режиме не темнее основного текста — отличается значком, а не яркостью. */
    val warn: Color get() = if (red) ink else mid

    /** Ошибка: в красном режиме тоже яркость основного текста (самый тёмный красный на чёрном не читается). */
    val error: Color get() = if (red) ink else bad

    /** Цвет оценки 0–100: зелёный — отлично, жёлтый — годится, бурый — так себе, тёмный — плохо. */
    fun score(s: Int): Color = when {
        s >= 70 -> good
        s >= 45 -> mid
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
            mid = Color(0xFFC8321F), bad = Color(0xFF7A160C), poor = Color(0xFF8E2014), skyLine = Color(0x99A8281E),
            horizon = Color(0xFFA8281E), red = true,
        )
    }
}
