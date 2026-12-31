package com.taikoris.rhythmos

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import java.security.MessageDigest
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Optional YouTube account login. Never required: anonymous playback stays
 * the default, and the account is only asked when every anonymous client
 * has been refused (LOGIN_REQUIRED / age-gated tracks). Cookies live only
 * in this app's private storage on the device; logout clears them and the
 * WebView session. Login does not lift the per-client PO-token stream cap
 * and is not a permanent fix — cookies expire and YouTube can flag an
 * account used by third-party clients, so the settings copy says so.
 *
 * One session, one store: the WebView cookie jar and the stored cookie
 * string are kept in sync by [harvest], which merges cookies from every
 * YouTube domain (the old code only read music.youtube.com and only
 * recognised a plain SAPISID cookie, so a completed sign-in often went
 * undetected and the user was left sitting on the YT Music web page).
 * Playback reads through [cookies], which harvests first, so the
 * authenticated pass always uses the freshest session the WebView has.
 */
internal object YouTubeLogin {
    private const val PREFS = "youtube_login"
    private const val KEY_COOKIES = "cookies"
    private const val KEY_SAVED_AT = "saved_at"
    private const val KEY_ACCOUNT = "account"
    // Signed-out tombstone (H5): set synchronously on logout and only
    // cleared by an explicit new sign-in flow. Cookie removal is async,
    // so without this, status() -> harvest() union-merged the not-yet-
    // cleared jar back into prefs and sign-out resurrected itself.
    private const val KEY_SIGNED_OUT = "signed_out"

    private val COOKIE_URLS = listOf(
        "https://music.youtube.com",
        "https://www.youtube.com",
        "https://youtube.com",
        "https://accounts.google.com",
    )

    // Google sets SAPISID on some flows and only the __Secure- variants
    // on others; any of them can sign the SAPISIDHASH authorization.
    private val AUTH_COOKIES = listOf("SAPISID", "__Secure-3PAPISID", "__Secure-1PAPISID")
    private val SESSION_COOKIES = listOf("SID", "__Secure-3PSID", "__Secure-1PSID", "LOGIN_INFO")

    data class Status(val signedIn: Boolean, val account: String?, val since: Long)

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun parse(cookies: String?): Map<String, String> =
        cookies.orEmpty().split(';').map(String::trim).filter { it.contains('=') }
            .associate { it.substringBefore('=') to it.substringAfter('=') }

    /** A cookie string only counts as signed in with both an auth cookie
     *  (for SAPISIDHASH) and a session cookie, each with a real value. */
    fun looksSignedIn(cookies: String?): Boolean {
        val map = parse(cookies)
        return AUTH_COOKIES.any { (map[it]?.length ?: 0) > 10 } &&
            SESSION_COOKIES.any { (map[it]?.length ?: 0) > 10 }
    }

    /**
     * Merge the WebView cookie jar (all YouTube domains) with the stored
     * string, persist the result if it is a valid signed-in session, and
     * return it. Live WebView values win over stored ones. Returns null
     * when neither source holds a valid session.
     */
    fun harvest(context: Context): String? {
        if (!CoreLogic.harvestAllowed(
                prefs(context).getBoolean(KEY_SIGNED_OUT, false))) {
            return null
        }
        val merged = LinkedHashMap<String, String>()
        merged.putAll(parse(prefs(context).getString(KEY_COOKIES, null)))
        val manager = CookieManager.getInstance()
        for (url in COOKIE_URLS) merged.putAll(parse(manager.getCookie(url)))
        if (merged.isEmpty()) return null
        val joined = merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        if (!looksSignedIn(joined)) return null
        if (joined != prefs(context).getString(KEY_COOKIES, null)) {
            prefs(context).edit()
                .putString(KEY_COOKIES, joined)
                .putLong(KEY_SAVED_AT, System.currentTimeMillis())
                .apply()
            manager.flush()
        }
        return joined
    }

    /** Cookies for the authenticated playback pass — always harvested
     *  fresh so playback and the WebView can never drift apart. */
    fun cookies(context: Context): String? = harvest(context)

    fun status(context: Context): Status {
        val signedIn = harvest(context) != null
        return Status(
            signedIn = signedIn,
            account = if (signedIn) prefs(context).getString(KEY_ACCOUNT, null) else null,
            since = if (signedIn) prefs(context).getLong(KEY_SAVED_AT, 0L) else 0L,
        )
    }

    fun isLoggedIn(context: Context): Boolean = status(context).signedIn

    fun saveAccount(context: Context, account: String) {
        if (prefs(context).getBoolean(KEY_SIGNED_OUT, false)) return
        if (account.contains('@')) {
            prefs(context).edit().putString(KEY_ACCOUNT, account.trim()).apply()
        }
    }

    fun logout(context: Context) {
        // Tombstone first, synchronously: any harvest racing the async
        // cookie removal below now returns null instead of re-persisting
        // the session being signed out of.
        writeTombstone(context)
        val manager = CookieManager.getInstance()
        manager.removeAllCookies {
            manager.removeSessionCookies {
                manager.flush()
                // Re-assert after the barrier: nothing harvested in the
                // meantime may survive sign-out.
                writeTombstone(context)
            }
        }
    }

    private fun writeTombstone(context: Context) {
        prefs(context).edit()
            .remove(KEY_COOKIES)
            .remove(KEY_SAVED_AT)
            .remove(KEY_ACCOUNT)
            .putBoolean(KEY_SIGNED_OUT, true)
            .commit()
    }

    /**
     * Explicit sign-in entry (H5): clears any leftover cookies behind a
     * callback barrier first, then lifts the tombstone, then calls
     * [ready]. Harvest stays blocked until [ready], so a previous
     * session still draining out of the jar cannot auto-complete the
     * new sign-in as the old account.
     */
    fun beginSignIn(context: Context, ready: () -> Unit) {
        val manager = CookieManager.getInstance()
        manager.removeAllCookies {
            manager.removeSessionCookies {
                manager.flush()
                prefs(context).edit().remove(KEY_SIGNED_OUT).apply()
                ready()
            }
        }
    }

    /** SAPISIDHASH authorization Innertube expects alongside the cookies. */
    fun authorization(cookies: String, origin: String): String? {
        val map = parse(cookies)
        val sapisid = AUTH_COOKIES.firstNotNullOfOrNull { map[it]?.takeIf { v -> v.length > 10 } }
            ?: return null
        val timestamp = System.currentTimeMillis() / 1000
        val hash = MessageDigest.getInstance("SHA-1")
            .digest("$timestamp $sapisid $origin".toByteArray())
            .joinToString("") { "%02x".format(it) }
        return "SAPISIDHASH ${timestamp}_$hash"
    }
}

private fun isYouTubeHost(url: String?): Boolean {
    val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() } ?: return false
    return host == "music.youtube.com" || host == "www.youtube.com" ||
        host == "youtube.com" || host == "m.youtube.com"
}

@Composable
internal fun YouTubeLoginScreen(modifier: Modifier, back: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var finished by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("Waiting for sign-in…") }
    LaunchedEffect(Unit) {
        YouTubeLogin.beginSignIn(context) {
            scope.launch { ready = true }
        }
    }

    // Single exit path: harvest the session into the shared store, then
    // return to Settings. Guarded so page callbacks, the poller and the
    // account lookup can race without finishing twice.
    lateinit var webView: WebView
    fun finish(account: String? = null) {
        if (finished) return
        if (YouTubeLogin.harvest(context) == null) return
        finished = true
        account?.let { YouTubeLogin.saveAccount(context, it) }
        statusText = "Sign-in complete. Returning to Rhythmos…"
        back()
    }

    fun finishWithAccountLookup() {
        if (finished) return
        statusText = "Sign-in complete. Returning to Rhythmos…"
        // Best-effort account label from the signed-in page; never let
        // the lookup delay the return to the app.
        scope.launch { delay(1_500); finish() }
        runCatching {
            webView.evaluateJavascript(
                "(function(){try{var h=document.documentElement.innerHTML;" +
                    "var m=h.match(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}/);" +
                    "return m?m[0]:''}catch(e){return ''}})()",
            ) { value -> finish(value?.trim('"')?.takeIf { it.contains('@') }) }
        }.onFailure { finish() }
    }

    fun checkCompletion(url: String?) {
        if (!ready || finished || !isYouTubeHost(url)) return
        if (YouTubeLogin.harvest(context) != null) finishWithAccountLookup()
    }

    webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean {
                    val url = request?.url?.toString()
                    // A redirect to YouTube with a valid session means
                    // sign-in is done: come back into the app instead of
                    // loading the YT Music web page. Without a session
                    // (2FA/consent still ahead, or cookies not set yet)
                    // let the navigation proceed; the poller finishes
                    // as soon as the session appears.
                    if (ready && isYouTubeHost(url) &&
                        YouTubeLogin.harvest(context) != null) {
                        finishWithAccountLookup()
                        return true
                    }
                    return false
                }

                override fun onPageFinished(view: WebView?, url: String?) =
                    checkCompletion(url)

                override fun doUpdateVisitedHistory(view: WebView?, url: String?, reload: Boolean) =
                    checkCompletion(url)
            }
            // Loaded only after beginSignIn's barrier (see LaunchedEffect
            // below), so no stale session can complete sign-in by itself.
        }
    }
    DisposableEffect(Unit) { onDispose { webView.destroy() } }
    LaunchedEffect(ready) {
        if (ready) {
            webView.loadUrl(
                "https://accounts.google.com/ServiceLogin?service=youtube" +
                    "&continue=https://music.youtube.com",
            )
        }
    }

    // SPA redirects and cookie writes do not always fire page callbacks,
    // so poll the shared store while the sign-in page is open.
    LaunchedEffect(Unit) {
        while (!finished) {
            delay(700)
            checkCompletion(webView.url)
        }
    }

    BackHandler {
        if (!finished && webView.canGoBack() && !isYouTubeHost(webView.url)) {
            webView.goBack()
        } else {
            back()
        }
    }

    Column(modifier.fillMaxSize()) {
        Text(
            "Optional. Signing in only helps when YouTube refuses a song " +
                "anonymously. Cookies stay on this phone; sign out anytime " +
                "in Settings. It is not a permanent fix.",
            style = MaterialTheme.typography.bodyMedium,
            color = Secondary,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 12.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = Secondary,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { if (!finished) back() }) { Text("Cancel") }
        }
        AndroidView(factory = { webView }, modifier = Modifier.fillMaxSize())
    }
}

/** "Signed in to YouTube · name@example.com · since 30 Dec 2026" copy. */
internal fun YouTubeLogin.Status.detail(): String {
    if (!signedIn) return "Not signed in"
    val parts = mutableListOf("Signed in to YouTube")
    account?.let { parts += it }
    if (since > 0) {
        parts += "since " + DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(since))
    }
    return parts.joinToString(" · ")
}
