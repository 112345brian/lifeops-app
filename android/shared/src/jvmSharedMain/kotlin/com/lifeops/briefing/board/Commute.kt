package com.lifeops.briefing.board

import java.net.URLEncoder
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONObject

data class GeoPoint(val lat: Double, val lon: Double) {
    fun metersTo(other: GeoPoint): Double {
        val dLat = Math.toRadians(other.lat - lat)
        val dLon = Math.toRadians(other.lon - lon)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat)) * cos(Math.toRadians(other.lat)) * sin(dLon / 2).pow(2)
        return 2 * 6_371_000.0 * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}

data class Place(val name: String, val point: GeoPoint, val radiusMeters: Int = 250) {
    fun toJson(): JSONObject = JSONObject().put("name", name).put("lat", point.lat).put("lon", point.lon)
        .put("radius", radiusMeters)

    companion object {
        fun fromJson(json: JSONObject) = Place(
            json.getString("name"), GeoPoint(json.getDouble("lat"), json.getDouble("lon")),
            json.optInt("radius", 250),
        )
    }
}

/** Where travel times come from. None ships a key: the ones that need one take the user's. */
enum class CommuteSource(val label: String, val needsKey: Boolean, val needs: String) {
    OSRM("OSRM public server", false,
        "Free, no key. Driving only and no live traffic. A shared demo server, for light personal use."),
    TOMTOM("TomTom", true,
        "Your own key from developer.tomtom.com (has a free tier). Live traffic; car, bike or walk."),
    GOOGLE("Google Routes", true,
        "Your own Google Cloud key with the Routes API on and billing set up. Live traffic and transit."),
    MANUAL("Typed by hand", false, "No network. Shows the minutes you give each commute block.");

    fun supports(mode: TravelMode): Boolean = when (this) {
        OSRM -> mode == TravelMode.CAR
        TOMTOM -> mode != TravelMode.TRANSIT
        GOOGLE, MANUAL -> true
    }
}

data class CommuteReading(
    val minutes: Int,
    /** Minutes lost to traffic, when the source knows. */
    val delayMinutes: Int? = null,
    val meters: Int? = null,
)

/** [headers] carry Google's key; TomTom's is in [url], so neither is ever logged. */
data class WebRequest(
    val url: String,
    val method: String = "GET",
    val headers: Map<String, String> = emptyMap(),
    val body: String? = null,
)

object Commute {
    fun request(source: CommuteSource, from: GeoPoint, to: GeoPoint, mode: TravelMode, key: String): WebRequest {
        require(source.supports(mode)) { "${source.label} has no ${mode.name.lowercase()} times" }
        require(!source.needsKey || key.isNotBlank()) { "${source.label} needs your key" }
        return when (source) {
            CommuteSource.OSRM -> WebRequest(
                "https://router.project-osrm.org/route/v1/driving/" +
                    "${from.lon},${from.lat};${to.lon},${to.lat}?overview=false",
                headers = mapOf("User-Agent" to AGENT),
            )
            CommuteSource.TOMTOM -> WebRequest(
                "https://api.tomtom.com/routing/1/calculateRoute/${from.lat},${from.lon}:${to.lat},${to.lon}/json" +
                    "?traffic=true&travelMode=${tomTomMode(mode)}&key=${URLEncoder.encode(key, "UTF-8")}",
            )
            CommuteSource.GOOGLE -> {
                fun point(p: GeoPoint) = JSONObject().put("location",
                    JSONObject().put("latLng", JSONObject().put("latitude", p.lat).put("longitude", p.lon)))
                val body = JSONObject().put("origin", point(from)).put("destination", point(to))
                    .put("travelMode", googleMode(mode))
                if (mode == TravelMode.CAR) body.put("routingPreference", "TRAFFIC_AWARE")
                WebRequest(
                    "https://routes.googleapis.com/directions/v2:computeRoutes", "POST",
                    mapOf("Content-Type" to "application/json", "X-Goog-Api-Key" to key,
                        "X-Goog-FieldMask" to "routes.duration,routes.staticDuration,routes.distanceMeters"),
                    body.toString(),
                )
            }
            CommuteSource.MANUAL -> throw IllegalArgumentException("A typed time needs no request")
        }
    }

    /** Throws [IllegalArgumentException] when the answer holds no route. */
    fun parse(source: CommuteSource, answer: String): CommuteReading {
        val route = JSONObject(answer).optJSONArray("routes")?.optJSONObject(0)
            ?: throw IllegalArgumentException("No route found")
        return when (source) {
            CommuteSource.OSRM -> CommuteReading(minutes(route.getDouble("duration")),
                meters = route.optDouble("distance").takeUnless { it.isNaN() }?.roundToInt())
            CommuteSource.TOMTOM -> route.getJSONObject("summary").let {
                CommuteReading(minutes(it.getDouble("travelTimeInSeconds")),
                    it.intOrNull("trafficDelayInSeconds")?.let { s -> (s / 60.0).roundToInt() },
                    it.intOrNull("lengthInMeters"))
            }
            CommuteSource.GOOGLE -> {
                fun seconds(key: String) = route.optString(key).removeSuffix("s").toDoubleOrNull()
                val now = requireNotNull(seconds("duration")) { "No route found" }
                CommuteReading(minutes(now), seconds("staticDuration")?.let { minutes((now - it).coerceAtLeast(0.0)) },
                    route.intOrNull("distanceMeters"))
            }
            CommuteSource.MANUAL -> throw IllegalArgumentException("A typed time needs no answer")
        }
    }

    private fun minutes(seconds: Double): Int = (seconds / 60).roundToInt()

    private fun tomTomMode(mode: TravelMode) = when (mode) {
        TravelMode.CAR -> "car"
        TravelMode.BIKE -> "bicycle"
        TravelMode.WALK -> "pedestrian"
        TravelMode.TRANSIT -> error("unsupported")
    }

    private fun googleMode(mode: TravelMode) = when (mode) {
        TravelMode.CAR -> "DRIVE"
        TravelMode.TRANSIT -> "TRANSIT"
        TravelMode.BIKE -> "BICYCLE"
        TravelMode.WALK -> "WALK"
    }
}

internal const val AGENT = "lifeops-app (personal use)"
