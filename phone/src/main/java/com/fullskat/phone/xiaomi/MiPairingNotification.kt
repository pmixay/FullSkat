package com.fullskat.phone.xiaomi

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R

/**
 * Pairing with the phone's own wireless debugging: Settings shows the code in a dialog that closes (and cancels the
 * pairing) when the user leaves it, so the code is typed into this notification's reply field instead, over Settings.
 */
object MiPairingNotification {
    private const val CHANNEL = "adb_pairing"
    private const val ID = 4207
    const val INPUT = "code"

    fun show(context: Context, text: String = context.getString(R.string.xm_log_notif_body), withInput: Boolean = true) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.xm_log_notif_channel), NotificationManager.IMPORTANCE_HIGH))
        }
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentTitle(context.getString(R.string.xm_log_notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
        if (withInput) {
            val reply = PendingIntent.getBroadcast(
                context, 0, Intent(context, MiPairingReceiver::class.java),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, // RemoteInput fills the intent in
            )
            val input = RemoteInput.Builder(INPUT).setLabel(context.getString(R.string.xm_log_notif_input)).build()
            builder.addAction(
                NotificationCompat.Action.Builder(R.drawable.ic_watch, context.getString(R.string.xm_log_notif_action), reply)
                    .addRemoteInput(input)
                    .setAllowGeneratedReplies(false)
                    .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
                    .setShowsUserInterface(false)
                    .build(),
            )
        }
        @Suppress("MissingPermission") // checked above
        NotificationManagerCompat.from(context).notify(ID, builder.build())
    }

    fun cancel(context: Context) = NotificationManagerCompat.from(context).cancel(ID)
}

/** Takes the pairing code typed into [MiPairingNotification]. */
class MiPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(MiPairingNotification.INPUT)?.toString().orEmpty()
        if (code.isBlank()) return
        MiPairingNotification.show(context, context.getString(R.string.xm_log_notif_pairing), withInput = false)
        PhoneApp.container(context).miLog.pairingCode(code)
    }
}
