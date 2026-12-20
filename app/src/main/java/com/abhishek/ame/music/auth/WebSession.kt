package com.abhishek.ame.music.auth

import android.webkit.CookieManager
import com.abhishek.ame.music.data.DebugLog as Log

/** What the in-app browser is being opened for. */
enum class WebSessionMode {
    /** No usable session yet: sign in to Google. */
    SIGN_IN,

    /**
     * Already signed in, but on the wrong channel. Opens YouTube Music itself
     * so its own Accounts switcher can be used, and takes the session from
     * whatever page the listener ends up on.
     */
    SWITCH_CHANNEL,
}

/**
 * A session lifted out of the in-app browser: the cookie, plus who the page
 * being looked at says it is.
 *
 * The identity fields come from the live page's `ytcfg` rather than from a
 * later server-side fetch of the shell, and that is the entire point. Which
 * channel YouTube Music serves by default is not a question this app gets to
 * answer, but which channel the page in front of the listener is *currently*
 * showing is not a question at all — it is written down in the page. Reading
 * it there is what lets "switch to the channel I want, then save" work.
 *
 * Individual identity fields are nullable because a personal viewer need not
 * have a channel. The capture itself is accepted only from a page whose config
 * says it is signed in, and the API verifies it before it is persisted.
 */
data class CapturedSession(
    val cookie: String,
    /** `DELEGATED_SESSION_ID` — set only while a brand channel is selected. */
    val pageId: String?,
    /** Active identity used as `context.user.onBehalfOfUser`. */
    val dataSyncId: String?,
    /** `SESSION_INDEX` — which Google account in the cookie jar. */
    val authUser: String?,
    val visitorData: String?,
    val clientVersion: String?,
    /** Whether the page reported itself signed in at all. */
    val loggedIn: Boolean,
)

/**
 * The WebView's own cookie jar, which is not the app's.
 *
 * These are separate stores and the difference is invisible until it bites:
 * signing out of Ame forgets the cookie the app makes requests with, and
 * leaves the browser's copy untouched. The next sign-in then loads
 * accounts.google.com, is recognised immediately, redirects straight through
 * to music.youtube.com and hands back a cookie for the account that was just
 * signed out of — a sign-in screen that cannot be used to sign in as anyone
 * else, and shows barely a flicker while refusing to.
 */
object BrowserSession {

    /**
     * Makes the in-app YouTube page use a saved account without asking Google
     * to sign any account out.
     *
     * The encrypted account registry owns independent cookie snapshots. The
     * WebView, however, has one process-wide jar, so opening the channel picker
     * after selecting an older account would otherwise show whichever account
     * happened to sign in most recently. Replace the local jar with that
     * account's snapshot before loading YouTube Music.
     */
    fun installGoogleCookies(cookieHeader: String) {
        clearGoogleCookies()
        val manager = runCatching { CookieManager.getInstance() }.getOrElse {
            Log.w("Ame", "no cookie manager to restore: ${it.message}")
            return
        }
        val entries = cookieHeader.split(';').mapNotNull { entry ->
            val name = entry.substringBefore('=').trim()
            val value = entry.substringAfter('=', "").trim()
            if (name.isEmpty() || value.isEmpty()) null else "$name=$value; Path=/; Secure"
        }
        YOUTUBE_ORIGINS.forEach { origin ->
            entries.forEach { cookie -> manager.setCookie(origin, cookie) }
        }
        runCatching { manager.flush() }
        Log.d("Ame", "restored ${entries.size} browser cookies for the selected account")
    }

    /**
     * Forgets the Google login the in-app browser is holding.
     *
     * Google's cookies only, by name, rather than [CookieManager.removeAllCookies]:
     * the same jar holds the Spotify/Discord logins from their own in-app
     * browsers, and signing out of YouTube Music is not a reason to sign out of
     * those. Every cookie is expired with `; Secure` and `; SameSite=None; Secure`
     * variants across host-only, host-domain, and apex-domain scopes — Chromium
     * silently rejects expiring `__Secure-*` and `__Host-*` cookies unless
     * `; Secure` is set (and rejects `__Host-*` if any `Domain=` is present).
     */
    fun clearGoogleCookies() {
        // Best effort throughout. CookieManager needs a WebView provider, and
        // on a device that is mid-update or has none there isn't one — which is
        // a reason for the next sign-in to be less convenient, not a reason for
        // signing out to crash.
        val manager = runCatching { CookieManager.getInstance() }.getOrElse {
            Log.w("Ame", "no cookie manager to clear: ${it.message}")
            return
        }
        var cleared = 0
        GOOGLE_ORIGINS.forEach { origin ->
            val jar = manager.getCookie(origin) ?: return@forEach
            val host = origin.substringAfter("://").substringBefore('/')
            val apex = when {
                host == "google.com" || host.endsWith(".google.com") -> ".google.com"
                host == "youtube.com" || host.endsWith(".youtube.com") -> ".youtube.com"
                else -> null
            }
            jar.split(';').forEach { entry ->
                val name = entry.substringBefore('=').trim()
                if (name.isEmpty()) return@forEach
                val expired = "$name=; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Max-Age=0"
                // Host-only forms (required for `__Host-*` and host-scoped `__Secure-*`)
                manager.setCookie(origin, "$expired; Path=/; Secure")
                manager.setCookie(origin, "$expired; Path=/; Secure; SameSite=None")
                manager.setCookie(origin, "$expired; Path=/")
                // Host-domain forms
                if (!name.startsWith("__Host-")) {
                    manager.setCookie(origin, "$expired; Path=/; Domain=$host; Secure")
                    manager.setCookie(origin, "$expired; Path=/; Domain=.$host; Secure")
                    manager.setCookie(origin, "$expired; Path=/; Domain=.$host; Secure; SameSite=None")
                    manager.setCookie(origin, "$expired; Path=/; Domain=$host")
                    manager.setCookie(origin, "$expired; Path=/; Domain=.$host")
                    if (apex != null) {
                        manager.setCookie(origin, "$expired; Path=/; Domain=$apex; Secure")
                        manager.setCookie(origin, "$expired; Path=/; Domain=$apex; Secure; SameSite=None")
                        manager.setCookie(origin, "$expired; Path=/; Domain=$apex")
                    }
                }
                // Sub-path forms Google Sign-In uses
                manager.setCookie(origin, "$expired; Path=/accounts; Secure")
                manager.setCookie(origin, "$expired; Path=/accounts")
                manager.setCookie(origin, "$expired; Path=/ServiceLogin; Secure")
                manager.setCookie(origin, "$expired; Path=/ServiceLogin")
                manager.setCookie(origin, "$expired; Path=/v3/signin; Secure")
                cleared++
            }
        }
        runCatching {
            val storage = android.webkit.WebStorage.getInstance()
            GOOGLE_ORIGINS.forEach { origin -> storage.deleteOrigin(origin) }
            manager.flush()
        }
        Log.d("Ame", "cleared $cleared browser cookies for Google")
    }

    /**
     * Unconditionally resets the WebView cookie jar and web storage before
     * [onReady] loads Google Sign-In, while preserving Spotify's `sp_dc` cookie.
     *
     * Targeted `setCookie` expiration alone is asynchronous and cannot see
     * Chromium's partitioned (CHIPS) or non-root subpath Google cookies (such
     * as `/v3/signin`), which caused "Add account" and post-logout sign-ins to
     * silently auto-reuse the previous Google account. Waiting for
     * [CookieManager.removeAllCookies]'s completion callback guarantees a
     * completely clean Google sign-in every time, while all already-saved
     * accounts remain safely stored in [AuthStore.sessions].
     */
    fun clearGoogleCookiesAndPrepare(onReady: () -> Unit) {
        val manager = runCatching { CookieManager.getInstance() }.getOrElse {
            onReady()
            return
        }
        val savedSpdc = runCatching {
            manager.getCookie("https://open.spotify.com")
                ?.split(';')
                ?.map { it.trim() }
                ?.firstOrNull { it.startsWith("sp_dc=") }
                ?.substringAfter('=')
                ?.takeIf { it.isNotBlank() }
        }.getOrNull() ?: com.abhishek.ame.music.data.settings.AppSettings.spotifySpdcToken.value
            .takeIf { it.isNotBlank() }

        runCatching { android.webkit.WebStorage.getInstance().deleteAllData() }
        manager.removeAllCookies {
            if (!savedSpdc.isNullOrBlank()) {
                runCatching {
                    manager.setCookie(
                        "https://open.spotify.com",
                        "sp_dc=$savedSpdc; Domain=.spotify.com; Path=/; Secure",
                    )
                }
            }
            runCatching { manager.flush() }
            Log.d("Ame", "WebView cookie jar cleared cleanly for Google sign-in")
            onReady()
        }
    }

    private val GOOGLE_ORIGINS = listOf(
        "https://music.youtube.com",
        "https://www.youtube.com",
        "https://youtube.com",
        "https://accounts.youtube.com",
        "https://accounts.google.com",
        "https://accounts.google.com/v3/signin",
        "https://www.google.com",
        "https://google.com",
    )

    private val YOUTUBE_ORIGINS = listOf(
        "https://music.youtube.com",
        "https://www.youtube.com",
        "https://youtube.com",
    )
}
