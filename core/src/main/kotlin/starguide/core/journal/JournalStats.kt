package starguide.core.journal

import starguide.core.catalog.Catalog

/** Статистика журнала: что уже снято, прогресс Мессье N/110 и созвездий N/88. */
object JournalStats {
    /** Все id целей из записей (для «ещё не снято» в ранжировании и фильтрах). */
    fun shotIds(entries: List<JournalEntry>): Set<String> = entries.flatMapTo(LinkedHashSet()) { it.targetIds }

    /** Число разных объектов Мессье; альтернативные обозначения («NGC224», «m 31») сводятся к одному объекту. */
    fun messierDone(entries: List<JournalEntry>, catalog: Catalog): Int =
        entries.asSequence().flatMap { it.targetIds }.mapNotNull { catalog.dso(it)?.messier }.toSet().size

    /** Число разных созвездий среди id вида «CON:Ori» (регистр аббревиатуры не важен). */
    fun constellationsDone(entries: List<JournalEntry>): Int =
        entries.asSequence().flatMap { it.targetIds }
            .filter { it.startsWith("CON:", ignoreCase = true) && it.length > 4 }
            .map { it.substring(4).lowercase() }
            .toSet().size
}
