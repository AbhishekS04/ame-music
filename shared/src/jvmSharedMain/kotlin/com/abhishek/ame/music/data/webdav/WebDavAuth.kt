package com.abhishek.ame.music.data.webdav

/**
 * In-memory credentials for [com.abhishek.ame.music.data.Http]'s interceptor.
 *
 * Held outside SharedPreferences so the network layer never touches prefs:
 * [com.abhishek.ame.music.data.settings.AppSettings] publishes here on init and
 * on every WebDAV edit.
 */
object WebDavAuth {
    @Volatile var host: String? = null
    @Volatile var authHeader: String? = null
    @Volatile var scheme: String? = null
    @Volatile var port: Int = -1

    /** [host] and [header] as WebDavConfig derives them from the saved server. */
    fun update(host: String?, header: String?) {
        updateEndpoint(host, header, scheme = null, port = -1)
    }

    fun updateEndpoint(host: String?, header: String?, scheme: String?, port: Int) {
        this.host = host
        this.authHeader = header
        this.scheme = scheme?.lowercase()
        this.port = port
    }

    fun shouldAuthorize(requestHost: String): Boolean =
        shouldAuthorize(requestHost, requestScheme = null, requestPort = -1)

    fun shouldAuthorize(requestHost: String, requestScheme: String?, requestPort: Int): Boolean {
        val expected = host ?: return false
        val header = authHeader ?: return false
        if (header.isBlank()) return false
        if (!requestHost.equals(expected, ignoreCase = true)) return false
        val expectedScheme = scheme
        if (expectedScheme != null && requestScheme != null && !requestScheme.equals(expectedScheme, ignoreCase = true)) {
            return false
        }
        val expectedPort = port
        if (expectedPort > 0 && requestPort > 0 && requestPort != expectedPort) {
            return false
        }
        return true
    }
}
