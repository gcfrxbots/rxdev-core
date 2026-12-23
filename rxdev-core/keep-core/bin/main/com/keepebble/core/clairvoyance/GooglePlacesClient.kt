package com.keepebble.core.clairvoyance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/**
 * Queries Google Places API (New) `places:searchNearby` (or free OpenStreetMap
 * backends: Komoot Photon primary + regional Dresel/Overpass fallback) and
 * returns named POIs with precomputed distance, bearing, and Skyrim icon IDs.
 */
class GooglePlacesClient(
    private val httpClient: OkHttpClient = defaultHttpClient(),
    private val googleEndpoint: String = GOOGLE_NEARBY_URL,
    private val overpassEndpoint: String = OVERPASS_URL,
    private val json: Json = defaultJson,
    private val overpassEndpoints: List<String>? = null,
    private val photonEndpoint: String = PHOTON_REVERSE_URL,
    private val googleTextSearchEndpoint: String = GOOGLE_TEXT_SEARCH_URL,
    private val photonSearchEndpoint: String = PHOTON_SEARCH_URL,
) {
    @Serializable
    private data class TextSearchRequest(
        val textQuery: String,
        val maxResultCount: Int,
        val locationBias: LocationRestriction,
    )
    @Serializable
    private data class NearbySearchRequest(
        val maxResultCount: Int,
        val locationRestriction: LocationRestriction,
        val includedTypes: List<String>? = null,
    )

    @Serializable
    private data class LocationRestriction(
        val circle: CircleRegion,
    )

    @Serializable
    private data class CircleRegion(
        val center: LatLngLiteral,
        val radius: Double,
    )

    @Serializable
    private data class LatLngLiteral(
        val latitude: Double,
        val longitude: Double,
    )

    @Serializable
    private data class NearbySearchResponse(
        val places: List<GooglePlaceDto> = emptyList(),
    )

    @Serializable
    private data class GooglePlaceDto(
        val id: String = "",
        val displayName: LocalizedText? = null,
        val location: LatLngLiteral? = null,
        val primaryType: String? = null,
        val types: List<String> = emptyList(),
    )

    @Serializable
    private data class LocalizedText(
        val text: String = "",
        @SerialName("languageCode")
        val languageCode: String? = null,
    )

    private class HttpStatusException(val code: Int, message: String) : IOException(message)

    suspend fun searchNearbyGoogleMaps(
        apiKey: String,
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        maxResultCount: Int = 20,
        includedTypes: List<String>? = null,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val cleanKey = apiKey.trim()
            require(cleanKey.isNotEmpty()) { "Google Maps API key is required" }

            val clampedRadius = radiusMeters.coerceIn(50, 50_000).toDouble()
            val payload = NearbySearchRequest(
                maxResultCount = maxResultCount.coerceIn(1, 20),
                locationRestriction = LocationRestriction(
                    circle = CircleRegion(
                        center = LatLngLiteral(latitude = lat, longitude = lon),
                        radius = clampedRadius,
                    ),
                ),
                includedTypes = includedTypes?.takeIf { it.isNotEmpty() },
            )
            val bodyJson = json.encodeToString(NearbySearchRequest.serializer(), payload)

            var lastErr: Throwable? = null
            for (attemptIdx in 0..1) {
                if (attemptIdx > 0) {
                    delay(700L)
                }
                try {
                    val req = Request.Builder()
                        .url(googleEndpoint)
                        .header("X-Goog-Api-Key", cleanKey)
                        .header(
                            "X-Goog-FieldMask",
                            "places.id,places.displayName,places.location,places.primaryType,places.types",
                        )
                        .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                        .build()

                    val places = httpClient.newCall(req).execute().use { res ->
                        val raw = res.body?.string().orEmpty()
                        if (!res.isSuccessful) {
                            throw HttpStatusException(res.code, "Google Places HTTP ${res.code}: ${raw.take(220)}")
                        }
                        val parsed = json.decodeFromString(NearbySearchResponse.serializer(), raw)
                        parsed.places.mapNotNull { dto ->
                            val name = dto.displayName?.text?.trim().orEmpty()
                            val loc = dto.location ?: return@mapNotNull null
                            if (name.isEmpty()) return@mapNotNull null

                            val dist = ClairvoyanceProtocol.haversineMeters(lat, lon, loc.latitude, loc.longitude)
                                .roundToInt()
                                .coerceIn(0, 65535)
                            val bearing = ClairvoyanceProtocol.initialBearingDeg(lat, lon, loc.latitude, loc.longitude)
                                .roundToInt()
                                .mod(360)
                            val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(dto.primaryType, dto.types)
                            val primary = dto.primaryType ?: dto.types.firstOrNull().orEmpty()
                            val cat = ClairvoyanceProtocol.classifyCategory(primary, dto.types, iconId)

                            ClairvoyanceProtocol.NearbyPoi(
                                id = dto.id.ifBlank { "${name}_${loc.latitude}_${loc.longitude}" },
                                name = name,
                                lat = loc.latitude,
                                lon = loc.longitude,
                                iconId = iconId,
                                bearingDeg = bearing,
                                distanceMeters = dist,
                                primaryType = primary,
                                category = cat,
                            )
                        }
                    }
                    return@withContext Result.success(places)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    lastErr = t
                    val isClientNonRetryable = (t is HttpStatusException && t.code in 400..499 && t.code != 429) ||
                        t !is IOException
                    if (isClientNonRetryable || attemptIdx == 1) {
                        throw t
                    }
                }
            }
            throw (lastErr ?: IOException("Google Places search failed"))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    suspend fun searchNearbyGoogleMapsRich(
        apiKey: String,
        lat: Double,
        lon: Double,
        radiusMeters: Int,
        maxPois: Int,
        priorityOrder: List<ClairvoyanceProtocol.PoiCategory>,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = coroutineScope {
        if (maxPois <= 16 && radiusMeters <= 1000) {
            return@coroutineScope searchNearbyGoogleMaps(apiKey, lat, lon, radiusMeters, maxResultCount = 20)
        }
        fun typesForCategory(cat: ClairvoyanceProtocol.PoiCategory): List<String> = when (cat) {
            ClairvoyanceProtocol.PoiCategory.FOOD -> listOf("restaurant", "fast_food_restaurant", "cafe", "bar")
            ClairvoyanceProtocol.PoiCategory.FUEL -> listOf("gas_station", "electric_vehicle_charging_station")
            ClairvoyanceProtocol.PoiCategory.STORES -> listOf("supermarket", "grocery_store", "convenience_store", "shopping_mall", "pharmacy")
            ClairvoyanceProtocol.PoiCategory.LODGING -> listOf("hotel", "motel")
            ClairvoyanceProtocol.PoiCategory.ENTERTAINMENT -> listOf("park", "movie_theater", "museum")
            ClairvoyanceProtocol.PoiCategory.SERVICES -> listOf("bank", "hospital", "parking")
            ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER -> listOf("church")
        }

        val topTypes = priorityOrder.take(3).flatMap(::typesForCategory).distinct()
        val midTypes = if (maxPois > 32) {
            priorityOrder.drop(3).take(3).flatMap(::typesForCategory).distinct()
        } else {
            emptyList()
        }

        val priorityJob = async {
            searchNearbyGoogleMaps(
                apiKey = apiKey,
                lat = lat,
                lon = lon,
                radiusMeters = radiusMeters,
                maxResultCount = 20,
                includedTypes = topTypes,
            )
        }
        val midJob = if (midTypes.isNotEmpty()) {
            async {
                searchNearbyGoogleMaps(
                    apiKey = apiKey,
                    lat = lat,
                    lon = lon,
                    radiusMeters = radiusMeters,
                    maxResultCount = 20,
                    includedTypes = midTypes,
                )
            }
        } else {
            null
        }
        val generalJob = async {
            searchNearbyGoogleMaps(
                apiKey = apiKey,
                lat = lat,
                lon = lon,
                radiusMeters = radiusMeters,
                maxResultCount = 20,
                includedTypes = null,
            )
        }

        val r1 = priorityJob.await()
        val rMid = midJob?.await()
        val r2 = generalJob.await()
        when {
            r1.isSuccess || rMid?.isSuccess == true || r2.isSuccess -> {
                val merged = (
                    r1.getOrDefault(emptyList()) +
                        (rMid?.getOrDefault(emptyList()) ?: emptyList()) +
                        r2.getOrDefault(emptyList())
                    ).distinctBy { it.id }
                Result.success(merged)
            }
            else -> r2
        }
    }

    suspend fun searchTextGoogleMaps(
        apiKey: String,
        query: String,
        lat: Double,
        lon: Double,
        radiusMeters: Int = 50_000,
        maxResultCount: Int = 5,
    ): Result<List<ClairvoyanceProtocol.NearbyPoi>> = withContext(Dispatchers.IO) {
        try {
            val cleanKey = apiKey.trim()
            val cleanQuery = query.trim()
            require(cleanKey.isNotEmpty()) { "Google Maps API key is required" }
            require(cleanQuery.isNotEmpty()) { "Search query is required" }

            val clampedRadius = radiusMeters.coerceIn(100, 50_000).toDouble()
            val payload = TextSearchRequest(
                textQuery = cleanQuery,
                maxResultCount = maxResultCount.coerceIn(1, 20),
                locationBias = LocationRestriction(
                    circle = CircleRegion(
                        center = LatLngLiteral(latitude = lat, longitude = lon),
                        radius = clampedRadius,
                    ),
                ),
            )
            val bodyJson = json.encodeToString(TextSearchRequest.serializer(), payload)
            val req = Request.Builder()
                .url(googleTextSearchEndpoint)
                .header("X-Goog-Api-Key", cleanKey)
                .header(
                    "X-Goog-FieldMask",
                    "places.id,places.displayName,places.location,places.primaryType,places.types",
                )
                .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
                .build()

            val places = httpClient.newCall(req).execute().use { res ->
                val raw = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    throw HttpStatusException(res.code, "Google Text Search HTTP ${res.code}: ${raw.take(220)}")
                }
                val parsed = json.decodeFromString(NearbySearchResponse.serializer(), raw)
                parsed.places.mapNotNull { dto ->
                    val name = dto.displayName?.text?.trim().orEmpty()
                    val loc = dto.location ?: return@mapNotNull null
                    if (name.isEmpty()) return@mapNotNull null

                    val dist = ClairvoyanceProtocol.haversineMeters(lat, lon, loc.latitude, loc.longitude)
                        .roundToInt()
                        .coerceIn(0, 65535)
                    val bearing = ClairvoyanceProtocol.initialBearingDeg(lat, lon, loc.latitude, loc.longitude)
                        .roundToInt()
                        .mod(360)
                    val iconId = ClairvoyanceProtocol.mapGooglePlaceTypeToIconId(dto.primaryType, dto.types)
                    val primary = dto.primaryType ?: dto.types.firstOrNull().orEmpty()
                    val cat = ClairvoyanceProtocol.classifyCategory(primary, dto.types, iconId)

                    ClairvoyanceProtocol.NearbyPoi(
                        id = dto.id.ifBlank { "${name}_${loc.latitude}_${loc.longitude}" },
                        name = name,
                        lat = loc.latitude,
                        lon = loc.longitude,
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
        const val GOOGLE_NEARBY_URL = "https://places.googleapis.com/v1/places:searchNearby"
        const val GOOGLE_TEXT_SEARCH_URL = "https://places.googleapis.com/v1/places:searchText"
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
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val defaultJson = Json { ignoreUnknownKeys = true }

        private fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .build()
    }
}
