package starguide.app.process

import starguide.core.catalog.Catalog
import starguide.core.catalog.CatalogHit
import starguide.core.catalog.Constellation
import starguide.core.image.FloatImage
import starguide.core.math.Spherical
import starguide.core.optics.CameraLens
import starguide.core.sky.Body
import starguide.core.sky.GeoLocation
import starguide.core.sky.SkyModel
import starguide.core.solve.Annotation
import starguide.core.solve.Annotator
import starguide.core.solve.PlateSolver
import starguide.core.solve.SolveFailure
import starguide.core.solve.SolveHints
import starguide.core.solve.SolveOutcome
import starguide.core.solve.StarDetector
import starguide.core.solve.Wcs
import java.time.Instant

/** Этап распознавания (для подписи прогресса). */
enum class SolvePhase { FINDING, MATCHING }

/** Объект в кадре для списка: [label] — «M42 — Туманность Ориона», [detail] — тип/латинское название. */
data class FoundObject(val id: String, val label: String, val detail: String?, val kind: Kind) {
    enum class Kind { DSO, CONSTELLATION, BODY }
}

/** Итог распознавания для экрана (без Android-типов — проверяется на JVM). */
sealed interface SolveOutcomeUi {
    data class Solved(
        val wcs: Wcs,
        val annotation: Annotation,
        /** Созвездие в центре кадра («CON:Ori») и его название на текущем языке. */
        val centreId: String?,
        val centreName: String?,
        val fovLongDeg: Double,
        val fovShortDeg: Double,
        val stars: Int,
        val rmsPx: Double,
        val objects: List<FoundObject>,
    ) : SolveOutcomeUi {
        val objectIds: List<String> get() = objects.map { it.id }
    }

    /** Не распознано: [reason] — на текущем языке; [kind] — для советов. */
    data class Failed(val reason: String, val kind: SolveFailure, val detectedStars: Int) : SolveOutcomeUi
}

/** Распознавание снимка: подсказки, решатель, подписи — чистые функции над [FloatImage]. */
object SolvePipeline {
    /** Снимок для распознавания уменьшается до этой длинной стороны. */
    const val MAX_SIDE = 2000

    /** Типовые поля (по длинной стороне), которые пробуются вместе с объективами телефона, если EXIF молчит. */
    val EXTRA_FOVS = listOf(100.0, 75.0, 30.0, 15.0)

    /**
     * Подсказки решателю: при известном ЭФР ([focal35], из EXIF) — поле `2·atan(36/(2·f35))` с допуском 20 %;
     * иначе — перебор полей объективов телефона ([lenses], по длинной стороне) и типовых [EXTRA_FOVS].
     */
    fun hints(focal35: Double?, lenses: List<CameraLens>): SolveHints {
        if (focal35 != null && focal35.isFinite() && focal35 > 0) {
            return SolveHints(fovLongSideDeg = FrameDecoders.fovForEquiv35(focal35), fovTolerance = 0.2, timeoutMs = 15_000)
        }
        // поля объективов — в приоритете; близкие (±5 %) типовые поля пробовать дважды незачем
        val distinct = ArrayList<Double>()
        for (f in lenses.map { maxOf(it.hFovDeg, it.vFovDeg) } + EXTRA_FOVS) {
            if (f.isFinite() && f in 1.0..150.0 && distinct.none { kotlin.math.abs(it / f - 1) < 0.05 }) distinct.add(f)
        }
        return SolveHints(fovLongSideDeg = null, candidateFovsDeg = distinct.sortedDescending(), timeoutMs = 25_000)
    }

    /** Луна и планеты (RA/Dec на дату) для подписей; без места или времени — пусто. */
    fun planets(location: GeoLocation?, time: Instant?): Map<Body, Pair<Double, Double>> {
        if (location == null || time == null) return emptyMap()
        return runCatching {
            val sky = SkyModel(location)
            (listOf(Body.MOON) + Body.PLANETS).associateWith { b -> sky.body(b, time, refraction = false).let { it.raDeg to it.decDeg } }
        }.getOrDefault(emptyMap())
    }

    /**
     * Распознать снимок [image] (яркость или RGB, уже уменьшенный): найти звёзды ([onPhase] FINDING с их числом),
     * сопоставить с атласом (MATCHING), подписать. [cancel] прерывает поиск.
     */
    fun run(
        catalog: Catalog,
        image: FloatImage,
        hints: SolveHints,
        planets: Map<Body, Pair<Double, Double>> = emptyMap(),
        cancel: () -> Boolean = { false },
        onPhase: (SolvePhase, Int?) -> Unit = { _, _ -> },
    ): SolveOutcomeUi {
        onPhase(SolvePhase.FINDING, null)
        val lum = image.luminance()
        val detected = runCatching { StarDetector.detect(lum.downscaled(MAX_SIDE).first, maxStars = 150).size }.getOrNull()
        onPhase(SolvePhase.MATCHING, detected)
        return when (val o = PlateSolver(catalog).solve(lum, hints, cancel)) {
            is SolveOutcome.Failed -> SolveOutcomeUi.Failed(o.reason, o.kind, o.detectedStars)
            is SolveOutcome.Solved -> {
                val wcs = o.result.wcs
                val annotation = Annotator.annotate(wcs, catalog, planets, grid = true)
                val centre = centreConstellation(catalog, wcs, annotation.objectIds)
                SolveOutcomeUi.Solved(
                    wcs = wcs,
                    annotation = annotation,
                    centreId = centre?.id,
                    centreName = centre?.name,
                    fovLongDeg = wcs.fovLongDeg,
                    fovShortDeg = wcs.fovShortDeg,
                    stars = o.result.matches.size,
                    rmsPx = o.result.rmsPx,
                    objects = annotation.objectIds.mapNotNull { foundObject(catalog, it) },
                )
            }
        }
    }

    /**
     * Созвездие в центре кадра: среди задетых кадром ([objectIds]) — то, чья точка подписи ближе всего к центру;
     * если ни одного — ближайшее по точке подписи вообще.
     */
    fun centreConstellation(catalog: Catalog, wcs: Wcs, objectIds: List<String>): Constellation? {
        val ra = wcs.centerRaDeg
        val dec = wcs.centerDecDeg
        val inFrame = objectIds.filter { it.startsWith("CON:") }.mapNotNull { catalog.constellation(it) }
        val pool = inFrame.ifEmpty { catalog.constellations }
        return pool.minByOrNull { Spherical.separationDeg(ra, dec, it.labelRaDeg, it.labelDecDeg) }
    }

    /** Подпись объекта для списка на текущем языке. */
    fun foundObject(catalog: Catalog, id: String): FoundObject? = when (val hit = catalog.hit(id)) {
        is CatalogHit.DsoHit -> {
            val d = hit.dso
            val name = d.name.trim()
            val label = when {
                name.isEmpty() -> d.designation.ifEmpty { d.nameEn.ifBlank { d.nameRu } }
            d.designation.isEmpty() -> name
                name.replace(" ", "").startsWith(d.designation.replace(" ", ""), ignoreCase = true) -> name
                else -> "${d.designation} — $name"
            }
            FoundObject(id, label, d.type.displayName, FoundObject.Kind.DSO)
        }
        is CatalogHit.ConstellationHit -> FoundObject(id, hit.title, hit.constellation.latin.takeIf { it != hit.title }, FoundObject.Kind.CONSTELLATION)
        is CatalogHit.BodyHit -> FoundObject(id, hit.title, null, FoundObject.Kind.BODY)
        else -> null
    }

    /** «68°×51°» — поле, округлённое до градуса (меньше 10° — до десятых). */
    fun fovText(longDeg: Double, shortDeg: Double, fmt: (Double, Int) -> String): String {
        val digits = if (longDeg < 10) 1 else 0
        return fmt(longDeg, digits) + "°×" + fmt(shortDeg, digits) + "°"
    }
}
