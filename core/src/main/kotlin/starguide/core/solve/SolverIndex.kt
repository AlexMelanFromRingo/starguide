package starguide.core.solve

import starguide.core.catalog.Catalog
import starguide.core.catalog.Star
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Звёзды каталога в виде единичных векторов, отсортированные по блеску, с зонным индексом
 * (полосы по склонению, внутри — по RA) для поиска соседей. Неизменяем, потокобезопасен.
 */
internal class SkyIndex(catalog: Catalog) {
    val stars: List<Star> = catalog.stars.sortedBy { it.mag }
    val n = stars.size
    val x = DoubleArray(n)
    val y = DoubleArray(n)
    val z = DoubleArray(n)
    val mag = DoubleArray(n) { stars[it].mag }
    private val ra = DoubleArray(n)
    private val bandDeg = 2.0
    private val nb = (180 / bandDeg).toInt()
    private val bands: Array<IntArray>

    init {
        val lists = Array(nb) { ArrayList<Int>() }
        for (i in 0 until n) {
            val s = stars[i]
            val a = Math.toRadians(s.raDeg)
            val d = Math.toRadians(s.decDeg)
            x[i] = cos(d) * cos(a); y[i] = cos(d) * sin(a); z[i] = sin(d)
            ra[i] = s.raDeg
            lists[band(s.decDeg)].add(i)
        }
        bands = Array(nb) { b -> lists[b].sortedBy { ra[it] }.toIntArray() }
    }

    private fun band(decDeg: Double) = floor((decDeg + 90) / bandDeg).toInt().coerceIn(0, nb - 1)

    /** Блеск, при котором в каталоге (по всему небу) [count] звёзд. */
    fun magForCount(count: Int): Double = mag[(count.coerceIn(1, n)) - 1]

    /** Все звёзды с блеском ≤ [maxMag] в пределах [radiusDeg] от направления (vx, vy, vz). */
    inline fun forEachWithin(vx: Double, vy: Double, vz: Double, radiusDeg: Double, maxMag: Double, action: (Int) -> Unit) {
        val cosR = cos(Math.toRadians(radiusDeg))
        val dec = Math.toDegrees(asin(vz.coerceIn(-1.0, 1.0)))
        val raq = Math.toDegrees(atan2(vy, vx)).let { if (it < 0) it + 360 else it }
        val b0 = bandIndex(dec - radiusDeg)
        val b1 = bandIndex(dec + radiusDeg)
        val maxAbsDec = min(90.0, max(abs(dec - radiusDeg), abs(dec + radiusDeg)))
        val half = if (maxAbsDec >= 89.0) 360.0 else radiusDeg / cos(Math.toRadians(maxAbsDec)) + 1e-6
        for (b in b0..b1) {
            val arr = bandArray(b)
            if (half >= 180.0) {
                for (i in arr) visit(i, vx, vy, vz, cosR, maxMag, action)
            } else {
                var lo = raq - half
                var hi = raq + half
                if (lo < 0) {
                    scanRange(arr, lo + 360, 360.0, vx, vy, vz, cosR, maxMag, action); lo = 0.0
                }
                if (hi >= 360) {
                    scanRange(arr, 0.0, hi - 360, vx, vy, vz, cosR, maxMag, action); hi = 360.0
                }
                scanRange(arr, lo, hi, vx, vy, vz, cosR, maxMag, action)
            }
        }
    }

    fun bandIndex(dec: Double) = floor((dec.coerceIn(-90.0, 90.0) + 90) / bandDeg).toInt().coerceIn(0, nb - 1)
    fun bandArray(b: Int): IntArray = bands[b]
    fun raOf(i: Int) = ra[i]

    inline fun visit(i: Int, vx: Double, vy: Double, vz: Double, cosR: Double, maxMag: Double, action: (Int) -> Unit) {
        if (mag[i] <= maxMag && x[i] * vx + y[i] * vy + z[i] * vz >= cosR) action(i)
    }

    inline fun scanRange(arr: IntArray, lo: Double, hi: Double, vx: Double, vy: Double, vz: Double, cosR: Double, maxMag: Double, action: (Int) -> Unit) {
        // бинарный поиск начала диапазона
        var l = 0
        var r = arr.size
        while (l < r) {
            val m = (l + r) ushr 1
            if (raOf(arr[m]) < lo) l = m + 1 else r = m
        }
        var k = l
        while (k < arr.size && raOf(arr[k]) <= hi) {
            visit(arr[k], vx, vy, vz, cosR, maxMag, action)
            k++
        }
    }

    /** Ближайшая звезда с блеском ≤ [maxMag] не дальше [radiusDeg]; −1 — нет. */
    fun nearest(vx: Double, vy: Double, vz: Double, radiusDeg: Double, maxMag: Double): Int {
        var best = -1
        var bestDot = -2.0
        forEachWithin(vx, vy, vz, radiusDeg, maxMag) { i ->
            val d = x[i] * vx + y[i] * vy + z[i] * vz
            if (d > bestDot) {
                bestDot = d; best = i
            }
        }
        return best
    }

    fun angleRad(i: Int, j: Int): Double {
        val cx = y[i] * z[j] - z[i] * y[j]
        val cy = z[i] * x[j] - x[i] * z[j]
        val cz = x[i] * y[j] - y[i] * x[j]
        return atan2(sqrt(cx * cx + cy * cy + cz * cz), x[i] * x[j] + y[i] * y[j] + z[i] * z[j])
    }

    private val triangleCache = ConcurrentHashMap<Int, TriangleIndex>()

    /** Индекс локальных треугольников для звёзд ярче [magLimit] (кэшируется с шагом 0.1m). */
    fun triangles(magLimit: Double): TriangleIndex {
        val key = (magLimit * 10).toInt()
        return triangleCache.computeIfAbsent(key) { TriangleIndex.build(this, key / 10.0, K_NEIGHBORS) }
    }

    companion object {
        const val K_NEIGHBORS = 10
        private val cache = ConcurrentHashMap<Catalog, SkyIndex>()
        fun of(catalog: Catalog): SkyIndex = cache.computeIfAbsent(catalog) { SkyIndex(it) }
    }
}

/**
 * Треугольники «звезда + две из её K ближайших соседей» для звёзд до предела блеска.
 * Вершины упорядочены канонически: A — против длинной стороны s1, B — против s2, C — против s3 (s1 ≥ s2 ≥ s3).
 * Ключ поиска: (s2/s1, s3/s1, ln s1) — сетка ячеек для быстрого отбора по допуску.
 */
internal class TriangleIndex private constructor(
    val magLimit: Double,
    val count: Int,
    val a: IntArray,
    val b: IntArray,
    val c: IntArray,
    val r2: FloatArray,
    val r3: FloatArray,
    val s1: FloatArray,
    val parity: ByteArray,
    private val cellStart: IntArray,
    private val order: IntArray,
) {
    /** Перебор треугольников в окне: r2 ± eps, r3 ± eps, s1 ∈ [s1Lo, s1Hi] (радианы). */
    inline fun query(qr2: Double, qr3: Double, eps: Double, s1Lo: Double, s1Hi: Double, action: (Int) -> Boolean) {
        val i0 = bin2(qr2 - eps)
        val i1 = bin2(qr2 + eps)
        val j0 = bin3(qr3 - eps)
        val j1 = bin3(qr3 + eps)
        val k0 = binS(s1Lo)
        val k1 = binS(s1Hi)
        for (i in i0..i1) for (j in j0..j1) for (k in k0..k1) {
            val cell = (i * NB3 + j) * NBS + k
            for (p in cellStartAt(cell) until cellStartAt(cell + 1)) {
                val t = orderAt(p)
                if (abs(r2[t] - qr2) <= eps && abs(r3[t] - qr3) <= eps && s1[t] >= s1Lo && s1[t] <= s1Hi) {
                    if (!action(t)) return
                }
            }
        }
    }

    fun cellStartAt(i: Int) = cellStart[i]
    fun orderAt(i: Int) = order[i]

    companion object {
        const val NB2 = 25 // r2 ∈ [0.5, 1]
        const val NB3 = 50 // r3 ∈ [0, 1]
        const val NBS = 100 // ln s1 ∈ [ln 0.05°, ln 180°]
        private val LN_MIN = ln(Math.toRadians(0.05))
        private val LN_MAX = ln(PI)

        fun bin2(r: Double) = floor((r - 0.5) / 0.5 * NB2).toInt().coerceIn(0, NB2 - 1)
        fun bin3(r: Double) = floor(r * NB3).toInt().coerceIn(0, NB3 - 1)
        fun binS(s: Double) = floor((ln(max(s, 1e-9)) - LN_MIN) / (LN_MAX - LN_MIN) * NBS).toInt().coerceIn(0, NBS - 1)

        fun build(sky: SkyIndex, magLimit: Double, k: Int): TriangleIndex {
            // звёзды подмножества — первые m в списке по блеску
            var m = 0
            while (m < sky.n && sky.mag[m] <= magLimit) m++
            val knn = Array(m) { IntArray(0) }
            for (i in 0 until m) {
                var r = Math.toDegrees(acos((1 - 2.0 * 2.5 * k / max(m, 1)).coerceIn(-1.0, 1.0))).coerceIn(0.2, 180.0)
                var found: List<Pair<Int, Double>>
                while (true) {
                    val acc = ArrayList<Pair<Int, Double>>()
                    sky.forEachWithin(sky.x[i], sky.y[i], sky.z[i], r, magLimit) { j ->
                        if (j != i) acc.add(j to (sky.x[i] * sky.x[j] + sky.y[i] * sky.y[j] + sky.z[i] * sky.z[j]))
                    }
                    found = acc
                    if (found.size >= k || r >= 180.0 || found.size >= m - 1) break
                    r = min(180.0, r * 1.6)
                }
                knn[i] = found.sortedByDescending { it.second }.take(k).map { it.first }.toIntArray()
            }
            val ta = IntArrayList()
            val tb = IntArrayList()
            val tc = IntArrayList()
            val fr2 = FloatArrayList()
            val fr3 = FloatArrayList()
            val fs1 = FloatArrayList()
            val par = ByteArrayList()
            fun owns(v: Int, p: Int, q: Int): Boolean = knn[v].contains(p) && knn[v].contains(q)
            for (i in 0 until m) {
                val nb = knn[i]
                for (u in nb.indices) for (w in u + 1 until nb.size) {
                    val j = nb[u]
                    val l = nb[w]
                    // каждый треугольник — один раз: от вершины с наименьшим номером среди «владельцев»
                    if (j < i && owns(j, i, l)) continue
                    if (l < i && owns(l, i, j)) continue
                    val dil = sky.angleRad(i, l)
                    val dij = sky.angleRad(i, j)
                    val djl = sky.angleRad(j, l)
                    // противолежащие стороны: i ↔ djl, j ↔ dil, l ↔ dij
                    val v = intArrayOf(i, j, l)
                    val s = doubleArrayOf(djl, dil, dij)
                    sort3(v, s)
                    if (s[0] <= 0) continue
                    ta.add(v[0]); tb.add(v[1]); tc.add(v[2])
                    fr2.add((s[1] / s[0]).toFloat()); fr3.add((s[2] / s[0]).toFloat()); fs1.add(s[0].toFloat())
                    par.add(parity(sky, v[0], v[1], v[2]))
                }
            }
            val nt = ta.size
            val cells = NB2 * NB3 * NBS
            val cellOf = IntArray(nt) { t -> (bin2(fr2[t].toDouble()) * NB3 + bin3(fr3[t].toDouble())) * NBS + binS(fs1[t].toDouble()) }
            val start = IntArray(cells + 1)
            for (t in 0 until nt) start[cellOf[t] + 1]++
            for (q in 0 until cells) start[q + 1] += start[q]
            val fill = start.copyOf()
            val order = IntArray(nt)
            for (t in 0 until nt) order[fill[cellOf[t]]++] = t
            return TriangleIndex(
                magLimit, nt, ta.toArray(), tb.toArray(), tc.toArray(), fr2.toArray(), fr3.toArray(), fs1.toArray(),
                par.toArray(), start, order,
            )
        }

        /** Сортировка вершин по убыванию противолежащих сторон. */
        fun sort3(v: IntArray, s: DoubleArray) {
            for (p in 0 until 2) for (q in 0 until 2 - p) {
                if (s[q] < s[q + 1]) {
                    val ts = s[q]; s[q] = s[q + 1]; s[q + 1] = ts
                    val tv = v[q]; v[q] = v[q + 1]; v[q + 1] = tv
                }
            }
        }

        fun parity(sky: SkyIndex, i: Int, j: Int, l: Int): Byte {
            val det = sky.x[i] * (sky.y[j] * sky.z[l] - sky.z[j] * sky.y[l]) -
                sky.y[i] * (sky.x[j] * sky.z[l] - sky.z[j] * sky.x[l]) +
                sky.z[i] * (sky.x[j] * sky.y[l] - sky.y[j] * sky.x[l])
            return if (det >= 0) 1 else -1
        }
    }
}

internal class IntArrayList {
    private var a = IntArray(1024)
    var size = 0
        private set

    fun add(v: Int) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }

    operator fun get(i: Int) = a[i]
    fun toArray(): IntArray = a.copyOf(size)
}

internal class FloatArrayList {
    private var a = FloatArray(1024)
    var size = 0
        private set

    fun add(v: Float) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }

    operator fun get(i: Int) = a[i]
    fun toArray(): FloatArray = a.copyOf(size)
}

internal class ByteArrayList {
    private var a = ByteArray(1024)
    var size = 0
        private set

    fun add(v: Byte) {
        if (size == a.size) a = a.copyOf(size * 2)
        a[size++] = v
    }

    fun toArray(): ByteArray = a.copyOf(size)
}

