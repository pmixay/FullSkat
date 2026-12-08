package com.fullskat.phone.ui.chat

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.phone.ScreenshotApp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class VoiceInputTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    /** Hears a word in every loud frame; says what it heard so far, and all of it at the end. */
    private class FakeEngine : SpeechEngine {
        var warmed = false
        override val loaded get() = warmed
        override suspend fun warmUp() { warmed = true }
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
            send(ListenEvent.Ready)
            val words = mutableListOf<String>()
            val capture = launch {
                audio.collect { pcm ->
                    if (pcm[0] != 0.toByte()) {
                        words += "слово"
                        send(ListenEvent.Partial(words.joinToString(" ")))
                    }
                }
            }
            val stopper = launch { stopSignal.first(); capture.cancel() }
            capture.join()
            stopper.cancel()
            send(ListenEvent.Final(words.joinToString(" ")))
        }
    }

    private class Events : VoiceInput.Listener {
        val partials = mutableListOf<String>()
        var final: String? = null
        var error: VoiceError? = null
        val levels = mutableListOf<Float>()
        override fun onPartial(text: String) { partials += text }
        override fun onFinal(text: String) { final = text }
        override fun onLevel(value: Float) { levels += value }
        override fun onError(error: VoiceError) { this.error = error }
    }

    private fun frame(loud: Boolean) = AudioFrame(
        ByteArray(AudioCapture.FRAME_BYTES) { if (loud) 0x40 else 0 },
        if (loud) 0.2f else 0.001f,
    )

    /** [loud] frames of speech, then quiet for ever, paced like a microphone (sped up). */
    private fun speech(loud: Int) = flow {
        repeat(loud) { emit(frame(true)); delay(2) }
        while (true) { emit(frame(false)); delay(2) }
    }

    private fun idleUntil(done: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!done() && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    @Test
    fun recognisesWithItsOwnEngineAndEndsAfterQuiet() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val engine = FakeEngine()
        val events = Events()
        val voice = VoiceInput(app, events) { engine }
        voice.start(speech(loud = 3))
        idleUntil { events.final != null || events.error != null }
        assertTrue("the model was loaded first", engine.warmed)
        assertEquals("слово слово слово", events.final)
        assertEquals(listOf("слово", "слово слово", "слово слово слово"), events.partials)
        assertTrue(events.levels.any { it > 0.9f })
    }

    @Test
    fun nothingHeard() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Events()
        val voice = VoiceInput(app, events) { FakeEngine() }
        voice.start(speech(loud = 0))
        idleUntil { events.final != null || events.error != null }
        assertEquals(VoiceError.NOTHING_HEARD, events.error)
    }

    @Test
    fun stopKeepsWhatWasHeard() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Events()
        val voice = VoiceInput(app, events) { FakeEngine() }
        voice.start(flow { emit(frame(true)); while (true) { emit(frame(true)); delay(20) } })
        idleUntil { events.partials.isNotEmpty() }
        voice.stop()
        idleUntil { events.final != null }
        assertTrue(events.final!!.startsWith("слово"))
    }

    @Test
    fun noMicrophonePermission() {
        shadowOf(app).denyPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Events()
        VoiceInput(app, events) { FakeEngine() }.start(speech(loud = 1))
        assertEquals(VoiceError.NO_PERMISSION, events.error)
    }

    @Test
    fun levelMeter() {
        assertEquals(0f, VoiceInput.level(0f))
        assertEquals(1f, VoiceInput.level(0.5f))
        assertTrue(VoiceInput.level(0.03f) in 0.3f..0.7f)
    }
}
