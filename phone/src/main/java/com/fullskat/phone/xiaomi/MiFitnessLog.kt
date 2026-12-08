package com.fullskat.phone.xiaomi

import android.content.Context
import com.fullskat.phone.watchinstall.AdbDiscovery
import com.fullskat.phone.watchinstall.WatchAdb
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

/**
 * Reads the watch's auth key from Mi Fitness's own log files, without root and without signing in anywhere.
 *
 * Mi Fitness (3.4x–3.5x, 2025–2026) writes the bound watch's key in plain text to
 * `Android/data/com.xiaomi.wearable/files/log/XiaomiFit.main.log` (Mi Health: `com.mi.health`) whenever it syncs the
 * watch: a JSON line with `"encryptKey"` / `"token"` and 32 hex characters. Other apps cannot open `Android/data`, but
 * the phone's shell user can: FullSkat connects to the phone's own wireless debugging (paired once with its code, the
 * same ADB client that installs the Wear OS app) and greps the logs there. Where Android 16 refuses the shell those
 * files, the system log (`logcat`), where Mi Fitness also prints the key while it syncs, is read instead.
 */
class MiFitnessLog(context: Context, deviceName: String, private val scope: CoroutineScope) {
    enum class Phase { IDLE, LOOKING, NEEDS_PAIRING, PAIRING, READING, DONE, FAILED }

    data class State(
        val phase: Phase = Phase.IDLE,
        /** The phone's wireless debugging is on (its connect service is visible). */
        val debugging: Boolean = false,
        /** "Pair device with pairing code" is open in Settings. */
        val pairingOpen: Boolean = false,
        val keys: List<LogKey> = emptyList(),
        val error: String? = null,
        val detail: String? = null,
    )

    data class LogKey(val key: String, val mac: String?)

    private val adb = WatchAdb(File(context.noBackupFilesDir, "adb"), "FullSkat@" + deviceName.replace(Regex("\\s+"), "-"))
    private val discovery = AdbDiscovery(context, local = true)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private var watching: Job? = null
    private var work: Job? = null
    private var code: String? = null

    /** Starts looking for the phone's wireless debugging; connects and reads as soon as it can. */
    fun start() {
        if (watching?.isActive == true && _state.value.phase !in listOf(Phase.DONE, Phase.FAILED)) return
        code = null
        _state.value = State(phase = Phase.LOOKING)
        discovery.stop()
        discovery.start()
        watching?.cancel()
        watching = scope.launch {
            combine(discovery.connect, discovery.pairing) { c, p -> c.firstOrNull() to p.firstOrNull() }.collect { (connect, pairing) ->
                _state.update { it.copy(debugging = connect != null, pairingOpen = pairing != null) }
                if (work?.isActive == true) return@collect
                val phase = _state.value.phase
                when {
                    pairing != null && code != null && phase in listOf(Phase.LOOKING, Phase.NEEDS_PAIRING) ->
                        work = scope.launch { pair(pairing.port, connect?.port) }
                    connect != null && phase == Phase.LOOKING -> work = scope.launch { connectAndRead(connect.port) }
                }
            }
        }
    }

    /** The code typed into the pairing notification. */
    fun pairingCode(text: String) {
        code = text.filter(Char::isDigit).ifEmpty { return }
        val pairing = discovery.pairing.value.firstOrNull()
        if (pairing != null && work?.isActive != true) {
            work = scope.launch { pair(pairing.port, discovery.connect.value.firstOrNull()?.port) }
        }
    }

    fun stop() {
        watching?.cancel()
        work?.cancel()
        discovery.stop()
        adb.disconnect()
        code = null
        _state.value = State()
    }

    private suspend fun pair(pairingPort: Int, connectPort: Int?) {
        val c = code ?: return
        _state.update { it.copy(phase = Phase.PAIRING, error = null) }
        try {
            adb.pair(LOCALHOST, pairingPort, c)
        } catch (e: Exception) {
            code = null
            _state.update { it.copy(phase = Phase.NEEDS_PAIRING, error = "pairing", detail = e.message) }
            return
        }
        code = null
        val port = connectPort ?: discovery.connect.value.firstOrNull()?.port
        if (port == null) _state.update { it.copy(phase = Phase.LOOKING) } else connectAndRead(port)
    }

    private suspend fun connectAndRead(port: Int) {
        _state.update { it.copy(phase = Phase.READING, error = null) }
        try {
            adb.connect(LOCALHOST, port)
        } catch (e: Exception) {
            // Not paired with this phone yet (or no longer): pair once.
            _state.update { it.copy(phase = Phase.NEEDS_PAIRING, detail = e.message) }
            return
        }
        try {
            val files = adb.shell(FILES_COMMAND, idleTimeoutMs = 20_000)
            var keys = parse(files)
            val noLogs = NO_LOGS in files
            val denied = files.contains("Permission denied", ignoreCase = true)
            if (keys.isEmpty()) keys = parse(adb.shell(LOGCAT_COMMAND, idleTimeoutMs = 20_000))
            _state.update {
                when {
                    keys.isNotEmpty() -> it.copy(phase = Phase.DONE, keys = keys)
                    noLogs -> it.copy(phase = Phase.FAILED, error = "no_logs")
                    denied -> it.copy(phase = Phase.FAILED, error = "denied")
                    else -> it.copy(phase = Phase.FAILED, error = "no_key")
                }
            }
        } catch (e: Exception) {
            _state.update { it.copy(phase = Phase.FAILED, error = "adb", detail = e.message) }
        } finally {
            adb.disconnect()
            if (_state.value.phase == Phase.DONE || _state.value.phase == Phase.FAILED) {
                watching?.cancel()
                discovery.stop()
            }
        }
    }

    companion object {
        private const val LOCALHOST = "127.0.0.1"
        const val NO_LOGS = "NO_MI_FITNESS_LOGS"
        private const val FIELDS = "token|encryptKey|encrypt_key|authKey|auth_key|huamiAuthKey"

        /** The lines of Mi Fitness's (or Mi Health's) logs that name a key, the newest 40 of each file. */
        const val FILES_COMMAND =
            "found=0; for p in com.xiaomi.wearable com.mi.health; do d=/sdcard/Android/data/\$p/files/log; " +
                "if [ -d \$d ]; then found=1; for f in \$(find \$d -type f -name '*.log*' ! -name '*.gz' ! -name '*.zip' 2>/dev/null); do " +
                "grep -hE '$FIELDS' \"\$f\" 2>&1 | grep -E '[0-9a-fA-F]{32}|denied' | tail -n 40; done; fi; done; " +
                "[ \$found = 0 ] && echo $NO_LOGS"

        /** The same from the system log, where Mi Fitness prints it while it syncs. */
        const val LOGCAT_COMMAND = "logcat -d -v raw 2>/dev/null | grep -E '$FIELDS' | grep -E '[0-9a-fA-F]{32}' | tail -n 40"

        private val KEY = Regex("""["']?($FIELDS)\\?["']?\s*[:=]\s*\\?["']?(?:0x)?([0-9a-fA-F]{32})(?![0-9a-fA-F])""")
        private val MAC = Regex("""(?<![0-9A-Fa-f:])([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})(?![0-9A-Fa-f:])""")

        /**
         * The keys named in [text], newest first: those named as keys (`encryptKey`, `authKey`, ...) before those named
         * only `token`, each with a Bluetooth address from the same line when there is one.
         */
        fun parse(text: String): List<LogKey> {
            data class Hit(val key: String, val mac: String?, val strong: Boolean, val order: Int)
            val hits = LinkedHashMap<String, Hit>()
            var order = 0
            text.lineSequence().forEach { line ->
                val mac = MAC.find(line)?.value?.uppercase()
                KEY.findAll(line).forEach { m ->
                    val key = m.groupValues[2].lowercase()
                    if (key.all { it == '0' } || key.all { it == 'f' }) return@forEach
                    val strong = m.groupValues[1] != "token"
                    val before = hits[key]
                    hits[key] = Hit(key, mac ?: before?.mac, strong || before?.strong == true, order++)
                }
            }
            return hits.values.sortedWith(compareByDescending<Hit> { it.strong }.thenByDescending { it.order }).map { LogKey(it.key, it.mac) }
        }
    }
}
