package starguide.app

import android.app.LocaleManager
import android.content.Context
import android.os.Build
import android.os.LocaleList
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang

/** Выставляет язык строк `core` по текущей локали контекста (вызывать в Application, Activity и Worker). */
fun syncCoreLanguage(context: Context) {
    L10n.lang = Lang.fromTag(context.resources.configuration.locales[0]?.language)
}

/** Выбор языка приложения. На Android 13+ — через системные настройки языка приложения (LocaleManager). */
object AppLanguage {
    /** "" — как в системе. */
    val options = listOf("", "en", "ru", "uk")

    val canChoose: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun current(context: Context): String {
        if (!canChoose) return ""
        val list = context.getSystemService(LocaleManager::class.java)?.applicationLocales ?: return ""
        return if (list.isEmpty) "" else list[0].language
    }

    fun set(context: Context, tag: String) {
        if (!canChoose) return
        context.getSystemService(LocaleManager::class.java)?.applicationLocales =
            if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
    }

    /** Название языка на нём самом. */
    fun nativeName(tag: String): String = when (tag) {
        "en" -> "English"
        "ru" -> "Русский"
        "uk" -> "Українська"
        else -> tag
    }
}
