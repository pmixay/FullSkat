package com.fullskat.watch.domain

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.FakeAndroidKeyStore
import com.fullskat.core.FullSkatCore
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.net.DeviceKind
import com.fullskat.core.net.JsonModels
import com.fullskat.core.speech.FallbackSpeech
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.watch.data.prefs.SettingsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Better transcription while the phone still loads its model: the watch must show that it hears, and that it stopped. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class AssistantTurnTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val core = FullSkatCore(app, DeviceKind.WATCH)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** The phone: takes the audio at once, says nothing until [model] is loaded, then a word for each loud frame. */
    private class SlowPhone : SpeechEngine {
        val model = CompletableDeferred<Unit>()
        override val loaded get() = true
        override suspend fun warmUp() = Unit
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = channelFlow {
            val received = audio.buffer(Channel.UNLIMITED).produceIn(this)
            model.await()
            send(ListenEvent.Ready)
            var words = ""
            for (pcm in received) if (pcm[0] != 0.toByte()) {
                words = "$words слово".trim()
                send(ListenEvent.Partial(words))
            }
            send(ListenEvent.Final(words))
        }
    }

    private object OwnModel : SpeechEngine {
        override val loaded get() = true
        override suspend fun warmUp() = Unit
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = flow { throw AssertionError("the phone was in time") }
    }

    private fun await(what: String, turn: AssistantTurn, ok: (TurnState) -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok(turn.state.value)) {
            assertTrue("$what: ${turn.state.value}", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(5)
        }
    }

    @After fun end() = scope.cancel()

    @Test
    fun aTapWhileThePhoneLoadsEndsTheRecordingAndLosesNothing() {
        FakeAndroidKeyStore.install()
        val dialog = runBlocking {
            core.session.save(
                JsonModels.session(
                    JSONObject("""{"token":"tok","server_name":"FullSkat","user":{"id":"u1","name":"u"},"device":{"id":"d1","kind":"watch","name":"W"},"model":"m","models":["m"]}"""),
                    firstSetupDefault = false,
                ),
            )
            core.sync.newDialog()
        }
        val phone = SlowPhone()
        var recorded = 0
        val turn = AssistantTurn(app, core, SettingsRepository(app, core.session), { FallbackSpeech(phone, OwnModel) }) {
            flow {
                while (true) {
                    val loud = recorded < 3
                    emit(AudioFrame(ByteArray(AudioCapture.FRAME_BYTES) { if (loud) 0x40 else 0 }, if (loud) 0.2f else 0.001f))
                    recorded++
                    delay(10)
                }
            }
        }
        turn.start(scope, dialog)
        await("the ring follows the voice", turn) { it is TurnState.Listening && it.level > 0.1f }
        await("three words were said", turn) { recorded > 4 }
        turn.finishListening()
        assertTrue("seen at once: ${turn.state.value}", (turn.state.value as TurnState.Listening).finishing)
        Thread.sleep(100)
        val atTap = recorded
        Thread.sleep(200)
        assertEquals("the microphone is closed", atTap, recorded)
        assertTrue((turn.state.value as TurnState.Listening).finishing)
        phone.model.complete(Unit)
        await("the question is asked", turn) { it !is TurnState.Listening }
        await("the turn ends (no server here)", turn) { !it.busy }
        assertEquals("слово слово слово", runBlocking { core.db.dao().messages(dialog) }.first().content)
    }
}
