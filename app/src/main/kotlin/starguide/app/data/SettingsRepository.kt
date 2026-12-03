package starguide.app.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import starguide.core.math.Mat3
import starguide.core.sky.GeoLocation

interface SettingsRepository {
    val settings: StateFlow<Settings>
    suspend fun update(transform: (Settings) -> Settings)
}

class DataStoreSettingsRepository(private val store: DataStore<Preferences>, scope: CoroutineScope) : SettingsRepository {
    private object K {
        val lat = doublePreferencesKey("lat")
        val lon = doublePreferencesKey("lon")
        val height = doublePreferencesKey("height")
        val placeName = stringPreferencesKey("place_name")
        val placeSource = stringPreferencesKey("place_source")
        val zone = stringPreferencesKey("zone")
        val red = booleanPreferencesKey("red")
        val bortle = intPreferencesKey("bortle")
        val notify = booleanPreferencesKey("notify")
        val notifyMin = intPreferencesKey("notify_min")
        val voice = booleanPreferencesKey("voice")
        val haptics = booleanPreferencesKey("haptics")
        val correction = stringPreferencesKey("compass_correction")
        val fovScale = doublePreferencesKey("fov_scale")
        val lens = stringPreferencesKey("capture_lens")
        val onboarding = booleanPreferencesKey("onboarding")
        val lastNotified = longPreferencesKey("last_notified")
    }

    override val settings: StateFlow<Settings> = store.data
        .catch { emit(androidx.datastore.preferences.core.emptyPreferences()) }
        // read() не бросает; страховка на случай будущих полей — поток настроек не должен умирать
        .map { p -> runCatching { read(p) }.getOrElse { Settings(loaded = true) } }
        .stateIn(scope, SharingStarted.Eagerly, Settings())

    override suspend fun update(transform: (Settings) -> Settings) {
        store.edit { p ->
            val next = transform(read(p))
            write(p, next)
        }
    }

    /** Разбор хранилища. Любое значение может оказаться мусором (битый файл, старая версия): негодное → по умолчанию. */
    private fun read(p: Preferences): Settings {
        val lat = p[K.lat]
        val lon = p[K.lon]
        val place = if (lat != null && lon != null && lat.isFinite() && lon.isFinite() && lat in -90.0..90.0 && lon in -180.0..180.0) {
            runCatching {
                Place(
                    GeoLocation(lat, lon, p[K.height]?.takeIf { it.isFinite() }?.coerceIn(MIN_HEIGHT_M, MAX_HEIGHT_M) ?: 0.0),
                    p[K.placeName] ?: "",
                    runCatching { PlaceSource.valueOf(p[K.placeSource] ?: "MANUAL") }.getOrDefault(PlaceSource.MANUAL),
                    p[K.zone],
                )
            }.getOrNull()
        } else {
            null
        }
        return Settings(
            loaded = true,
            place = place,
            redMode = p[K.red] ?: false,
            skyBortle = (p[K.bortle] ?: 6).coerceIn(1, 9),
            notifyEnabled = p[K.notify] ?: true,
            notifyMinScore = (p[K.notifyMin] ?: 60).coerceIn(30, 95),
            voiceGuide = p[K.voice] ?: false,
            haptics = p[K.haptics] ?: true,
            compassCorrection = parseCorrection(p[K.correction]),
            fovScale = p[K.fovScale]?.takeIf { it.isFinite() }?.coerceIn(0.7, 1.3) ?: 1.0,
            captureLensId = p[K.lens],
            onboardingDone = p[K.onboarding] ?: false,
            lastNotifiedWindow = p[K.lastNotified] ?: 0L,
        )
    }

    /** Поправка компаса: 9 чисел собственного поворота; иначе (нули, NaN, искажённая матрица) — поправки нет. */
    private fun parseCorrection(raw: String?): List<Double> {
        val l = raw?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() } ?: return emptyList()
        return if (Mat3.rotationFromList(l) != null) l else emptyList()
    }

    private companion object {
        /** Пределы высоты места (м): всё, что за ними, — ошибка датчика или мусор в хранилище. */
        const val MIN_HEIGHT_M = -1_000.0
        const val MAX_HEIGHT_M = 12_000.0
    }

    private fun write(p: MutablePreferences, s: Settings) {
        val place = s.place
        if (place == null) {
            listOf(K.lat, K.lon, K.height).forEach { p.remove(it) }
            listOf(K.placeName, K.placeSource, K.zone).forEach { p.remove(it) }
        } else {
            p[K.lat] = place.location.latDeg
            p[K.lon] = place.location.lonDeg
            p[K.height] = place.location.heightM
            p[K.placeName] = place.name
            p[K.placeSource] = place.source.name
            if (place.zoneId != null) p[K.zone] = place.zoneId else p.remove(K.zone)
        }
        p[K.red] = s.redMode
        p[K.bortle] = s.skyBortle
        p[K.notify] = s.notifyEnabled
        p[K.notifyMin] = s.notifyMinScore
        p[K.voice] = s.voiceGuide
        p[K.haptics] = s.haptics
        if (s.compassCorrection.size == 9) p[K.correction] = s.compassCorrection.joinToString(",") else p.remove(K.correction)
        p[K.fovScale] = s.fovScale
        if (s.captureLensId != null) p[K.lens] = s.captureLensId else p.remove(K.lens)
        p[K.onboarding] = s.onboardingDone
        p[K.lastNotified] = s.lastNotifiedWindow
    }
}
