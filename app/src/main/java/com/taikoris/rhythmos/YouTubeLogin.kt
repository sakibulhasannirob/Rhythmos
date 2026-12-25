package com.taikoris.rhythmos

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.security.MessageDigest

/**
 * Optional YouTube account login. Never required: anonymous playback stays
 * the default, and the account is only asked when every anonymous client
 * has been refused (LOGIN_REQUIRED / age-gated tracks). Cookies live only
 * in this app's private storage on the device; logout clears them and the
 * WebView session. Login does not lift the per-client PO-token stream cap
 * and is not a permanent fix — cookies expire and YouTube can flag an
 * account used by third-party clients, so the settings copy says so.
 */
internal object YouTubeLogin {
    private const val PREFS = "youtube_login"
    private const val KEY_COOKIES = "cookies"

    fun cookies(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_COOKIES, null)?.takeIf { it.contains("SAPISID") }

    fun isLoggedIn(context: Context): Boolean = cookies(context) != null

    fun save(context: Context, cookies: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_COOKIES, cookies).apply()
    }

    fun logout(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    /** SAPISIDHASH authorization Innertube expects alongside the cookies. */
    fun authorization(cookies: String, origin: String): String? {
        val sapisid = cookies.split(';').map(String::trim)
            .firstOrNull { it.startsWith("SAPISID=") }?.substringAfter('=') ?: return null
        val timestamp = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1")
            .digest("$timestamp $sapisid $origin".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestamp}_$hash"
    }
}

@Composable
internal fun YouTubeLoginScreen(modifier: Modifier, back: () -> Unit) {
    val context = LocalContext.current
    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView?, url: String?) {
                    // Once the signed-in Music home loads, harvest the
                    // session cookies for the authenticated fallback pass.
                    if (url != null && url.startsWith("https://music.youtube.com")) {
                        val cookies = CookieManager.getInstance()
                            .getCookie("https://music.youtube.com")
                        if (cookies != null && cookies.contains("SAPISID")) {
                            YouTubeLogin.save(context, cookies)
                            back()
                        }
                    }
                }
            }
            loadUrl(
                "https://accounts.google.com/ServiceLogin?service=youtube" +
                    "&continue=https://music.youtube.com",
            )
        }
    }
    DisposableEffect(Unit) { onDispose { webView.destroy() } }
    Column(modifier.fillMaxSize()) {
        Text(
            "Optional. Signing in only helps when YouTube refuses a song " +
                "anonymously. Cookies stay on this phone; log out anytime " +
                "in Settings. It is not a permanent fix.",
            style = MaterialTheme.typography.bodyMedium,
            color = Secondary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
        )
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
    }
}
