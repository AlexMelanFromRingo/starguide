package starguide.core.stack

import starguide.core.catalog.Catalog
import starguide.core.testing.SyntheticSky
import java.io.File
import java.lang.management.ManagementFactory
import kotlin.system.exitProcess

/**
 * Проверка памяти сложения в отдельной JVM (тест запускает её с `-Xmx512m`):
 * 30 кадров 2000×1500×3 в [FileFrameStore] (≈ 1 ГБ во float, 540 МБ на диске) → [Stacker].
 * Если бы сложение держало кадры в памяти, JVM упала бы с OutOfMemoryError.
 * Аргументы: пустая папка для кадров; необязательно «memory» — контрольный режим: те же кадры в [MemoryFrameStore]
 * (должен упасть по памяти, это доказывает, что проверка что-то проверяет).
 * Код выхода 0 и строка «OK …» — успех, 3 — нехватка памяти.
 */
object StackMemoryCheck {
    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args[0])
        val inMemory = args.getOrNull(1) == "memory"
        val frames = 30
        try {
            val t0 = System.nanoTime()
            val fileStore = FileFrameStore(dir)
            fileStore.clear()
            val held = ArrayList<starguide.core.image.FloatImage>()
            for ((img, _) in SyntheticSky.frames(
                Catalog.default, 83.8, -5.4, 60.0, 2000, 1500, frames, maxShiftPx = 10.0, maxRotationDeg = 0.3,
                noise = 0.02, seed = 5, channels = 3, snrMag = 5.0,
            )) {
                if (inMemory) held.add(img) else fileStore.add(img)
            }
            val store: FrameStore = if (inMemory) MemoryFrameStore(held) else fileStore
            val t1 = System.nanoTime()
            var peak = 0L
            val rt = Runtime.getRuntime()
            val sampler = Thread {
                while (!Thread.currentThread().isInterrupted) {
                    peak = maxOf(peak, rt.totalMemory() - rt.freeMemory())
                    try {
                        Thread.sleep(20)
                    } catch (e: InterruptedException) {
                        break
                    }
                }
            }.apply { isDaemon = true; start() }
            val report = Stacker().stack(store)
            sampler.interrupt()
            val t2 = System.nanoTime()
            val heapPools = ManagementFactory.getMemoryPoolMXBeans().filter { it.type == java.lang.management.MemoryType.HEAP }
            println(
                "OK used=${report.used.size} rejected=${report.rejected.size} maxHeap=${rt.maxMemory() shr 20}MB " +
                    "peakSampled=${peak shr 20}MB poolPeaks=${heapPools.sumOf { it.peakUsage.used } shr 20}MB " +
                    "generate=${(t1 - t0) / 1_000_000}ms stack=${(t2 - t1) / 1_000_000}ms",
            )
            fileStore.clear()
            exitProcess(0)
        } catch (e: OutOfMemoryError) {
            println("OOM: ${e.message}")
            exitProcess(3)
        }
    }
}
