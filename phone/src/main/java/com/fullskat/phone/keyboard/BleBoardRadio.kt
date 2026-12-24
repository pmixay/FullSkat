package com.fullskat.phone.keyboard

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.fullskat.core.link.KeyboardError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/** [BoardRadio] over Bluetooth LE. The board accepts strokes only over an encrypted link to a paired phone. */
@SuppressLint("MissingPermission") // checked in ready()
class BleBoardRadio(private val context: Context) : BoardRadio {
    private val adapter: BluetoothAdapter? get() = context.getSystemService(BluetoothManager::class.java)?.adapter

    private fun allowed(permission: String) = ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

    private fun ready(vararg permissions: String): BluetoothAdapter {
        if (!permissions.all(::allowed)) throw BoardException(KeyboardError.NO_PERMISSION)
        return adapter?.takeIf { it.isEnabled } ?: throw BoardException(KeyboardError.BLUETOOTH_OFF)
    }

    override fun scan(): Flow<KeyboardStore.Board> = callbackFlow {
        val scanner = ready(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT).bluetoothLeScanner
            ?: throw BoardException(KeyboardError.BLUETOOTH_OFF)
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val name = result.scanRecord?.deviceName ?: result.device.name ?: DEFAULT_NAME
                trySend(KeyboardStore.Board(result.device.address, name))
            }

            override fun onScanFailed(errorCode: Int) {
                close(BoardException(KeyboardError.NOT_FOUND, "scan failed: $errorCode"))
            }
        }
        scanner.startScan(
            listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(BoardProtocol.SERVICE)).build()),
            ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(),
            callback,
        )
        awaitClose { runCatching { scanner.stopScan(callback) } }
    }

    override suspend fun connect(address: String, pair: Boolean): BoardLink {
        val device = ready(Manifest.permission.BLUETOOTH_CONNECT).getRemoteDevice(address)
        // Setting up again starts from nothing: old keys the board no longer has would only be refused.
        if (pair && device.bondState != BluetoothDevice.BOND_NONE) {
            removeBond(device)
            delay(500)
        }
        var last: BoardException? = null
        // Android's first try often ends in the well-known status 133; the next one works.
        repeat(3) { attempt ->
            val link = GattLink(context, device)
            try {
                link.open(pair)
                return link
            } catch (e: BoardException) {
                Log.i(TAG, "try ${attempt + 1}: ${e.message}")
                link.close()
                last = e
                if (e.error != KeyboardError.NOT_FOUND && e.error != KeyboardError.LOST) throw e
                delay(300)
            } catch (e: Throwable) {
                link.close()
                throw e
            }
        }
        // It answers but hangs up every time: it does not (or no longer) accept this phone.
        if (last?.error == KeyboardError.LOST) {
            if (pair) removeBond(device)
            throw BoardException(KeyboardError.PAIRING, "refused: ${last.message}")
        }
        throw last ?: BoardException(KeyboardError.NOT_FOUND)
    }

    override fun unpair(address: String) {
        runCatching { ready(Manifest.permission.BLUETOOTH_CONNECT).getRemoteDevice(address) }.onSuccess(::removeBond)
    }

    /** Not a public call, but it has been there under this name since Android 2; without it the user forgets the board in Settings. */
    private fun removeBond(device: BluetoothDevice) {
        runCatching { device.javaClass.getMethod("removeBond").invoke(device) }.onFailure { Log.i(TAG, "removeBond: $it") }
    }

    companion object {
        const val TAG = "BoardRadio"
        const val DEFAULT_NAME = "FullSkat Keyboard"
    }
}

/** One connection to the board. GATT allows one operation at a time: [op] waits for the answer to each. */
@SuppressLint("MissingPermission")
private class GattLink(private val context: Context, private val device: BluetoothDevice) : BoardLink {
    private val _status = MutableStateFlow<BoardStatus?>(null)
    override val status: StateFlow<BoardStatus?> = _status.asStateFlow()
    override var chunk = 20
        private set

    private val turn = Mutex()
    private var gatt: BluetoothGatt? = null
    private val connected = CompletableDeferred<Int>()
    private val gone = CompletableDeferred<Unit>()
    @Volatile private var answer: CompletableDeferred<Pair<Int, ByteArray?>>? = null

    private val callback = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, code: Int, newState: Int) {
            Log.i(BleBoardRadio.TAG, "connection $newState, status $code")
            if (newState == BluetoothProfile.STATE_CONNECTED && code == BluetoothGatt.GATT_SUCCESS) {
                connected.complete(0)
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || code != BluetoothGatt.GATT_SUCCESS) {
                lost(code)
            }
        }

        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, code: Int) {
            if (code == BluetoothGatt.GATT_SUCCESS) chunk = (mtu - 3).coerceAtMost(244) and 1.inv()
            done(code)
        }

        override fun onServicesDiscovered(g: BluetoothGatt, code: Int) = done(code)
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, code: Int) = done(code)
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, code: Int) = done(code)

        // Android 13+ calls the versions with the value, older ones those without.
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, code: Int) = done(code, value)

        @Deprecated("Android 12")
        @Suppress("DEPRECATION")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, code: Int) {
            if (Build.VERSION.SDK_INT < 33) done(code, c.value)
        }

        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) = told(value)

        @Deprecated("Android 12")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < 33) told(c.value)
        }
    }

    private fun done(code: Int, value: ByteArray? = null) {
        answer?.complete(code to value)
    }

    private fun told(value: ByteArray) {
        val s = BoardStatus.parse(value) ?: return
        if (!gone.isCompleted) _status.value = s
    }

    private fun lost(code: Int) {
        gone.complete(Unit)
        connected.complete(if (code == 0) -1 else code)
        answer?.complete(GONE to null)
        _status.value = null
    }

    suspend fun open(pair: Boolean) {
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        val code = withTimeoutOrNull(CONNECT_MS) { connected.await() }
        if (code != 0) throw BoardException(KeyboardError.NOT_FOUND, "no connection: $code")
        if (device.bondState != BluetoothDevice.BOND_BONDED) {
            // The phone lost its keys (forgotten in Bluetooth settings): pairing again is for the setup screen.
            if (!pair) throw BoardException(KeyboardError.PAIRING, "not paired")
            bond()
        }
        op("mtu") { requestMtu(247) }
        gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
        op("services") { discoverServices() }
        // The first read needs the encrypted link: a board that does not know this phone refuses it or hangs up.
        refresh()
        val c = characteristic(BoardProtocol.STATUS)
        gatt?.setCharacteristicNotification(c, true)
        val d = c.getDescriptor(CCCD) ?: throw BoardException(KeyboardError.FIRMWARE, "no notifications")
        op("notify") { write(d) }
    }

    private suspend fun bond() {
        val result = CompletableDeferred<Boolean>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                val d = IntentCompat.getParcelableExtra(i, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                if (d?.address != device.address) return
                val state = i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, 0)
                val before = i.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, 0)
                if (state == BluetoothDevice.BOND_BONDED) result.complete(true)
                else if (state == BluetoothDevice.BOND_NONE && before == BluetoothDevice.BOND_BONDING) result.complete(false)
            }
        }
        // A broadcast of the system.
        ContextCompat.registerReceiver(context, receiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        try {
            if (!device.createBond() && device.bondState == BluetoothDevice.BOND_NONE) throw BoardException(KeyboardError.PAIRING, "createBond refused")
            // The user has to accept Android's pairing question.
            val ok = withTimeoutOrNull(BOND_MS) { result.await() }
            if (ok != true) throw BoardException(KeyboardError.PAIRING, "bond: $ok")
        } finally {
            runCatching { context.unregisterReceiver(receiver) }
        }
    }

    private suspend fun op(what: String, start: BluetoothGatt.() -> Boolean): ByteArray? = turn.withLock {
        // Seen through even when the caller is cancelled: Android would refuse the next one (the Stop) meanwhile.
        withContext(NonCancellable) {
            val g = gatt
            if (g == null || gone.isCompleted) throw BoardException(KeyboardError.LOST, "$what: link is gone")
            val a = CompletableDeferred<Pair<Int, ByteArray?>>()
            answer = a
            try {
                if (gone.isCompleted || !g.start()) throw BoardException(KeyboardError.LOST, "$what: not started")
                val (code, value) = withTimeoutOrNull(OP_MS) { a.await() } ?: throw BoardException(KeyboardError.LOST, "$what: no answer")
                if (code != BluetoothGatt.GATT_SUCCESS) throw BoardException(KeyboardError.LOST, "$what: status $code")
                value
            } finally {
                answer = null
            }
        }
    }

    private fun characteristic(id: UUID): BluetoothGattCharacteristic =
        gatt?.getService(BoardProtocol.SERVICE)?.getCharacteristic(id) ?: throw BoardException(KeyboardError.FIRMWARE, "no characteristic $id")

    override suspend fun refresh(): BoardStatus {
        val c = characteristic(BoardProtocol.STATUS)
        val s = op("status") { readCharacteristic(c) }?.let(BoardStatus::parse) ?: throw BoardException(KeyboardError.FIRMWARE, "bad status")
        if (!gone.isCompleted) _status.value = s
        return s
    }

    override suspend fun control(data: ByteArray) = write(BoardProtocol.CONTROL, data)
    override suspend fun keys(data: ByteArray) = write(BoardProtocol.KEYS, data)

    /** With an answer to each write: a lost one would garble the code. */
    private suspend fun write(id: UUID, data: ByteArray) {
        val c = characteristic(id)
        op("write") {
            if (Build.VERSION.SDK_INT >= 33) {
                writeCharacteristic(c, data, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                run {
                    c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
                    c.value = data
                    writeCharacteristic(c)
                }
            }
        }
    }

    private fun BluetoothGatt.write(d: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            writeDescriptor(d, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                d.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                writeDescriptor(d)
            }
        }

    override fun close() {
        lost(0)
        runCatching { gatt?.disconnect() }
        runCatching { gatt?.close() }
        gatt = null
    }

    private companion object {
        val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        const val GONE = -1000
        const val CONNECT_MS = 8_000L
        const val BOND_MS = 40_000L
        const val OP_MS = 10_000L
    }
}
