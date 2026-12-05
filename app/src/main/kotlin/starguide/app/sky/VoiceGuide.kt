package starguide.app.sky

import android.content.Context
import android.speech.tts.TextToSpeech
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/** Почему голос молчит. */
enum class VoiceProblem {
    /** Нет движка синтеза речи. */
    NO_ENGINE,

    /** Движок есть, но голосовых данных для языка нет (или язык не поддерживается). */
    NO_LANGUAGE_DATA,
}

/**
 * Голосовые подсказки (короткие слова), чтобы не смотреть на экран. [problem] — голос молчит и почему: экран
 * предупреждает и предлагает установить голосовые данные ([TextToSpeech.Engine.ACTION_INSTALL_TTS_DATA]).
 */
class VoiceGuide(context: Context, private val locale: Locale) {
    private var ready = false

    var problem by mutableStateOf<VoiceProblem?>(null)
        private set

    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        if (status == TextToSpeech.SUCCESS) {
            applyLanguage()
        } else {
            ready = false
            problem = VoiceProblem.NO_ENGINE
        }
    }

    private fun applyLanguage() {
        val r = runCatching { tts.setLanguage(locale) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        ready = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
        problem = if (ready) null else VoiceProblem.NO_LANGUAGE_DATA
    }

    /** Повторная проверка языка — после возврата из установки голосовых данных. */
    fun recheck() {
        if (problem == VoiceProblem.NO_LANGUAGE_DATA) applyLanguage()
    }

    fun say(text: String) {
        if (ready) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sg")
    }

    fun shutdown() = runCatching { tts.stop(); tts.shutdown() }
}
