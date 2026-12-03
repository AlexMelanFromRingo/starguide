package starguide.app

import org.junit.Assert.assertEquals
import org.junit.Test
import starguide.app.process.StackStart
import starguide.app.process.StackWorker

/**
 * Сложение после гибели процесса: из фона foreground-сервис запрещён, без него система останавливает работу через
 * 10 минут, и WorkManager запускал бы её с нуля снова и снова. Теперь — повтор с просьбой открыть приложение и не
 * больше трёх запусков.
 */
class StackRetryTest {
    @Test
    fun foregroundDeniedRetriesThenLastAttemptRunsAnywayThenGivesUp() {
        assertEquals(StackStart.RUN, StackWorker.startDecision(0, foregroundOk = true))
        assertEquals("нет foreground — повтор позже, «откройте приложение»", StackStart.RETRY, StackWorker.startDecision(0, foregroundOk = false))
        assertEquals(StackStart.RETRY, StackWorker.startDecision(1, foregroundOk = false))
        assertEquals("последняя попытка — в фоне, как получится", StackStart.RUN, StackWorker.startDecision(2, foregroundOk = false))
        assertEquals(StackStart.RUN, StackWorker.startDecision(2, foregroundOk = true))
        // четвёртый запуск (в том числе после остановки системой через 10 минут) — понятная ошибка, не бесконечный круг
        for (n in StackWorker.MAX_ATTEMPTS..StackWorker.MAX_ATTEMPTS + 5) {
            assertEquals(StackStart.GIVE_UP, StackWorker.startDecision(n, foregroundOk = true))
            assertEquals(StackStart.GIVE_UP, StackWorker.startDecision(n, foregroundOk = false))
        }
    }

    @Test
    fun everySequenceOfDenialsEndsWithinMaxAttempts() {
        // сколько бы раз ни отказали, после MAX_ATTEMPTS запусков работа закончена (успех или отказ)
        var attempt = 0
        while (StackWorker.startDecision(attempt, foregroundOk = false) == StackStart.RETRY) attempt++
        assertEquals(StackWorker.MAX_ATTEMPTS - 1, attempt)
    }
}
