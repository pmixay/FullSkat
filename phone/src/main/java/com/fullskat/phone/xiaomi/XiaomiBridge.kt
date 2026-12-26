package com.fullskat.phone.xiaomi

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Build
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.keepAwake
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * The phone's side of FullSkat Lite on a Xiaomi watch: keeps one Bluetooth connection to the saved watch (and
 * reconnects), answers the quick app through [LiteSession] and installs it. Runs inside [LiteBridgeService], which
 * keeps the process and the microphone access alive in the background; screens read [status] and [log].
 */
class XiaomiBridge(private val container: PhoneContainer) {
    enum class Phase { OFF, CONNECTING, AUTHENTICATING, CONNECTED, WAITING, FAILED }

    /** [code]: why the last attempt failed (an [XiaomiException] code, "bluetooth_off", "permission", "io"). */
    data class Status(
        val phase: Phase = Phase.OFF,
        val code: String? = null,
        val appInstalled: Boolean? = null,
        /** FullSkat Lite on the watch is older than the one this phone app carries. */
        val appOutdated: Boolean = false,
        val battery: Int? = null,
        val installProgress: Float? = null,
        /** When FullSkat Lite last spoke on this connection (it started, or sent a message); null: not yet. */
        val appHeardAt: Long? = null,
    ) {
        /** Everything works: connected, the app installed, and it has spoken to this phone on this connection. */
        val working: Boolean get() = phase == Phase.CONNECTED && appInstalled == true && appHeardAt != null
    }

    val store = XiaomiStore(container.appContext)
    private val context: Context = container.appContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mic = HeadsetMic(context, refused = { micRefused.value }, log = ::log)

    /**
     * Android refused [LiteBridgeService] the microphone: it was started without the app on screen. The link works;
     * questions wait until the app is opened, which starts the service again.
     */
    val micRefused = MutableStateFlow(false)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()

    private val _log = MutableStateFlow<List<String>>(emptyList())
    /** The last lines of what happened on the link, for the setup screen ("Details"). */
    val log: StateFlow<List<String>> = _log.asStateFlow()

    @Volatile private var channel: QuickAppChannel? = null
    @Volatile private var lite: LiteSession? = null
    private var job: Job? = null
    private val retryNow = MutableStateFlow(0)

    fun log(line: String) {
        val stamp = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        _log.update { (it + "$stamp $line").takeLast(120) }
    }

    val running: Boolean get() = job?.isActive == true

    /** Starts (or keeps) the connection loop; the service calls this. */
    fun start() {
        if (running) return
        job = scope.launch { loop() }
    }

    fun stop() {
        val running = job
        val ch = channel
        job = null
        _status.value = Status()
        // Tell the watch app the phone side is gone (its sends then fail at once instead of timing out), then close.
        scope.launch {
            if (ch != null) kotlinx.coroutines.withTimeoutOrNull(1_500) { runCatching { ch.end() } }
            running?.cancel()
        }
    }

    /** Try again at once instead of after the back-off. */
    fun reconnect() {
        retryNow.update { it + 1 }
        if (!running) start()
    }

    private suspend fun loop() {
        var backoff = 5_000L
        while (scope.isActive) {
            val watch = store.watch ?: break
            try {
                session(watch)
                backoff = 5_000L
                _status.update { it.copy(phase = Phase.WAITING, code = XiaomiException.CLOSED, appHeardAt = null) }
            } catch (e: XiaomiException) {
                log("connection ended: ${e.code} (${e.message})")
                _status.update { it.copy(phase = Phase.FAILED, code = e.code, appHeardAt = null) }
                if (e.code == XiaomiException.WRONG_KEY) break // the same key fails the same way: wait for a new one
            } catch (e: SecurityException) {
                log("no Bluetooth permission")
                _status.update { it.copy(phase = Phase.FAILED, code = "permission") }
                break
            } catch (e: IOException) {
                log("can't connect: ${e.message}")
                _status.update { it.copy(phase = Phase.FAILED, code = if (bluetoothOn()) "io" else "bluetooth_off", appHeardAt = null) }
            }
            val seen = retryNow.value
            kotlinx.coroutines.withTimeoutOrNull(backoff) { retryNow.first { it != seen } }
            backoff = (backoff * 2).coerceAtMost(60_000L)
        }
    }

    private fun bluetoothOn(): Boolean = runCatching { context.getSystemService(BluetoothManager::class.java).adapter?.isEnabled == true }.getOrDefault(false)

    @SuppressLint("MissingPermission") // checked by the setup screen before the service starts; a SecurityException ends the loop
    private suspend fun open(address: String): BluetoothSocket = withContext(Dispatchers.IO) {
        val adapter = context.getSystemService(BluetoothManager::class.java).adapter ?: throw IOException("no Bluetooth")
        if (!adapter.isEnabled) throw XiaomiException("bluetooth_off", "Bluetooth is off")
        val device = adapter.getRemoteDevice(address)
        runCatching { adapter.cancelDiscovery() }
        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            socket.connect()
        } catch (e: IOException) {
            runCatching { socket.close() }
            throw e
        }
        socket
    }

    private suspend fun session(watch: XiaomiStore.Watch) {
        _status.update { it.copy(phase = Phase.CONNECTING, code = null) }
        log("connecting to ${watch.name}")
        val socket = open(watch.address)
        try {
            coroutineScope {
                // Cancelling the session closes the socket, which ends the blocked read.
                launch { try { awaitCancellation() } finally { runCatching { socket.close() } } }
                val link = XiaomiLink(
                    socket.inputStream, socket.outputStream, watch.key,
                    XiaomiLink.PhoneInfo(Build.VERSION.SDK_INT, Build.MODEL, Locale.getDefault().language.uppercase()),
                    ::log, close = { runCatching { socket.close() } },
                )
                val run = launch { link.run() }
                launch {
                    link.state.collect { s ->
                        when (s) {
                            XiaomiLink.State.AUTHENTICATING -> _status.update { it.copy(phase = Phase.AUTHENTICATING) }
                            XiaomiLink.State.READY -> _status.update { it.copy(phase = Phase.CONNECTED, code = null) }
                            else -> Unit
                        }
                    }
                }
                launch {
                    link.commands.collect { c ->
                        if (c.type == Command.SYSTEM && c.subtype == 1) {
                            c.body.message(4)?.message(2)?.message(1)?.int(1)?.let { level -> _status.update { it.copy(battery = level) } }
                        }
                        // Everything else the watch sends goes to Details (quick-app commands: QuickAppChannel), so a
                        // quick app's messages show up whatever command the firmware puts them in.
                        val known = c.type == Command.AUTH || c.type == Command.RPK || c.type == Command.DATA_UPLOAD ||
                            (c.type == Command.SYSTEM && c.subtype in 1..3)
                        if (!known) log("watch ${c.type}/${c.subtype}: ${c.body.toString().take(300)}")
                    }
                }
                if (link.state.first { it == XiaomiLink.State.READY || it == XiaomiLink.State.CLOSED } == XiaomiLink.State.READY) {
                    val ch = QuickAppChannel(link, APP_ID, ::log)
                    val session = LiteSession(container, ch::send, mic, store, watch.address, this, log = ::log)
                    channel = ch
                    lite = session
                    launch {
                        ch.messages.collect { m ->
                            _status.update { it.copy(appHeardAt = System.currentTimeMillis()) }
                            launch { runCatching { session.onMessage(m) }.onFailure { log("message failed: $it") } }
                                .keepAwake(context, LiteSession.MESSAGE_AWAKE_MS)
                        }
                    }
                    launch {
                        val app = runCatching { ch.find() }.getOrNull()
                        val bundled = if (app != null) bundledRpk(container.appContext) else null
                        val outdated = bundled != null && store.liteVersion < bundled.versionCode
                        _status.update { it.copy(appInstalled = app != null, appOutdated = outdated) }
                        log(if (app != null) "FullSkat Lite is installed" else "FullSkat Lite is not installed")
                        // The phone side is there: a FullSkat Lite already open on the watch may send again. (The app
                        // itself is never launched from here; it asks for this status whenever it starts.)
                        if (app != null && runCatching { ch.announce() }.getOrDefault(false)) log("told the watch the phone app is connected")
                        if (outdated && store.liteTried != bundled!!.versionCode) {
                            // The phone app was updated: bring the watch app along, once per version.
                            store.liteTried = bundled.versionCode
                            log("updating FullSkat Lite to ${bundled.versionName}")
                            runCatching { install(bundled) }.onFailure { log("update failed: $it") }
                        }
                    }
                    launch {
                        // The battery now and then: a cheap request that also keeps an idle link in use.
                        while (true) {
                            delay(15 * 60_000L)
                            runCatching { link.send(XiaomiCommands.battery()) }
                        }
                    }
                }
                run.join()
                coroutineContext[Job]?.cancelChildren()
            }
        } finally {
            lite?.close()
            lite = null
            channel = null
            runCatching { socket.close() }
        }
    }

    /** Installs the bundled FullSkat Lite on the connected watch. Throws [XiaomiException] when not connected. */
    suspend fun install(rpk: RpkPackage) {
        val ch = channel ?: throw XiaomiException(XiaomiException.CLOSED, "the watch is not connected")
        try {
            ch.install(rpk) { p -> _status.update { it.copy(installProgress = p) } }
            store.liteVersion = rpk.versionCode
            _status.update { it.copy(appInstalled = true, appOutdated = false, installProgress = null, appHeardAt = null) }
            log("installed ${rpk.id} ${rpk.versionName}")
        } catch (e: Exception) {
            _status.update { it.copy(installProgress = null) }
            throw e
        }
    }

    /**
     * Tells the watch app it is linked (or not) now, if it is running: it is told again whenever it starts (and asks
     * for the phone app's status), so a closed app is never launched for this.
     */
    fun pushState() {
        val session = lite ?: return
        if (channel?.isOpen != true) return
        scope.launch { runCatching { session.sendState() } }
    }

    companion object {
        /** FullSkat Lite's package: the same id as the phone app, as quick-app messaging expects. */
        const val APP_ID = "com.fullskat.phone"
        val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805f9b34fb")
        const val RPK_ASSET = "watch/fullskat-lite.rpk"

        fun bundledRpk(context: Context): RpkPackage? =
            runCatching { context.assets.open(RPK_ASSET).use { RpkPackage(it.readBytes()) } }.getOrNull()
    }
}
