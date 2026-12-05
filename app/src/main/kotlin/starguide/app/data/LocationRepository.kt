package starguide.app.data

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import starguide.core.i18n.L10n
import starguide.core.sky.GeoLocation
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Почему место не определилось — для интерфейса (текст подбирает экран по [reason]; [message] — запасной текст
 * на текущем языке `core`).
 */
class LocationFailure(val reason: Reason) : IllegalStateException(reason.text()) {
    enum class Reason {
        /** Службы геолокации на телефоне нет. */
        NO_SERVICE,

        /** Геолокация выключена в настройках телефона, последнего известного места нет. */
        DISABLED,

        /** Сигнала нет: за отведённое время ни одного отсчёта, последнего известного места нет. */
        NO_SIGNAL;

        fun text(): String = when (this) {
            NO_SERVICE -> L10n.tr("no location service", "службы геолокации нет", "служби геолокації немає")
            DISABLED -> L10n.tr("location is turned off in phone settings", "геолокация выключена в настройках телефона", "геолокацію вимкнено в налаштуваннях телефона")
            NO_SIGNAL -> L10n.tr("no GPS signal", "нет сигнала GPS", "немає сигналу GPS")
        }
    }
}

/** Нет разрешения на геолокацию (по-прежнему [SecurityException] — экран показывает свою просьбу о разрешении). */
class LocationPermissionException : SecurityException(L10n.tr("no location permission", "нет разрешения на геолокацию", "немає дозволу на геолокацію"))

interface LocationRepository {
    /**
     * Однократное определение места. Ошибки: без разрешения — [LocationPermissionException] (это [SecurityException]),
     * иначе — [LocationFailure] с причиной.
     */
    suspend fun locate(timeoutMs: Long = 15_000): Result<Place>
    fun hasPermission(): Boolean
}

class AndroidLocationRepository(private val context: Context) : LocationRepository {
    private val manager = context.getSystemService(LocationManager::class.java)
    private val executor = Executors.newSingleThreadExecutor()

    override fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    override suspend fun locate(timeoutMs: Long): Result<Place> {
        if (!hasPermission()) return Result.failure(LocationPermissionException())
        val lm = manager ?: return Result.failure(LocationFailure(LocationFailure.Reason.NO_SERVICE))
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            return lastKnown(lm)?.let { Result.success(toPlace(it, stale = true)) }
                ?: Result.failure(LocationFailure(LocationFailure.Reason.DISABLED))
        }
        val providers = buildList {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) add(LocationManager.GPS_PROVIDER)
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) add(LocationManager.NETWORK_PROVIDER)
            if (isEmpty()) add(LocationManager.PASSIVE_PROVIDER)
        }
        val fix = withTimeoutOrNull(timeoutMs) { current(lm, providers.first()) }
            ?: if (providers.size > 1) withTimeoutOrNull(timeoutMs / 2) { current(lm, providers[1]) } else null
        val loc = fix ?: lastKnown(lm)
        return loc?.let { Result.success(toPlace(it, stale = fix == null)) }
            ?: Result.failure(LocationFailure(LocationFailure.Reason.NO_SIGNAL))
    }

    @SuppressLint("MissingPermission")
    private suspend fun current(lm: LocationManager, provider: String): Location? = suspendCancellableCoroutine { cont ->
        val signal = CancellationSignal()
        cont.invokeOnCancellation { signal.cancel() }
        try {
            LocationManagerCompat.getCurrentLocation(lm, provider, signal, executor) { loc -> if (cont.isActive) cont.resume(loc) }
        } catch (e: Exception) {
            if (cont.isActive) cont.resume(null)
        }
    }

    @SuppressLint("MissingPermission")
    private fun lastKnown(lm: LocationManager): Location? =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

    private fun toPlace(l: Location, stale: Boolean): Place = Place(
        GeoLocation(l.latitude, l.longitude, if (l.hasAltitude()) l.altitude else 0.0),
        gpsPlaceName(stale, if (l.hasAccuracy()) l.accuracy.roundToInt() else null),
        PlaceSource.GPS,
    )
}

/** Название места по GPS на языке интерфейса: «GPS ±12 m», «GPS (последнее известное) ±12 м». */
internal fun gpsPlaceName(stale: Boolean, accuracyM: Int?): String {
    val base = if (stale) L10n.tr("GPS (last known)", "GPS (последнее известное)", "GPS (останнє відоме)") else "GPS"
    val acc = accuracyM?.let { " ±$it " + L10n.tr("m", "м", "м") }.orEmpty()
    return base + acc
}
