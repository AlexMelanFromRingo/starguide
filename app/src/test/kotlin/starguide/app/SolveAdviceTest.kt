package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import starguide.app.process.failureAdvice
import starguide.core.solve.SolveFailure

class SolveAdviceTest {
    @Test
    fun manyStarsWithoutMatchPointsToFieldOfViewNotToStarCount() {
        for (kind in listOf(SolveFailure.NO_MATCH, SolveFailure.TIMEOUT)) {
            val a = failureAdvice(kind, 150)
            assertEquals(R.string.proc_fail_nomatch_title, a.title)
            assertTrue(R.string.proc_tip_fov in a.tips)
            assertFalse("при 150 звёздах не советуем «хотя бы 10 звёзд»", R.string.proc_tip_stars in a.tips)
        }
    }

    @Test
    fun fewStarsAndBrightFramesGetTheirOwnTitles() {
        assertEquals(R.string.proc_fail_few_title, failureAdvice(SolveFailure.TOO_FEW_STARS, 3).title)
        assertEquals(R.string.proc_fail_few_title, failureAdvice(SolveFailure.NO_MATCH, 5).title)
        assertEquals(R.string.proc_fail_bright_title, failureAdvice(SolveFailure.OVEREXPOSED, 0).title)
        // прочие отказы — причина из ядра
        assertNull(failureAdvice(SolveFailure.ERROR, 0).title)
    }
}
