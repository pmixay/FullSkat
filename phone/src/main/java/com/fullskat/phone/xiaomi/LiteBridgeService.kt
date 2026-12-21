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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps FullSkat Lite working while the phone app is closed: a foreground service ("connected device" for the
 * watch's Bluetooth link, "microphone" for the headset mic) hosting [XiaomiBridge]. Started from the Xiaomi setup
 * screen (in the foreground, so the microphone may be used later in the background) and again by the system when
 * the watch comes near ([LiteCompanionService], once the watch is associated as a companion device).
 */
class LiteBridgeService : Service() {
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
            bridge.status.map { it.phase }.distinctUntilChanged().collect { phase ->
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification(bridge.store.watch?.name.orEmpty(), phase))
            }
        }
        return START_STICKY
    }

    private fun goForeground(name: String): Boolean {
        val mic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        if (!mic) PhoneApp.container(this).xiaomi.log("service: no microphone permission, the watch microphone cannot be used")
        if (mic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        val n = notification(name, XiaomiBridge.Phase.CONNECTING)
        return try {
            ServiceCompat.startForeground(this, NOTIFICATION, n, types)
            true
        } catch (e: Exception) {
            // Started from the background without the right to the microphone: the link alone still works (questions
            // need the phone app opened once, which restarts this with the microphone).
            PhoneApp.container(this).xiaomi.log("service: microphone type refused ($e); questions need the app opened once")
            if (types == ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) return false
            runCatching { ServiceCompat.startForeground(this, NOTIFICATION, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE) }.isSuccess
        }
    }

    private fun notification(name: String, phase: XiaomiBridge.Phase): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val text = getString(
            when (phase) {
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
        private const val ACTION_STOP = "com.fullskat.phone.STOP_WATCH_LINK"

        private fun channel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.xm_notif_channel), NotificationManager.IMPORTANCE_LOW))
            }
        }

        /** Starts the bridge (call from the foreground for microphone access in the background later). */
        fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, LiteBridgeService::class.java)) }
                .onFailure { PhoneApp.container(context).xiaomi.log("can't start the service: $it") }
        }

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, LiteBridgeService::class.java).setAction(ACTION_STOP)) }
        }
    }
}
