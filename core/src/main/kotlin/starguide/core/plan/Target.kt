package starguide.core.plan

import starguide.core.catalog.Catalog
import starguide.core.catalog.DeepSkyObject
import starguide.core.sky.Body

/** Цель съёмки: объект каталога или тело Солнечной системы. [name] — на текущем языке. */
sealed interface Target {
    val id: String
    val name: String

    data class Dso(val dso: DeepSkyObject) : Target {
        override val id: String get() = dso.id
        override val name: String get() = dso.name
    }

    /** Планета (или Луна); id — "BODY:MARS". */
    data class Planet(val body: Body) : Target {
        override val id: String get() = body.id
        override val name: String get() = body.displayName
    }

    companion object {
        /** Все объекты каталога и планеты Меркурий…Нептун. */
        fun all(catalog: Catalog = Catalog.default): List<Target> =
            catalog.dsos.map { Dso(it) } + Body.PLANETS.map { Planet(it) }
    }
}
