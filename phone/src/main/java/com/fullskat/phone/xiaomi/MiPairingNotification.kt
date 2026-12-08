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
import androidx.core.app.Person
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.LocusIdCompat
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.fullskat.phone.MainActivity
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.R

/**
 * Pairing with the phone's own wireless debugging: Settings shows the code in a dialog that closes (and cancels the
 * pairing) when the user leaves it, so the code is typed into this notification's reply field instead, over Settings.
 *
 * It is posted as a conversation (a messaging style with a long-lived shortcut, like a chat app's): some phones,
 * HyperOS among them, give a reply field only to those, and show none in a plain notification's reply action.
 */
object MiPairingNotification {
    private const val CHANNEL = "adb_pairing"
    private const val ID = 4207
    private const val SHORTCUT = "adb_pairing"
    const val INPUT = "code"

    fun show(context: Context, text: String = context.getString(R.string.xm_log_notif_body), withInput: Boolean = true) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.xm_log_notif_channel), NotificationManager.IMPORTANCE_HIGH))
        }
        val title = context.getString(R.string.xm_log_notif_title)
        val icon = IconCompat.createWithResource(context, R.mipmap.ic_launcher)
        val sender = Person.Builder().setName(context.getString(R.string.xm_log_notif_sender)).setIcon(icon).setKey(SHORTCUT).setBot(true).build()
        val me = Person.Builder().setName(context.getString(R.string.xm_log_notif_me)).build()
        val open = Intent(context, MainActivity::class.java).setAction(Intent.ACTION_VIEW).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching {
            ShortcutManagerCompat.pushDynamicShortcut(
                context,
                ShortcutInfoCompat.Builder(context, SHORTCUT)
                    .setShortLabel(title)
                    .setLongLived(true)
                    .setPerson(sender)
                    .setIcon(icon)
                    .setIntent(open)
                    .setLocusId(LocusIdCompat(SHORTCUT))
                    .build(),
            )
        }
        val style = NotificationCompat.MessagingStyle(me)
            .setConversationTitle(title)
            .setGroupConversation(false)
            .addMessage(text, System.currentTimeMillis(), sender)
        val builder = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_watch)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(style)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setShortcutId(SHORTCUT)
            .setLocusId(LocusIdCompat(SHORTCUT))
            .setContentIntent(PendingIntent.getActivity(context, 0, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setAutoCancel(false)
        if (withInput) {
            val reply = PendingIntent.getBroadcast(
                context, 0, Intent(context, MiPairingReceiver::class.java).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE, // RemoteInput fills the intent in
            )
            val input = RemoteInput.Builder(INPUT).setLabel(context.getString(R.string.xm_log_notif_input)).setAllowFreeFormInput(true).build()
            builder.addAction(
                NotificationCompat.Action.Builder(IconCompat.createWithResource(context, R.drawable.ic_watch), context.getString(R.string.xm_log_notif_action), reply)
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

    fun cancel(context: Context) {
        NotificationManagerCompat.from(context).cancel(ID)
        runCatching { ShortcutManagerCompat.removeDynamicShortcuts(context, listOf(SHORTCUT)) }
        runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, listOf(SHORTCUT)) }
    }
}

/** Takes the pairing code typed into [MiPairingNotification]. */
class MiPairingReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(MiPairingNotification.INPUT)?.toString().orEmpty()
        if (code.isBlank()) {
            // The phone sent the reply without a field to type into: the floating box, where allowed, takes the code.
            MiPairingOverlay.reopen(context)
            return
        }
        MiPairingNotification.show(context, context.getString(R.string.xm_log_notif_pairing), withInput = false)
        PhoneApp.container(context).miLog.pairingCode(code)
    }
}
