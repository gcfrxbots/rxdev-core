package com.keepebble.core.update

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.security.MessageDigest

class UpdateManifestTest {

    @Test
    fun `compareSemVer orders multi-digit and prefixed versions accurately`() {
        assertTrue(UpdateVersionComparator.compareSemVer("1.0.1", "1.0.0") > 0)
        assertTrue(UpdateVersionComparator.compareSemVer("1.10.0", "1.2.0") > 0)
        assertTrue(UpdateVersionComparator.compareSemVer("v2.0", "1.9.9") > 0)
        assertEquals(0, UpdateVersionComparator.compareSemVer("1.0", "1.0.0"))
        assertTrue(UpdateVersionComparator.compareSemVer("1.0.0", "1.0.1") < 0)
    }

    @Test
    fun `isCoreUpdateAvailable checks versionCode first then versionName`() {
        val baseRemote = CoreReleaseArtifact(
            versionCode = 2,
            versionName = "1.1.0",
            file = "rxdev-core.apk",
            downloadUrl = "https://example.com/core.apk",
            sha256 = "abcd",
        )
        assertTrue(UpdateVersionComparator.isCoreUpdateAvailable(1L, "1.0.0", baseRemote))
        assertFalse(UpdateVersionComparator.isCoreUpdateAvailable(2L, "1.1.0", baseRemote))
        assertTrue(UpdateVersionComparator.isCoreUpdateAvailable(3L, "2.0.0", baseRemote))
        assertTrue(UpdateVersionComparator.isCoreDowngrade(3L, "2.0.0", baseRemote))
        assertFalse(UpdateVersionComparator.isCoreDowngrade(2L, "1.1.0", baseRemote))

        val sameCodeNewerName = baseRemote.copy(versionCode = 1, versionName = "1.0.1")
        assertTrue(UpdateVersionComparator.isCoreUpdateAvailable(1L, "1.0.0", sameCodeNewerName))
    }

    @Test
    fun `isWatchappUpdateAvailable distinguishes untracked newer version and changed sha`() {
        val remote = WatchappReleaseArtifact(
            id = "keepebble",
            name = "Keepebble",
            watchappUuid = "8c4a2e10-7b3d-4f6a-9c5e-1d8a3f7b2e01",
            version = "1.1.0",
            platforms = listOf("emery", "basalt"),
            file = "keepebble.pbw",
            downloadUrl = "https://example.com/keepebble.pbw",
            sha256 = "deadbeef",
        )

        // Untracked local watchapp shows Install rather than Update
        assertFalse(UpdateVersionComparator.isWatchappUpdateAvailable(null, null, remote))
        assertTrue(UpdateVersionComparator.isWatchappUpdateAvailable("1.0.0", "deadbeef", remote))
        assertTrue(UpdateVersionComparator.isWatchappUpdateAvailable("1.1.0", "00000000", remote))
        assertFalse(UpdateVersionComparator.isWatchappUpdateAvailable("1.1.0", "DEADBEEF", remote))
    }

    @Test
    fun `fetchManifest parses valid manifest and reports http failure`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val manifestBody = """
                {
                  "schemaVersion": 1,
                  "repo": "gcfrxbots/rxdev-core",
                  "branch": "main",
                  "updatedAtUtc": "2026-12-17T00:00:00Z",
                  "core": {
                    "versionCode": 2,
                    "versionName": "1.1.0",
                    "file": "rxdev-core.apk",
                    "downloadUrl": "https://raw.githubusercontent.com/gcfrxbots/rxdev-core/main/Releases/rxdev-core.apk",
                    "sha256": "0123456789abcdef",
                    "sizeBytes": 1234,
                    "notes": "Bugfixes"
                  },
                  "watchapps": [
                    {
                      "id": "shutterbeam",
                      "name": "Shutterbeam",
                      "watchappUuid": "9d5b3f21-8c4e-4a7b-8d6f-2e9b4a8c3f02",
                      "version": "1.0.1",
                      "platforms": ["emery"],
                      "file": "shutterbeam.pbw",
                      "downloadUrl": "https://raw.githubusercontent.com/gcfrxbots/rxdev-core/main/Releases/shutterbeam.pbw",
                      "sha256": "fedcba9876543210",
                      "sizeBytes": 567,
                      "notes": "Sharper viewfinder"
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(manifestBody))
            server.enqueue(MockResponse().setResponseCode(404).setBody("Not Found"))

            val client = UpdateRepositoryClient()
            val okResult = client.fetchManifest(server.url("/Releases/manifest.json").toString())
            assertTrue(okResult.isSuccess)
            val parsed = okResult.getOrThrow()
            assertEquals(2, parsed.core?.versionCode)
            assertEquals("1.1.0", parsed.core?.versionName)
            assertEquals(1, parsed.watchapps.size)
            assertEquals("shutterbeam", parsed.watchapps.first().id)

            val errResult = client.fetchManifest(server.url("/Releases/missing.json").toString())
            assertTrue(errResult.isFailure)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloadVerifiedFile validates sha256 and deletes corrupted download`(@TempDir tempDir: Path) = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val payload = "rxdev-core-test-binary".encodeToByteArray()
            val expectedSha = MessageDigest.getInstance("SHA-256")
                .digest(payload)
                .joinToString("") { "%02x".format(it) }

            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))

            val client = UpdateRepositoryClient()
            val goodFile = File(tempDir.toFile(), "updates/good.pbw")
            val progressEvents = mutableListOf<Pair<Long, Long>>()
            val okRes = client.downloadVerifiedFile(
                downloadUrl = server.url("/Releases/good.pbw").toString(),
                expectedSha256 = expectedSha,
                destinationFile = goodFile,
                expectedSizeBytes = payload.size.toLong(),
                onProgress = { dl, total -> progressEvents.add(dl to total) },
            )
            assertTrue(okRes.isSuccess)
            assertTrue(goodFile.exists())
            assertEquals(expectedSha, UpdateRepositoryClient.computeSha256Hex(goodFile))
            assertTrue(progressEvents.isNotEmpty())
            assertEquals(payload.size.toLong(), progressEvents.last().first)

            val badFile = File(tempDir.toFile(), "updates/bad.pbw")
            val badRes = client.downloadVerifiedFile(
                downloadUrl = server.url("/Releases/bad.pbw").toString(),
                expectedSha256 = "0".repeat(64),
                destinationFile = badFile,
            )
            assertTrue(badRes.isFailure)
            assertFalse(badFile.exists())
            assertFalse(File(tempDir.toFile(), "updates/bad.pbw.tmp").exists())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `fetchManifest parses companion repo manifest without core field`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val manifestBody = """
                {
                  "schemaVersion": 1,
                  "repo": "gcfrxbots/clairvoyance",
                  "branch": "main",
                  "updatedAtUtc": "2026-12-23T00:00:00Z",
                  "companionApps": [
                    {
                      "id": "clairvoyance_android",
                      "name": "Clairvoyance",
                      "packageName": "com.rxdev.clairvoyance",
                      "versionCode": 34,
                      "versionName": "2.8.11",
                      "file": "clairvoyance.apk",
                      "downloadUrl": "https://raw.githubusercontent.com/gcfrxbots/clairvoyance/main/Releases/clairvoyance.apk",
                      "sha256": "abcd",
                      "sizeBytes": 1234
                    }
                  ],
                  "watchapps": [
                    {
                      "id": "clairvoyance",
                      "name": "Clairvoyance",
                      "watchappUuid": "a16c4032-9d5f-4b8c-9e70-3f0c5b9d4003",
                      "version": "2.10.21",
                      "platforms": ["emery"],
                      "file": "clairvoyance.pbw",
                      "downloadUrl": "https://raw.githubusercontent.com/gcfrxbots/clairvoyance/main/Releases/clairvoyance.pbw",
                      "sha256": "ef01",
                      "sizeBytes": 567
                    }
                  ]
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(manifestBody))
            val client = UpdateRepositoryClient()
            val parsed = client.fetchManifest(server.url("/Releases/manifest.json").toString()).getOrThrow()
            assertEquals(null, parsed.core)
            assertEquals(1, parsed.companionApps.size)
            assertEquals("clairvoyance_android", parsed.companionApps.first().id)
            assertEquals(1, parsed.watchapps.size)
            assertEquals("clairvoyance", parsed.watchapps.first().id)
        } finally {
            server.shutdown()
        }
    }
}
