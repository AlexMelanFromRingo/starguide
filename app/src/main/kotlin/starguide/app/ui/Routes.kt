package starguide.app.ui

import kotlinx.serialization.Serializable

/** Типобезопасные маршруты навигации. */
@Serializable object PlanRoute
@Serializable data class NightRoute(val date: String)
@Serializable object AtlasRoute
@Serializable data class ObjectRoute(val id: String)
@Serializable data class SkyRoute(val targetId: String? = null)
@Serializable data class CaptureRoute(val targetId: String? = null)
@Serializable data class StackRoute(val sessionDir: String? = null)
@Serializable data class SolveRoute(val uri: String? = null, val entryId: String? = null)
@Serializable object JournalRoute
@Serializable data class EntryRoute(val id: String)
/** Новая запись журнала (с объектом [targetId]) или правка записи [editId]. */
@Serializable data class NewEntryRoute(val targetId: String? = null, val editId: String? = null)
@Serializable object SettingsRoute
@Serializable object MyCameraRoute
@Serializable object AboutRoute
