package starguide.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import starguide.core.journal.JournalEntry

/**
 * Постоянные права чтения на чужие снимки (Photo Picker, SAF). Их число ограничено (128–512 на приложение), поэтому
 * право берётся только там, где ссылка нужна после жизни процесса — сложение в WorkManager и запись журнала, — и
 * отдаётся, когда ссылка больше не нужна. Распознавание работает, пока приложение живо, — ему хватает временного права.
 */
interface UriGrants {
    /** Взять постоянное право чтения (если источник его даёт и временное право ещё есть). */
    fun take(uri: String): Boolean

    /** Отдать постоянное право (временное, если есть, остаётся). */
    fun release(uri: String)

    /** Ссылки, на которые у приложения есть постоянное право чтения. */
    fun persisted(): Set<String>

    /** Снимок в MediaStore, сохранённый этим приложением (серия, сложение, подписанный снимок). */
    fun isOwnMedia(uri: String): Boolean

    companion object {
        /** Без прав (тесты, старые контейнеры). */
        val NONE: UriGrants = object : UriGrants {
            override fun take(uri: String) = false
            override fun release(uri: String) {}
            override fun persisted(): Set<String> = emptySet()
            override fun isOwnMedia(uri: String) = false
        }
    }
}

/** Отдать права на [uris], кроме тех, что ещё нужны ([keep]). Не бросает. */
fun UriGrants.releaseUnused(uris: Collection<String>, keep: Set<String>) {
    for (u in uris.toSet()) if (u !in keep) runCatching { release(u) }
}

/** Ссылки, которые держит журнал: фото и подписанные снимки всех записей. */
fun journalUris(entries: List<JournalEntry>): Set<String> =
    entries.flatMapTo(HashSet()) { it.photoUris + listOfNotNull(it.annotatedUri) }

/** Как открыть снимок в чужом просмотрщике. */
enum class ViewerAccess {
    /** С временным правом чтения для просмотрщика: снимок наш или на него есть постоянное право. */
    WITH_GRANT,

    /** Без права: снимок из общей галереи (MediaStore) — просмотрщик читает его сам. */
    WITHOUT_GRANT,

    /** Не открывать: чужая ссылка (например, из импортированного журнала) — передавать право на неё нельзя. */
    REFUSE,
}

/**
 * Решение для ACTION_VIEW. Право чтения передаётся просмотрщику только на ссылки, на которые оно есть у приложения
 * постоянно ([persisted]), или на снимки MediaStore этого приложения ([isOwnMedia]). Иначе ссылка из импортированного
 * журнала (например, на FileProvider самого приложения) открыла бы чужому приложению доступ к его файлам.
 */
fun viewerAccess(uri: String, persisted: Set<String>, isOwnMedia: (String) -> Boolean): ViewerAccess {
    val u = runCatching { java.net.URI(uri) }.getOrNull() ?: return ViewerAccess.REFUSE
    if (!u.scheme.equals("content", ignoreCase = true) || u.rawAuthority.isNullOrEmpty()) return ViewerAccess.REFUSE
    if (uri in persisted) return ViewerAccess.WITH_GRANT
    if (runCatching { isOwnMedia(uri) }.getOrDefault(false)) return ViewerAccess.WITH_GRANT
    return if (u.rawAuthority == MEDIA_AUTHORITY) ViewerAccess.WITHOUT_GRANT else ViewerAccess.REFUSE
}

/** Намерение ACTION_VIEW для снимка по решению [viewerAccess]; null — открывать нельзя. */
fun viewIntent(uri: String, grants: UriGrants): Intent? {
    val access = runCatching { viewerAccess(uri, grants.persisted(), grants::isOwnMedia) }.getOrDefault(ViewerAccess.REFUSE)
    if (access == ViewerAccess.REFUSE) return null
    val intent = Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "image/*")
    if (access == ViewerAccess.WITH_GRANT) intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    return intent
}

private const val MEDIA_AUTHORITY = "media"

class AndroidUriGrants(context: Context) : UriGrants {
    private val app = context.applicationContext
    private val resolver = app.contentResolver

    override fun take(uri: String): Boolean = try {
        resolver.takePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        true
    } catch (e: Exception) {
        // источник не даёт постоянного права (свой MediaStore, чужой провайдер) или временного уже нет
        false
    }

    override fun release(uri: String) {
        try {
            resolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
            // постоянного права и не было
        }
    }

    override fun persisted(): Set<String> =
        runCatching { resolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(HashSet()) { it.uri.toString() } }.getOrDefault(emptySet())

    override fun isOwnMedia(uri: String): Boolean {
        val u = Uri.parse(uri)
        if (u.scheme != "content" || u.authority != MediaStore.AUTHORITY) return false
        // ссылки Photo Picker — чужие снимки, право на них временное
        if (u.pathSegments.any { it.startsWith("picker") }) return false
        return try {
            resolver.query(u, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)?.use { c ->
                c.moveToFirst() && c.getString(0) == app.packageName
            } ?: false
        } catch (e: Exception) {
            false
        }
    }
}
