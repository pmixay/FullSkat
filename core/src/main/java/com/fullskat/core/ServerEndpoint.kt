package com.fullskat.core

import android.content.Context
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale

/**
 * The server this install talks to: there is no built-in one. The phone gets it on first launch (an address the
 * user types, or the server its installer put on a VDS) and hands it to the watch together with the watch's token.
 *
 * [url] is the base address without a trailing slash (`https://host[:port]`). [pin] is the SHA-256 of the server's
 * certificate (lower-case hex of its DER bytes) when the server uses the self-signed certificate made by the
 * installer: that certificate, and only it, is then trusted for this address. Null: the system's CAs decide.
 */
data class ServerEndpoint(val url: String, val pin: String? = null) {
    val host: String get() = url.substringAfter("://").substringBefore('/')

    companion object {
        /**
         * What the user typed as an address, as a base URL: `https://` is assumed when no scheme is given, a path or
         * trailing slash is dropped. Null when it cannot be an address. Only HTTPS: tokens never travel in clear text.
         */
        fun normalize(raw: String): String? {
            var s = raw.trim().trimEnd('/')
            if (s.isEmpty() || s.any { it.isWhitespace() }) return null
            if (!s.contains("://")) s = "https://$s"
            val scheme = s.substringBefore("://").lowercase(Locale.ROOT)
            if (scheme != "https") return null
            val rest = s.substringAfter("://").substringBefore('/').substringBefore('?').substringBefore('#')
            if (rest.isEmpty() || rest.startsWith(":") || rest.contains('@')) return null
            return "$scheme://$rest"
        }

        /** The pin of a certificate: SHA-256 of its DER encoding, lower-case hex. */
        fun pinOf(cert: X509Certificate): String = sha256Hex(cert.encoded)

        fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/**
 * Where the endpoint is kept: plain SharedPreferences (it is no secret), read synchronously when the process starts
 * so the API client knows its server before anything else runs.
 */
class ServerConfigStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("fullskat_server", Context.MODE_PRIVATE)

    fun load(): ServerEndpoint? {
        val url = prefs.getString(KEY_URL, null)?.takeIf { it.isNotBlank() } ?: return null
        return ServerEndpoint(url, prefs.getString(KEY_PIN, null)?.takeIf { it.isNotBlank() })
    }

    fun save(endpoint: ServerEndpoint?) {
        prefs.edit().apply {
            if (endpoint == null) {
                remove(KEY_URL)
                remove(KEY_PIN)
            } else {
                putString(KEY_URL, endpoint.url)
                if (endpoint.pin != null) putString(KEY_PIN, endpoint.pin) else remove(KEY_PIN)
            }
        }.commit()
    }

    private companion object {
        const val KEY_URL = "url"
        const val KEY_PIN = "pin"
    }
}
