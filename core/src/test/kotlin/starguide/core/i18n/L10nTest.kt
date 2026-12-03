package starguide.core.i18n

import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals

class L10nTest {
    @Test
    fun pinnedLanguageIgnoresGlobalChanges() {
        val before = L10n.lang
        try {
            L10n.lang = Lang.EN
            val inside = L10n.pinned(Lang.EN) {
                val a = tr("a", "б", "в")
                L10n.lang = Lang.RU // смена языка интерфейса посреди расчёта
                a + tr("a", "б", "в")
            }
            assertEquals("aa", inside)
            assertEquals(Lang.RU, L10n.lang, "общий язык сменился")

            // закрепление — только за своим потоком
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            var other = ""
            val t = thread {
                L10n.pinned(Lang.UK) {
                    started.countDown()
                    release.await()
                    other = tr("a", "б", "в")
                }
            }
            started.await()
            assertEquals("б", tr("a", "б", "в"), "главный поток не видит чужого закрепления")
            L10n.lang = Lang.EN
            release.countDown()
            t.join()
            assertEquals("в", other)
            // вложенные блоки восстанавливают внешний язык
            L10n.pinned(Lang.RU) {
                L10n.pinned(Lang.UK) { assertEquals(Lang.UK, L10n.lang) }
                assertEquals(Lang.RU, L10n.lang)
            }
            assertEquals(Lang.EN, L10n.lang)
        } finally {
            L10n.lang = before
        }
    }
}
