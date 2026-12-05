package starguide.app.process

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import starguide.app.AppContainer
import starguide.app.MainActivity
import starguide.app.R
import starguide.app.StarGuideApp
import starguide.app.camera.CaptureSessionInfo
import starguide.app.camera.MediaSaver
import starguide.app.data.releaseUnused
import starguide.app.syncCoreLanguage
import starguide.core.image.FloatImage
import starguide.core.image.Stretch
import starguide.core.image.Tiff16
import starguide.core.journal.JournalEntry
import starguide.core.stack.FileFrameStore
import starguide.core.stack.StackMethod
import starguide.core.stack.StackOptions
import starguide.core.stack.Stacker
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.math.max
import starguide.core.text.truncateSafe

/** Что сложить: сессия съёмки ([sessionId]) или снимки по ссылкам ([lights], [darks]). */
@Serializable
data class StackRequest(
    val sessionId: String? = null,
    val lights: List<String> = emptyList(),
    val darks: List<String> = emptyList(),
    val method: String = StackMethod.AUTO.name,
)

/** Отброшенный кадр: номер (с 1, в порядке выбора) и причина на языке интерфейса. */
@Serializable
data class Rejection(val index: Int, val reason: String)

/** Источник кадра: RAW-копия своей съёмки или снимок по ссылке; выдержка (с), если известна. */
sealed interface FrameSource {
    val exposureS: Double?

    data class Raw(val file: File, override val exposureS: Double?) : FrameSource
    data class Media(val uri: String, override val exposureS: Double?) : FrameSource
}

/** Решение при запуске работы сложения (см. [StackWorker.startDecision]). */
enum class StackStart { RUN, RETRY, GIVE_UP }

/** Этап сложения (для прогресса). */
enum class StackPhase { READING, STACKING, SAVING }

/**
 * Сложение в фоне: кадры по одному читаются ([FrameDecoders]) во временное хранилище `cacheDir/stack/<id>`
 * ([FileFrameStore]), складываются ([Stacker]), результат — 16-битный TIFF (линейный) и JPEG (авто-растяжение)
 * в Pictures/StarGuide/stack-<время>/, запись в журнал. Временные файлы удаляются при любом исходе.
 * Работает как foreground-сервис (mediaProcessing на API 35+, dataSync ниже) с уведомлением прогресса.
 */
class StackWorker(appContext: Context, params: WorkerParameters) : CoroutineWorker(appContext, params) {
    private var lastNotified = -1
    private var lastProgressMs = 0L

    override suspend fun getForegroundInfo(): ForegroundInfo = foregroundInfo(applicationContext.getString(R.string.proc_phase_queued), null)

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        syncCoreLanguage(ctx)
        val container = (ctx as? StarGuideApp)?.container ?: return fail("no app container")
        val name = inputData.getString(KEY_REQUEST) ?: return fail(ctx.getString(R.string.proc_err_request))
        val reqFile = File(requestsDir(ctx), name)
        val request = runCatching { JSON.decodeFromString(StackRequest.serializer(), reqFile.readText()) }.getOrNull()
            ?: return fail(ctx.getString(R.string.proc_err_request))
        // Foreground-сервис из фона (Android 12+, перезапуск после гибели процесса) может быть запрещён: тогда система
        // остановит работу через 10 минут и запустит её снова с нуля. Поэтому — повтор позже с просьбой открыть
        // приложение, не больше MAX_ATTEMPTS попыток (последняя — как получится, в фоне).
        val foregroundOk = runAttemptCount < MAX_ATTEMPTS && try {
            setForeground(foregroundInfo(ctx.getString(R.string.proc_phase_queued), null))
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        when (startDecision(runAttemptCount, foregroundOk)) {
            StackStart.GIVE_UP -> {
                reqFile.delete()
                releaseInputs(container, request)
                val msg = ctx.getString(R.string.plat_stack_gave_up)
                notifyUser(ctx, msg)
                return fail(msg)
            }
            StackStart.RETRY -> {
                notifyUser(ctx, ctx.getString(R.string.plat_stack_open_app))
                return Result.retry()
            }
            StackStart.RUN -> NotificationManagerCompat.from(ctx).cancel(USER_NOTIFICATION_ID)
        }
        val work = File(ctx.cacheDir, "stack/$id")
        // складываемую сессию не удалят ни кнопка «Удалить копии», ни уборка
        request.sessionId?.let(container.sessions::pin)
        return try {
            work.deleteRecursively()
            val out = withContext(Dispatchers.Default) { stack(ctx, container, request, work) }
            reqFile.delete()
            // копии RAW сложенной сессии больше не нужны; session.json — пока нет записи журнала
            request.sessionId?.let { sid ->
                container.sessions.unpin(sid)
                withContext(Dispatchers.IO) { runCatching { container.sessions.onStacked(sid, out.getString(KEY_ENTRY) != null) } }
            }
            releaseInputs(container, request)
            Result.success(out)
        } catch (e: CancellationException) {
            throw e
        } catch (e: FrameDecodeException) {
            reqFile.delete()
            releaseInputs(container, request)
            fail(e.userMessage(ctx))
        } catch (e: OutOfMemoryError) {
            reqFile.delete()
            releaseInputs(container, request)
            fail(ctx.getString(R.string.proc_err_stack_memory))
        } catch (e: Exception) {
            reqFile.delete()
            releaseInputs(container, request)
            fail(e.message ?: e.javaClass.simpleName)
        } finally {
            request.sessionId?.let(container.sessions::unpin)
            work.deleteRecursively()
        }
    }

    private fun fail(message: String) = Result.failure(workDataOf(KEY_ERROR to message))

    /**
     * Сложение закончено (готово или окончательно не удалось): постоянные права на входные снимки больше не нужны —
     * кроме тех, что держит журнал. Результат — свой снимок в MediaStore, права на него не нужны. Пока журнал не
     * прочитан (5 с), ничего не отдаётся.
     */
    private suspend fun releaseInputs(container: AppContainer, request: StackRequest) {
        val uris = request.lights + request.darks
        if (uris.isEmpty()) return
        withTimeoutOrNull(5_000) { container.journal.loaded.first { it } } ?: return
        val keep = starguide.app.data.journalUris(container.journal.entries.value)
        withContext(Dispatchers.IO) { container.uriGrants.releaseUnused(uris, keep) }
    }

    /** Уведомление для пользователя (не прогресс): «откройте приложение» или почему сложение не сделано. */
    @SuppressLint("MissingPermission") // проверено в canNotify
    private fun notifyUser(ctx: Context, text: String) {
        if (!starguide.app.plan.ClearNightWorker.canNotify(ctx)) return
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 1, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_process)
            .setColor(ContextCompat.getColor(ctx, R.color.night_accent))
            .setContentTitle(ctx.getString(R.string.proc_notify_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(ctx).notify(USER_NOTIFICATION_ID, n) }
    }

    private suspend fun stack(ctx: Context, container: AppContainer, request: StackRequest, work: File): Data {
        val session: CaptureSessionInfo?
        val lightSources: List<FrameSource>
        val darkSources: List<FrameSource>
        if (request.sessionId != null) {
            val dir = File(container.sessionsDir, request.sessionId)
            session = readSession(dir) ?: throw IllegalArgumentException(ctx.getString(R.string.proc_err_no_session))
            val (l, d) = sessionSources(dir, session)
            lightSources = l
            darkSources = d
        } else {
            session = null
            lightSources = request.lights.map { FrameSource.Media(it, null) }
            darkSources = request.darks.map { FrameSource.Media(it, null) }
        }
        val total = lightSources.size
        if (total < 2) throw IllegalArgumentException(ctx.getString(R.string.proc_err_few_frames, total, total))
        val maxPixels = pixelBudget(Runtime.getRuntime().maxMemory())
        val zone = container.settings.settings.value.place?.zone() ?: ZoneId.systemDefault()

        // 1. чтение кадров по одному в файлы
        val lights = FileFrameStore(File(work, "lights"))
        val storeToOriginal = ArrayList<Int>()
        val exposures = HashMap<Int, Double?>()
        val rejected = ArrayList<Rejection>()
        var firstTime: Instant? = null
        var iso: Int? = null
        for ((i, src) in lightSources.withIndex()) {
            currentCoroutineContext().ensureActive()
            progress(ctx, StackPhase.READING, 0.35f * i / total, i, total)
            try {
                val img = decode(ctx, src, maxPixels)
                lights.add(img)
                storeToOriginal.add(i)
                var exp = src.exposureS
                if (src is FrameSource.Media) {
                    val ex = FrameDecoders.readExif(ctx, src.uri.toUri(), zone)
                    if (exp == null) exp = ex.exposureS
                    if (firstTime == null) firstTime = ex.time
                    if (iso == null) iso = ex.iso
                }
                exposures[i] = exp
            } catch (e: FrameDecodeException) {
                rejected.add(Rejection(i + 1, e.userMessage(ctx)))
            } catch (e: IllegalArgumentException) {
                // кадр другого размера, чем первый
                rejected.add(Rejection(i + 1, ctx.getString(R.string.proc_reject_size)))
            }
        }
        if (lights.count < 2) throw IllegalArgumentException(ctx.getString(R.string.proc_err_few_frames, lights.count, total))
        val darks = FileFrameStore(File(work, "darks"))
        for (src in darkSources) {
            currentCoroutineContext().ensureActive()
            try {
                val img = decode(ctx, src, maxPixels)
                if (img.width == lights.width && img.height == lights.height && img.channels == lights.channels) darks.add(img)
            } catch (e: FrameDecodeException) {
                // негодный тёмный кадр просто пропускаем
            } catch (e: IllegalArgumentException) {
                // другого размера — тоже
            }
        }

        // 2. сложение
        val method = runCatching { StackMethod.valueOf(request.method) }.getOrDefault(StackMethod.AUTO)
        val job = currentCoroutineContext()
        var image: FloatImage?
        val used: List<Int>
        run {
            val report = Stacker().stack(
                lights, darks.takeIf { it.count > 0 }, StackOptions(method = method),
                progress = { p -> progress(ctx, StackPhase.STACKING, 0.35f + 0.6f * p, 0, 0) },
                cancel = { isStopped || !job.isActive },
            )
            image = report.image
            used = report.used.map { storeToOriginal[it] }
            for ((k, reason) in report.rejected) rejected.add(Rejection(storeToOriginal[k] + 1, reason))
        }
        lights.clear()
        darks.clear()
        rejected.sortBy { it.index }

        // 3. результат: TIFF (линейный), затем JPEG (растяжение); большие массивы освобождаются по ходу
        progress(ctx, StackPhase.SAVING, 0.96f, 0, 0)
        val now = container.clock.now()
        val ts = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneId.systemDefault()).format(now)
        val folder = "stack-$ts"
        val tiffUri = MediaSaver.save(ctx, folder, "SG_stack_$ts.tif", "image/tiff") { Tiff16.write(image!!, it) }
        var stretched: FloatImage? = Stretch.auto(image!!)
        image = null
        val bmp = FrameDecoders.floatToBitmap(stretched!!)
        stretched = null
        val jpegUri = try {
            MediaSaver.save(ctx, folder, "SG_stack_$ts.jpg", "image/jpeg") { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        } finally {
            bmp.recycle()
        }

        // 4. журнал (ошибка журнала не отменяет готовый результат)
        val usedExp = used.map { exposures[it] }
        val totalS = if (usedExp.isNotEmpty() && usedExp.all { it != null }) usedExp.sumOf { it!! } else null
        val entryId = "stack-$ts"
        val entry = JournalEntry(
            id = entryId,
            createdAt = now.toEpochMilli(),
            observedAt = session?.startedAtMs ?: firstTime?.toEpochMilli() ?: now.toEpochMilli(),
            title = session?.targetId?.let { container.catalog.hit(it)?.title }
                ?: ctx.resources.getQuantityString(R.plurals.proc_stack_entry_title, used.size, used.size),
            targetIds = listOfNotNull(session?.targetId),
            lensLabel = session?.lensLabel?.takeIf { it.isNotBlank() },
            focalMm = session?.focalMm,
            exposureS = usedExp.firstNotNullOfOrNull { it } ?: session?.settings?.exposureS,
            iso = session?.frames?.firstNotNullOfOrNull { f -> f.iso.takeIf { !f.dark } } ?: session?.settings?.iso ?: iso,
            frames = used.size,
            totalIntegrationS = totalS,
            latRounded = session?.latRounded,
            lonRounded = session?.lonRounded,
            bortle = container.settings.settings.value.skyBortle,
            photoUris = listOf(jpegUri.toString()),
            source = "stack",
        )
        val journalOk = runCatching { container.journal.add(entry) }.isSuccess
        progress(ctx, StackPhase.SAVING, 1f, 0, 0)
        return workDataOf(
            KEY_JPEG to jpegUri.toString(),
            KEY_TIFF to tiffUri.toString(),
            KEY_USED to used.size,
            KEY_TOTAL to total,
            KEY_REJECTED to encodeRejected(rejected),
            KEY_ENTRY to if (journalOk) entryId else null,
        )
    }

    private fun decode(ctx: Context, src: FrameSource, maxPixels: Int): FloatImage = when (src) {
        is FrameSource.Media -> FrameDecoders.decode(ctx, src.uri.toUri(), maxPixels)
        is FrameSource.Raw -> FrameDecoders.decodeRaw16(src.file).let { img ->
            if (img.width.toLong() * img.height <= maxPixels) {
                img
            } else {
                val (tw, th) = FrameDecoders.targetSize(img.width, img.height, maxPixels.toLong())
                img.downscaled(max(tw, th)).first
            }
        }
    }

    /** Прогресс для экрана (не чаще 4 раз в секунду) и уведомления (по процентам). */
    private fun progress(ctx: Context, phase: StackPhase, fraction: Float, done: Int, total: Int) {
        val t = System.currentTimeMillis()
        val pct = (fraction * 100).toInt()
        if (t - lastProgressMs < 250 && pct != 100 && done == 0) return
        lastProgressMs = t
        setProgressAsync(workDataOf(KEY_PHASE to phase.name, KEY_FRACTION to fraction, KEY_DONE to done, KEY_COUNT to total))
        if (pct != lastNotified) {
            lastNotified = pct
            val text = when (phase) {
                StackPhase.READING -> ctx.getString(R.string.proc_phase_reading, done + 1, total)
                StackPhase.STACKING -> ctx.getString(R.string.proc_phase_aligning)
                StackPhase.SAVING -> ctx.getString(R.string.proc_phase_saving)
            }
            runCatching { setForegroundAsync(foregroundInfo(text, fraction)) }
        }
    }

    /** Красный режим по текущим настройкам (на момент показа уведомления). */
    private fun redMode(ctx: Context): Boolean = (ctx as? StarGuideApp)?.container?.settings?.settings?.value?.redMode == true

    private fun foregroundInfo(text: String, fraction: Float?): ForegroundInfo {
        val ctx = applicationContext
        ensureChannel(ctx)
        val open = PendingIntent.getActivity(
            ctx, 0, Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_process)
            .setColor(ContextCompat.getColor(ctx, if (redMode(ctx)) R.color.night_red_dark else R.color.night_accent))
            .setContentTitle(ctx.getString(R.string.proc_notify_title))
            .setContentText(text)
            .setProgress(100, ((fraction ?: 0f) * 100).toInt(), fraction == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, ctx.getString(R.string.action_cancel), WorkManager.getInstance(ctx).createCancelPendingIntent(id))
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        return ForegroundInfo(NOTIFICATION_ID, n, type)
    }

    companion object {
        const val UNIQUE_NAME = "stack"
        const val KEY_REQUEST = "request"
        const val KEY_PHASE = "phase"
        const val KEY_FRACTION = "fraction"
        const val KEY_DONE = "done"
        const val KEY_COUNT = "count"
        const val KEY_JPEG = "jpeg"
        const val KEY_TIFF = "tiff"
        const val KEY_USED = "used"
        const val KEY_TOTAL = "total"
        const val KEY_REJECTED = "rejected"
        const val KEY_ENTRY = "entry"
        const val KEY_ERROR = "error"
        const val CHANNEL_ID = "processing"
        const val NOTIFICATION_ID = 4201
        const val USER_NOTIFICATION_ID = 4202

        /** Сколько раз сложение запускается (в том числе после гибели процесса), прежде чем сдаться. */
        const val MAX_ATTEMPTS = 3

        /** Пауза перед повтором (дальше растёт экспоненциально). */
        const val BACKOFF_S = 30L

        /**
         * Запуск номер [runAttemptCount] (с 0): работать, повторить позже (нет foreground-сервиса — уйти и попросить
         * открыть приложение) или сдаться. Последняя попытка без foreground-сервиса всё же работает (в фоне).
         */
        internal fun startDecision(runAttemptCount: Int, foregroundOk: Boolean): StackStart = when {
            runAttemptCount >= MAX_ATTEMPTS -> StackStart.GIVE_UP
            foregroundOk -> StackStart.RUN
            runAttemptCount < MAX_ATTEMPTS - 1 -> StackStart.RETRY
            else -> StackStart.RUN
        }

        /** Не больше стольких отброшенных кадров в результате (лимит Data — 10 КБ). */
        private const val MAX_REJECTED_IN_DATA = 40
        private const val MAX_REASON = 120
        private const val MAX_REJECTED_BYTES = 6000

        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        fun requestsDir(ctx: Context) = File(ctx.noBackupFilesDir, "stack-requests")

        /** Записать запрос в файл (список ссылок может не влезть в Data) и вернуть входные данные работы. */
        fun inputFor(ctx: Context, request: StackRequest): Data {
            val dir = requestsDir(ctx).apply { mkdirs() }
            // старые запросы (прерванные работы) — убрать
            val cutoff = System.currentTimeMillis() - 3L * 24 * 3600 * 1000
            dir.listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
            val name = UUID.randomUUID().toString() + ".json"
            File(dir, name).writeText(JSON.encodeToString(StackRequest.serializer(), request))
            return workDataOf(KEY_REQUEST to name)
        }

        fun ensureChannel(ctx: Context) {
            val channel = NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName(ctx.getString(R.string.proc_channel))
                .setDescription(ctx.getString(R.string.proc_channel_desc))
                .build()
            NotificationManagerCompat.from(ctx).createNotificationChannel(channel)
        }

        /** Отброшенные для результата работы: не больше [MAX_REJECTED_IN_DATA] и ~[MAX_REJECTED_BYTES] байт UTF-8. */
        fun encodeRejected(list: List<Rejection>): String {
            val out = ArrayList<Rejection>()
            var bytes = 2
            for (r in list) {
                if (out.size >= MAX_REJECTED_IN_DATA) break
                val item = r.copy(reason = r.reason.truncateSafe(MAX_REASON))
                val size = item.reason.toByteArray(Charsets.UTF_8).size + 32
                if (bytes + size > MAX_REJECTED_BYTES) break
                bytes += size
                out.add(item)
            }
            return JSON.encodeToString(ListSerializer(Rejection.serializer()), out)
        }

        fun decodeRejected(s: String?): List<Rejection> =
            s?.let { runCatching { JSON.decodeFromString(ListSerializer(Rejection.serializer()), it) }.getOrNull() }.orEmpty()

        fun readSession(dir: File): CaptureSessionInfo? =
            runCatching { JSON.decodeFromString(CaptureSessionInfo.serializer(), File(dir, "session.json").readText()) }.getOrNull()
    }
}

/**
 * Кадры сессии съёмки: RAW-копии (`.raw16`), если они есть у всех светлых кадров, иначе JPEG (или DNG) из галереи.
 * Тёмные — в том же виде, что светлые. Выдержка — из метаданных кадра или настроек серии.
 */
fun sessionSources(dir: File, info: CaptureSessionInfo): Pair<List<FrameSource>, List<FrameSource>> {
    val lights = info.frames.filter { !it.dark }.sortedBy { it.index }
    val darks = info.frames.filter { it.dark }.sortedBy { it.index }
    fun rawOf(f: starguide.app.camera.CapturedFrame) = f.rawFile?.let { File(dir, it) }?.takeIf { it.isFile }
    fun exp(f: starguide.app.camera.CapturedFrame) = f.exposureNs?.let { it / 1e9 } ?: info.settings.exposureS
    val useRaw = lights.isNotEmpty() && lights.all { rawOf(it) != null }
    fun src(f: starguide.app.camera.CapturedFrame): FrameSource? =
        if (useRaw) rawOf(f)?.let { FrameSource.Raw(it, exp(f)) } else (f.jpegUri ?: f.dngUri)?.let { FrameSource.Media(it, exp(f)) }
    return lights.mapNotNull(::src) to darks.mapNotNull(::src)
}

/**
 * Наибольшее число пикселей кадра для сложения при куче [maxMemoryBytes]: на выходе одновременно живут результат
 * и его растянутая копия (2 × 12 байт на пиксель RGB) — плюс запас на всё остальное.
 */
fun pixelBudget(maxMemoryBytes: Long): Int =
    ((maxMemoryBytes - 96L * 1024 * 1024) / 26).coerceIn(2_000_000L, FrameDecoders.DEFAULT_MAX_PIXELS.toLong()).toInt()
