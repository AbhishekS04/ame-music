package com.abhishek.ame.music.data.webdav

/**
 * In-memory credentials for [com.abhishek.ame.music.data.Http]'s interceptor.
 *
 * Held outside SharedPreferences so the network layer never touches prefs:
 * [com.abhishek.ame.music.data.settings.AppSettings] publishes here on init and
 * on every WebDAV edit.
 */
object WebDavAuth {
    @Volatile var scheme: String? = null
    @Volatile var host: String? = null
    @Volatile var port: Int = -1
    @Volatile var basePath: String = ""
    @Volatile var authHeader: String? = null

    /** [host] and [header] as WebDavConfig derives them from the saved server. */
    fun update(host: String?, header: String?) {
        this.scheme = null
        this.host = host
        this.port = -1
        this.basePath = ""
        authHeader = header
    }

    /** Publishes exact origin + path scope so credentials never leak across schemes, ports, or sibling paths. */
    fun updateOrigin(
        scheme: String?,
        host: String?,
        port: Int,
        basePath: String,
        header: String?,
    ) {
        this.scheme = scheme?.lowercase()
        this.host = host?.lowercase()
        this.port = port
        this.basePath = basePath.trimEnd('/')
        authHeader = header
    }

    fun shouldAuthorize(requestHost: String): Boolean {
        val expected = host ?: return false
        val header = authHeader ?: return false
        if (header.isBlank()) return false
        return requestHost.equals(expected, ignoreCase = true)
    }

    fun shouldAuthorize(
        requestScheme: String,
        requestHost: String,
        requestPort: Int,
        requestPath: String,
    ): Boolean {
        if (!shouldAuthorize(requestHost)) return false
        val expectedScheme = scheme
        if (expectedScheme != null && !requestScheme.equals(expectedScheme, ignoreCase = true)) {
            return false
        }
        val expectedPort = port
        if (expectedPort > 0 && requestPort != expectedPort) {
            return false
        }
        val prefix = basePath
        if (prefix.isNotEmpty() && prefix != "/") {
            if (!requestPath.equals(prefix, ignoreCase = true) && !requestPath.startsWith("$prefix/", ignoreCase = true)) {
                return false
            }
        }
        return true
    }
}
