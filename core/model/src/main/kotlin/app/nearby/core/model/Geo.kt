package app.nearby.core.model

import kotlinx.serialization.Serializable
import kotlin.math.*

@Serializable
data class GeoPoint(val latitude: Double, val longitude: Double)

/** A place the user is browsing from: GPS (approximate) or a manually chosen city/area. */
@Serializable
data class BrowseLocation(
    val label: String,
    val point: GeoPoint,
    val isFromDevice: Boolean,
)

object Geo {
    private const val EARTH_RADIUS_M = 6_371_008.8

    fun distanceMeters(a: GeoPoint, b: GeoPoint): Double {
        val dLat = Math.toRadians(b.latitude - a.latitude)
        val dLng = Math.toRadians(b.longitude - a.longitude)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.latitude)) * cos(Math.toRadians(b.latitude)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    /** Same rounding as public.round_km: 0.5 km steps, never below 0.5 — no precise distances leak. */
    fun roundedKm(meters: Double): Double = max(0.5, (meters / 1000.0 * 2).roundToLong() / 2.0)

    fun formatKm(km: Double?): String = when {
        km == null -> ""
        km <= 0.5 -> "< 1 km"
        km < 10 -> if (km % 1.0 == 0.0) "${km.toInt()} km" else "%.1f km".format(km)
        else -> "${km.roundToInt()} km"
    }

    /** Coarsens the device position to ~1.1 km before it leaves the phone for discovery queries. */
    fun coarsen(p: GeoPoint): GeoPoint = GeoPoint((p.latitude * 100).roundToLong() / 100.0, (p.longitude * 100).roundToLong() / 100.0)

    val radiusOptionsKm = listOf(1, 3, 5, 10, 25, 50)
}

/** Well-known cities for manual selection when location permission is not granted. */
object Cities {
    data class City(val name: String, val state: String, val point: GeoPoint, val areas: List<Pair<String, GeoPoint>> = emptyList())

    val india = listOf(
        City("Chennai", "Tamil Nadu", GeoPoint(13.0827, 80.2707), listOf(
            "Adyar" to GeoPoint(13.0012, 80.2565), "T. Nagar" to GeoPoint(13.0418, 80.2341), "Anna Nagar" to GeoPoint(13.0850, 80.2101),
            "Velachery" to GeoPoint(12.9815, 80.2180), "OMR" to GeoPoint(12.9010, 80.2279), "Besant Nagar" to GeoPoint(13.0003, 80.2667),
        )),
        City("Bengaluru", "Karnataka", GeoPoint(12.9716, 77.5946), listOf(
            "Indiranagar" to GeoPoint(12.9784, 77.6408), "Koramangala" to GeoPoint(12.9352, 77.6245), "Whitefield" to GeoPoint(12.9698, 77.7500),
        )),
        City("Coimbatore", "Tamil Nadu", GeoPoint(11.0168, 76.9558)),
        City("Salem", "Tamil Nadu", GeoPoint(11.6643, 78.1460)),
        City("Madurai", "Tamil Nadu", GeoPoint(9.9252, 78.1198)),
        City("Hyderabad", "Telangana", GeoPoint(17.3850, 78.4867)),
        City("Mumbai", "Maharashtra", GeoPoint(19.0760, 72.8777)),
        City("Pune", "Maharashtra", GeoPoint(18.5204, 73.8567)),
        City("Delhi", "Delhi", GeoPoint(28.6139, 77.2090)),
        City("Kochi", "Kerala", GeoPoint(9.9312, 76.2673)),
        City("Kolkata", "West Bengal", GeoPoint(22.5726, 88.3639)),
        City("Ahmedabad", "Gujarat", GeoPoint(23.0225, 72.5714)),
        City("Jaipur", "Rajasthan", GeoPoint(26.9124, 75.7873)),
    )

    fun search(q: String): List<City> {
        val n = q.trim().lowercase()
        if (n.isEmpty()) return india
        return india.filter { c -> c.name.lowercase().contains(n) || c.state.lowercase().contains(n) || c.areas.any { it.first.lowercase().contains(n) } }
    }
}
