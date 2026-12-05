package starguide.core.optics

import starguide.core.catalog.DeepSkyObject
import starguide.core.catalog.DsoType
import starguide.core.i18n.L10n
import starguide.core.i18n.Lang
import starguide.core.i18n.tr
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.pow
import kotlin.math.roundToInt

/** Засветка неба (шкала Бортля). */
enum class SkyBrightness(val bortle: Int, private val en: String, private val ru: String, private val uk: String) {
    CITY(8, "city", "город", "місто"),
    SUBURB(6, "suburbs", "пригород", "передмістя"),
    RURAL(4, "countryside", "село", "село"),
    DARK(2, "dark sky", "тёмное небо", "темне небо");

    /** Название на текущем языке. */
    val displayName: String get() = tr(en, ru, uk)

    internal val baseIso: Int
        get() = when (this) {
            CITY -> 400
            SUBURB -> 800
            RURAL -> 1600
            DARK -> 3200
        }
}

/**
 * План серии: [npfStrictS] — строгое NPF (звёзды точками при 100 %), [npfRelaxedS] — мягкий предел
 * (вдвое больше, кадр смотрят целиком), [rule500S] — «правило 500», [recommendedS] — стандартная ступень
 * выдержки, [frames] кадров на [totalS] секунд накопления.
 */
data class ExposurePlan(
    val npfStrictS: Double,
    val npfRelaxedS: Double,
    val rule500S: Double,
    val recommendedS: Double,
    val limitedByCamera: Boolean,
    val iso: Int,
    val frames: Int,
    val totalS: Double,
    val tips: List<String>,
    /** Камера даёт слишком короткую выдержку — снимать в режиме живого сложения. */
    val liveStackingRecommended: Boolean = false,
)

/** Как объект ляжет в кадр: доля короткой стороны кадра, которую занимает большая ось объекта. */
data class Framing(val fractionOfShortSide: Double, val fits: Boolean, val verdict: String)

object ExposureAdvisor {
    /** Стандартные ступени выдержки (с), по убыванию. */
    /** Предел выдержки, ниже которого серия в галерею бессмысленна и нужен режим живого сложения. */
    const val SEVERE_LIMIT_S = 2.0

    val STANDARD_STEPS: List<Double> = listOf(
        30.0, 25.0, 20.0, 15.0, 13.0, 10.0, 8.0, 6.0, 5.0, 4.0, 3.2, 2.5, 2.0, 1.6, 1.3, 1.0, 0.8, 0.6, 0.5, 0.4, 0.3,
    ) + listOf(4, 5, 6, 8, 10, 13, 15, 20, 25, 30, 40, 50, 60, 80, 100, 125, 160, 200, 250, 320, 400, 500, 640, 800,
        1000, 1250, 1600, 2000, 2500, 3200, 4000, 5000, 6400, 8000).map { 1.0 / it }

    /** Объект считается влезающим, если большая ось не длиннее этой доли короткой стороны кадра. */
    private const val FIT_FRACTION = 0.9

    /**
     * Правило NPF (Michaud): (16,856·N + 0,0997·f + 13,713·p) / (f · cos δ), секунды; cos δ ограничен снизу 0,05.
     */
    fun npf(lens: CameraLens, decDeg: Double): Double =
        (16.856 * lens.aperture + 0.0997 * lens.focalMm + 13.713 * lens.pixelPitchUm) / (lens.focalMm * cosDec(decDeg))

    fun plan(lens: CameraLens, decDeg: Double, sky: SkyBrightness, totalMinutes: Double): ExposurePlan {
        val strict = npf(lens, decDeg)
        val rule500 = 500.0 / (lens.equiv35mm * cosDec(decDeg))
        val limit = minOf(1.5 * strict, lens.exposureMaxS)
        val limited = lens.exposureMaxS < 1.5 * strict
        val step = STANDARD_STEPS.firstOrNull { it <= limit * (1 + 1e-9) && it >= lens.exposureMinS * (1 - 1e-9) }
        val recommended = (step ?: limit).coerceAtMost(lens.exposureMaxS).coerceAtLeast(minOf(lens.exposureMinS, lens.exposureMaxS))

        val totalS = (totalMinutes * 60.0).coerceAtLeast(0.0)
        var frames = maxOf(1, ceil(totalS / recommended - 1e-9).toInt())
        if (frames * recommended < totalS) frames++

        // Очень короткий предел выдержки (Samsung даёт приложениям ~0,25 с): в каждом кадре мало сигнала, шум считывания
        // доминирует — нужна максимальная ISO и живое сложение сотен кадров.
        val severe = lens.exposureMaxS < SEVERE_LIMIT_S && strict > 2 * lens.exposureMaxS
        val iso = if (severe) maxOf(lens.isoMin, lens.isoMax) else roundIso(sky.baseIso * (lens.aperture / 1.8).pow(2)).coerceIn(lens.isoMin, maxOf(lens.isoMin, lens.isoMax))

        val tips = buildList {
            add(tr("Use a tripod and a 2 s self-timer; set focus manually to infinity and check it on a bright star with magnification.",
                "Штатив и спуск с задержкой 2 с; фокус — вручную на бесконечность, проверьте по яркой звезде с увеличением.",
                "Штатив і спуск із затримкою 2 с; фокус — вручну на нескінченність, перевірте по яскравій зорі зі збільшенням."))
            if (severe) {
                val s = formatExposure(lens.exposureMaxS)
                add(tr("The phone limits apps to $s s per frame: use live stacking — hundreds of short frames are aligned and added up on the fly. It works for the Moon, planets, bright stars and constellations; for faint galaxies and nebulae shoot in the built-in Expert RAW astro mode (≈25 s frames), then use “Stack from gallery”.",
                    "Телефон даёт приложениям не больше $s с на кадр: используйте живое сложение — сотни коротких кадров совмещаются и складываются на лету. Это подходит для Луны, планет, ярких звёзд и созвездий; слабые галактики и туманности снимайте в штатном Expert RAW (астрорежим, кадры ≈25 с), а затем «Сложить из галереи».",
                    "Телефон дає застосункам не більше $s с на кадр: використовуйте живе складання — сотні коротких кадрів суміщаються й складаються на льоту. Це підходить для Місяця, планет, яскравих зір і сузір’їв; слабкі галактики й туманності знімайте в штатному Expert RAW (астрорежим, кадри ≈25 с), а потім «Скласти з галереї»."))
            } else if (limited) {
                val s = formatExposure(lens.exposureMaxS)
                add(tr("The camera won't expose longer than $s s — take more frames instead.",
                    "Камера не даёт выдержку длиннее $s с — снимайте больше кадров.",
                    "Камера не дає витримку довшу за $s с — знімайте більше кадрів."))
            }
            if (recommended > strict * 1.001) {
                add(tr("The exposure is a little longer than strict NPF: stars stay points in the full frame but are slightly trailed at 100 % zoom.",
                    "Выдержка чуть длиннее строгого NPF: в целом кадре звёзды — точки, при 100 % увеличении слегка вытянуты.",
                    "Витримка трохи довша за строге NPF: у повному кадрі зорі — точки, при 100 % збільшенні трохи витягнуті."))
            }
            if (!lens.supportsManual) {
                add(tr("This lens has no manual mode — use the camera's built-in night or astro mode.",
                    "У этого объектива нет ручного режима — используйте встроенный ночной или астрорежим камеры.",
                    "Цей об’єктив не має ручного режиму — скористайтеся вбудованим нічним або астрорежимом камери."))
            }
            if (lens.supportsRaw) {
                add(tr("Shoot RAW (DNG): after stacking you get noticeably more detail.",
                    "Снимайте в RAW (DNG): после сложения деталей заметно больше.",
                    "Знімайте в RAW (DNG): після складання деталей помітно більше."))
            }
            when (sky) {
                SkyBrightness.CITY, SkyBrightness.SUBURB -> add(tr("Light pollution brightens the sky quickly: if frames look grey, lower ISO and take more of them.",
                    "Засветка быстро «съедает» небо: если кадр серый, снизьте ISO и снимите больше кадров.",
                    "Світлове забруднення швидко «з’їдає» небо: якщо кадр сірий, знизьте ISO і зніміть більше кадрів."))
                SkyBrightness.DARK -> add(tr("Under a dark sky you can raise ISO one step if the frames look too dark.",
                    "Под тёмным небом можно поднять ISO на ступень, если кадры слишком тёмные.",
                    "Під темним небом можна підняти ISO на сходинку, якщо кадри надто темні."))
                SkyBrightness.RURAL -> Unit
            }
            add(tr("At the end, take 10–20 dark frames with the lens covered at the same settings.",
                "В конце снимите 10–20 тёмных кадров с закрытым объективом при тех же настройках.",
                "Наприкінці зніміть 10–20 темнових кадрів із закритим об’єктивом за тих самих налаштувань."))
        }

        return ExposurePlan(
            npfStrictS = strict, npfRelaxedS = 2.0 * strict, rule500S = rule500, recommendedS = recommended,
            limitedByCamera = limited, iso = iso, frames = frames, totalS = frames * recommended, tips = tips,
            liveStackingRecommended = severe,
        )
    }

    fun framing(lens: CameraLens, dso: DeepSkyObject): Framing {
        val sizeArcmin = dso.sizeMajArcmin ?: dso.sizeMinArcmin
        if (sizeArcmin == null || sizeArcmin <= 0.0) {
            return Framing(0.0, true, tr("Size unknown — treated as a point-like object.",
                "Размер неизвестен — считается точечным объектом.",
                "Розмір невідомий — вважається точковим об’єктом."))
        }
        val fraction = sizeArcmin / 60.0 / lens.shortSideFovDeg
        val fits = fraction <= FIT_FRACTION
        val p = percent(fraction)
        val verdict = when {
            !fits -> tr("Doesn't fit: the object is larger than the frame ($p of the short side). Use a wider lens or a mosaic.",
                "Не влезает: объект больше кадра ($p короткой стороны). Нужен более широкий объектив или мозаика.",
                "Не вміщується: об’єкт більший за кадр ($p короткої сторони). Потрібен ширший об’єктив або мозаїка.")
            fraction > 0.6 -> tr("A tight fit: about $p of the short side — aim carefully.",
                "Впритык: около $p короткой стороны — наводитесь точно.",
                "Впритул: близько $p короткої сторони — наводьтеся точно.")
            fraction >= 0.10 -> tr("Fits well: about $p of the short side.",
                "Хорошо помещается: около $p короткой стороны кадра.",
                "Добре вміщується: близько $p короткої сторони кадру.")
            fraction >= 0.03 -> tr("Small: about $p of the short side — crop the result.",
                "Мелко: около $p короткой стороны — результат придётся кадрировать.",
                "Дрібно: близько $p короткої сторони — результат доведеться кадрувати.")
            else -> tr("Tiny: under 3% of the frame, it will look like a dot — a longer lens is better.",
                "Крошечный: меньше 3 % кадра, будет точкой — лучше длиннофокусный объектив.",
                "Крихітний: менше 3 % кадру, буде цяткою — краще довгофокусний об’єктив.")
        }
        return Framing(fraction, fits, verdict)
    }

    /**
     * Какую камеру выбрать для объекта.
     * Без объекта — основная (кратность ближе всего к 1x). Млечный Путь и звёздные облака, а также объекты,
     * которые никуда не влезают, — самый широкий объектив. Тусклые протяжённые (сложность 3 или блеск слабее 7,5m
     * при размере больше 10′) — самый светосильный из тех, куда объект влезает. Остальные (мелкие яркие) —
     * самый длиннофокусный, где объект занимает ≥ 10 % короткой стороны и целиком влезает; если такого нет —
     * самый длиннофокусный из вмещающих.
     */
    fun bestLens(lenses: List<CameraLens>, dso: DeepSkyObject?): CameraLens {
        require(lenses.isNotEmpty()) { "нет объективов" }
        val widest = lenses.maxBy { it.diagFovDeg }
        if (dso == null) return lenses.minBy { if (it.zoomFactor > 0) abs(ln(it.zoomFactor)) else Double.MAX_VALUE }
        if (dso.type == DsoType.MILKY_WAY || dso.type == DsoType.STAR_CLOUD) return widest
        val framings = lenses.associateWith { framing(it, dso) }
        val fitting = lenses.filter { framings.getValue(it).fits }
        if (fitting.isEmpty()) return widest
        val faintExtended = dso.difficulty >= 3 || ((dso.mag ?: 99.0) > 7.5 && (dso.sizeMajArcmin ?: 0.0) > 10.0)
        if (faintExtended) return fitting.minWith(compareBy<CameraLens> { it.aperture }.thenByDescending { it.equiv35mm })
        val framed = fitting.filter { framings.getValue(it).fractionOfShortSide >= 0.10 }
        return framed.ifEmpty { fitting }.maxBy { it.equiv35mm }
    }

    private fun cosDec(decDeg: Double) = maxOf(0.05, abs(cos(Math.toRadians(decDeg))))

    /** Ступени ISO 50·2^k, ближайшая в логарифмической шкале. */
    private fun roundIso(iso: Double): Int {
        val k = log2(iso.coerceAtLeast(1.0) / 50.0).roundToInt().coerceIn(0, 12)
        return 50 shl k
    }

    /** «30», «2,5», «0,5», «1/250» — запись выдержки в секундах на текущем языке. */
    fun formatExposure(s: Double): String = when {
        s >= 10.0 -> L10n.num(s, 0)
        s >= 0.3 -> L10n.num(s, 1).let { if (it.endsWith(",0") || it.endsWith(".0")) it.dropLast(2) else it }
        else -> "1/${(1.0 / s).roundToInt()}"
    }

    private fun percent(fraction: Double): String {
        val v = L10n.num(fraction * 100.0, 0)
        return if (L10n.lang == Lang.EN) "$v%" else "$v %"
    }
}
