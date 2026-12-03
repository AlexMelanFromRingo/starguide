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
    private var global: Lang = Lang.RU

    /** Язык, закреплённый за текущим потоком блоком [pinned]; null — общий язык. */
    @PublishedApi
    internal val pinnedLang = ThreadLocal<Lang?>()

    /**
     * Текущий язык: закреплённый за потоком ([pinned]), иначе общий. Присваивание меняет общий язык
     * (язык интерфейса), но не язык блоков [pinned], которые уже идут в других потоках или в этом.
     */
    var lang: Lang
        get() = pinnedLang.get() ?: global
        set(value) {
            global = value
        }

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

    /**
     * Выполнить [block] с языком [l], закреплённым только за текущим потоком: смена языка интерфейса во время
     * блока (из главного потока или изнутри) не перемешивает языки в результате. Для фоновых расчётов, результат
     * которых кэшируется по языку. Блок не должен переходить в другие потоки (без приостановки корутин внутри).
     */
    inline fun <T> pinned(l: Lang, block: () -> T): T {
        val old = pinnedLang.get()
        pinnedLang.set(l)
        try {
            return block()
        } finally {
            if (old == null) pinnedLang.remove() else pinnedLang.set(old)
        }
    }

    /** Выполнить блок с другим языком (для тестов; меняет общий язык). */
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
