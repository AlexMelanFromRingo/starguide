package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.catalog.Star
import starguide.core.i18n.tr
import starguide.core.image.FloatImage
import starguide.core.math.Spherical
import starguide.core.math.Vec3
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Подсказки решателю.
 * @param fovLongSideDeg поле зрения по длинной стороне (если известно), допуск — [fovTolerance] (доля)
 * @param centerRaDeg, centerDecDeg, centerRadiusDeg — примерное направление (если снято в приложении)
 * @param candidateFovsDeg поля объективов телефона, если точное поле неизвестно (перебираются вместе)
 * @param timeoutMs предел времени поиска
 */
data class SolveHints(
    val fovLongSideDeg: Double?,
    val fovTolerance: Double = 0.2,
    val centerRaDeg: Double? = null,
    val centerDecDeg: Double? = null,
    val centerRadiusDeg: Double? = null,
    val candidateFovsDeg: List<Double> = emptyList(),
    val timeoutMs: Long = 10_000,
)

/** Опознанная звезда: координаты [detected] — в пикселях исходного снимка. */
data class StarMatch(val detected: DetectedStar, val star: Star, val residualPx: Double)

/** Решение: WCS для исходного размера снимка, опознанные звёзды, СКО (пикс. исходного снимка), время. */
data class SolveResult(val wcs: Wcs, val matches: List<StarMatch>, val rmsPx: Double, val elapsedMs: Long)

/** Вид отказа (для подсказок в интерфейсе). */
enum class SolveFailure { BAD_INPUT, EMPTY, OVEREXPOSED, TOO_FEW_STARS, NO_MATCH, TIMEOUT, CANCELLED, ERROR }

sealed interface SolveOutcome {
    data class Solved(val result: SolveResult) : SolveOutcome

    /** Отказ с понятной причиной на текущем языке ([starguide.core.i18n.L10n]). */
    data class Failed(val reason: String, val detectedStars: Int, val kind: SolveFailure = SolveFailure.NO_MATCH) : SolveOutcome
}

/**
 * «Слепой» решатель (plate solving) для снимков неба телефоном.
 *
 * 1. Снимок уменьшается до ≤ 2000 пикс., детектор находит звёзды (до 150, по убыванию потока).
 * 2. Гипотезы масштаба: из подсказки поля (±допуск) или списка полей объективов; широкие поля делятся на ступени
 *    фокусного расстояния (±6 %), чтобы нелинейность TAN не искажала форму треугольников.
 * 3. Треугольники «звезда + две из 6 ближайших» среди ~30 ярчайших звёзд снимка (в угловой мере при данном фокусе)
 *    сравниваются по форме (s2/s1, s3/s1) и размеру с индексом треугольников каталога — звёзды до предела блеска,
 *    при котором в поле ожидается ~1.5× столько же звёзд (до 6m у узких полей).
 * 4. Для каждого кандидата: фокус по трём сторонам, поворот (TRIAD, с учётом зеркальности по ориентации треугольника),
 *    быстрая проверка 8 соседними звёздами, затем полная: проекция каталога, сопоставление, МНК (центр, CD,
 *    дисторсия до 3–5 порядка) с отбраковкой выбросов, сужение допуска.
 * 5. Принятие: ≥ 8 совпадений и вероятность случайного совпадения (Пуассон) < 1e−10.
 *
 * Потокобезопасен; индексы каталога кэшируются между вызовами.
 */
class PlateSolver(private val catalog: Catalog) {
    fun solve(lum: FloatImage, hints: SolveHints, cancel: () -> Boolean = { false }): SolveOutcome {
        val t0 = System.nanoTime()
        return try {
            val search = Search(lum, hints, cancel, t0)
            search.run().also { lastStats = search.stats() + " tier=" + search.lastTier }
        } catch (e: OutOfMemoryError) {
            SolveOutcome.Failed(tr("Not enough memory to process the image", "Недостаточно памяти для обработки снимка", "Недостатньо пам'яті для обробки знімка"), 0, SolveFailure.ERROR)
        } catch (e: RuntimeException) {
            SolveOutcome.Failed(
                tr("Internal recognition error", "Внутренняя ошибка распознавания", "Внутрішня помилка розпізнавання") + ": ${e.message}",
                0, SolveFailure.ERROR,
            )
        }
    }

    /** Для отладки: статистика последнего поиска. */
    @Volatile
    internal var lastStats: String = ""

    private class Hyp(
        val fovDeg: Double,
        val fLo: Double,
        val fHi: Double,
        val steps: DoubleArray, // центры ступеней фокуса
        val stepRatio: Double, // ступень: [fc/√r, fc·√r]
        val tri: TriangleIndex,
        val magV: Double,
        val eps: Double,
    )

    private class ImgTri(val i: Int, val j: Int, val l: Int, val key: Int)

    private class Candidate(val wcs: Wcs, val pairs: List<Pair<Int, Int>>, val rms: Double, val logP: Double)

    private inner class Search(val input: FloatImage, val hints: SolveHints, val cancel: () -> Boolean, val t0: Long) {
        val deadline = t0 + max(100L, hints.timeoutMs) * 1_000_000L
        val sky = SkyIndex.of(catalog)
        lateinit var img: FloatImage
        var m = 1.0
        var w = 0
        var h = 0
        var cx = 0.0
        var cy = 0.0
        lateinit var sx: DoubleArray
        lateinit var sy: DoubleArray
        lateinit var stars: List<DetectedStar>
        var nUse = 0
        var verifications = 0
        var trianglesTried = 0
        var lookups = 0
        var candidates = 0
        var quickPassed = 0
        var lastTier = -1
        var hintVec: Vec3? = null
        var hintRadiusDeg = 0.0

        fun elapsedMs() = (System.nanoTime() - t0) / 1_000_000

        fun failed(reason: String, kind: SolveFailure, n: Int = if (::stars.isInitialized) stars.size else 0) =
            SolveOutcome.Failed(reason, n, kind)

        fun run(): SolveOutcome {
            if (input.width < 16 || input.height < 16) {
                return failed(tr("Image is too small", "Снимок слишком мал", "Знімок замалий"), SolveFailure.BAD_INPUT, 0)
            }
            // отмена и лимит времени проверяются и до поиска: уменьшение и детекция огромного снимка небыстры
            stopped()?.let { return it }
            val shouldStop = { cancel() || System.nanoTime() > deadline }
            // сначала уменьшение, потом яркость: большой RGB-снимок не копируется целиком
            val (small, mul) = input.downscaled(MAX_SIDE, shouldStop) ?: return stopped() ?: timeout()
            stopped()?.let { return it }
            img = small.luminance(); m = mul
            w = img.width; h = img.height
            cx = (w - 1) / 2.0; cy = (h - 1) / 2.0
            var det = StarDetector.analyze(img, maxStars = 150, sigma = 5.0, stop = shouldStop)
            if (det.cancelled) return stopped() ?: timeout()
            if (det.saturatedFraction > 0.3 || det.backgroundMedian > 0.9) {
                stars = emptyList()
                return failed(
                    tr(
                        "The frame is overexposed — reduce exposure time or ISO",
                        "Кадр пересвечен — уменьшите выдержку или ISO",
                        "Кадр пересвічений — зменшіть витримку або ISO",
                    ),
                    SolveFailure.OVEREXPOSED, 0,
                )
            }
            // мало звёзд — поискать слабее, но только если настоящие звёзды есть (иначе это шум)
            if (det.stars.size in 4 until 25) {
                val deeper = StarDetector.analyze(img, maxStars = 150, sigma = 4.0, stop = shouldStop)
                if (deeper.cancelled) return stopped() ?: timeout()
                if (deeper.stars.size > det.stars.size) det = deeper
            }
            stars = det.stars
            val n = stars.size
            if (n < MIN_MATCHES) {
                val reason = if (n == 0 && det.maxValue - det.backgroundMedian < 1e-3) {
                    tr(
                        "The frame is empty: no stars found",
                        "Кадр пустой: звёзды не найдены",
                        "Кадр порожній: зірок не знайдено",
                    )
                } else {
                    tr(
                        "Too few stars: found $n, need at least $MIN_MATCHES",
                        "Мало звёзд: найдено $n, нужно хотя бы $MIN_MATCHES",
                        "Замало зірок: знайдено $n, потрібно щонайменше $MIN_MATCHES",
                    )
                }
                return failed(reason, if (n == 0) SolveFailure.EMPTY else SolveFailure.TOO_FEW_STARS, n)
            }
            sx = DoubleArray(n) { stars[it].x }
            sy = DoubleArray(n) { stars[it].y }
            nUse = min(n, 100)
            setupHint()
            val hyps = hypotheses()
            if (hyps.isEmpty()) return failed(tr("Invalid field of view hint", "Неверная подсказка поля зрения", "Неправильна підказка поля зору"), SolveFailure.BAD_INPUT)
            val tris = imageTriangles(min(n, 30))
            for (t in tris) {
                trianglesTried++
                if (cancel()) return failed(tr("Recognition cancelled", "Распознавание отменено", "Розпізнавання скасовано"), SolveFailure.CANCELLED)
                if (System.nanoTime() > deadline) return timeout()
                for (hp in hyps) {
                    for (fc in hp.steps) {
                        val found = tryTriangle(t, hp, fc) ?: continue
                        return solved(found)
                    }
                }
            }
            if (System.nanoTime() > deadline) return timeout()
            return failed(
                tr(
                    "Could not identify the sky region: the star pattern does not match the atlas for this field of view",
                    "Не удалось опознать участок неба: рисунок звёзд не совпал с атласом при таком поле зрения",
                    "Не вдалося розпізнати ділянку неба: візерунок зірок не збігся з атласом за такого поля зору",
                ),
                SolveFailure.NO_MATCH,
            )
        }

        /** Отмена или истёкший лимит — готовый отказ, иначе null. */
        fun stopped(): SolveOutcome? = when {
            cancel() -> failed(tr("Recognition cancelled", "Распознавание отменено", "Розпізнавання скасовано"), SolveFailure.CANCELLED)
            System.nanoTime() > deadline -> timeout()
            else -> null
        }

        fun timeout() = failed(
            tr(
                "Could not match the stars to the atlas within the time limit",
                "Не удалось сопоставить звёзды с атласом за отведённое время",
                "Не вдалося зіставити зорі з атласом за відведений час",
            ),
            SolveFailure.TIMEOUT,
        )

        fun setupHint() {
            val ra = hints.centerRaDeg
            val dec = hints.centerDecDeg
            val r = hints.centerRadiusDeg
            if (ra != null && dec != null && r != null && ra.isFinite() && dec.isFinite() && r.isFinite() && r > 0 && r < 180) {
                hintVec = Spherical.eqj(ra, dec)
                hintRadiusDeg = r
            }
        }

        fun hypotheses(): List<Hyp> {
            val tol = hints.fovTolerance.takeIf { it.isFinite() && it > 0 }?.coerceIn(0.02, 0.6) ?: 0.2
            val fovs = buildList {
                hints.fovLongSideDeg?.let { add(it) }
                addAll(hints.candidateFovsDeg)
                if (isEmpty()) addAll(BLIND_FOVS)
            }.filter { it.isFinite() && it > 0.5 && it < 170 }.distinct()
            val L = max(w, h) / 2.0
            val mTri = min(stars.size, 30)
            return fovs.map { fov ->
                val fMax = min(fov * (1 - tol), 179.0)
                val fMin = min(fov * (1 + tol), 175.0)
                val fLo = L / tan(Math.toRadians(fMin / 2))
                val fHi = L / tan(Math.toRadians(fMax / 2))
                val wide = fMin > 35.0
                val nSteps = if (wide) max(1, ceil(ln(fHi / fLo) / ln(1.12)).toInt()) else 1
                val r = (fHi / fLo).pow(1.0 / nSteps)
                val steps = DoubleArray(nSteps) { fLo * r.pow(it + 0.5) }
                val fMid = sqrt(fLo * fHi)
                val fh = 2 * atan(w / 2.0 / fMid)
                val fv = 2 * atan(h / 2.0 / fMid)
                val omega = 4 * asin(sin(fh / 2) * sin(fv / 2))
                val perSky = 4 * PI / omega
                val magT = min(6.5, sky.magForCount(ceil(1.6 * mTri * perSky).toInt()))
                val magV = min(6.5, sky.magForCount(ceil(2.0 * (mTri + 15) * perSky).toInt()))
                Hyp(fov, fLo, fHi, steps, r, sky.triangles(magT), magV, 0.02 + 0.015 * min(1.0, fov / 90.0))
            }
        }

        /** Треугольники снимка из [mTop] ярчайших звёзд: вершина + две из 6 ближайших; порядок — от ярких. */
        fun imageTriangles(mTop: Int): List<ImgTri> {
            val k = min(6, mTop - 1)
            val seen = HashSet<Long>()
            val out = ArrayList<ImgTri>()
            val minSide = max(6.0, 0.006 * hypot(w.toDouble(), h.toDouble()))
            for (i in 0 until mTop) {
                val nb = (0 until mTop).filter { it != i && hypot(sx[it] - sx[i], sy[it] - sy[i]) >= minSide }
                    .sortedBy { hypot(sx[it] - sx[i], sy[it] - sy[i]) }.take(k)
                for (u in nb.indices) for (v in u + 1 until nb.size) {
                    val tri = intArrayOf(i, nb[u], nb[v]).also { it.sort() }
                    val key = (tri[0].toLong() shl 40) or (tri[1].toLong() shl 20) or tri[2].toLong()
                    if (!seen.add(key)) continue
                    if (hypot(sx[tri[1]] - sx[tri[2]], sy[tri[1]] - sy[tri[2]]) < minSide) continue
                    out.add(ImgTri(tri[0], tri[1], tri[2], tri[2] * 1000 + tri[0] + tri[1]))
                }
            }
            // от ярких: сначала по самой слабой вершине (tri[2] — наибольший номер), затем по сумме
            out.sortBy { it.key }
            return out
        }

        fun ray(i: Int, f: Double, mirror: Boolean): Vec3 {
            val dx = sx[i] - cx
            val dy = sy[i] - cy
            val n = sqrt(dx * dx + dy * dy + f * f)
            return Vec3((if (mirror) -dx else dx) / n, dy / n, f / n)
        }

        fun ang(a: Vec3, b: Vec3): Double = atan2(a.cross(b).norm(), a.dot(b))

        fun tryTriangle(t: ImgTri, hp: Hyp, fc: Double): Candidate? {
            val ids = intArrayOf(t.i, t.j, t.l)
            val r0 = ray(t.i, fc, false)
            val r1 = ray(t.j, fc, false)
            val r2v = ray(t.l, fc, false)
            val s = doubleArrayOf(ang(r1, r2v), ang(r0, r2v), ang(r0, r1))
            TriangleIndex.sort3(ids, s)
            val eps = hp.eps
            val q2 = s[1] / s[0]
            val q3 = s[2] / s[0]
            if (1 - q2 < 2 * eps || q2 - q3 < 2 * eps || q2 + q3 - 1 < 0.02) return null
            val ra = ray(ids[0], fc, false)
            val rb = ray(ids[1], fc, false)
            val rc = ray(ids[2], fc, false)
            val parityImg: Byte = if (ra.dot(rb.cross(rc)) >= 0) 1 else -1
            val sr = sqrt(hp.stepRatio)
            val s1Lo = s[0] * fc / (fc * sr) * 0.93
            val s1Hi = s[0] * fc / (fc / sr) * 1.07
            val catSides = DoubleArray(3)
            var result: Candidate? = null
            var checked = 0
            lookups++
            hp.tri.query(q2, q3, eps, s1Lo, s1Hi) { ct ->
                candidates++
                if ((++checked and 255) == 0 && (System.nanoTime() > deadline || cancel())) return@query false
                val ca = hp.tri.a[ct]
                val cb = hp.tri.b[ct]
                val cc = hp.tri.c[ct]
                val hv = hintVec
                if (hv != null && sky.x[ca] * hv.x + sky.y[ca] * hv.y + sky.z[ca] * hv.z < hintAllowCos(hp)) return@query true
                val mirror = parityImg != hp.tri.parity[ct]
                catSides[0] = sky.angleRad(cb, cc); catSides[1] = sky.angleRad(ca, cc); catSides[2] = sky.angleRad(ca, cb)
                val f = estimateF(ids, catSides, fc)
                if (!(f > hp.fLo * 0.9 && f < hp.fHi * 1.1)) return@query true
                val rot = triad(ids, ca, cb, cc, f, mirror)
                if (!quickCheck(rot, f, mirror, ids, hp.magV)) return@query true
                quickPassed++
                val cand = verify(rot, f, mirror) ?: return@query true
                result = cand
                false
            }
            return result
        }

        fun hintAllowCos(hp: Hyp): Double {
            val diagHalf = Math.toDegrees(atan(hypot(w.toDouble(), h.toDouble()) / 2 / hp.fLo))
            return cos(Math.toRadians(min(180.0, hintRadiusDeg + diagHalf)))
        }

        /** Фокус (пикс.), при котором сумма угловых сторон треугольника снимка равна каталожной. */
        fun estimateF(ids: IntArray, cat: DoubleArray, f0: Double): Double {
            val target = cat[0] + cat[1] + cat[2]
            fun g(f: Double): Double {
                val a = ray(ids[0], f, false)
                val b = ray(ids[1], f, false)
                val c = ray(ids[2], f, false)
                return ang(b, c) + ang(a, c) + ang(a, b) - target
            }
            var f = f0
            for (it in 0 until 4) {
                val gv = g(f)
                val d = 1e-3 * f
                val dg = (g(f + d) - gv) / d
                if (dg == 0.0 || !dg.isFinite()) break
                val nf = f - gv / dg
                f = if (nf > 0.2 * f && nf < 5 * f) nf else f * (if (nf <= 0.2 * f) 0.5 else 2.0)
                if (kotlin.math.abs(gv) < 1e-9) break
            }
            return f
        }

        /** Поворот «камера → небо» по треугольнику (TRIAD: центр масс + направление длинной стороны). */
        fun triad(ids: IntArray, ca: Int, cb: Int, cc: Int, f: Double, mirror: Boolean): DoubleArray {
            val a = ray(ids[0], f, mirror)
            val b = ray(ids[1], f, mirror)
            val c = ray(ids[2], f, mirror)
            val ua = Vec3(sky.x[ca], sky.y[ca], sky.z[ca])
            val ub = Vec3(sky.x[cb], sky.y[cb], sky.z[cb])
            val uc = Vec3(sky.x[cc], sky.y[cc], sky.z[cc])
            val v1 = (a + b + c).normalized()
            val v2 = v1.cross(b - c).normalized()
            val v3 = v1.cross(v2)
            val w1 = (ua + ub + uc).normalized()
            val w2 = w1.cross(ub - uc).normalized()
            val w3 = w1.cross(w2)
            // R = W·Vᵀ (строки)
            val r = DoubleArray(9)
            val vv = arrayOf(v1, v2, v3)
            val ww = arrayOf(w1, w2, w3)
            for (i in 0..2) for (j in 0..2) {
                var sum = 0.0
                for (k in 0..2) sum += comp(ww[k], i) * comp(vv[k], j)
                r[i * 3 + j] = sum
            }
            return r
        }

        fun comp(v: Vec3, i: Int) = when (i) {
            0 -> v.x
            1 -> v.y
            else -> v.z
        }

        fun rotate(r: DoubleArray, v: Vec3) = Vec3(
            r[0] * v.x + r[1] * v.y + r[2] * v.z,
            r[3] * v.x + r[4] * v.y + r[5] * v.z,
            r[6] * v.x + r[7] * v.y + r[8] * v.z,
        )

        /** Быстрая проверка: соседние звёзды снимка должны попадать на звёзды каталога. */
        fun quickCheck(rot: DoubleArray, f: Double, mirror: Boolean, ids: IntArray, magV: Double): Boolean {
            val pool = min(stars.size, 45)
            val gx = (sx[ids[0]] + sx[ids[1]] + sx[ids[2]]) / 3
            val gy = (sy[ids[0]] + sy[ids[1]] + sy[ids[2]]) / 3
            val extra = (0 until pool).filter { it != ids[0] && it != ids[1] && it != ids[2] }
                .sortedBy { hypot(sx[it] - gx, sy[it] - gy) }.take(QUICK_STARS)
            if (extra.isEmpty()) return true
            val need = if (extra.size >= 6) 3 else max(1, extra.size / 2)
            var hits = 0
            val used = HashSet<Int>()
            for ((k, i) in extra.withIndex()) {
                val d = rotate(rot, ray(i, f, mirror))
                val tolPx = 4.0 + 0.05 * hypot(sx[i] - gx, sy[i] - gy)
                val j = sky.nearest(d.x, d.y, d.z, Math.toDegrees(tolPx / f), magV)
                if (j >= 0 && used.add(j)) hits++
                if (hits >= need) return true
                if (hits + (extra.size - k - 1) < need) return false
            }
            return false
        }

        /** Полная проверка гипотезы с уточнением WCS; null — гипотеза отвергнута. */
        fun verify(rot: DoubleArray, f: Double, mirror: Boolean): Candidate? {
            verifications++
            var wcs = initialWcs(rot, f, mirror) ?: return null
            // каталог в кадре: ярчайшие, примерно в 1.6 раза больше, чем используемых звёзд снимка
            val center = wcs.pixelToVector(cx, cy)
            val radius = Math.toDegrees(atan(hypot(w.toDouble(), h.toDouble()) / 2 / f)) + 2.0
            val inFrame = ArrayList<Int>()
            sky.forEachWithin(center.x, center.y, center.z, min(radius, 89.0), 6.5) { inFrame.add(it) }
            inFrame.sort()
            val margin = 0.03 * max(w, h)
            val catIdx = ArrayList<Int>()
            val maxCat = ceil(1.6 * nUse).toInt() + 10
            for (i in inFrame) {
                val p = wcs.vectorToPixel(Vec3(sky.x[i], sky.y[i], sky.z[i])) ?: continue
                if (p.first < -margin || p.second < -margin || p.first > w - 1 + margin || p.second > h - 1 + margin) continue
                catIdx.add(i)
                if (catIdx.size >= maxCat) break
            }
            if (catIdx.size < MIN_MATCHES) return null
            val diag = hypot(w.toDouble(), h.toDouble())
            var tol = max(10.0, 0.012 * diag)
            var maxTier = 0
            var pairs: List<Pair<Int, Int>> = emptyList()
            var rms = Double.NaN
            for (iter in 0 until 7) {
                pairs = matchPairs(wcs, catIdx, tol)
                if (pairs.size < 6) return null
                val pts = pairs.map { (d, c) -> FitPoint(sx[d], sy[d], Vec3(sky.x[c], sky.y[c], sky.z[c])) }
                val fit = WcsFit.fitBest(w, h, pts, wcs, maxTier, minClipPx = max(1.5, 0.3 * tol)) ?: return null
                if (fit.inlierCount < 6) return null
                wcs = fit.wcs
                rms = fit.rms
                lastTier = fit.tier
                val newTol = max(MIN_TOL, min(tol, 3.5 * rms + 0.5))
                maxTier = when {
                    fit.inlierCount >= 40 -> 3
                    fit.inlierCount >= 16 -> 2
                    fit.inlierCount >= 10 -> 1
                    else -> 0
                }
                if (iter >= 2 && newTol >= tol * 0.97 && fit.tier == maxTier) {
                    tol = newTol
                    break
                }
                tol = newTol
            }
            pairs = matchPairs(wcs, catIdx, tol)
            if (pairs.size < MIN_MATCHES) return null
            // итоговые остатки
            var sum = 0.0
            for ((d, c) in pairs) {
                val p = wcs.vectorToPixel(Vec3(sky.x[c], sky.y[c], sky.z[c])) ?: return null
                sum += (p.first - sx[d]).pow(2) + (p.second - sy[d]).pow(2)
            }
            rms = sqrt(sum / pairs.size)
            if (rms > MAX_RMS) return null
            // вероятность случайного совпадения
            val lambda = nUse.toDouble() * catIdx.size * PI * tol * tol / (w.toDouble() * h)
            val logP = poissonTailLog(pairs.size, lambda)
            if (logP > LOG_P_ACCEPT) return null
            return Candidate(wcs, pairs, rms, logP)
        }

        fun initialWcs(rot: DoubleArray, f: Double, mirror: Boolean): Wcs? {
            val c = rotate(rot, Vec3(0.0, 0.0, 1.0))
            val a = rotate(rot, Vec3(if (mirror) -1.0 else 1.0, 0.0, 0.0))
            val b = rotate(rot, Vec3(0.0, 1.0, 0.0))
            val (e, n) = WcsFit.tangentBasis(c)
            val k = Math.toDegrees(1.0 / f)
            val cd = doubleArrayOf(k * a.dot(e), k * b.dot(e), k * a.dot(n), k * b.dot(n))
            val (ra, dec) = Spherical.raDec(c)
            return try {
                Wcs(w, h, cx, cy, ra, dec, cd, DoubleArray(0), DoubleArray(0))
            } catch (e: IllegalArgumentException) {
                null
            }
        }

        /** Взаимно ближайшие пары (звезда снимка, звезда каталога) в пределах [tol] пикс. */
        fun matchPairs(wcs: Wcs, catIdx: List<Int>, tol: Double): List<Pair<Int, Int>> {
            val px = DoubleArray(catIdx.size)
            val py = DoubleArray(catIdx.size)
            val cell = max(tol, 4.0)
            val gw = (w / cell).toInt() + 3
            val gh = (h / cell).toInt() + 3
            val grid = HashMap<Int, MutableList<Int>>()
            for ((k, i) in catIdx.withIndex()) {
                val p = wcs.vectorToPixel(Vec3(sky.x[i], sky.y[i], sky.z[i]))
                if (p == null) {
                    px[k] = Double.NaN; continue
                }
                px[k] = p.first; py[k] = p.second
                val gx = ((p.first / cell).toInt() + 1).coerceIn(0, gw - 1)
                val gy = ((p.second / cell).toInt() + 1).coerceIn(0, gh - 1)
                grid.getOrPut(gy * gw + gx) { ArrayList(2) }.add(k)
            }
            val bestCat = IntArray(nUse) { -1 }
            val bestDist = DoubleArray(nUse) { Double.MAX_VALUE }
            for (d in 0 until nUse) {
                val gx = ((sx[d] / cell).toInt() + 1).coerceIn(0, gw - 1)
                val gy = ((sy[d] / cell).toInt() + 1).coerceIn(0, gh - 1)
                for (yy in gy - 1..gy + 1) for (xx in gx - 1..gx + 1) {
                    val list = grid[yy * gw + xx] ?: continue
                    for (k in list) {
                        val dist = hypot(px[k] - sx[d], py[k] - sy[d])
                        if (dist <= tol && dist < bestDist[d]) {
                            bestDist[d] = dist; bestCat[d] = k
                        }
                    }
                }
            }
            // одна звезда каталога — одной звезде снимка (ближайшей)
            val owner = HashMap<Int, Int>()
            for (d in 0 until nUse) {
                val k = bestCat[d]
                if (k < 0) continue
                val o = owner[k]
                if (o == null || bestDist[d] < bestDist[o]) owner[k] = d
            }
            return owner.entries.map { (k, d) -> d to catIdx[k] }.sortedBy { it.first }
        }

        fun stats() = "tri=$trianglesTried look=$lookups cand=$candidates quick=$quickPassed ver=$verifications"

        fun solved(c: Candidate): SolveOutcome {
            val inv = 1.0 / m
            val wcsOrig = if (m == 1.0) c.wcs else c.wcs.rescaled(inv, input.width, input.height)
            val matches = c.pairs.map { (d, ci) ->
                val s = stars[d]
                val p = c.wcs.vectorToPixel(Vec3(sky.x[ci], sky.y[ci], sky.z[ci]))
                val res = if (p == null) Double.NaN else hypot(p.first - s.x, p.second - s.y) * inv
                val orig = if (m == 1.0) s else s.copy(
                    x = (s.x + 0.5) * inv - 0.5, y = (s.y + 0.5) * inv - 0.5,
                    flux = s.flux * inv * inv, fwhm = s.fwhm * inv, area = (s.area * inv * inv).toInt(),
                )
                StarMatch(orig, sky.stars[ci], res)
            }.sortedBy { it.star.mag }
            return SolveOutcome.Solved(SolveResult(wcsOrig, matches, c.rms * inv, elapsedMs()))
        }
    }

    companion object {
        /** Длинная сторона, до которой уменьшается снимок перед поиском. */
        const val MAX_SIDE = 2000
        const val MIN_MATCHES = 8
        private const val QUICK_STARS = 8
        private const val MIN_TOL = 2.0
        private const val MAX_RMS = 3.0
        private val LOG_P_ACCEPT = ln(1e-10)

        /** Поля зрения для поиска без подсказки (±20 % перекрывают 8°…130°). */
        val BLIND_FOVS = listOf(110.0, 78.0, 56.0, 40.0, 28.0, 20.0, 14.0, 10.0)

        /** ln P(X ≥ n) для пуассоновского X со средним λ. */
        internal fun poissonTailLog(n: Int, lambda: Double): Double {
            if (n <= 0) return 0.0
            if (lambda <= 0) return Double.NEGATIVE_INFINITY
            // P(X ≥ n) = Σ_{k≥n} e^{−λ} λ^k / k!; суммируем члены в логарифмах
            var logTerm = -lambda + n * ln(lambda) - lnFactorial(n)
            var sum = 0.0
            val first = logTerm
            var k = n
            while (true) {
                sum += kotlin.math.exp(logTerm - first)
                k++
                logTerm += ln(lambda) - ln(k.toDouble())
                if (logTerm - first < -40 || k > n + 1000) break
            }
            return min(0.0, first + ln(sum))
        }

        private fun lnFactorial(n: Int): Double {
            var s = 0.0
            for (i in 2..n) s += ln(i.toDouble())
            return s
        }
    }
}
