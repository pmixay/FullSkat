package com.fullskat.phone.xiaomi

import android.Manifest
import android.app.Application
import android.app.Notification
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.ScreenshotApp
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** When the watch link's service starts, and what it does when Android refuses it the microphone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class LiteBridgeServiceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val bridge = PhoneApp.container(app).xiaomi

    /** Android's rule for a service started from the background: no microphone type. */
    class Service : LiteBridgeService() {
        val types = mutableListOf<Int>()
        override fun enterForeground(n: Notification, types: Int) {
            if (background && types and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE != 0) throw SecurityException("not in the foreground")
            this.types += types
            super.enterForeground(n, types)
        }
    }

    private fun started(): String? = shadowOf(app).nextStartedService?.component?.className

    @Before
    fun setUp() {
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.RECORD_AUDIO)
        bridge.store.save("AA:BB:CC:DD:EE:01", "Redmi Watch 6 1234", ByteArray(16) { 1 })
        background = false
    }

    @After
    fun tearDown() {
        bridge.stop()
        bridge.store.forget()
        bridge.micRefused.value = false
    }

    @Test
    fun openingTheAppStartsTheLink() {
        PhoneApp.container(app).onForeground()
        assertEquals(LiteBridgeService::class.java.name, started())
    }

    @Test
    fun aRestartedPhoneAndAnUpdatedAppStartTheLink() {
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            app.sendBroadcast(Intent(action).setPackage(app.packageName))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(action, LiteBridgeService::class.java.name, started())
        }
    }

    @Test
    fun nothingStartsWithoutAWatchOrBluetooth() {
        shadowOf(app).denyPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        LiteBridgeService.resume(app)
        assertNull(started())
        shadowOf(app).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        bridge.store.forget()
        LiteBridgeService.resume(app)
        assertNull(started())
    }

    @Test
    fun aRefusedMicrophoneComesBackWhenTheAppIsOpened() {
        background = true
        val service = Robolectric.buildService(Service::class.java).create()
        service.get().onStartCommand(Intent(), 0, 1)
        assertEquals("the link runs without the microphone", listOf(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE), service.get().types)
        assertTrue(bridge.micRefused.value)
        assertTrue(bridge.running)

        background = false // the app is on screen now
        service.get().onStartCommand(Intent(), 0, 2)
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE, service.get().types.last())
        assertFalse(bridge.micRefused.value)

        // Android starts it again in the background (the watch came near): the microphone it has is kept.
        background = true
        service.get().onStartCommand(Intent(), 0, 3)
        assertFalse(bridge.micRefused.value)
        assertEquals("nothing was taken away", 2, service.get().types.size)
        service.destroy()
    }

    private companion object {
        @Volatile var background = false
    }
}
