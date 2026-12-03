package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.catalog.Constellation
import starguide.core.catalog.Star
import starguide.core.image.FloatImage
import starguide.core.testing.SyntheticSky
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Red team: распознавание, детектор, аннотация. Каждый тест показывает найденную ошибку
 * (падает на текущем коде; после исправления должен проходить).
 */
class RedTeamSolveTest {
    private val catalog = Catalog.default
    private val solver = PlateSolver(catalog)

    private fun orion(seed: Long = 1) = SyntheticSky.render(
        catalog, 83.8, -5.4, 23.0, 70.0, 2000, 1500, distortionK1 = -0.03, noise = 0.01, gradient = 0.05, hotPixels = 100,
        falseStars = 0.3, dropFraction = 0.3, trail = true, seed = seed,
    )

    /**
     * StarDetector.kt:55 — `!maxValue.isFinite()` → пустой результат. Один пиксель +Inf (дефект, деление на ноль
     * при калибровке, импорт float-файла) обнуляет детекцию всего кадра, и решатель сообщает «Кадр пустой: звёзды
     * не найдены» о кадре с сотней ярких звёзд. NaN-пиксели при этом обрабатываются (пропускаются) — +Inf нет.
     */
    @Test
    fun singlePlusInfPixelMakesWholeFrameLookEmpty() {
        val (img, _) = orion()
        assertTrue(StarDetector.detect(img).size >= 50, "контроль: без +Inf звёзды находятся")
        img.data[700 * 2000 + 1000] = Float.POSITIVE_INFINITY
        val stars = StarDetector.detect(img)
        val o = solver.solve(img, SolveHints(70.0))
        assertTrue(
            stars.size >= 50 && o is SolveOutcome.Solved,
            "один пиксель +Inf: звёзд ${stars.size}, решатель: ${(o as? SolveOutcome.Failed)?.let { "${it.kind} «${it.reason}»" }}",
        )
    }

    /**
     * StarDetector.kt:244–256 — если в апертуру звезды попадает NaN-пиксель (битый пиксель), поток = NaN
     * (`max(NaN, s)` = NaN), а `sortByDescending { flux }` ставит NaN выше всех: слабая звезда становится «самой яркой»
     * и вытесняет настоящие яркие из 30 опорных звёзд решателя и совмещения.
     */
    @Test
    fun nanPixelNearFaintStarMakesItTheBrightest() {
        val img = FloatImage(400, 300, 1).also { it.data.fill(0.05f) }
        val amps = doubleArrayOf(0.9, 0.7, 0.5, 0.3, 0.08)
        val xs = doubleArrayOf(60.0, 140.0, 220.0, 300.0, 200.0)
        for (k in amps.indices) SyntheticSky.addGaussian(img, xs[k], if (k == 4) 220.0 else 80.0, amps[k], 1.5)
        SyntheticSky.addNoise(img, 0.005, 1)
        img[204, 220, 0] = Float.NaN // в 4 пикс. от самой слабой звезды
        val stars = StarDetector.detect(img)
        val first = stars.first()
        assertTrue(
            first.flux.isFinite() && kotlin.math.abs(first.x - 60.0) < 1.0,
            "первая (самая яркая) — (${first.x}, ${first.y}) flux=${first.flux}; ожидалась звезда (60, 80)",
        )
    }

    /**
     * PlateSolver.kt:140–161 — уменьшение, яркость и детекция (дважды при 4–24 звёздах) выполняются до первой проверки
     * отмены и лимита времени. Для 48-Мп RGB-снимка (8000×6000×3) отмена с первого же опроса и лимит 100 мс
     * соблюдаются лишь через сотни миллисекунд на ноутбуке (на телефоне — в разы дольше).
     */
    @Test
    fun cancelAndTimeoutNotHonouredBeforeSearchOnHugeImage() {
        val rgb = SyntheticSky.toChannels(
            SyntheticSky.render(catalog, 83.8, -5.4, 23.0, 70.0, 8000, 6000, distortionK1 = -0.03, noise = 0.01, seed = 1).first, 3,
        )
        solver.solve(rgb, SolveHints(70.0)) // прогрев JIT
        var polls = 0
        val t0 = System.nanoTime()
        val o = solver.solve(rgb, SolveHints(70.0, timeoutMs = 100)) { polls++; true }
        val ms = (System.nanoTime() - t0) / 1_000_000
        println("8000×6000×3: отмена с первого опроса — ${(o as? SolveOutcome.Failed)?.kind} через $ms мс")
        assertTrue(ms <= 250, "отмена/лимит 100 мс соблюдены только через $ms мс")
    }

    /**
     * Annotator.kt:220–224 — отрезок созвездия пропускается целиком, если один его конец за касательной плоскостью
     * (дальше 90° от центра проекции), хотя видимая часть дуги проходит через кадр. На широкоугольных снимках (110–120°)
     * линия от звезды у края кадра к звезде за горизонтом проекции пропадает.
     */
    @Test
    fun constellationLineWithFarEndBehindTangentPlaneIsDropped() {
        val a = Star(1, 40.0, 0.0, 1.0, null, "Tst", null, null, null)
        val b = Star(2, 105.0, 0.0, 1.0, null, "Tst", null, null, null)
        val con = Constellation("Tst", "Test", "Тест", 40.0, 0.0, listOf(intArrayOf(1, 2)))
        val cat = Catalog(listOf(a, b), listOf(con), emptyList())
        // поле 120° по длинной стороне, центр (0, 0): звезда A (40°) в кадре, B (105°) — за касательной плоскостью
        val wcs = SyntheticSky.truthWcs(0.0, 0.0, 0.0, 120.0, 2000, 1500)
        val pa = wcs.skyToPixel(a.raDeg, a.decDeg)!!
        assertTrue(pa.first in 0.0..1999.0 && pa.second in 0.0..1499.0, "контроль: A в кадре $pa")
        val ann = Annotator.annotate(wcs, cat)
        val lines = ann.lines.filter { it.kind == AnnoLine.Kind.CONSTELLATION }
        assertTrue(lines.isNotEmpty(), "видимая часть линии A–B (от A до края кадра) не нарисована")
    }
}
