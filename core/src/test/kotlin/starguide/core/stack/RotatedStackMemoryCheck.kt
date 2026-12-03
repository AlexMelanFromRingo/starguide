package starguide.core.stack

import kotlin.system.exitProcess

/**
 * Сложение в отдельной JVM (тест задаёт -Xmx): [FRAMES] кадров 4000×3000×3 (12 Мп RGB, как в 5.2 проекта)
 * из [AnalyticStore] — кадры генерируются по запросу, на диск ничего не пишется, все кадры в памяти не держатся.
 * Аргумент — поворот (градусы) всех кадров, кроме опорного, относительно опорного.
 * Выход 0 и «OK …» — успех, 3 — нехватка памяти.
 */
object RotatedStackMemoryCheck {
    const val FRAMES = 9
    const val W = 4000
    const val H = 3000

    @JvmStatic
    fun main(args: Array<String>) {
        val deg = args[0].toDouble()
        val stars = AnalyticStore.randomStars(W, H, 400, 1)
        val tf = List(FRAMES) { i -> if (i == 0) Transform2D.IDENTITY else AnalyticStore.rotAboutCenter(W, H, deg + 0.05 * i, 2.0 * i, -1.5 * i) }
        val store = AnalyticStore(W, H, 3, stars, tf)
        try {
            val t0 = System.nanoTime()
            val r = Stacker().stack(store)
            val frameBytes = W.toLong() * H * 3 * 4
            println(
                "OK deg=$deg used=${r.used.size} rejected=${r.rejected.size} ${(System.nanoTime() - t0) / 1_000_000}ms " +
                    "maxRegion=${store.maxRegionBytes.get() shr 20}MB read=${store.bytesRead.get() shr 20}MB " +
                    "(%.1f× of all frames)".format(store.bytesRead.get().toDouble() / (frameBytes * FRAMES)),
            )
            exitProcess(0)
        } catch (e: OutOfMemoryError) {
            println("OOM deg=$deg maxRegionSoFar=${store.maxRegionBytes.get() shr 20}MB: ${e.message}")
            exitProcess(3)
        }
    }
}
