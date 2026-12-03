package starguide.core.image

/** Устойчивая статистика (медиана, MAD) без сортировки целиком: quickselect по копии. */
object Stats {
    /** Медиана первых [n] элементов массива (массив переупорядочивается). NaN не допускаются. */
    fun medianInPlace(a: FloatArray, n: Int = a.size): Float {
        if (n <= 0) return 0f
        val k = n / 2
        val hi = select(a, 0, n - 1, k)
        if (n and 1 == 1) return hi
        // для чётного n — среднее двух центральных: максимум левой части
        var lo = a[0]
        for (i in 1 until k) if (a[i] > lo) lo = a[i]
        return (lo + hi) * 0.5f
    }

    /** k-я порядковая статистика на отрезке [l, r] (переупорядочивает массив). */
    fun select(a: FloatArray, l0: Int, r0: Int, k: Int): Float {
        var l = l0
        var r = r0
        while (r > l) {
            // медиана трёх как опорный
            val m = (l + r) ushr 1
            if (a[m] < a[l]) swap(a, m, l)
            if (a[r] < a[l]) swap(a, r, l)
            if (a[r] < a[m]) swap(a, r, m)
            val pivot = a[m]
            var i = l
            var j = r
            while (i <= j) {
                while (a[i] < pivot) i++
                while (a[j] > pivot) j--
                if (i <= j) {
                    swap(a, i, j); i++; j--
                }
            }
            if (k <= j) r = j else if (k >= i) l = i else return a[k]
        }
        return a[k]
    }

    private fun swap(a: FloatArray, i: Int, j: Int) {
        val t = a[i]; a[i] = a[j]; a[j] = t
    }

    /**
     * Медиана и MAD (нормированный ×1.4826, т. е. оценка σ) по выборке не более [maxSamples] значений
     * из отрезка [offset, offset + count) массива с шагом; NaN и ±∞ пропускаются.
     */
    fun medianSigma(data: FloatArray, offset: Int, count: Int, maxSamples: Int = 400_000): Pair<Float, Float> {
        if (count <= 0) return 0f to 0f
        val step = maxOf(1, count / maxSamples)
        val buf = FloatArray((count + step - 1) / step)
        var n = 0
        var i = offset
        val end = offset + count
        while (i < end) {
            val v = data[i]
            if (v.isFinite()) buf[n++] = v
            i += step
        }
        if (n == 0) return 0f to 0f
        val med = medianInPlace(buf, n)
        for (j in 0 until n) buf[j] = kotlin.math.abs(buf[j] - med)
        val mad = medianInPlace(buf, n)
        return med to mad * 1.4826f
    }
}
