package com.keepebble.core.clairvoyance

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.random.Random

class ClairvoyanceTest {

    @Test
    fun `haversine and bearing calculate accurate cardinal directions and distances`() {
        // Point roughly ~111m North
        val distN = ClairvoyanceProtocol.haversineMeters(40.0, -75.0, 40.001, -75.0)
        val brgN = ClairvoyanceProtocol.initialBearingDeg(40.0, -75.0, 40.001, -75.0)
        assertTrue(distN in 105.0..118.0)
        assertTrue(brgN < 1.0 || brgN > 359.0)

        // Point due East
        val brgE = ClairvoyanceProtocol.initialBearingDeg(40.0, -75.0, 40.0, -74.999)
        assertTrue(brgE in 89.0..91.0)

        // Point due South
        val brgS = ClairvoyanceProtocol.initialBearingDeg(40.0, -75.0, 39.999, -75.0)
        assertTrue(brgS in 179.0..181.0)

        // Point due West
        val brgW = ClairvoyanceProtocol.initialBearingDeg(40.0, -75.0, 40.0, -75.001)
        assertTrue(brgW in 269.0..271.0)
    }

    @Test
    fun `formatDistanceImperial switches from feet to miles at one quarter mile`() {
        assertEquals("100 ft", ClairvoyanceProtocol.formatDistanceImperial(30))
        assertEquals("1150 ft", ClairvoyanceProtocol.formatDistanceImperial(350))
        // >= 402 meters (~1/4 mile) formats in miles
        assertEquals("0.3 mi", ClairvoyanceProtocol.formatDistanceImperial(420))
        assertEquals("1.0 mi", ClairvoyanceProtocol.formatDistanceImperial(1609))
    }

    @Test
    fun `speed tiers scale range cleanly from foot to highway`() {
        assertEquals(ClairvoyanceProtocol.SpeedTier.FOOT, ClairvoyanceProtocol.SpeedTier.fromSpeedMetersPerSec(1.2f))
        assertEquals(500, ClairvoyanceProtocol.SpeedTier.FOOT.radiusMeters)
        assertEquals(ClairvoyanceProtocol.SpeedTier.BIKE, ClairvoyanceProtocol.SpeedTier.fromSpeedMetersPerSec(5.5f))
        assertEquals(ClairvoyanceProtocol.SpeedTier.CAR, ClairvoyanceProtocol.SpeedTier.fromSpeedMetersPerSec(15.0f))
        assertEquals(4800, ClairvoyanceProtocol.SpeedTier.CAR.radiusMeters)
        assertEquals(ClairvoyanceProtocol.SpeedTier.HIGHWAY, ClairvoyanceProtocol.SpeedTier.fromSpeedMetersPerSec(28.0f))
        assertEquals(12000, ClairvoyanceProtocol.SpeedTier.HIGHWAY.radiusMeters)
    }

    @Test
    fun `google place types map accurately to 64-icon skyrim atlas indices`() {
        assertEquals(2, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("restaurant"))
        assertEquals(6, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("coffee_shop"))
        assertEquals(27, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("hotel"))
        assertEquals(30, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("gas_station"))
        assertEquals(32, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("hospital"))
        assertEquals(40, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("pizza_restaurant"))
        assertEquals(43, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("bank"))
        assertEquals(63, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("historical_landmark"))
        assertEquals(ClairvoyanceProtocol.ICON_DEFAULT_LANDMARK, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("unknown_xyz"))
        assertEquals(63, ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("cemetery"))
        // Car icon (#1) is reserved exclusively for saved parking locations
        assertTrue(ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("car") != ClairvoyanceProtocol.ICON_PARKING_CAR)
        assertTrue(ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("car_rental") != ClairvoyanceProtocol.ICON_PARKING_CAR)
        assertTrue(ClairvoyanceProtocol.mapGooglePlaceTypeToIconId("car_dealer") != ClairvoyanceProtocol.ICON_PARKING_CAR)
    }

    @Test
    fun `selectRandomPois caps count without duplicates and binary batch round-trips`() {
        val all = (0 until 20).map { idx ->
            ClairvoyanceProtocol.NearbyPoi(
                id = "poi_$idx",
                name = "Tavern #$idx LongNameTrimmedCheck",
                lat = 40.0 + idx * 0.001,
                lon = -75.0,
                iconId = idx % 64,
                bearingDeg = (idx * 18) % 360,
                distanceMeters = 80 + idx * 45,
                primaryType = "restaurant",
            )
        }
        val picked = ClairvoyanceProtocol.selectRandomPois(all, maxPois = 8, random = Random(42))
        assertEquals(8, picked.size)
        assertEquals(8, picked.map { it.id }.toSet().size)

        val packed = ClairvoyanceProtocol.packPoiBatch(picked)
        assertTrue(packed.size <= ClairvoyanceProtocol.MAX_BATCH_BYTES)
        val unpacked = ClairvoyanceProtocol.unpackPoiBatch(packed)
        assertEquals(picked.size, unpacked.size)
        for (i in picked.indices) {
            assertEquals(picked[i].bearingDeg, unpacked[i].bearingDeg)
            assertEquals(picked[i].distanceMeters, unpacked[i].distanceMeters)
            val expectedIcon = if (picked[i].iconId == 0 || picked[i].iconId == 1) {
                ClairvoyanceProtocol.ICON_DEFAULT_LANDMARK
            } else {
                picked[i].iconId
            }
            assertEquals(expectedIcon, unpacked[i].iconId)
            assertTrue(picked[i].name.startsWith(unpacked[i].name))
            assertTrue(unpacked[i].name.toByteArray(Charsets.UTF_8).size <= ClairvoyanceProtocol.MAX_POI_NAME_BYTES)
        }
    }

    @Test
    fun `selectPrioritizedPois gates low-priority POIs at distance and preserves Destination Quest Marker`() {
        val churchFar = ClairvoyanceProtocol.NearbyPoi(
            id = "church_far",
            name = "Old Parish Church",
            lat = 40.005,
            lon = -75.0,
            iconId = 62,
            bearingDeg = 10,
            distanceMeters = 900,
            primaryType = "church",
            category = ClairvoyanceProtocol.PoiCategory.CIVIC_OTHER,
        )
        val churchNear = churchFar.copy(
            id = "church_near",
            name = "Chapel Close",
            distanceMeters = 120,
        )
        val dinerFar = ClairvoyanceProtocol.NearbyPoi(
            id = "food_far",
            name = "Highway Diner",
            lat = 40.008,
            lon = -75.0,
            iconId = 2,
            bearingDeg = 90,
            distanceMeters = 950,
            primaryType = "restaurant",
            category = ClairvoyanceProtocol.PoiCategory.FOOD,
        )
        val dest = ClairvoyanceProtocol.NearbyPoi(
            id = "dest_1",
            name = "Destination",
            lat = 40.05,
            lon = -75.0,
            iconId = ClairvoyanceProtocol.ICON_QUEST_MARKER,
            bearingDeg = 200,
            distanceMeters = 6000,
            isDestination = true,
        )

        val picked = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = listOf(churchFar, churchNear, dinerFar),
            maxPois = 10,
            rangeMeters = 1000,
            priorityOrder = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER,
            destination = dest,
        )

        assertEquals(3, picked.size)
        assertTrue(picked[0].isDestination)
        assertEquals("Destination", picked[0].name)
        assertEquals(ClairvoyanceProtocol.ICON_QUEST_MARKER, picked[0].iconId)
        assertTrue(picked.any { it.id == "food_far" })
        assertTrue(picked.any { it.id == "church_near" })
        assertTrue(picked.none { it.id == "church_far" })

        val packed = ClairvoyanceProtocol.packPoiBatch(picked)
        val unpacked = ClairvoyanceProtocol.unpackPoiBatch(packed)
        assertEquals(3, unpacked.size)
        assertTrue(unpacked[0].isDestination)
        assertEquals("Destination", unpacked[0].name)
        assertEquals(ClairvoyanceProtocol.ICON_QUEST_MARKER, unpacked[0].iconId)
        assertEquals(false, unpacked[1].isDestination)
    }

    @Test
    fun `destination preserves POI icon while parking uses exclusive Car icon and merges when navigated`() {
        val diner = ClairvoyanceProtocol.NearbyPoi(
            id = "diner_1",
            name = "Highway Diner",
            lat = 40.008,
            lon = -75.0,
            iconId = 2,
            bearingDeg = 90,
            distanceMeters = 950,
            primaryType = "restaurant",
            category = ClairvoyanceProtocol.PoiCategory.FOOD,
        )
        val shop = ClairvoyanceProtocol.NearbyPoi(
            id = "shop_1",
            name = "General Store",
            lat = 40.003,
            lon = -75.002,
            iconId = 19,
            bearingDeg = 310,
            distanceMeters = 420,
            primaryType = "store",
            category = ClairvoyanceProtocol.PoiCategory.STORES,
        )
        val parking = ClairvoyanceProtocol.NearbyPoi(
            id = ClairvoyanceProtocol.PARKING_POI_ID,
            name = "Parked Car",
            lat = 40.001,
            lon = -75.001,
            iconId = ClairvoyanceProtocol.ICON_PARKING_CAR,
            bearingDeg = 225,
            distanceMeters = 150,
            isParking = true,
        )
        val poiDest = diner.copy(isDestination = true)

        val picked = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = listOf(diner, shop),
            maxPois = 10,
            rangeMeters = 1000,
            destination = poiDest,
            parking = parking,
        )

        // Diner destination preserves its iconId=2 + name and is deduplicated from normal candidates
        assertEquals(3, picked.size)
        assertTrue(picked[0].isDestination)
        assertEquals(false, picked[0].isParking)
        assertEquals(2, picked[0].iconId)
        assertEquals("Highway Diner", picked[0].name)

        // Standalone parking retains exclusive Car icon (#1) and isParking=true
        assertEquals(false, picked[1].isDestination)
        assertTrue(picked[1].isParking)
        assertEquals(ClairvoyanceProtocol.ICON_PARKING_CAR, picked[1].iconId)
        assertEquals("Parked Car", picked[1].name)

        val unpacked = ClairvoyanceProtocol.unpackPoiBatch(ClairvoyanceProtocol.packPoiBatch(picked))
        assertEquals(3, unpacked.size)
        assertTrue(unpacked[0].isDestination)
        assertEquals(2, unpacked[0].iconId)
        assertEquals("Highway Diner", unpacked[0].name)
        assertTrue(unpacked[1].isParking)
        assertEquals(ClairvoyanceProtocol.ICON_PARKING_CAR, unpacked[1].iconId)

        // Navigating to parked car merges into one combined Destination+Parking entry
        val merged = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = listOf(diner, shop),
            maxPois = 10,
            rangeMeters = 1000,
            destination = parking.copy(isDestination = true),
            parking = parking,
        )
        val parkEntries = merged.filter { it.isParking }
        assertEquals(1, parkEntries.size)
        assertTrue(parkEntries[0].isDestination)
        assertEquals(ClairvoyanceProtocol.ICON_PARKING_CAR, parkEntries[0].iconId)

        val mergedUnpacked = ClairvoyanceProtocol.unpackPoiBatch(ClairvoyanceProtocol.packPoiBatch(merged))
        assertTrue(mergedUnpacked[0].isDestination)
        assertTrue(mergedUnpacked[0].isParking)
        assertEquals(ClairvoyanceProtocol.ICON_PARKING_CAR, mergedUnpacked[0].iconId)
    }

    @Test
    fun `searchNearbyGoogleMaps and searchNearbyOsmOverpass parse places cleanly`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val googleJson = """
                {
                  "places": [
                    {
                      "id": "g1",
                      "displayName": {"text": "The Bannered Mare", "languageCode": "en"},
                      "location": {"latitude": 40.001, "longitude": -75.0},
                      "primaryType": "hotel",
                      "types": ["hotel", "lodging"]
                    },
                    {
                      "id": "g2",
                      "displayName": {"text": "Winking Skeever", "languageCode": "en"},
                      "location": {"latitude": 40.0, "longitude": -74.998},
                      "primaryType": "restaurant",
                      "types": ["restaurant", "bar"]
                    }
                  ]
                }
            """.trimIndent()

            val osmJson = """
                {
                  "elements": [
                    {
                      "type": "node",
                      "id": 999,
                      "lat": 39.999,
                      "lon": -75.0,
                      "tags": {"name": "Arcadia's Cauldron", "amenity": "pharmacy"}
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(googleJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(osmJson))

            val client = GooglePlacesClient(
                googleEndpoint = server.url("/v1/places:searchNearby").toString(),
                overpassEndpoint = server.url("/api/interpreter").toString(),
            )

            val gRes = client.searchNearbyGoogleMaps("test_key_123", 40.0, -75.0, 500)
            assertTrue(gRes.isSuccess)
            val gPlaces = gRes.getOrThrow()
            assertEquals(2, gPlaces.size)
            assertEquals("The Bannered Mare", gPlaces[0].name)
            assertEquals(27, gPlaces[0].iconId)
            assertEquals(2, gPlaces[1].iconId)

            val recordedGoogleReq = server.takeRequest()
            assertEquals("test_key_123", recordedGoogleReq.getHeader("X-Goog-Api-Key"))
            assertTrue(recordedGoogleReq.getHeader("X-Goog-FieldMask").orEmpty().contains("places.primaryType"))

            val oRes = client.searchNearbyOsmOverpass(40.0, -75.0, 500)
            assertTrue(oRes.isSuccess)
            val oPlaces = oRes.getOrThrow()
            assertEquals(1, oPlaces.size)
            assertEquals("Arcadia's Cauldron", oPlaces[0].name)
            assertEquals(38, oPlaces[0].iconId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `searchNearbyOsmOverpass fails over past 502 and html responses and parses way centers`() = runTest {
        val badMirror = MockWebServer()
        val goodMirror = MockWebServer()
        badMirror.start()
        goodMirror.start()
        try {
            badMirror.enqueue(MockResponse().setResponseCode(502).setBody("Bad Gateway"))
            badMirror.enqueue(MockResponse().setResponseCode(200).setBody("<html><body>Too busy</body></html>"))

            val wayJson = """
                {
                  "elements": [
                    {
                      "type": "way",
                      "id": 4242,
                      "center": {"lat": 40.002, "lon": -75.0},
                      "tags": {"name": "Candlehearth Hall", "tourism": "hotel"}
                    }
                  ]
                }
            """.trimIndent()
            goodMirror.enqueue(MockResponse().setResponseCode(200).setBody(wayJson))

            val client = GooglePlacesClient(
                overpassEndpoints = listOf(
                    badMirror.url("/api/interpreter").toString(),
                    goodMirror.url("/api/interpreter").toString(),
                ),
            )

            val res1 = client.searchNearbyOsmOverpass(40.0, -75.0, 600)
            assertTrue(res1.isSuccess)
            val places1 = res1.getOrThrow()
            assertEquals(1, places1.size)
            assertEquals("Candlehearth Hall", places1[0].name)
            assertEquals(27, places1[0].iconId)

            // Also verify HTML-with-200 fails over cleanly to Mirror 2
            goodMirror.enqueue(MockResponse().setResponseCode(200).setBody(wayJson))
            val res2 = client.searchNearbyOsmOverpass(40.0, -75.0, 600)
            assertTrue(res2.isSuccess)
            assertEquals("Candlehearth Hall", res2.getOrThrow().first().name)
        } finally {
            badMirror.shutdown()
            goodMirror.shutdown()
        }
    }

    @Test
    fun `selectPrioritizedPois populates full 36 POIs across 12km without starving`() {
        val widePool = (0 until 45).map { idx ->
            val bearing = (idx * 17) % 360
            val dist = 600 + idx * 240
            val isFood = idx % 3 == 0
            ClairvoyanceProtocol.NearbyPoi(
                id = "wide_$idx",
                name = if (isFood) "Tavern #$idx" else "Shop #$idx",
                lat = 40.0 + idx * 0.002,
                lon = -75.0 + idx * 0.002,
                iconId = if (isFood) 2 else 19,
                bearingDeg = bearing,
                distanceMeters = dist,
                primaryType = if (isFood) "restaurant" else "store",
                category = if (isFood) ClairvoyanceProtocol.PoiCategory.FOOD else ClairvoyanceProtocol.PoiCategory.STORES,
            )
        }

        val picked = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = widePool,
            maxPois = 36,
            rangeMeters = 12_000,
            priorityOrder = ClairvoyanceProtocol.PoiCategory.DEFAULT_ORDER,
        )

        assertEquals(36, picked.size)
        val packed = ClairvoyanceProtocol.packPoiBatch(picked)
        assertTrue(packed.size <= ClairvoyanceProtocol.MAX_BATCH_BYTES)
        val unpacked = ClairvoyanceProtocol.unpackPoiBatch(packed)
        assertEquals(36, unpacked.size)
    }

    @Test
    fun `searchNearbyGoogleMaps retries once on HTTP 503 and succeeds`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(503).setBody("Unavailable"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "places": [
                        {
                          "id": "g_retry",
                          "displayName": {"text": "Belethor's Goods", "languageCode": "en"},
                          "location": {"latitude": 40.001, "longitude": -75.0},
                          "primaryType": "store"
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val client = GooglePlacesClient(googleEndpoint = server.url("/v1/places:searchNearby").toString())
            val res = client.searchNearbyGoogleMaps("test_key_123", 40.0, -75.0, 500)
            assertTrue(res.isSuccess)
            assertEquals("Belethor's Goods", res.getOrThrow().single().name)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `searchNearbyOsmOverpass retries once on HTTP 429 and succeeds`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(429).setBody("Too Many Requests"))
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "elements": [
                        {
                          "type": "node",
                          "id": 777,
                          "lat": 40.001,
                          "lon": -75.0,
                          "tags": {"name": "Drunken Huntsman", "amenity": "pub"}
                        }
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            val client = GooglePlacesClient(overpassEndpoint = server.url("/api/interpreter").toString())
            val res = client.searchNearbyOsmOverpass(40.0, -75.0, 500)
            assertTrue(res.isSuccess)
            assertEquals("Drunken Huntsman", res.getOrThrow().single().name)
            assertEquals(2, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `searchNearbyOsmOverpass rethrows CancellationException cleanly`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setHeadersDelay(5, java.util.concurrent.TimeUnit.SECONDS)
                    .setBody("""{"elements":[]}"""),
            )
            val client = GooglePlacesClient(overpassEndpoint = server.url("/api/interpreter").toString())
            val job = async {
                client.searchNearbyOsmOverpass(40.0, -75.0, 500)
            }
            kotlinx.coroutines.delay(50)
            job.cancel()
            var threwCancel = false
            try {
                job.await()
            } catch (_: CancellationException) {
                threwCancel = true
            }
            assertTrue(threwCancel)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `searchNearbyPhotonOsm parses GeoJSON coords, merges parallel batches, and maps icons`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return if (path.contains("amenity:restaurant")) {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "type": "FeatureCollection",
                              "features": [
                                {
                                  "type": "Feature",
                                  "geometry": {"type": "Point", "coordinates": [-75.0, 40.001]},
                                  "properties": {"osm_type": "N", "osm_id": 101, "osm_key": "amenity", "osm_value": "cafe", "name": "Bree Coffee"}
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    } else {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "type": "FeatureCollection",
                              "features": [
                                {
                                  "type": "Feature",
                                  "geometry": {"type": "Point", "coordinates": [-75.0, 40.001]},
                                  "properties": {"osm_type": "N", "osm_id": 101, "osm_key": "amenity", "osm_value": "cafe", "name": "Bree Coffee"}
                                },
                                {
                                  "type": "Feature",
                                  "geometry": {"type": "Point", "coordinates": [-75.002, 40.0]},
                                  "properties": {"osm_type": "W", "osm_id": 202, "osm_key": "leisure", "osm_value": "park", "name": "Whiterun Meadery Park"}
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
                }
            }
            val client = GooglePlacesClient(photonEndpoint = server.url("/reverse").toString())
            val res = client.searchNearbyPhotonOsm(40.0, -75.0, 1200)
            assertTrue(res.isSuccess)
            val pois = res.getOrThrow()
            assertEquals(2, pois.size)
            val cafe = pois.first { it.name == "Bree Coffee" }
            assertEquals(6, cafe.iconId)
            assertTrue(cafe.bearingDeg < 5 || cafe.bearingDeg > 355)
            val park = pois.first { it.name == "Whiterun Meadery Park" }
            assertEquals(9, park.iconId)
            assertTrue(park.bearingDeg in 265..275)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `searchNearbyOpenStreetMap falls back cleanly to Overpass when Photon returns 503`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    return if (request.path.orEmpty().startsWith("/reverse")) {
                        MockResponse().setResponseCode(503).setBody("Photon Busy")
                    } else {
                        MockResponse().setResponseCode(200).setBody(
                            """
                            {
                              "elements": [
                                {
                                  "type": "node",
                                  "id": 888,
                                  "lat": 40.001,
                                  "lon": -75.0,
                                  "tags": {"name": "Silver-Blood Inn", "tourism": "hotel"}
                                }
                              ]
                            }
                            """.trimIndent(),
                        )
                    }
                }
            }
            val client = GooglePlacesClient(
                photonEndpoint = server.url("/reverse").toString(),
                overpassEndpoints = listOf(server.url("/api/interpreter").toString()),
            )
            val res = client.searchNearbyOpenStreetMap(40.0, -75.0, 800)
            assertTrue(res.isSuccess)
            assertEquals("Silver-Blood Inn", res.getOrThrow().single().name)
            assertEquals(27, res.getOrThrow().single().iconId)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `packPoiBatches splits 64 POIs into valid chunks and round-trips cleanly`() {
        val widePool = (0 until 72).map { idx ->
            ClairvoyanceProtocol.NearbyPoi(
                id = "poi64_$idx",
                name = "Long Tavern Landmark Name #$idx",
                lat = 40.0 + idx * 0.001,
                lon = -75.0 + idx * 0.001,
                iconId = 2 + (idx % 40),
                bearingDeg = (idx * 5) % 360,
                distanceMeters = 100 + idx * 45,
                primaryType = "restaurant",
                category = ClairvoyanceProtocol.PoiCategory.FOOD,
            )
        }
        val picked = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = widePool,
            maxPois = 64,
            rangeMeters = 12_000,
        )
        assertEquals(64, picked.size)

        val chunks = ClairvoyanceProtocol.packPoiBatches(picked, maxBytesPerChunk = 1024)
        assertTrue(chunks.size >= 2)
        assertTrue(chunks.all { it.size <= 1024 })
        val unpacked = chunks.flatMap { ClairvoyanceProtocol.unpackPoiBatch(it) }
        assertEquals(64, unpacked.size)
        for (i in picked.indices) {
            assertEquals(picked[i].bearingDeg, unpacked[i].bearingDeg)
            assertEquals(picked[i].distanceMeters, unpacked[i].distanceMeters)
        }
    }

    @Test
    fun `selectPrioritizedPois excludedIds hides visible POIs while preserving destination and parking`() {
        val p1 = ClairvoyanceProtocol.NearbyPoi(
            id = "food_1",
            name = "Bree Bakery",
            lat = 40.001,
            lon = -75.0,
            iconId = 42,
            bearingDeg = 10,
            distanceMeters = 120,
            primaryType = "bakery",
        )
        val p2 = ClairvoyanceProtocol.NearbyPoi(
            id = "food_2",
            name = "Prancing Pony",
            lat = 40.002,
            lon = -75.0,
            iconId = 2,
            bearingDeg = 90,
            distanceMeters = 220,
            primaryType = "restaurant",
        )
        val parking = ClairvoyanceProtocol.NearbyPoi(
            id = ClairvoyanceProtocol.PARKING_POI_ID,
            name = "Parked Car",
            lat = 40.003,
            lon = -75.0,
            iconId = ClairvoyanceProtocol.ICON_PARKING_CAR,
            bearingDeg = 180,
            distanceMeters = 80,
            isParking = true,
        )

        val picked = ClairvoyanceProtocol.selectPrioritizedPois(
            candidates = listOf(p1, p2),
            maxPois = 10,
            rangeMeters = 1000,
            destination = p1.copy(isDestination = true),
            parking = parking,
            excludedIds = setOf("food_1", "food_2", ClairvoyanceProtocol.PARKING_POI_ID),
        )

        assertTrue(picked.any { it.isDestination && it.id == "food_1" })
        assertTrue(picked.any { it.isParking && it.id == ClairvoyanceProtocol.PARKING_POI_ID })
        assertTrue(picked.none { it.id == "food_2" })
    }

    @Test
    fun `MapsNavigationParser extracts destination hints, distances, and filters maneuvers`() {
        // 1) Subtext middots with destination name + ETA + distance
        val subtextParsed = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("Turn right onto Oak St", "14 min · 5.2 mi · 1:05 PM · Target"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertTrue(subtextParsed.isNavigation)
        assertEquals("Target", subtextParsed.destinationHint)
        assertEquals(DestinationHintConfidence.HIGH, subtextParsed.confidence)
        assertEquals(8369, subtextParsed.remainingDistanceMeters)

        // 2) ETA-only notification still flags nav and extracts remainingDistanceMeters (ignores next-step ft)
        val etaOnly = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("400 ft · Turn right on Pine Ave", "12 min · 3.0 mi"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertTrue(etaOnly.isNavigation)
        assertEquals(null, etaOnly.destinationHint)
        assertEquals(DestinationHintConfidence.NONE, etaOnly.confidence)
        assertEquals(4828, etaOnly.remainingDistanceMeters)

        // 3) Explicit prefixes & medium-confidence "toward"
        val toPrefix = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("To Whole Foods Market · 8 min · 2.0 mi"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals("Whole Foods Market", toPrefix.destinationHint)
        assertEquals(DestinationHintConfidence.HIGH, toPrefix.confidence)

        val arriving = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("Arriving at Trader Joe's", "1 min · 0.1 mi"),
            hasExitAction = true,
            isNavigationCategory = false,
        )
        assertEquals("Trader Joe's", arriving.destinationHint)
        assertEquals(DestinationHintConfidence.HIGH, arriving.confidence)

        val toward = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("Head north toward Market Street", "10 min · 2.5 mi"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals(null, toward.destinationHint)
        assertEquals(DestinationHintConfidence.NONE, toward.confidence)

        val stepDistOnly = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("400 ft · Main St", "0.3 mi · Broadway"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals(null, stepDistOnly.destinationHint)
        assertEquals(DestinationHintConfidence.NONE, stepDistOnly.confidence)

        val routeSummary = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("14 min · 5.2 mi · Fastest route · No tolls"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals(null, routeSummary.destinationHint)
        assertEquals(DestinationHintConfidence.NONE, routeSummary.confidence)

        val hwyOnly = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("14 min · 5.2 mi · I-95 N"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals(null, hwyOnly.destinationHint)
        assertEquals(DestinationHintConfidence.NONE, hwyOnly.confidence)

        // 4) Pure maneuvers don't masquerade as destination names
        val maneuverOnly = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("Turn left onto Elm Rd", "10 min · 2.5 mi"),
            hasExitAction = true,
            isNavigationCategory = true,
        )
        assertEquals(null, maneuverOnly.destinationHint)

        // 5) Non-navigation Maps ongoing notifications rejected
        val locShare = MapsNavigationParser.parseNotificationTexts(
            texts = listOf("Location sharing is active"),
            hasExitAction = false,
            isNavigationCategory = false,
        )
        assertEquals(false, locShare.isNavigation)
    }

    @Test
    fun `MapsNavigationParser cleans UI text and disambiguates chain stores by distance`() {
        assertEquals(null, MapsNavigationParser.cleanUiDestinationText("Your location"))
        assertEquals(null, MapsNavigationParser.cleanUiDestinationText("Start navigation"))
        assertEquals(null, MapsNavigationParser.cleanUiDestinationText("14 min · 5.2 mi"))
        assertEquals("Costco Wholesale", MapsNavigationParser.cleanUiDestinationText("Destination: Costco Wholesale · 18 min · 6.4 mi"))

        val nearStore = ClairvoyanceProtocol.NearbyPoi(
            id = "target_near",
            name = "Target",
            lat = 40.005,
            lon = -75.0,
            iconId = 19,
            bearingDeg = 0,
            distanceMeters = 640, // 0.4 mi
        )
        val routeMatchStore = ClairvoyanceProtocol.NearbyPoi(
            id = "target_far",
            name = "Target",
            lat = 40.06,
            lon = -75.0,
            iconId = 19,
            bearingDeg = 90,
            distanceMeters = 6759, // ~4.2 mi (matches ~7.7 km driving route)
        )
        val picked = MapsNavigationParser.pickBestDestinationCandidate(
            candidates = listOf(nearStore, routeMatchStore),
            query = "Target",
            expectedRouteDistanceMeters = 7700,
        )
        assertEquals("target_far", picked?.id)
    }

    @Test
    fun `GooglePlacesClient searchTextGoogleMaps and searchTextPhotonOsm resolve places`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val googleTextJson = """
                {
                  "places": [
                    {
                      "id": "g_text_1",
                      "displayName": {"text": "Starbucks", "languageCode": "en"},
                      "location": {"latitude": 40.01, "longitude": -75.0},
                      "primaryType": "cafe",
                      "types": ["cafe", "coffee_shop"]
                    }
                  ]
                }
            """.trimIndent()
            val photonSearchJson = """
                {
                  "features": [
                    {
                      "type": "Feature",
                      "geometry": {"type": "Point", "coordinates": [-75.01, 40.02]},
                      "properties": {
                        "osm_type": "W",
                        "osm_id": 7788,
                        "name": "Target",
                        "osm_key": "shop",
                        "osm_value": "department_store"
                      }
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(googleTextJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(photonSearchJson))

            val client = GooglePlacesClient(
                googleTextSearchEndpoint = server.url("/v1/places:searchText").toString(),
                photonSearchEndpoint = server.url("/api").toString(),
            )

            val gRes = client.searchTextGoogleMaps("key_abc", "Starbucks", 40.0, -75.0)
            assertTrue(gRes.isSuccess)
            val gPoi = gRes.getOrThrow().single()
            assertEquals("Starbucks", gPoi.name)
            assertEquals(6, gPoi.iconId)
            val gReq = server.takeRequest()
            assertTrue(gReq.body.readUtf8().contains("Starbucks"))

            val pRes = client.searchTextPhotonOsm("Target", 40.0, -75.0)
            assertTrue(pRes.isSuccess)
            val pPoi = pRes.getOrThrow().single()
            assertEquals("Target", pPoi.name)
            assertEquals("osm_W_7788", pPoi.id)
        } finally {
            server.shutdown()
        }
    }
}
