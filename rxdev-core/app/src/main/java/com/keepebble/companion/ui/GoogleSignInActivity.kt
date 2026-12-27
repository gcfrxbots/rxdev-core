package com.keepebble.companion.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.keepebble.core.auth.GpsOAuthClient
import org.json.JSONObject

/**
 * Embedded Google EmbeddedSetup WebView that captures the oauth_token cookie once sign-in finishes,
 * allowing zero-server Master Token exchange right on the phone (supporting 2FA and passkeys).
 */
class GoogleSignInActivity : ComponentActivity() {
    private var completed = false
    private var webViewRef: WebView? = null
    @Volatile
    private var capturedEmail: String = ""
    private val mainHandler = Handler(Looper.getMainLooper())

    private val cookiePollRunnable = object : Runnable {
        override fun run() {
            if (completed || isFinishing || isDestroyed) return
            checkForOAuthCookie()
            if (!completed && !isFinishing && !isDestroyed) {
                mainHandler.postDelayed(this, COOKIE_POLL_INTERVAL_MS)
            }
        }
    }

    private inner class EmailObserverBridge {
        @JavascriptInterface
        fun onEmailObserved(raw: String?) {
            recordEmailCandidate(raw)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )

        val prefilledEmail = intent.getStringExtra(EXTRA_EMAIL).orEmpty().trim()
        capturedEmail = prefilledEmail

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)

        setContent {
            RxDevTheme {
                var loading by remember { mutableStateOf(true) }

                Scaffold(
                    containerColor = RxBgDark,
                    topBar = {
                        TopAppBar(
                            title = { Text("Sign in to Google Keep") },
                            navigationIcon = {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                }
                            },
                        )
                    },
                ) { padding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding),
                    ) {
                        if (loading) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    webViewRef = this
                                    settings.javaScriptEnabled = true
                                    settings.domStorageEnabled = true
                                    settings.allowFileAccess = false
                                    settings.allowContentAccess = false
                                    settings.setSupportMultipleWindows(false)
                                    @Suppress("DEPRECATION")
                                    settings.saveFormData = false
                                    settings.userAgentString = settings.userAgentString.replace("; wv", "")
                                    cookieManager.setAcceptThirdPartyCookies(this, true)
                                    addJavascriptInterface(EmailObserverBridge(), JS_BRIDGE_NAME)

                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(
                                            view: WebView?,
                                            request: WebResourceRequest?,
                                        ): Boolean {
                                            val requestUrl = request?.url?.toString()
                                            captureEmailFromUrl(requestUrl)
                                            checkForOAuthCookie()
                                            val scheme = request?.url?.scheme?.lowercase()
                                            if (scheme != null && scheme != "https") {
                                                return true
                                            }
                                            return false
                                        }

                                        override fun onPageFinished(view: WebView?, url: String?) {
                                            loading = false
                                            captureEmailFromUrl(url)
                                            injectEmailObserverIfGoogleAccounts(view, url, prefilledEmail)
                                            checkForOAuthCookie()
                                        }
                                    }

                                    // Clear cookies first so we only detect the freshly issued oauth_token cookie.
                                    clearWebViewSessionData {
                                        mainHandler.post {
                                            if (completed || isFinishing || isDestroyed || webViewRef !== this) {
                                                return@post
                                            }
                                            loadUrl(GpsOAuthClient.EMBEDDED_SETUP_URL)
                                            mainHandler.removeCallbacks(cookiePollRunnable)
                                            mainHandler.postDelayed(cookiePollRunnable, COOKIE_POLL_INTERVAL_MS)
                                        }
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }

    override fun onDestroy() {
        mainHandler.removeCallbacks(cookiePollRunnable)
        webViewRef?.let { view ->
            runCatching { view.removeJavascriptInterface(JS_BRIDGE_NAME) }
        }
        clearWebViewSessionData(null)
        webViewRef = null
        super.onDestroy()
    }

    private fun recordEmailCandidate(raw: String?) {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isEmpty() || candidate.length > 254) return
        if (!candidate.contains('@')) return
        if (candidate.any { it.isWhitespace() }) return
        capturedEmail = candidate
    }

    private fun captureEmailFromUrl(url: String?) {
        if (url.isNullOrBlank()) return
        runCatching {
            val uri = Uri.parse(url)
            val host = uri.host ?: return
            if (!host.endsWith("google.com", ignoreCase = true)) return
            for (param in EMAIL_QUERY_PARAMS) {
                val value = uri.getQueryParameter(param)
                if (!value.isNullOrBlank()) {
                    recordEmailCandidate(value)
                }
            }
        }
    }

    private fun injectEmailObserverIfGoogleAccounts(
        view: WebView?,
        url: String?,
        prefilledEmail: String,
    ) {
        if (view == null || url.isNullOrBlank()) return
        val isGoogleAccounts = runCatching {
            val uri = Uri.parse(url)
            uri.scheme.equals("https", ignoreCase = true) &&
                uri.host.equals("accounts.google.com", ignoreCase = true)
        }.getOrDefault(false)
        if (!isGoogleAccounts) return

        val quotedPrefill = JSONObject.quote(prefilledEmail)
        val js = """
            (function() {
                try {
                    var bridge = window.$JS_BRIDGE_NAME;
                    if (!bridge || !bridge.onEmailObserved) return;
                    function emit(val) {
                        if (typeof val === 'string' && val.indexOf('@') > 0) {
                            bridge.onEmailObserved(val.trim());
                        }
                    }
                    function scan() {
                        var inputs = document.querySelectorAll('input[type="email"], input[name="identifier"], #identifierId');
                        for (var i = 0; i < inputs.length; i++) {
                            emit(inputs[i].value || '');
                        }
                        var attrs = document.querySelectorAll('[data-email], [data-identifier]');
                        for (var j = 0; j < attrs.length; j++) {
                            emit(attrs[j].getAttribute('data-email') || '');
                            emit(attrs[j].getAttribute('data-identifier') || '');
                        }
                    }
                    var prefill = $quotedPrefill;
                    if (prefill && prefill.indexOf('@') > 0 && !window.__rxKeepPrefilled) {
                        var target = document.querySelector('#identifierId, input[type="email"], input[name="identifier"]');
                        if (target && !target.value) {
                            window.__rxKeepPrefilled = true;
                            target.value = prefill;
                            try {
                                target.dispatchEvent(new Event('input', { bubbles: true }));
                                target.dispatchEvent(new Event('change', { bubbles: true }));
                            } catch (evtErr) {}
                        }
                    }
                    scan();
                    if (!window.__rxKeepEmailHooked) {
                        window.__rxKeepEmailHooked = true;
                        function handleEvent(e) {
                            var el = e && e.target;
                            if (!el) return;
                            if (el.tagName === 'INPUT') {
                                var type = (el.getAttribute('type') || '').toLowerCase();
                                var name = (el.getAttribute('name') || '').toLowerCase();
                                var id = el.id || '';
                                if (type === 'email' || name === 'identifier' || id === 'identifierId') {
                                    emit(el.value || '');
                                }
                            }
                            scan();
                        }
                        document.addEventListener('input', handleEvent, true);
                        document.addEventListener('change', handleEvent, true);
                        document.addEventListener('blur', handleEvent, true);
                        document.addEventListener('submit', scan, true);
                    }
                } catch (err) {}
            })();
        """.trimIndent()
        view.evaluateJavascript(js, null)
    }

    private fun checkForOAuthCookie() {
        if (completed) return
        val cookieManager = CookieManager.getInstance()
        val currentGoogleUrl = webViewRef?.url?.takeIf { currentUrl ->
            currentUrl.startsWith("https://") && runCatching {
                Uri.parse(currentUrl).host?.endsWith("google.com", ignoreCase = true) == true
            }.getOrDefault(false)
        }
        val urlsToCheck = listOfNotNull(
            "https://accounts.google.com",
            "https://accounts.google.com/EmbeddedSetup",
            currentGoogleUrl,
        ).distinct()

        var oauthToken: String? = null
        for (targetUrl in urlsToCheck) {
            val cookieHeader = cookieManager.getCookie(targetUrl).orEmpty()
            if (cookieHeader.isEmpty()) continue
            val emailCookie = parseCookieValue(cookieHeader, "email")
            if (!emailCookie.isNullOrBlank()) {
                recordEmailCandidate(runCatching { Uri.decode(emailCookie) }.getOrDefault(emailCookie))
            }
            if (oauthToken.isNullOrBlank()) {
                oauthToken = parseCookieValue(cookieHeader, "oauth_token")
            }
        }

        if (!oauthToken.isNullOrBlank()) {
            completed = true
            mainHandler.removeCallbacks(cookiePollRunnable)
            val resolvedEmail = capturedEmail.trim()
            clearWebViewSessionData(null)
            setResult(
                Activity.RESULT_OK,
                Intent().apply {
                    putExtra(EXTRA_OAUTH_TOKEN, oauthToken)
                    putExtra(EXTRA_EMAIL, resolvedEmail)
                },
            )
            finish()
        }
    }

    private fun clearWebViewSessionData(onDone: (() -> Unit)?) {
        runCatching {
            val cookieManager = CookieManager.getInstance()
            WebStorage.getInstance().deleteAllData()
            webViewRef?.apply {
                clearCache(true)
                clearHistory()
                @Suppress("DEPRECATION")
                clearFormData()
            }
            cookieManager.removeAllCookies {
                runCatching { cookieManager.flush() }
                onDone?.invoke()
            }
        }.onFailure {
            onDone?.invoke()
        }
    }

    private fun parseCookieValue(cookieHeader: String, name: String): String? {
        for (part in cookieHeader.split(';')) {
            val trimmed = part.trim()
            val eq = trimmed.indexOf('=')
            if (eq > 0) {
                val key = trimmed.substring(0, eq).trim()
                if (key == name) {
                    return trimmed.substring(eq + 1).trim()
                }
            }
        }
        return null
    }

    companion object {
        const val EXTRA_EMAIL = "extra_email"
        const val EXTRA_OAUTH_TOKEN = "extra_oauth_token"
        private const val JS_BRIDGE_NAME = "RxKeepBridge"
        private const val COOKIE_POLL_INTERVAL_MS = 400L
        private val EMAIL_QUERY_PARAMS = listOf("Email", "email", "login_hint")
    }
}
