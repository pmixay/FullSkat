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
import kotlinx.coroutines.CompletableDeferred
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
        /** The model loads until this completes: seconds on a phone. */
        var load = CompletableDeferred(Unit)
        override val loaded get() = warmed
        override suspend fun warmUp() { load.await(); warmed = true }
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
        var recognising = 0
        override fun onRecognising() { recognising++ }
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

    /** The microphone does not wait for the model: the level moves, and a tap ends the recording, while it still loads. */
    @Test
    fun aTapWhileTheModelLoadsEndsTheRecordingAndLosesNothing() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val engine = FakeEngine().apply { load = CompletableDeferred() }
        val events = Events()
        val voice = VoiceInput(app, events) { engine }
        var sent = 0
        voice.start(flow { repeat(4) { emit(frame(true)); sent++; delay(2) }; while (true) { emit(frame(false)); sent++; delay(2) } })
        idleUntil { sent >= 6 }
        assertTrue("the level is shown", events.levels.any { it > 0.9f })
        voice.stop()
        idleUntil { events.recognising > 0 }
        assertEquals("the user sees that recording ended", 1, events.recognising)
        assertEquals("nothing is recognised yet", null, events.final)
        val recorded = sent
        engine.load.complete(Unit)
        idleUntil { events.final != null || events.error != null }
        assertEquals("слово слово слово слово", events.final)
        assertEquals("the microphone was closed at the tap", recorded, sent)
    }

    /** Quiet after speech ends the recording by itself, also while the model still loads. */
    @Test
    fun quietWhileTheModelLoadsEndsTheRecording() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val engine = FakeEngine().apply { load = CompletableDeferred() }
        val events = Events()
        VoiceInput(app, events) { engine }.start(speech(loud = 3))
        idleUntil { events.recognising > 0 }
        assertEquals(1, events.recognising)
        engine.load.complete(Unit)
        idleUntil { events.final != null || events.error != null }
        assertEquals("слово слово слово", events.final)
    }

    /** The phone's mic button: nothing shown while recording, all of it recognised once stop is tapped. */
    @Test
    fun recordModeRecognisesTheWholeRecordingAfterStop() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val engine = FakeEngine()
        val events = Events()
        val voice = VoiceInput(app, events) { engine }
        var sent = 0
        voice.start(flow { repeat(4) { emit(frame(true)); sent++; delay(2) }; while (true) { emit(frame(false)); sent++; delay(2) } }, VoiceInput.Mode.RECORD)
        // 2.5 s of quiet after words (25 frames) does not end a recording.
        idleUntil { sent > 60 }
        assertEquals(null, events.final)
        assertEquals(0, events.recognising)
        assertTrue(events.partials.isEmpty())
        voice.stop()
        idleUntil { events.final != null || events.error != null }
        assertEquals(1, events.recognising)
        assertEquals("слово слово слово слово", events.final)
        assertTrue(events.partials.isEmpty())
        assertTrue(engine.warmed)
    }

    /** 15 s after the voice was last heard, the recording ends by itself and is recognised. */
    @Test
    fun recordModeEndsAfterQuietAndRecognises() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Events()
        VoiceInput(app, events) { FakeEngine() }.start(speech(loud = 2), VoiceInput.Mode.RECORD)
        idleUntil { events.final != null || events.error != null }
        assertEquals("слово слово", events.final)
    }

    /** 15 s with nothing heard: it gives up without recognising. */
    @Test
    fun recordModeTimesOutWithNothingHeard() {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val events = Events()
        var sent = 0
        VoiceInput(app, events) { FakeEngine() }.start(flow { while (true) { emit(frame(false)); sent++; delay(1) } }, VoiceInput.Mode.RECORD)
        idleUntil { events.final != null || events.error != null }
        assertEquals(VoiceError.NOTHING_HEARD, events.error)
        assertEquals(0, events.recognising)
        assertTrue("about ${VoiceInput.RECORD_QUIET_MS / AudioCapture.FRAME_MS} frames, got $sent", sent in 145..170)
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
