package starguide.core.image

/** Порядок цветов в блоке 2×2 матрицы Байера (строка 0, затем строка 1). */
enum class CfaPattern { RGGB, GRBG, GBRG, BGGR }

object Bayer {
    /**
     * «Суперпиксель»: каждый блок 2×2 сырого кадра → один RGB-пиксель (вдвое меньше по каждой стороне), без интерполяции.
     *
     * @param raw сырые 16-битные значения без знака (как у `RAW_SENSOR`); читаются как `v and 0xFFFF`
     * @param rowStride шаг строки в элементах `short` (не в байтах!)
     * @param blackLevel чёрный уровень: 1 значение или 4 — по позициям блока 2×2 в порядке строк
     *   (индекс = столбец + 2·строка, как `BlackLevelPattern.copyTo`)
     * @param whiteLevel уровень насыщения (`SENSOR_INFO_WHITE_LEVEL`)
     * @param wbGains усиления баланса белого: 3 (R, G, B) или 4 (R, G чётных строк, G нечётных строк, B — как `RggbChannelVector`)
     * @return RGB, 0..1 для ненасыщенных пикселей при единичных усилениях; отрицательные значения после вычитания
     *   чёрного уровня сохраняются (шум фона не обрезается, это важно для сложения)
     */
    fun superpixel(
        raw: ShortArray,
        w: Int,
        h: Int,
        rowStride: Int,
        cfa: CfaPattern,
        blackLevel: FloatArray,
        whiteLevel: Float,
        wbGains: FloatArray,
    ): FloatImage {
        require(w >= 2 && h >= 2) { "сырой кадр слишком мал: ${w}×$h" }
        require(rowStride >= w) { "rowStride ($rowStride) меньше ширины ($w)" }
        require(raw.size.toLong() >= (h - 1).toLong() * rowStride + w) { "массив RAW меньше заявленного размера" }
        require(blackLevel.size == 1 || blackLevel.size == 4) { "blackLevel: нужно 1 или 4 значения" }
        require(wbGains.size == 3 || wbGains.size == 4) { "wbGains: нужно 3 или 4 значения" }
        val ow = w / 2
        val oh = h / 2
        val out = FloatImage(ow, oh, 3)
        val n = ow * oh
        // цвет каждой позиции блока (индекс = col + 2·row): 0 = R, 1 = G, 2 = B
        val colors = when (cfa) {
            CfaPattern.RGGB -> intArrayOf(0, 1, 1, 2)
            CfaPattern.GRBG -> intArrayOf(1, 0, 2, 1)
            CfaPattern.GBRG -> intArrayOf(1, 2, 0, 1)
            CfaPattern.BGGR -> intArrayOf(2, 1, 1, 0)
        }
        val black = FloatArray(4) { if (blackLevel.size == 1) blackLevel[0] else blackLevel[it] }
        // усиление для каждой позиции блока
        val gain = FloatArray(4) { pos ->
            val row = pos / 2
            when (colors[pos]) {
                0 -> wbGains[0]
                2 -> if (wbGains.size == 4) wbGains[3] else wbGains[2]
                else -> if (wbGains.size == 4) (if (row == 0) wbGains[1] else wbGains[2]) else wbGains[1]
            }
        }
        // зелёных в блоке два — каждый входит с весом 1/2
        val scale = FloatArray(4) { pos -> gain[pos] / maxOf(1e-6f, whiteLevel - black[pos]) * (if (colors[pos] == 1) 0.5f else 1f) }
        val dst = IntArray(4) { pos -> colors[pos] * n }
        val d = out.data
        for (y in 0 until oh) {
            val r0 = 2 * y * rowStride
            val r1 = r0 + rowStride
            for (x in 0 until ow) {
                val c0 = r0 + 2 * x
                val c1 = r1 + 2 * x
                val i = y * ow + x
                d[dst[0] + i] += ((raw[c0].toInt() and 0xFFFF) - black[0]) * scale[0]
                d[dst[1] + i] += ((raw[c0 + 1].toInt() and 0xFFFF) - black[1]) * scale[1]
                d[dst[2] + i] += ((raw[c1].toInt() and 0xFFFF) - black[2]) * scale[2]
                d[dst[3] + i] += ((raw[c1 + 1].toInt() and 0xFFFF) - black[3]) * scale[3]
            }
        }
        return out
    }
}
