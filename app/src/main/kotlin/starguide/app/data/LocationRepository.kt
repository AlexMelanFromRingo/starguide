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

interface LocationRepository {
    /** Однократное определение места. Без разрешения — `Result.failure(SecurityException)`. */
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
        if (!hasPermission()) return Result.failure(SecurityException(L10n.tr("no location permission", "нет разрешения на геолокацию", "немає дозволу на геолокацію")))
        val lm = manager ?: return Result.failure(IllegalStateException(L10n.tr("no location service", "службы геолокации нет", "служби геолокації немає")))
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            return lastKnown(lm)?.let { Result.success(toPlace(it, stale = true)) }
                ?: Result.failure(IllegalStateException(L10n.tr("location is turned off in phone settings", "геолокация выключена в настройках телефона", "геолокацію вимкнено в налаштуваннях телефона")))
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
            ?: Result.failure(IllegalStateException(L10n.tr("no GPS signal", "нет сигнала GPS", "немає сигналу GPS")))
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
