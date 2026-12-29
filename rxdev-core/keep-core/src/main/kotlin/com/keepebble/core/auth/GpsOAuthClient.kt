package com.keepebble.core.auth

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import java.io.IOException
import java.net.InetAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

data class MasterTokenResult(
    val masterToken: String,
    val email: String,
    val rawFields: Map<String, String> = emptyMap(),
)

data class OAuthTokenResult(
    val authToken: String,
    val expiresAtEpochSec: Long? = null,
)

class KeepAuthException(
    val errorCode: String,
    val detail: String? = null,
    message: String = buildString {
        append("Google Keep auth failed: ")
        append(errorCode)
        if (!detail.isNullOrBlank()) {
            append(" (")
            append(detail)
            append(")")
        }
    },
) : Exception(message)

/**
 * Kotlin port of the token exchange and OAuth flows from simon-weber/gpsoauth.
 *
 * Uses HTTP/1.1 with ALPN explicitly suppressed because android.clients.google.com/auth
 * rejects TLS handshakes that offer ALPN extensions with 403 BadAuthentication.
 */
class GpsOAuthClient(
    private val authUrl: String = AUTH_URL,
    private val httpClient: OkHttpClient = createGpsOAuthHttpClient(),
) {

    /**
     * Exchanges a web oauth_token cookie (obtained from https://accounts.google.com/EmbeddedSetup)
     * for a long-lived Android Master Token (aas_et/...).
     */
    suspend fun exchangeToken(
        email: String,
        oauthCookieToken: String,
        androidId: String,
        service: String = "ac2dm",
    ): MasterTokenResult = withContext(Dispatchers.IO) {
        val cleanedEmail = email.trim()
        val formBuilder = FormBody.Builder()
            .add("accountType", "HOSTED_OR_GOOGLE")
        if (cleanedEmail.isNotEmpty()) {
            formBuilder.add("Email", cleanedEmail)
        }
        val form = formBuilder
            .add("has_permission", "1")
            .add("add_account", "1")
            .add("ACCESS_TOKEN", "1")
            .add("Token", oauthCookieToken.trim())
            .add("service", service)
            .add("source", "android")
            .add("androidId", androidId)
            .add("device_country", "us")
            .add("operatorCountry", "us")
            .add("lang", "en")
            .add("sdk_version", "17")
            .add("google_play_services_version", GOOGLE_PLAY_SERVICES_VERSION)
            .add("client_sig", DEFAULT_CLIENT_SIG)
            .add("callerSig", DEFAULT_CLIENT_SIG)
            .add("droidguard_results", "dummy123")
            .build()

        val fields = postAuthForm(form)
        val token = fields["Token"]
            ?: throw KeepAuthException(
                errorCode = fields["Error"] ?: "MissingToken",
                detail = fields["ErrorDetail"],
            )

        MasterTokenResult(
            masterToken = token,
            email = fields["Email"]?.trim()?.takeIf { it.isNotEmpty() } ?: cleanedEmail,
            rawFields = fields,
        )
    }

    /**
     * Exchanges a Google Master Token (aas_et/...) for a short-lived scoped OAuth access token
     * authorized for the Google Keep mobile client API.
     */
    suspend fun performKeepOAuth(
        email: String,
        masterToken: String,
        androidId: String,
    ): OAuthTokenResult = withContext(Dispatchers.IO) {
        val form = FormBody.Builder()
            .add("accountType", "HOSTED_OR_GOOGLE")
            .add("Email", email.trim())
            .add("has_permission", "1")
            .add("EncryptedPasswd", masterToken.trim())
            .add("service", KEEP_OAUTH_SCOPES)
            .add("source", "android")
            .add("androidId", androidId)
            .add("app", KEEP_ANDROID_PACKAGE)
            .add("client_sig", DEFAULT_CLIENT_SIG)
            .add("device_country", "us")
            .add("operatorCountry", "us")
            .add("lang", "en")
            .add("sdk_version", "17")
            .add("google_play_services_version", GOOGLE_PLAY_SERVICES_VERSION)
            .build()

        val fields = postAuthForm(form)
        val authToken = fields["Auth"]
            ?: throw KeepAuthException(
                errorCode = fields["Error"] ?: "MissingAuthToken",
                detail = fields["ErrorDetail"],
            )

        OAuthTokenResult(
            authToken = authToken,
            expiresAtEpochSec = fields["Expiry"]?.toLongOrNull(),
        )
    }

    private fun postAuthForm(form: FormBody): Map<String, String> {
        val request = Request.Builder()
            .url(authUrl)
            .header("Accept-Encoding", "identity")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("User-Agent", USER_AGENT)
            .post(form)
            .build()

        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            val parsed = parseAuthResponse(body)
            if (!response.isSuccessful && parsed["Error"] == null && parsed["Token"] == null && parsed["Auth"] == null) {
                throw KeepAuthException(
                    errorCode = "HTTP_${response.code}",
                    detail = body.take(200),
                )
            }
            return parsed
        }
    }

    companion object {
        const val AUTH_URL = "https://android.clients.google.com/auth"
        const val EMBEDDED_SETUP_URL = "https://accounts.google.com/EmbeddedSetup"
        const val USER_AGENT = "GoogleAuth/1.4"
        const val KEEP_ANDROID_PACKAGE = "com.google.android.keep"
        const val DEFAULT_CLIENT_SIG = "38918a453d07199354f8b19af05ec6562ced5788"
        const val GOOGLE_PLAY_SERVICES_VERSION = "240913000"
        const val KEEP_OAUTH_SCOPES =
            "oauth2:https://www.googleapis.com/auth/memento https://www.googleapis.com/auth/reminders"

        fun generateAndroidId(): String {
            val bytes = ByteArray(8)
            SecureRandom().nextBytes(bytes)
            return bytes.joinToString("") { "%02x".format(it) }
        }

        fun parseAuthResponse(text: String): Map<String, String> {
            val result = LinkedHashMap<String, String>()
            for (line in text.lineSequence()) {
                val trimmed = line.trim()
                if (trimmed.isEmpty()) continue
                val idx = trimmed.indexOf('=')
                if (idx <= 0) continue
                val key = trimmed.substring(0, idx)
                val value = trimmed.substring(idx + 1)
                result[key] = value
            }
            return result
        }

        /**
         * Builds an OkHttpClient matching gpsoauth's TLS profile:
         * HTTP/1.1 only with ALPN explicitly cleared on every SSLSocket.
         */
        fun createGpsOAuthHttpClient(): OkHttpClient {
            val trustManagerFactory = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm(),
            )
            trustManagerFactory.init(null as java.security.KeyStore?)
            val trustManager = trustManagerFactory.trustManagers
                .filterIsInstance<X509TrustManager>()
                .first()

            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(trustManager), null)

            return OkHttpClient.Builder()
                .protocols(listOf(Protocol.HTTP_1_1))
                .sslSocketFactory(NoAlpnSslSocketFactory(sslContext.socketFactory), trustManager)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .callTimeout(30, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }
    }
}

private class NoAlpnSslSocketFactory(
    private val delegate: SSLSocketFactory,
) : SSLSocketFactory() {

    override fun getDefaultCipherSuites(): Array<String> = delegate.defaultCipherSuites
    override fun getSupportedCipherSuites(): Array<String> = delegate.supportedCipherSuites

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        stripAlpn(delegate.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String, port: Int): Socket =
        stripAlpn(delegate.createSocket(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        stripAlpn(delegate.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket =
        stripAlpn(delegate.createSocket(host, port))

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket = stripAlpn(delegate.createSocket(address, port, localAddress, localPort))

    @Throws(IOException::class)
    override fun createSocket(): Socket = stripAlpn(delegate.createSocket())

    private fun stripAlpn(socket: Socket): Socket {
        if (socket is SSLSocket) {
            try {
                val params = socket.sslParameters
                params.applicationProtocols = emptyArray()
                socket.sslParameters = params
            } catch (_: Throwable) {
                // Older JVMs/Android APIs without applicationProtocols setter simply omit ALPN.
            }
        }
        return socket
    }
}
