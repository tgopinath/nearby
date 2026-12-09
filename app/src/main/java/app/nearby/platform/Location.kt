package app.nearby.platform

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.os.Build
import androidx.core.content.ContextCompat
import app.nearby.core.model.BrowseLocation
import app.nearby.core.model.Geo
import app.nearby.core.model.GeoPoint
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

sealed interface LocationResult {
    data class Found(val location: BrowseLocation) : LocationResult
    data object NoPermission : LocationResult
    data object Unavailable : LocationResult
}

/**
 * Foreground, approximate location only. The precise fix never leaves this class: it is coarsened to ~1 km
 * before being stored or sent, and is never shared with other users.
 */
@Singleton
class LocationProvider @Inject constructor(@ApplicationContext private val context: Context) {
    fun hasPermission() = listOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
        .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    @SuppressLint("MissingPermission")
    suspend fun current(): LocationResult {
        if (!hasPermission()) return LocationResult.NoPermission
        val client = LocationServices.getFusedLocationProviderClient(context)
        val loc = withTimeoutOrNull(10_000) {
            runCatching {
                client.getCurrentLocation(CurrentLocationRequest.Builder().setPriority(Priority.PRIORITY_BALANCED_POWER_ACCURACY)
                    .setMaxUpdateAgeMillis(10 * 60_000).build(), null).await()
            }.getOrNull() ?: runCatching { client.lastLocation.await() }.getOrNull()
        } ?: return LocationResult.Unavailable
        val point = Geo.coarsen(GeoPoint(loc.latitude, loc.longitude))
        return LocationResult.Found(BrowseLocation(label(point) ?: "Current area", point, isFromDevice = true))
    }

    /** Area/locality name for the header (on-device geocoder, no network key needed). */
    private suspend fun label(p: GeoPoint): String? = withContext(Dispatchers.IO) {
        if (!Geocoder.isPresent()) return@withContext null
        val g = Geocoder(context, Locale.getDefault())
        val address = if (Build.VERSION.SDK_INT >= 33) suspendCancellableCoroutine { cont ->
            g.getFromLocation(p.latitude, p.longitude, 1, object : Geocoder.GeocodeListener {
                override fun onGeocode(list: MutableList<android.location.Address>) { cont.resume(list.firstOrNull()) }
                override fun onError(errorMessage: String?) { cont.resume(null) }
            })
        } else @Suppress("DEPRECATION") runCatching { g.getFromLocation(p.latitude, p.longitude, 1)?.firstOrNull() }.getOrNull()
        address?.let { listOfNotNull(it.subLocality, it.locality).distinct().joinToString(", ").ifBlank { it.adminArea } }
    }
}
