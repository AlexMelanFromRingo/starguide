package starguide.core.i18n

/** Языки интерфейса. По умолчанию для неизвестных локалей — английский. */
enum class Lang(val tag: String) {
    EN("en"), RU("ru"), UK("uk");

    companion object {
        fun fromTag(tag: String?): Lang = when (tag?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
            "ru", "be", "kk" -> RU
            "uk" -> UK
            else -> EN
        }
    }
}

/**
 * Текущий язык для строк, которые формирует `core` (подсказки, события, причины отказов, названия).
 * Приложение выставляет его из локали при запуске и при смене языка.
 */
object L10n {
    @Volatile
    var lang: Lang = Lang.RU

    fun tr(en: String, ru: String, uk: String): String = when (lang) {
        Lang.EN -> en
        Lang.RU -> ru
        Lang.UK -> uk
    }

    /** Число с [digits] знаками после запятой: десятичная запятая для ru/uk, точка для en. */
    fun num(x: Double, digits: Int = 0): String {
        val s = if (digits <= 0) Math.round(x).toString() else String.format(java.util.Locale.ROOT, "%.${digits}f", x)
        return if (lang == Lang.EN) s else s.replace('.', ',')
    }

    /** Выполнить блок с другим языком (для тестов). */
    inline fun <T> with(l: Lang, block: () -> T): T {
        val old = lang
        lang = l
        try {
            return block()
        } finally {
            lang = old
        }
    }
}

/** Короткая запись: `tr("Turn right", "Поверните вправо", "Поверніть праворуч")`. */
fun tr(en: String, ru: String, uk: String): String = L10n.tr(en, ru, uk)

/** Текст на трёх языках (для данных каталога). Пустые варианты заменяются английским, затем русским. */
data class LocalizedText(val en: String, val ru: String, val uk: String) {
    fun get(lang: Lang = L10n.lang): String {
        val v = when (lang) {
            Lang.EN -> en
            Lang.RU -> ru
            Lang.UK -> uk
        }
        return v.ifBlank { en.ifBlank { ru.ifBlank { uk } } }
    }

    override fun toString() = get()

    companion object {
        fun of(en: String?, ru: String?, uk: String?) = LocalizedText(en.orEmpty(), ru.orEmpty(), uk.orEmpty())
    }
}
