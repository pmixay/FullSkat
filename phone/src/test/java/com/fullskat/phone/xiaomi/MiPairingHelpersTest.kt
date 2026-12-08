package com.fullskat.phone.xiaomi

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Looper
import android.view.WindowManager
import androidx.core.app.NotificationCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.ScreenshotApp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSettings
import org.robolectric.shadows.ShadowWindowManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class MiPairingHelpersTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun notificationIsAConversationWithAReplyField() {
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        MiPairingNotification.show(app)
        val posted = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.single()
        assertEquals(Notification.CATEGORY_MESSAGE, posted.category)
        assertEquals("adb_pairing", posted.shortcutId)
        assertNotNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(posted))
        val reply = posted.actions.single()
        assertEquals("code", reply.remoteInputs.single().resultKey)
        assertTrue(reply.remoteInputs.single().allowFreeFormInput)
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(app).any { it.id == "adb_pairing" })

        MiPairingNotification.cancel(app)
        assertTrue(shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications.isEmpty())
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(app).none { it.id == "adb_pairing" })
    }

    private fun overlays() = Shadow.extract<ShadowWindowManagerImpl>(app.getSystemService(WindowManager::class.java)).views
        .count { (it.layoutParams as? WindowManager.LayoutParams)?.type == WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY }

    @Test
    fun floatingBoxFollowsThePairing() {
        val waiting = MiFitnessLog.State(phase = MiFitnessLog.Phase.NEEDS_PAIRING)
        ShadowSettings.setCanDrawOverlays(false)
        MiPairingOverlay.update(app, waiting)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, overlays())

        ShadowSettings.setCanDrawOverlays(true)
        MiPairingOverlay.update(app, waiting)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlays())
        MiPairingOverlay.update(app, waiting.copy(phase = MiFitnessLog.Phase.PAIRING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, overlays())

        MiPairingOverlay.update(app, MiFitnessLog.State(phase = MiFitnessLog.Phase.READING))
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, overlays())
    }
}
