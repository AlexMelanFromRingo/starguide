package starguide.core.text

import kotlin.test.Test
import kotlin.test.assertEquals

class TruncateTest {
    @Test
    fun keepsSurrogatePairsWhole() {
        val star = "🌟" // 🌟
        assertEquals("ab", "ab$star".truncateSafe(3), "половинка пары отброшена")
        assertEquals("ab$star", "ab${star}c".truncateSafe(4))
        assertEquals("abc", "abc".truncateSafe(10))
        assertEquals("", star.truncateSafe(1))
        assertEquals("", "abc".truncateSafe(0))
        val s = "ж".repeat(3) + star.repeat(10)
        for (n in 0..s.length) {
            val t = s.truncateSafe(n)
            assertEquals(t, String(t.toByteArray(Charsets.UTF_8), Charsets.UTF_8), "n = $n")
        }
    }
}
