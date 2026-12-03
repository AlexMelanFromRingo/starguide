package starguide.core.text

/**
 * Не больше [maxChars] символов UTF-16, не разрывая суррогатную пару (эмодзи, редкие иероглифы): если обрезка
 * пришлась на середину пары, пара отбрасывается целиком. В отличие от [String.take], не оставляет «половинку»
 * символа, которая превращается в «?»/U+FFFD при записи в UTF-8.
 */
fun String.truncateSafe(maxChars: Int): String {
    require(maxChars >= 0) { "maxChars < 0: $maxChars" }
    if (length <= maxChars) return this
    var end = maxChars
    if (end > 0 && Character.isHighSurrogate(this[end - 1]) && Character.isLowSurrogate(this[end])) end--
    return substring(0, end)
}
