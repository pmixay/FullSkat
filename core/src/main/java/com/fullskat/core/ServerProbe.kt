package com.fullskat.core

import com.fullskat.core.net.ApiClient
import com.fullskat.core.net.ApiException
import kotlinx.coroutines.CancellationException

/** What is at an address the user typed (sign-in on the phone, linking a watch by code). */
sealed interface Probe {
    /** Not an address at all (or not HTTPS). */
    data object Invalid : Probe

    /** A FullSkat server; use [endpoint]. */
    data class Found(val endpoint: ServerEndpoint) : Probe

    /** HTTPS with a certificate no CA signed (made by the installer): compare [pin] and trust it, or not. */
    data class Untrusted(val url: String, val pin: String) : Probe
    data object NotFullSkat : Probe
    data object Unreachable : Probe
}

object ServerProbe {
    /** Looks at [raw]: a FullSkat server, an untrusted certificate to show, or why not. */
    suspend fun probe(api: ApiClient, raw: String): Probe {
        val url = ServerEndpoint.normalize(raw) ?: return Probe.Invalid
        return try {
            if (api.check(ServerEndpoint(url))) Probe.Found(ServerEndpoint(url)) else Probe.NotFullSkat
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            val cert = runCatching { api.peekCertificate(url) }.getOrNull()
            if (cert != null && e is ApiException.Network && looksLikeTls(e.message.orEmpty())) {
                Probe.Untrusted(url, ServerEndpoint.pinOf(cert))
            } else {
                Probe.Unreachable
            }
        }
    }

    /** The user compared the fingerprint: the server at [url] with exactly this certificate, if it answers. */
    suspend fun trust(api: ApiClient, url: String, pin: String): ServerEndpoint? {
        val endpoint = ServerEndpoint(url, pin)
        val ok = try {
            api.check(endpoint)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            false
        }
        return endpoint.takeIf { ok }
    }

    /**
     * The first 96 bits of a pin as "AB12 CD34 EF56" / "7890 1234 5678": short enough for a watch, the same on the
     * phone's Link a device screen to compare with.
     */
    fun shortFingerprint(pin: String): String =
        pin.uppercase().take(24).chunked(4).chunked(3).joinToString("\n") { it.joinToString(" ") }

    private fun looksLikeTls(message: String): Boolean {
        val m = message.lowercase()
        return "certificate" in m || "trust anchor" in m || "ssl" in m || "handshake" in m || "pkix" in m
    }
}
