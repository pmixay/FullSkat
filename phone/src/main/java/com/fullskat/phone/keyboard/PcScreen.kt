package com.fullskat.phone.keyboard

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import com.fullskat.core.link.KeyboardError
import com.fullskat.phone.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.URL
import java.security.MessageDigest

/** Screenshots of the computer, taken by the PC helper (tools/pc-screenshot) and fetched over the Wi-Fi. */
class PcScreen(private val context: Context, private val store: KeyboardStore) {
    class Failure(@StringRes val messageRes: Int) : Exception()

    private val nsd: NsdManager? = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val _helper = MutableStateFlow<Helper?>(null)

    /** The helper on the LAN once it has been found, else null. */
    val helper: StateFlow<Helper?> = _helper.asStateFlow()

    data class Helper(val host: String, val port: Int)

    private var listener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var generation = 0

    /** Starts looking for the helper on the Wi-Fi (idempotent). */
    fun start() {
        val nsd = nsd ?: return
        if (listener != null) return
        generation++
        val gen = generation
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) {
                Log.w(TAG, "discovery failed: $code")
            }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onServiceLost(info: NsdServiceInfo) = Unit // the helper is kept until another replaces it
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    if (gen == generation) {
                        resolveQueue.addLast(info)
                        resolveNext()
                    }
                }
            }
        }
        listener = l
        runCatching { nsd.discoverServices(SERVICE, NsdManager.PROTOCOL_DNS_SD, l) }
            .onFailure { Log.w(TAG, "cannot discover", it); listener = null }
    }

    fun stop() {
        val nsd = nsd ?: return
        listener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        listener = null
        resolveQueue.clear()
        generation++
    }

    @Suppress("DEPRECATION")
    private fun resolveNext() {
        val nsd = nsd ?: return
        if (resolving) return
        val info = resolveQueue.removeFirstOrNull() ?: return
        resolving = true
        val started = generation
        nsd.resolveService(info, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, code: Int) {
                main.post {
                    resolving = false
                    if (code == NsdManager.FAILURE_ALREADY_ACTIVE && started == generation) {
                        main.postDelayed({ resolveQueue.addLast(info); resolveNext() }, 300)
                    } else {
                        resolveNext()
                    }
                }
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                main.post {
                    resolving = false
                    if (started == generation && matchesToken(serviceInfo.attributes, store.screenToken())) {
                        hostOf(serviceInfo)?.let { host ->
                            if (serviceInfo.port > 0) _helper.value = Helper(host, serviceInfo.port)
                        }
                    }
                    resolveNext()
                }
            }
        })
    }

    /**
     * A screenshot, launching the helper through [keyboard] and waiting for it to appear if it is not found yet.
     * Throws [Failure] with a message to show.
     */
    suspend fun grab(keyboard: CodeKeyboard): ByteArray {
        if (store.board.value == null) throw Failure(KeyboardError.NOT_SET_UP.text)
        start()
        if (_helper.value == null) {
            // Not seen yet: have the board open Run and start the helper, then wait for it on the network.
            val error = keyboard.launchHelper(launchCommand())
            if (error != null) throw Failure(error.text)
            withTimeoutOrNull(FIND_MS) { helper.first { it != null } } ?: throw Failure(R.string.scr_err_no_helper)
        }
        val target = _helper.value ?: throw Failure(R.string.scr_err_no_helper)
        return fetch(target)
    }

    private suspend fun fetch(target: Helper): ByteArray = withContext(Dispatchers.IO) {
        val url = URL("http://${target.host}:${target.port}/shot?token=${store.screenToken()}")
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = 20_000
        }
        try {
            if (conn.responseCode != 200) {
                Log.w(TAG, "shot returned ${conn.responseCode}")
                _helper.value = null // it may be gone; look again next time
                throw Failure(R.string.scr_err_failed)
            }
            val bytes = conn.inputStream.use { it.readBytes() }
            if (bytes.isEmpty()) throw Failure(R.string.scr_err_failed)
            bytes
        } catch (e: Failure) {
            throw e
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "could not fetch a screenshot: ${e.message}")
            _helper.value = null
            throw Failure(R.string.scr_err_failed)
        } finally {
            conn.disconnect()
        }
    }

    /** The Run command the board types to start the helper on the computer (see tools/pc-screenshot). */
    fun launchCommand(): String = "pyw %USERPROFILE%\\fullskat_screen.pyw --token ${store.screenToken()}"

    @Suppress("DEPRECATION")
    private fun hostOf(info: NsdServiceInfo): String? {
        val addresses = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) info.hostAddresses else listOfNotNull(info.host)
        return (addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull())?.hostAddress
    }

    companion object {
        private const val TAG = "PcScreen"
        const val SERVICE = "_fullskat-screen._tcp"

        /** How long to wait for the helper to come up on the network after launching it. */
        private const val FIND_MS = 18_000L

        /** The public id of [token], as the helper advertises it in its mDNS TXT record (key "h"). */
        fun tokenHash(token: String): String =
            MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).joinToString("") { "%02x".format(it) }.take(16)

        /** Whether an mDNS service's TXT records name our token: its "h" equals [tokenHash]. */
        fun matchesToken(attributes: Map<String, ByteArray>?, token: String): Boolean {
            val advertised = attributes?.get("h")?.toString(Charsets.UTF_8) ?: return false
            return advertised == tokenHash(token)
        }
    }
}
