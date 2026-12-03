package starguide.app.sky

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

/** Голосовые подсказки (короткие слова), чтобы не смотреть на экран. */
class VoiceGuide(context: Context, private val locale: Locale) {
    private var ready = false
    private val tts: TextToSpeech = TextToSpeech(context.applicationContext) { status ->
        ready = status == TextToSpeech.SUCCESS
        if (ready) runCatching { tts.language = locale }
    }

    fun say(text: String) {
        if (ready) tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "sg")
    }

    fun shutdown() = runCatching { tts.stop(); tts.shutdown() }
}
