package com.abhishek.ame.music.auth

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import com.abhishek.ame.music.data.DebugLog as Log
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

private const val MUSIC_ORIGIN = "https://music.youtube.com"

private const val LOGIN_URL =
    "https://accounts.google.com/ServiceLogin" +
        "?ltmpl=music&service=youtube&prompt=select_account" +
        "&continue=https%3A%2F%2Fmusic.youtube.com%2F"

private const val TAG = "Ame"
private const val MAX_CAPTURE_ATTEMPTS = 6
private const val CAPTURE_RETRY_MS = 350L

private fun isMusicOrigin(url: String?): Boolean {
    val parsed = url?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() } ?: return false
    return parsed.scheme.equals("https", ignoreCase = true) &&
        parsed.host.equals("music.youtube.com", ignoreCase = true)
}

private val ALLOWED_GOOGLE_AUTH_SUFFIXES = listOf(
    "music.youtube.com",
    "youtube.com",
    "youtu.be",
    "google.com",
    "gstatic.com",
    "googleapis.com",
    "googlevideo.com",
    "googleusercontent.com",
    "youtube-nocookie.com",
    "g.co",
    "withgoogle.com",
)

// Matches official regional Google domains used during 2FA / SetSID redirect hops
// (e.g. accounts.google.co.in, accounts.google.co.uk, accounts.google.com.br, accounts.google.de)
// without matching lookalike domains like google.com.attacker.tld.
private val GOOGLE_REGIONAL_HOST = Regex(
    """^([a-z0-9-]+\.)*google\.(com|cat|co\.[a-z]{2}|com\.[a-z]{2}|[a-z]{2})$""",
)

private fun isAllowedGoogleAuthUrl(url: String?): Boolean {
    val parsed = url?.let { runCatching { android.net.Uri.parse(it) }.getOrNull() } ?: return false
    if (!parsed.scheme.equals("https", ignoreCase = true)) return false
    val host = parsed.host?.lowercase() ?: return false
    if (GOOGLE_REGIONAL_HOST.matches(host)) return true
    return ALLOWED_GOOGLE_AUTH_SUFFIXES.any { suffix ->
        host == suffix || host.endsWith(".$suffix")
    }
}

private fun hasSignedInMusicCookie(): Boolean {
    val cookies = runCatching { CookieManager.getInstance().getCookie(MUSIC_ORIGIN) }.getOrNull()
    return cookies != null && AuthStore.hasApiSid(cookies)
}

/**
 * In-app Google sign-in for YouTube Music, and the way to change which channel
 * it listens as.
 *
 * [WebSessionMode.SIGN_IN] loads the standard Google web login with
 * `continue=music.youtube.com`. The user authenticates directly against
 * accounts.google.com (2FA, passkeys, Android Autofill / Password Manager all
 * work — it's the real page with WebView UA markers stripped). When Google
 * redirects back to music.youtube.com with a signed-in cookie,
 * [onCompletingSignIn] fires immediately on navigation start so the host can
 * present a native "Signing in…" transition without flashing the web player.
 * Local Google cookies are only cleared when [clearExistingCookies] is true
 * (e.g. adding another account while already signed in; signing out clears
 * cookies in [AuthStore.signOut]).
 *
 * [WebSessionMode.SWITCH_CHANNEL] keeps those cookies and opens YouTube Music
 * itself, so the listener can use the avatar menu's own Accounts list — the one
 * screen that authoritatively knows which channels exist and which is which.
 * Nothing is taken automatically there: the session is read when they say so,
 * by raising [captureRequest].
 *
 * Either way what is read is the page's own `ytcfg`, not a guess made later
 * from a server-side fetch. The credential itself never passes through app code.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun YtMusicLoginScreen(
    mode: WebSessionMode,
    /** Cookie snapshot to install before opening an existing account's channel picker. */
    initialCookie: String? = null,
    /**
     * When true in [WebSessionMode.SIGN_IN], clears the WebView's Google cookies
     * before loading so signing back in after logout or adding an additional
     * Google account never silently reuses a previous session.
     */
    clearExistingCookies: Boolean = true,
    onCaptured: (CapturedSession) -> Unit,
    modifier: Modifier = Modifier,
    /**
     * Raise to take the session from the page as it stands. Ignored at its
     * initial value, so arriving on the screen doesn't capture anything.
     */
    captureRequest: Int = 0,
    /** Told when a capture was asked for and there was no session to take. */
    onCaptureUnavailable: () -> Unit = {},
    /** True once a signed-in YouTube Music page is available for confirmation. */
    onPageReady: (Boolean) -> Unit = {},
    /** Page load progress (0..100) for a native top progress indicator. */
    onProgressChanged: (Int) -> Unit = {},
    /**
     * In [WebSessionMode.SIGN_IN], true the moment Google redirects back to
     * music.youtube.com with a signed-in cookie so the host can cover the
     * WebView with a native transition overlay before the web UI flashes.
     */
    onCompletingSignIn: (Boolean) -> Unit = {},
    /** For a host that needs the WebView set up differently — the TV app, for its remote. */
    configureWebView: (WebView) -> Unit = {},
) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var released by remember { mutableStateOf(false) }
    val backgroundArgb = MaterialTheme.colorScheme.background.toArgb()
    val currentOnCaptured by rememberUpdatedState(onCaptured)
    val currentOnUnavailable by rememberUpdatedState(onCaptureUnavailable)
    val currentOnPageReady by rememberUpdatedState(onPageReady)
    val currentOnProgressChanged by rememberUpdatedState(onProgressChanged)
    val currentOnCompletingSignIn by rememberUpdatedState(onCompletingSignIn)

    LaunchedEffect(captureRequest) {
        if (captureRequest == 0) return@LaunchedEffect
        val view = webView
        if (view == null) currentOnUnavailable()
        else captureFrom(view, currentOnCaptured, currentOnUnavailable)
    }

    AndroidView(
        modifier = modifier.fillMaxSize(),
        factory = { context ->
            if (mode == WebSessionMode.SWITCH_CHANNEL) {
                initialCookie?.let(BrowserSession::installGoogleCookies)
            }
            WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                setBackgroundColor(backgroundArgb)
                isFocusable = true
                isFocusableInTouchMode = true
                importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_YES

                if (mode == WebSessionMode.SIGN_IN && clearExistingCookies) {
                    clearCache(true)
                    clearHistory()
                }
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                // Strip `; wv` and `Version/4.0` so Google serves its modern
                // mobile sign-in with full Passkey & Password Manager support.
                settings.userAgentString = browserUserAgent(settings.userAgentString)

                val cookieManager = CookieManager.getInstance()
                cookieManager.setAcceptCookie(true)
                cookieManager.setAcceptThirdPartyCookies(this, true)
                configureWebView(this)

                webChromeClient = object : WebChromeClient() {
                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                        currentOnProgressChanged(newProgress)
                    }
                }

                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: android.webkit.WebResourceRequest?,
                    ): Boolean {
                        if (request?.isForMainFrame == false) return false
                        val target = request?.url?.toString()
                        if (isAllowedGoogleAuthUrl(target)) return false
                        Log.w(TAG, "Blocked non-Google login navigation: ${request?.url?.host}")
                        return true
                    }

                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        canGoBack = view?.canGoBack() == true
                        if (mode == WebSessionMode.SIGN_IN) {
                            if (isMusicOrigin(url) && hasSignedInMusicCookie()) {
                                currentOnCompletingSignIn(true)
                            } else if (!isMusicOrigin(url)) {
                                currentOnCompletingSignIn(false)
                                currentOnPageReady(false)
                            }
                        } else if (!isMusicOrigin(url)) {
                            currentOnPageReady(false)
                        }
                    }

                    override fun doUpdateVisitedHistory(
                        view: WebView?,
                        url: String?,
                        isReload: Boolean,
                    ) {
                        canGoBack = view?.canGoBack() == true
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        canGoBack = view?.canGoBack() == true
                        val onMusic = isMusicOrigin(url)
                        if (mode == WebSessionMode.SIGN_IN) {
                            if (onMusic && hasSignedInMusicCookie()) {
                                currentOnCompletingSignIn(true)
                                currentOnPageReady(true)
                            } else {
                                currentOnCompletingSignIn(false)
                                currentOnPageReady(false)
                            }
                        } else {
                            // Reaching the Music origin only enables confirmation.
                            // A multi-channel login can still be waiting for the
                            // listener to choose an identity on this very page.
                            currentOnPageReady(onMusic)
                        }
                    }
                }

                webView = this
                if (mode == WebSessionMode.SIGN_IN && clearExistingCookies) {
                    // Wait until Google cookies are fully cleared (including any
                    // async removeAllCookies fallback) before loading Google
                    // Sign-In, so the previous account is never auto-selected.
                    BrowserSession.clearGoogleCookiesAndPrepare {
                        post {
                            if (!released && webView === this) {
                                loadUrl(LOGIN_URL)
                            }
                        }
                    }
                } else {
                    loadUrl(if (mode == WebSessionMode.SIGN_IN) LOGIN_URL else "$MUSIC_ORIGIN/")
                }
            }
        },
        onRelease = {
            released = true
            if (webView === it) webView = null
            it.stopLoading()
            it.destroy()
        },
    )

    BackHandler(enabled = canGoBack) {
        webView?.goBack()
    }
}

/**
 * Takes the session from [view], if it is holding one.
 *
 * Retries a few times when a valid signing cookie is already in the jar but
 * `window.ytcfg` has not finished hydrating yet, so a fast redirect into
 * music.youtube.com doesn't trigger a false failure.
 */
private fun captureFrom(
    view: WebView,
    onCaptured: (CapturedSession) -> Unit,
    onUnavailable: () -> Unit,
    attempt: Int = 1,
) {
    if (!view.isAttachedToWindow) return
    if (!isMusicOrigin(view.url)) {
        onUnavailable()
        return
    }
    val cookies = CookieManager.getInstance().getCookie(MUSIC_ORIGIN)
    if (cookies == null || !AuthStore.hasApiSid(cookies)) {
        onUnavailable()
        return
    }
    // Flushed here rather than left to the WebView's own schedule: the screen
    // is usually closing in the next frame, and a cookie jar written after
    // that is a jar the next sign-in reads instead of this one.
    CookieManager.getInstance().flush()

    view.evaluateJavascript(YTCFG_PROBE) { raw ->
        if (!view.isAttachedToWindow) return@evaluateJavascript
        val config = raw.parseConfig()
        val loggedIn = config?.get("loggedIn").let {
            it is JsonPrimitive && it.content == "true"
        }
        if (config == null || !loggedIn) {
            if (attempt < MAX_CAPTURE_ATTEMPTS) {
                view.postDelayed(
                    { captureFrom(view, onCaptured, onUnavailable, attempt + 1) },
                    CAPTURE_RETRY_MS,
                )
                return@evaluateJavascript
            }
            Log.w(TAG, "confirmation requested before the page exposed a signed-in identity")
            onUnavailable()
            return@evaluateJavascript
        }
        val pageId = config.string("pageId")
        onCaptured(
            CapturedSession(
                cookie = cookies,
                // A delegated identity is the most specific answer the live
                // page can give. Otherwise normalise its DATASYNC_ID.
                dataSyncId = pageId ?: normalizeDataSyncId(config.string("dataSyncId")),
                pageId = pageId,
                authUser = config.string("authUser"),
                visitorData = config.string("visitorData"),
                clientVersion = config.string("clientVersion"),
                loggedIn = true,
            ),
        )
    }
}

/**
 * The identity of the page as the page itself has it.
 *
 * Returns an object rather than a string so the WebView serialises it — a
 * probe that stringified its own result would come back double-encoded. A page
 * without `ytcfg` (an error page, a redirect that hasn't landed) returns null,
 * which is a fine answer and not an error.
 */
private const val YTCFG_PROBE = """
(function () {
  try {
    if (!window.ytcfg || !window.ytcfg.get) return null;
    var get = function (key) {
      var value = window.ytcfg.get(key);
      return (value === undefined || value === null || value === '') ? null : String(value);
    };
    return {
      loggedIn: String(!!window.ytcfg.get('LOGGED_IN')),
      pageId: get('DELEGATED_SESSION_ID'),
      dataSyncId: get('DATASYNC_ID'),
      authUser: get('SESSION_INDEX'),
      visitorData: get('VISITOR_DATA'),
      clientVersion: get('INNERTUBE_CLIENT_VERSION')
    };
  } catch (e) {
    return null;
  }
})()
"""

private val json = Json { ignoreUnknownKeys = true }

/** The probe's result, or null for anything that isn't the object it promises. */
private fun String?.parseConfig(): JsonObject? =
    this?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }

private fun JsonObject.string(key: String): String? =
    (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
