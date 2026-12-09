package com.fullskat.phone.xiaomi

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.ScreenshotApp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The auth key outlives leaving the setup screen, a new store (the app reopened) and Forget. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class XiaomiStoreTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val key = "00112233445566778899aabbccddeeff".unhex()

    @Test fun keysOutliveReopeningAndForget() {
        XiaomiStore(app).apply {
            draft = "0011 2233"
            remember("aa:bb:cc:dd:ee:ff", key)
        }
        XiaomiStore(app).apply {
            assertEquals("0011 2233", draft)
            assertArrayEquals(key, keyFor("AA:BB:CC:DD:EE:FF"))
            save("AA:BB:CC:DD:EE:FF", "Redmi Watch 6 1A2B", key)
            linked = true
        }
        XiaomiStore(app).apply {
            assertArrayEquals(key, watch!!.key)
            forget()
            assertNull(watch)
            assertEquals(false, linked)
            assertArrayEquals(key, keyFor("AA:BB:CC:DD:EE:FF"))
        }
    }
}
