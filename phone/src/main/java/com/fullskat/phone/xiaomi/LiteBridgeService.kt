package com.fullskat.phone.xiaomi

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.fullskat.phone.MainActivity
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps FullSkat Lite working while the phone app is closed: a foreground service ("connected device" for the
 * watch's Bluetooth link, "microphone" for the headset mic) hosting [XiaomiBridge]. Started whenever the app comes on
 * screen ([resume]): only then does Android let it use the microphone, which it keeps after the app is closed. Without
 * the app it is started by the system when the watch comes near ([LiteCompanionService], once the watch is associated
 * as a companion device) and after a restart or an update ([LiteStartReceiver]); the link works then, the microphone
 * only once the app was opened ([XiaomiBridge.micRefused]).
 */
open class LiteBridgeService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var notifier: kotlinx.coroutines.Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        channel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bridge = PhoneApp.container(this).xiaomi
        if (intent?.action == ACTION_STOP || bridge.store.watch == null) {
            bridge.stop()
            stopSelf()
            return START_NOT_STICKY
        }
        if (!goForeground(bridge.store.watch?.name.orEmpty())) {
            stopSelf()
            return START_NOT_STICKY
        }
        bridge.start()
        notifier?.cancel()
        notifier = scope.launch {
            combine(bridge.status.map { it.phase }, bridge.micRefused) { phase, refused -> phase to refused }.distinctUntilChanged().collect { (phase, refused) ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(bridge.store.watch?.name.orEmpty(), phase, refused))
            }
        }
        return START_STICKY
    }

    private fun goForeground(name: String): Boolean {
        val bridge = PhoneApp.container(this).xiaomi
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!mic) bridge.log("service: no microphone permission, the watch microphone cannot be used")
        val phase = bridge.status.value.phase
        if (mic) {
            try {
                enterForeground(notification(name, phase, false), LINK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
                bridge.micRefused.value = false
                return true
            } catch (e: Exception) {
                // Started again from the background while it runs with the microphone: it stays as it is.
                if (foregroundServiceType and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0) return true
                // Started from the background, where Android 14+ refuses the microphone: the link alone still works, and
                // opening the app starts this again with the microphone.
                bridge.log("service: microphone type refused ($e); questions need the app opened once")
                bridge.micRefused.value = true
            }
        }
        return runCatching { enterForeground(notification(name, phase, mic), LINK) }
            .onFailure { bridge.log("service: refused ($it)") }.isSuccess
    }

    /** A seam for tests: Robolectric refuses no type. */
    protected open fun enterForeground(n: Notification, types: Int) = ServiceCompat.startForeground(this, NOTIFICATION, n, types)

    private fun notification(name: String, phase: XiaomiBridge.Phase, micRefused: Boolean): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = getString(
            when (phase) {
                XiaomiBridge.Phase.CONNECTED if micRefused -> R.string.xm_notif_mic
                XiaomiBridge.Phase.CONNECTED -> R.string.xm_notif_connected
                XiaomiBridge.Phase.FAILED, XiaomiBridge.Phase.WAITING -> R.string.xm_notif_waiting
                else -> R.string.xm_notif_connecting
            },
            name,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentTitle(getString(R.string.xm_notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "watch_link"
        private const val NOTIFICATION = 41
        private const val LINK = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        private const val ACTION_STOP = "com.fullskat.phone.STOP_WATCH_LINK"

        private fun channel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.xm_notif_channel), NotificationManager.IMPORTANCE_LOW))
            }
        }

        /**
         * Starts the bridge (call from the foreground for microphone access in the background later). Does nothing
         * without a watch or the Bluetooth permission: a service started for the foreground that then cannot go there
         * crashes the app.
         */
        fun start(context: Context) {
            if (PhoneApp.container(context).xiaomi.store.watch == null) return
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, LiteBridgeService::class.java)) }
                .onFailure { PhoneApp.container(context).xiaomi.log("can't start the service: $it") }
        }

        /**
         * The app came on screen: the service runs from now on, with the microphone, whoever started it before or if it
         * was not running (closed by the phone, a restart, an update). A link that is waiting is tried at once: the
         * watch says "Open FullSkat on the phone" then.
         */
        fun resume(context: Context) {
            start(context)
            val bridge = PhoneApp.container(context).xiaomi
            if (bridge.running && bridge.status.value.phase in setOf(XiaomiBridge.Phase.WAITING, XiaomiBridge.Phase.FAILED)) bridge.reconnect()
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, LiteBridgeService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
