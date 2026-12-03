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
        if (!hasPermission()) return Result.failure(SecurityException("нет разрешения на геолокацию"))
        val lm = manager ?: return Result.failure(IllegalStateException("службы геолокации нет"))
        if (!LocationManagerCompat.isLocationEnabled(lm)) {
            return lastKnown(lm)?.let { Result.success(toPlace(it, stale = true)) }
                ?: Result.failure(IllegalStateException("геолокация выключена в настройках телефона"))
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
            ?: Result.failure(IllegalStateException("нет сигнала GPS"))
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

    private fun toPlace(l: Location, stale: Boolean): Place {
        val acc = if (l.hasAccuracy()) " ±${l.accuracy.roundToInt()} м" else ""
        return Place(
            GeoLocation(l.latitude, l.longitude, if (l.hasAltitude()) l.altitude else 0.0),
            if (stale) "GPS (последнее известное)$acc" else "GPS$acc",
            PlaceSource.GPS,
        )
    }
}
