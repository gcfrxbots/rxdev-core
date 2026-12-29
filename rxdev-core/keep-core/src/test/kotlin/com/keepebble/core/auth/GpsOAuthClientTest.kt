package com.keepebble.core.auth

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class GpsOAuthClientTest {
    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `exchangeToken sends expected form fields and parses master token`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    SID=fake_sid
                    Token=aas_et/AKppINtestMasterToken123
                    Email=shopper@gmail.com
                    services=hist,mail,memento
                    """.trimIndent(),
                ),
        )

        val client = GpsOAuthClient(
            authUrl = server.url("/auth").toString(),
            httpClient = OkHttpClient(),
        )

        val result = client.exchangeToken(
            email = "shopper@gmail.com",
            oauthCookieToken = "oauth2_4/testCookieToken",
            androidId = "0123456789abcdef",
        )

        assertEquals("aas_et/AKppINtestMasterToken123", result.masterToken)
        assertEquals("shopper@gmail.com", result.email)

        val req = server.takeRequest()
        assertEquals("POST", req.method)
        assertEquals(GpsOAuthClient.USER_AGENT, req.getHeader("User-Agent"))
        val body = req.body.readUtf8()
        assertTrue(body.contains("ACCESS_TOKEN=1"))
        assertTrue(body.contains("Token=oauth2_4%2FtestCookieToken"))
        assertTrue(body.contains("androidId=0123456789abcdef"))
        assertTrue(body.contains("client_sig=${GpsOAuthClient.DEFAULT_CLIENT_SIG}"))
    }

    @Test
    fun `performKeepOAuth sends keep package and memento scopes`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    Auth=ya29.testKeepAccessToken
                    Expiry=1893456000
                    """.trimIndent(),
                ),
        )

        val client = GpsOAuthClient(
            authUrl = server.url("/auth").toString(),
            httpClient = OkHttpClient(),
        )

        val result = client.performKeepOAuth(
            email = "shopper@gmail.com",
            masterToken = "aas_et/master",
            androidId = "0123456789abcdef",
        )

        assertEquals("ya29.testKeepAccessToken", result.authToken)
        assertEquals(1893456000L, result.expiresAtEpochSec)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("app=com.google.android.keep"))
        assertTrue(body.contains("EncryptedPasswd=aas_et%2Fmaster"))
        assertTrue(body.contains("memento"))
    }

    @Test
    fun `exchangeToken omits empty Email and resolves email from auth response`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    Token=aas_et/AKppINtestMasterToken456
                    Email=resolved@gmail.com
                    """.trimIndent(),
                ),
        )

        val client = GpsOAuthClient(
            authUrl = server.url("/auth").toString(),
            httpClient = OkHttpClient(),
        )

        val result = client.exchangeToken(
            email = "   ",
            oauthCookieToken = "oauth2_4/testCookieToken",
            androidId = "0123456789abcdef",
        )

        assertEquals("aas_et/AKppINtestMasterToken456", result.masterToken)
        assertEquals("resolved@gmail.com", result.email)

        val body = server.takeRequest().body.readUtf8()
        assertTrue(!body.contains("Email="))
        assertTrue(body.contains("ACCESS_TOKEN=1"))
    }

    @Test
    fun `BadAuthentication surfaces KeepAuthException`() = runTest {
        server.enqueue(
            MockResponse()
                .setResponseCode(403)
                .setBody("Error=BadAuthentication\nErrorDetail=Invalid token"),
        )

        val client = GpsOAuthClient(
            authUrl = server.url("/auth").toString(),
            httpClient = OkHttpClient(),
        )

        val ex = assertFailsWith<KeepAuthException> {
            client.performKeepOAuth("shopper@gmail.com", "bad", "0123456789abcdef")
        }
        assertEquals("BadAuthentication", ex.errorCode)
        assertEquals("Invalid token", ex.detail)
    }
}
