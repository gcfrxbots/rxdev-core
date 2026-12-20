package com.keepebble.core.clairvoyance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Queries free OpenStreetMap backends (Komoot Photon primary + regional Dresel/Overpass
 * failover) and returns named POIs with precomputed distance, bearing, and Skyrim icon IDs.
 */
class OsmPlacesClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val overpassEndpoint: String = OVERPASS_URL,
    private val json: Json = defaultJson,
    private val overpassEndpoints: List<String>? = null,
    private val photonEndpoint: String = PHOTON_REVERSE_URL,
    private val photonSearchEndpoint: String = PHOTON_SEARCH_URL,
) {
    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    suspend fun searchNearbyOpenStreetMap(
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        limit: Int = 100,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> {
        val photonResult = searchNearbyPhotonOsm(
            lat = lat,
            lon = lon,
            radiusMeters = radiusMeters,
            limit = minOf(limit, 50),
        )
        val photonPois = photonResult.getOrNull()
        if (!photonPois.isNullOrEmpty()) {
            return Result.success(photonPois)
        }

        val overpassResult = searchNearbyOsmOverpass(
            lat = lat,
            lon = lon,
            radiusMeters = radiusMeters,
            limit = limit,
        )
        return when {
            overpassResult.isSuccess -> overpassResult
            photonResult.isSuccess -> Result.success(emptyList())
            else -> overpassResult
        }
    }

    suspend fun searchNearbyPhotonOsm(
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        limit: Int = 50,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val cap = limit.coerceIn(10, 50)
            val radiusKmStr = String.format(
                java.util.Locale.US,
                "%.2f",
                (radiusMeters / 1000.0).coerceIn(0.2, 15.0),
            )
            val latStr = String.format(java.util.Locale.US, "%.6f", lat)
            val lonStr = String.format(java.util.Locale.US, "%.6f", lon)
            val fastClient = httpClient.newBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()

            val priorityUrl = "$photonEndpoint?lat=$latStr&lon=$lonStr&radius=$radiusKmStr&limit=$cap" +
                "&osm_tag=amenity:restaurant&osm_tag=amenity:fast_food&osm_tag=amenity:cafe" +
                "&osm_tag=amenity:bar&osm_tag=amenity:fuel&osm_tag=amenity:pharmacy&osm_tag=shop"
            val generalUrl = "$photonEndpoint?lat=$latStr&lon=$lonStr&radius=$radiusKmStr&limit=$cap" +
                "&osm_tag=amenity&osm_tag=tourism&osm_tag=leisure"

            val maxDistM = (radiusMeters * 1.25).roundToInt().coerceAtLeast(250)

            suspend fun fetchPhoton(url: String): Result<List<ClairvoyanceProtocol.NearbyPoi>> {
                return try {
                    val req = Request.Builder()
                        .url(url)
                        .header("User-Agent", "RxDevPebbleCore-Clairvoyance/1.0")
                        .header("Accept", "application/json")
                        .get()
                        .build()

                    val list = fastClient.newCall(req).execute().use { res ->
                        val raw = res.body?.string().orEmpty()
                        if (!res.isSuccessful) {
                            throw HttpStatusException(res.code, "Photon HTTP ${res.code}: ${raw.take(160)}")
                        }
                        val trimmed = raw.trimStart()
                        if (!trimmed.startsWith("{")) {
                            throw IOException("Photon non-JSON response: ${trimmed.take(160)}")
                        }
                        val root = json.parseToJsonElement(raw).jsonObject
                        val features = root["features"]?.jsonArray ?: JsonArray(emptyList())
                        features.mapNotNull { featElem ->
                            val feat = featElem as? JsonObject ?: return@mapNotNull null
                            val props = feat["properties"] as? JsonObject ?: return@mapNotNull null
                            val name = props["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                            if (name.isEmpty()) return@mapNotNull null

                            val coords = (feat["geometry"] as? JsonObject)?.get("coordinates")?.jsonArray
                                ?: return@mapNotNull null
                            if (coords.size < 2) return@mapNotNull null
                            // GeoJSON coordinates order is strictly [longitude, latitude]
                            val pLon = coords[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                            val pLat = coords[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null

                            val osmKey = props["osm_key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val osmVal = props["osm_value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            val tagTypes = listOf(osmVal, osmKey).filter { it.isNotBlank() }
                            val primary = osmVal.ifBlank { osmKey }

                            val dist = ClairvoyanceProtocol.haversineMeters(lat, lon, pLat, pLon)
                                .roundToInt()
                                .coerceIn(0, 65535)
                            if (dist > maxDistM) return@mapNotNull null

                            val bearing = ClairvoyanceProtocol.initialBearingDeg(lat, lon, pLat, pLon)
                                .roundToInt()
                                .mod(360)
                            val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(primary, tagTypes)
                            val cat = ClairvoyanceProtocol.classifyCategory(primary, tagTypes, iconId)
                            val osmType = props["osm_type"]?.jsonPrimitive?.contentOrNull ?: "N"
                            val osmId = props["osm_id"]?.jsonPrimitive?.contentOrNull ?: "${name}_${pLat}_${pLon}"

                            ClairvoyanceProtocol.NearbyPoi(
                                id = "osm_${osmType}_${osmId}",
                                name = name,
                                lat = pLat,
                                lon = pLon,
                                iconId = iconId,
                                bearingDeg = bearing,
                                distanceMeters = dist,
                                primaryType = primary,
                                category = cat,
                            )
                        }
                    }
                    Result.success(list)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }

            coroutineScope {
                val pJob = async { fetchPhoton(priorityUrl) }
                val gJob = async { fetchPhoton(generalUrl) }
                val r1 = pJob.await()
                val r2 = gJob.await()
                when {
                    r1.isSuccess || r2.isSuccess -> {
                        val merged = (r1.getOrDefault(emptyList()) + r2.getOrDefault(emptyList()))
                            .distinctBy { it.id }
                        Result.success(merged)
                    }
                    else -> r2
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun searchTextPhotonOsm(
        query: String,
        lat: Double,
        lon: Double,
        limit: Int = 5,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val cleanQuery = query.trim()
            require(cleanQuery.isNotEmpty()) { "Search query is required" }

            val cap = limit.coerceIn(1, 10)
            val encodedQuery = URLEncoder.encode(cleanQuery, "UTF-8")
            val latStr = String.format(java.util.Locale.US, "%.6f", lat)
            val lonStr = String.format(java.util.Locale.US, "%.6f", lon)
            val url = "$photonSearchEndpoint?q=$encodedQuery&lat=$latStr&lon=$lonStr&limit=$cap"

            val fastClient = httpClient.newBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "RxDevPebbleCore-Clairvoyance/1.0")
                .header("Accept", "application/json")
                .get()
                .build()

            val places = fastClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw HttpStatusException(res.code, "Photon Search HTTP ${res.code}: ${raw.take(160)}")
                }
                val trimmed = raw.trimStart()
                if (!trimmed.startsWith("{")) {
                    throw IOException("Photon Search non-JSON response: ${trimmed.take(160)}")
                }
                val root = json.parseToJsonElement(raw).jsonObject
                val features = root["features"]?.jsonArray ?: JsonArray(emptyList())
                features.mapNotNull { featElem ->
                    val feat = featElem as? JsonObject ?: return@mapNotNull null
                    val props = feat["properties"] as? JsonObject ?: return@mapNotNull null
                    val house = props["housenumber"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val street = props["street"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val city = props["city"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val rawName = props["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val name = when {
                        rawName.isNotEmpty() -> rawName
                        house.isNotEmpty() && street.isNotEmpty() -> "$house $street"
                        street.isNotEmpty() -> street
                        city.isNotEmpty() -> city
                        else -> return@mapNotNull null
                    }

                    val coords = (feat["geometry"] as? JsonObject)?.get("coordinates")?.jsonArray
                        ?: return@mapNotNull null
                    if (coords.size < 2) return@mapNotNull null
                    val pLon = coords[0].jsonPrimitive.doubleOrNull ?: return@mapNotNull null
                    val pLat = coords[1].jsonPrimitive.doubleOrNull ?: return@mapNotNull null

                    val osmKey = props["osm_key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val osmVal = props["osm_value"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val tagTypes = listOf(osmVal, osmKey).filter { it.isNotBlank() }
                    val primary = osmVal.ifBlank { osmKey }

                    val dist = ClairvoyanceProtocol.haversineMeters(lat, lon, pLat, pLon)
                        .roundToInt()
                        .coerceIn(0, 65535)
                    val bearing = ClairvoyanceProtocol.initialBearingDeg(lat, lon, pLat, pLon)
                        .roundToInt()
                        .mod(360)
                    val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(primary, tagTypes)
                    val cat = ClairvoyanceProtocol.classifyCategory(primary, tagTypes, iconId)
                    val osmType = props["osm_type"]?.jsonPrimitive?.contentOrNull ?: "N"
                    val osmId = props["osm_id"]?.jsonPrimitive?.contentOrNull ?: "${name}_${pLat}_${pLon}"

                    ClairvoyanceProtocol.NearbyPoi(
                        id = "osm_${osmType}_${osmId}",
                        name = name,
                        lat = pLat,
                        lon = pLon,
                        iconId = iconId,
                        bearingDeg = bearing,
                        distanceMeters = dist,
                        primaryType = primary,
                        category = cat,
                    )
                }
            }
            Result.success(places)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    /**
     * Fallback text search using OpenStreetMap Nominatim when Photon returns no hits
     * or when no anchor coordinates are available.
     */
    suspend fun searchTextNominatimOsm(
        query: String,
        lat: Double? = null,
        lon: Double? = null,
        limit: Int = 3,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val cleanQuery = query.trim()
            require(cleanQuery.isNotEmpty()) { "Search query is required" }

            val cap = limit.coerceIn(1, 5)
            val encodedQuery = URLEncoder.encode(cleanQuery, "UTF-8")
            val viewbox = if (lat != null && lon != null) {
                val dLat = 0.45
                val dLon = 0.55
                String.format(
                    java.util.Locale.US,
                    "&viewbox=%.5f,%.5f,%.5f,%.5f&bounded=0",
                    lon - dLon,
                    lat + dLat,
                    lon + dLon,
                    lat - dLat,
                )
            } else {
                ""
            }
            val url = "https://nominatim.openstreetmap.org/search?q=$encodedQuery&format=jsonv2&limit=$cap$viewbox"

            val fastClient = httpClient.newBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .build()

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "RxDevPebbleCore-QuestLog/1.14")
                .header("Accept", "application/json")
                .get()
                .build()

            val places = fastClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw HttpStatusException(res.code, "Nominatim HTTP ${res.code}")
                }
                val arr = json.parseToJsonElement(raw).jsonArray
                arr.mapNotNull { elem ->
                    val obj = elem as? JsonObject ?: return@mapNotNull null
                    val pLat = obj["lat"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
                    val pLon = obj["lon"]?.jsonPrimitive?.contentOrNull?.toDoubleOrNull() ?: return@mapNotNull null
                    val displayName = obj["display_name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                    val shortName = obj["name"]?.jsonPrimitive?.contentOrNull?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?: displayName.substringBefore(",").trim().ifEmpty { cleanQuery }
                    val primary = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(primary, emptyList())
                    val cat = ClairvoyanceProtocol.classifyCategory(primary, emptyList(), iconId)
                    val dist = if (lat != null && lon != null) {
                        ClairvoyanceProtocol.haversineMeters(lat, lon, pLat, pLon).roundToInt().coerceIn(0, 65535)
                    } else {
                        0
                    }
                    ClairvoyanceProtocol.NearbyPoi(
                        id = "nom:${obj["osm_id"]?.jsonPrimitive?.contentOrNull ?: "$pLat,$pLon"}",
                        name = shortName,
                        lat = pLat,
                        lon = pLon,
                        iconId = iconId,
                        bearingDeg = 0,
                        distanceMeters = dist,
                        primaryType = primary,
                        category = cat,
                    )
                }
            }
            Result.success(places)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun searchNearbyOsmOverpass(
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        limit: Int = 20,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val r = radiusMeters.coerceIn(100, 12_000)
            val dLat = r / 111_320.0
            val cosLat = cos(lat * PI / 180.0).coerceAtLeast(0.2)
            val dLon = r / (111_320.0 * cosLat)
            val nearR = minOf(r, 800)
            val nLat = nearR / 111_320.0
            val nLon = nearR / (111_320.0 * cosLat)

            val bbox = String.format(
                java.util.Locale.US,
                "%.5f,%.5f,%.5f,%.5f",
                (lat - dLat).coerceAtLeast(-89.9),
                (lon - dLon).coerceAtLeast(-179.9),
                (lat + dLat).coerceAtMost(89.9),
                (lon + dLon).coerceAtMost(179.9),
            )
            val nearBbox = String.format(
                java.util.Locale.US,
                "%.5f,%.5f,%.5f,%.5f",
                (lat - nLat).coerceAtLeast(-89.9),
                (lon - nLon).coerceAtLeast(-179.9),
                (lat + nLat).coerceAtMost(89.9),
                (lon + nLon).coerceAtMost(179.9),
            )

            val shopClause = if (r > 2500) {
                """nw($bbox)["name"]["shop"~"^(supermarket|convenience|mall|department_store|bakery|hardware|clothes|electronics|chemist|books)$"];"""
            } else {
                """nw($bbox)["name"]["shop"];"""
            }
            val query = """
                [out:json][timeout:9];
                (
                  nw($bbox)["name"]["amenity"~"^(restaurant|fast_food|cafe|bar|pub|fuel|charging_station|pharmacy|bank|hospital|clinic|cinema|theatre|ice_cream)$"];
                  $shopClause
                  nw($bbox)["name"]["tourism"~"^(hotel|motel|museum|attraction|theme_park|viewpoint|camp_site)$"];
                  nw($bbox)["name"]["leisure"~"^(park|fitness_centre|sports_centre|stadium|bowling_alley|swimming_pool|water_park)$"];
                  nw($nearBbox)["name"]["amenity"~"^(place_of_worship|school|library|post_office)$"];
                );
                out center ${limit.coerceIn(1, 160)};
            """.trimIndent()

            val endpoints = overpassEndpoints ?: if (overpassEndpoint != OVERPASS_URL) {
                listOf(overpassEndpoint)
            } else {
                regionalOverpassEndpoints(lat, lon) + DEFAULT_OVERPASS_ENDPOINTS
            }

            val fastClient = httpClient.newBuilder()
                .connectTimeout(6, TimeUnit.SECONDS)
                .readTimeout(10, TimeUnit.SECONDS)
                .build()

            var lastFailure: Throwable? = null
            for (endpoint in endpoints) {
                for (attemptIdx in 0..1) {
                    if (attemptIdx > 0) {
                        delay(1200L)
                    }
                    try {
                        val formBody = FormBody.Builder()
                            .add("data", query)
                            .build()
                        val req = Request.Builder()
                            .url(endpoint)
                            .header("User-Agent", "RxDevPebbleCore-Clairvoyance/1.0")
                            .header("Accept", "application/json")
                            .post(formBody)
                            .build()

                        val pois = fastClient.newCall(req).execute().use { res ->
                            val raw = res.body?.string().orEmpty()
                            val trimmed = raw.trimStart()
                            if (!res.isSuccessful) {
                                throw HttpStatusException(
                                    res.code,
                                    "Overpass HTTP ${res.code} at $endpoint: ${trimmed.take(160)}",
                                )
                            }
                            if (!trimmed.startsWith("{")) {
                                throw IOException("Overpass non-JSON response at $endpoint: ${trimmed.take(160)}")
                            }
                            val root = json.parseToJsonElement(raw).jsonObject
                            val elements: JsonArray = root["elements"]?.jsonArray ?: JsonArray(emptyList())
                            elements.mapNotNull { elem ->
                                val obj = elem as? JsonObject ?: return@mapNotNull null
                                val center = obj["center"] as? JsonObject
                                val eLat = obj["lat"]?.jsonPrimitive?.doubleOrNull
                                    ?: center?.get("lat")?.jsonPrimitive?.doubleOrNull
                                    ?: return@mapNotNull null
                                val eLon = obj["lon"]?.jsonPrimitive?.doubleOrNull
                                    ?: center?.get("lon")?.jsonPrimitive?.doubleOrNull
                                    ?: return@mapNotNull null
                                val tags = obj["tags"] as? JsonObject ?: return@mapNotNull null
                                val name = tags["name"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                                if (name.isEmpty()) return@mapNotNull null

                                val tagTypes = listOfNotNull(
                                    tags["amenity"]?.jsonPrimitive?.contentOrNull,
                                    tags["shop"]?.jsonPrimitive?.contentOrNull,
                                    tags["tourism"]?.jsonPrimitive?.contentOrNull,
                                    tags["leisure"]?.jsonPrimitive?.contentOrNull,
                                )
                                val primary = tagTypes.firstOrNull().orEmpty()
                                val dist = ClairvoyanceProtocol.haversineMeters(lat, lon, eLat, eLon)
                                    .roundToInt()
                                    .coerceIn(0, 65535)
                                val bearing = ClairvoyanceProtocol.initialBearingDeg(lat, lon, eLat, eLon)
                                    .roundToInt()
                                    .mod(360)
                                val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(primary, tagTypes)
                                val cat = ClairvoyanceProtocol.classifyCategory(primary, tagTypes, iconId)
                                val idStr = obj["id"]?.jsonPrimitive?.contentOrNull ?: "${name}_${eLat}_${eLon}"

                                ClairvoyanceProtocol.NearbyPoi(
                                    id = "osm_$idStr",
                                    name = name,
                                    lat = eLat,
                                    lon = eLon,
                                    iconId = iconId,
                                    bearingDeg = bearing,
                                    distanceMeters = dist,
                                    primaryType = primary,
                                    category = cat,
                                )
                            }
                        }
                        return@withContext Result.success(pois)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        lastFailure = t
                        val retrySameMirror = attemptIdx == 0 && t is HttpStatusException && t.code == 429
                        if (!retrySameMirror) {
                            break
                        }
                    }
                }
            }
            throw (lastFailure ?: IOException("All OpenStreetMap Overpass mirrors failed"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    companion object {
        const val PHOTON_REVERSE_URL = "https://photon.komoot.io/reverse"
        const val PHOTON_SEARCH_URL = "https://photon.komoot.io/api"
        const val OVERPASS_URL = "https://overpass-api.de/api/interpreter"
        val DEFAULT_OVERPASS_ENDPOINTS = listOf(
            "https://overpass.openstreetmap.fr/api/interpreter",
            "https://overpass-api.de/api/interpreter",
            "https://lz4.overpass-api.de/api/interpreter",
            "https://z.overpass-api.de/api/interpreter",
        )

        fun regionalOverpassEndpoints(lat: Double, lon: Double): List<String> {
            val primary = when {
                lon < -30.0 && lat >= 12.0 -> "https://ovp.dresel.systems/api-na/interpreter"
                lon < -30.0 -> "https://ovp.dresel.systems/api-sa/interpreter"
                lon >= 110.0 && lat <= -10.0 -> "https://ovp.dresel.systems/api-oc/interpreter"
                lon >= 55.0 -> "https://ovp.dresel.systems/api-as/interpreter"
                lat < 35.0 && lon in -25.0..55.0 -> "https://ovp.dresel.systems/api-af/interpreter"
                else -> "https://ovp.dresel.systems/api/interpreter"
            }
            return listOf(primary)
        }

        private val defaultJson = Json { ignoreUnknownKeys = true }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()
    }
}
