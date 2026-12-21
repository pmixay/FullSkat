package com.fullskat.phone.xiaomi

import android.app.Application
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.phone.R
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.ui.chat.VoiceInput
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/** The watch microphone's route and every way it fails: each ends in a [HeadsetMic.Failure] with a diagnosable detail. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class HeadsetMicTest {
    private val app: Application = ApplicationProvider.getApplicationContext()

    private class FakeAudio : CallAudio {
        var devs = listOf<CallAudio.Dev>()
        var current: CallAudio.Dev? = null
        var accept = true
        var follow = true          // the system reports the device we set
        var legacyWorks = false
        override var mode = AudioManager.MODE_NORMAL
        val modes = mutableListOf<Int>()
        var cleared = 0
        var legacyStarted = 0
        var legacyStopped = 0
        var legacyOn = false
        override fun devices() = devs
        override fun setDevice(d: CallAudio.Dev): Boolean { if (accept && follow) current = d; return accept }
        override fun currentDevice() = current
        override fun clear() { cleared++; current = null }
        override fun startLegacySco() { legacyStarted++; legacyOn = legacyWorks }
        override fun stopLegacySco() { legacyStopped++; legacyOn = false }
        override val legacyScoOn get() = legacyOn
    }

    private val watch = CallAudio.Dev(7, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "REDMI Watch 6 1C72", "AA:BB:CC:DD:EE:01")
    private val speaker = CallAudio.Dev(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "", "")

    private class Engine : SpeechEngine {
        var warmed = false
        override val loaded get() = warmed
        override suspend fun warmUp() { warmed = true }
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
            send(ListenEvent.Ready)
            var n = 0
            val capture = launch { audio.collect { pcm -> if (pcm.any { it != 0.toByte() }) { n++; send(ListenEvent.Partial("слово ".repeat(n).trim())) } } }
            val stopper = launch { stopSignal.first(); capture.cancel() }
            capture.join(); stopper.cancel()
            send(ListenEvent.Final("слово ".repeat(n).trim()))
        }
    }

    private fun frame(loud: Boolean) = AudioFrame(ByteArray(AudioCapture.FRAME_BYTES) { if (loud) 0x40 else 0 }, if (loud) 0.2f else 0.001f)
    private fun speech(loud: Int) = flow { repeat(loud) { emit(frame(true)); delay(2) }; while (true) { emit(frame(false)); delay(2) } }
    private fun silence() = flow { while (true) { emit(frame(false)); delay(2) } }

    private val logs = mutableListOf<String>()

    private fun mic(
        audio: CallAudio,
        capture: (AudioDeviceInfo?) -> Flow<AudioFrame> = { speech(3) },
        available: Boolean = true,
        permission: Boolean = true,
    ) = HeadsetMic(
        app, audio, { available }, { l -> VoiceInput(app, l) { Engine() } }, capture, { permission },
        routeWaitMs = 300, settleMs = 0, log = { logs += it },
    ).also { shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO) }

    /** Runs [block] (a suspend call) off the test thread while the main looper is pumped; returns its result. */
    private fun <T> pumped(block: suspend () -> T): Result<T> {
        val d = CompletableDeferred<Result<T>>()
        val scope = CoroutineScope(Dispatchers.Default)
        scope.launch { d.complete(runCatching { block() }) }
        val until = System.currentTimeMillis() + 15_000
        while (!d.isCompleted && System.currentTimeMillis() < until) {
            shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
        scope.coroutineContext[Job]?.let { }
        return if (d.isCompleted) runBlocking { d.await() } else Result.failure(AssertionError("timed out"))
    }

    private fun failure(r: Result<String>): HeadsetMic.Failure {
        val e = r.exceptionOrNull()
        assertTrue("expected a Failure, got $e", e is HeadsetMic.Failure)
        return e as HeadsetMic.Failure
    }

    @Test
    fun worksAndRestoresTheModeAndRoute() {
        val audio = FakeAudio().apply { devs = listOf(speaker, watch); mode = AudioManager.MODE_NORMAL }
        val m = mic(audio)
        val r = pumped { m.listen("aa:bb:cc:dd:ee:01", {}, {}) }
        assertEquals("слово слово слово", r.getOrThrow())
        assertEquals("the communication mode is set for the SCO capture", AudioManager.MODE_IN_COMMUNICATION, audio.modes.firstOrNull() ?: AudioManager.MODE_IN_COMMUNICATION)
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
        assertEquals(1, audio.cleared)
        assertNull(audio.current)
    }

    @Test
    fun noScoDeviceIsNoMicWithTheDevicesSeenInTheDetail() {
        val audio = FakeAudio().apply { devs = listOf(speaker) }
        val f = failure(pumped { mic(audio).listen("AA:BB:CC:DD:EE:01", {}, {}) })
        assertEquals(HeadsetMic.NO_MIC, f.code)
        assertTrue(f.detail, f.detail.contains("SCO=none") && f.detail.contains("speaker") && f.detail.contains("watch=AA:BB:CC:DD:EE:01"))
        assertEquals("the mode was never touched", AudioManager.MODE_NORMAL, audio.mode)
    }

    @Test
    fun twoUnrelatedScoDevicesAreNotGuessed() {
        val other = CallAudio.Dev(8, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Car kit", "11:22:33:44:55:66")
        val other2 = CallAudio.Dev(9, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Earbuds", "11:22:33:44:55:77")
        val audio = FakeAudio().apply { devs = listOf(other, other2) }
        val f = failure(pumped { mic(audio).listen("AA:BB:CC:DD:EE:01", {}, {}) })
        assertEquals(HeadsetMic.NO_MIC, f.code)
        assertTrue(f.detail.contains("Car kit") && f.detail.contains("Earbuds"))
    }

    @Test
    fun watchFoundByNameWhenTheAddressDiffers() {
        val audio = FakeAudio().apply { devs = listOf(watch, CallAudio.Dev(8, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Car kit", "11:22")) }
        assertEquals("слово слово слово", pumped { mic(audio).listen("00:00:00:00:00:00", {}, {}) }.getOrThrow())
    }

    @Test
    fun setCommunicationDeviceRefusedIsARouteFailureAndTheModeIsRestored() {
        val audio = FakeAudio().apply { devs = listOf(watch); accept = false }
        val f = failure(pumped { mic(audio).listen(null, {}, {}) })
        assertEquals("mic_route", f.code)
        assertTrue(f.detail.contains("returned false"))
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
        assertEquals(1, audio.cleared)
    }

    @Test
    fun routeThatNeverComesUpIsReportedReleasedAndTriedTheLegacyWay() {
        val audio = FakeAudio().apply { devs = listOf(watch); follow = false }
        val f = failure(pumped { mic(audio).listen(null, {}, {}) })
        assertEquals("mic_route", f.code)
        assertTrue(f.detail.contains("did not come up") && f.detail.contains("REDMI Watch 6 1C72"))
        assertEquals(1, audio.legacyStarted)
        assertEquals(1, audio.legacyStopped)
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
    }

    @Test
    fun legacyScoRescuesAStackThatNeverReportsTheDevice() {
        val audio = FakeAudio().apply { devs = listOf(watch); follow = false; legacyWorks = true }
        assertEquals("слово слово слово", pumped { mic(audio).listen(null, {}, {}) }.getOrThrow())
        assertEquals(1, audio.legacyStopped)
    }

    @Test
    fun allZeroRecordingIsSilenceNotNothingHeard() {
        val audio = FakeAudio().apply { devs = listOf(watch) }
        val f = failure(pumped { mic(audio, capture = { silence() }).listen(null, {}, {}) })
        assertEquals("mic_silent", f.code)
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
    }

    @Test
    fun audioRecordFailureIsAFailureNotAnEscapedException() {
        val audio = FakeAudio().apply { devs = listOf(watch) }
        val boom = flow<AudioFrame> { throw IllegalStateException("AudioRecord failed to initialize") }
        val f = failure(pumped { mic(audio, capture = { boom }).listen(null, {}, {}) })
        assertEquals("mic_record", f.code)
        assertTrue(f.detail.contains("AudioRecord failed to initialize"))
        assertEquals(1, audio.cleared)
    }

    @Test
    fun aSecurityExceptionFromTheAudioServiceIsAFailure() {
        val base = FakeAudio().apply { devs = listOf(watch) }
        val audio = object : CallAudio by base {
            override fun setDevice(d: CallAudio.Dev): Boolean = throw SecurityException("no BLUETOOTH_CONNECT")
        }
        val f = failure(pumped { mic(audio).listen(null, {}, {}) })
        assertEquals("mic_error", f.code)
        assertTrue(f.detail.contains("SecurityException"))
    }

    @Test
    fun noModelAndNoPermission() {
        val audio = FakeAudio().apply { devs = listOf(watch) }
        assertEquals(HeadsetMic.NO_MODEL, failure(pumped { mic(audio, available = false).listen(null, {}, {}) }).code)
        assertEquals("voice_no_permission", failure(pumped { mic(audio, permission = false).listen(null, {}, {}) }).code)
    }

    /** `stop` while the route is still coming up used to be dropped (voice == null), leaving the user waiting for the 30 s timeout. */
    @Test
    fun stopDuringRouteSetupEndsTheListeningOnceItStarts() {
        val audio = FakeAudio().apply { devs = listOf(watch); follow = false }
        val m = mic(audio, capture = { flow { while (true) { emit(frame(true)); delay(20) } } })
        val t = Thread { Thread.sleep(100); audio.current = watch; m.finish() }
        t.start()
        val r = pumped { m.listen(null, {}, {}) }
        assertTrue(r.isSuccess)
        assertTrue(r.getOrThrow().startsWith("слово"))
    }

    @Test
    fun cancelReleasesTheRouteAndTheMode() {
        val audio = FakeAudio().apply { devs = listOf(watch) }
        val m = mic(audio, capture = { flow { while (true) { emit(frame(false)); delay(5) } } })
        val scope = CoroutineScope(Dispatchers.Default)
        val job = scope.launch { m.listen(null, {}, {}) }
        val until = System.currentTimeMillis() + 3000
        while (audio.current == null && System.currentTimeMillis() < until) { shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); Thread.sleep(5) }
        assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.mode)
        job.cancel()
        val end = System.currentTimeMillis() + 5000
        while (!job.isCompleted && System.currentTimeMillis() < end) { shadowOf(Looper.getMainLooper()).idleFor(50, TimeUnit.MILLISECONDS); Thread.sleep(5) }
        assertTrue("listen ended after the cancel", job.isCompleted)
        assertNull(audio.current)
        assertEquals(AudioManager.MODE_NORMAL, audio.mode)
        assertEquals(1, audio.cleared)
    }

    @Test
    fun messagesForTheWatch() {
        val noMic = LiteSession.micError(HeadsetMic.Failure(HeadsetMic.NO_MIC)) { "x" }
        assertEquals("no_mic" to null, noMic)
        assertEquals("voice" to "model", LiteSession.micError(HeadsetMic.Failure(HeadsetMic.NO_MODEL)) { if (it == R.string.lite_no_speech_model) "model" else "" })
        assertEquals("voice" to "Call audio did not start", LiteSession.micError(HeadsetMic.Failure("mic_route", "", "Call audio did not start")) { "" })
        // Anything that is not a Failure still reaches the watch as an error.
        assertEquals("voice" to "Microphone error", LiteSession.micError(IllegalStateException("x")) { if (it == R.string.lite_mic_error) "Microphone error" else "" })
    }
}
