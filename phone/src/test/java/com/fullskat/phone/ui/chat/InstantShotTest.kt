package com.fullskat.phone.ui.chat

import android.app.Application
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.camera.CameraPopupContent
import com.fullskat.phone.chat.Turn
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The camera's "send at once" mode: one photo, sent with the typed text by the shutter itself. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class InstantShotTest {
    @get:Rule val compose = createComposeRule()

    private val container = PhoneApp.container(ApplicationProvider.getApplicationContext<Application>())
    private val vm = ChatViewModel(container, "d1")
    private val photo = Uri.parse("content://photos/1")

    @After fun stop() = container.turns.stopAll()

    @Test fun `the photo goes with the typed text and the composer empties`() {
        vm.setText("What is this?")
        assertTrue(vm.sendCameraShot(photo))
        val turn = container.turns.turns.value["d1"] as Turn.Uploading
        assertEquals("What is this?", turn.draft.text)
        assertEquals(listOf(photo), turn.draft.images)
        assertEquals("", vm.input.text)
        assertTrue(vm.images.isEmpty())
    }

    @Test fun `the photo goes alone when nothing was typed`() {
        assertTrue(vm.sendCameraShot(photo))
        assertEquals(listOf(photo), (container.turns.turns.value["d1"] as Turn.Uploading).draft.images)
    }

    @Test fun `while the chat is busy the photo waits in the message`() {
        vm.setText("first")
        assertTrue(vm.sendCameraShot(photo))
        vm.setText("second")
        val next = Uri.parse("content://photos/2")
        assertFalse(vm.sendCameraShot(next))
        assertEquals("second", vm.input.text)
        assertEquals(listOf(next), vm.images.toList())
    }

    @Test fun `the shutter sends one photo only, and only in the mode`() {
        val shots = mutableStateListOf<Uri>()
        var instant by mutableStateOf(false)
        var pending by mutableStateOf(0)
        val taken = mutableListOf<Boolean>()
        compose.setContent {
            CameraPopupContent(shots, pending, 5, false, instant, { instant = it }, {}, { taken += it; pending++ }, {}) { Box(it) }
        }
        compose.onNodeWithContentDescription("Take a photo").performClick()
        compose.runOnIdle { pending = 0 }
        compose.onNodeWithContentDescription("Send at once").performClick()
        compose.onNodeWithContentDescription("Take a photo and send it").performClick()
        // Until that photo is saved and sent, a second tap takes no other.
        compose.onNodeWithContentDescription("Take a photo and send it").assertIsNotEnabled()
        assertEquals(listOf(false, true), taken)
        // A message that already has a photo collects more as usual, with the mode still on.
        compose.runOnIdle { pending = 0; shots += photo }
        compose.onNodeWithContentDescription("Take a photo").performClick()
        assertEquals(listOf(false, true, false), taken)
        shadowOf(Looper.getMainLooper()).idle()
    }
}
