package com.fullskat.phone.xiaomi

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.Roles
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.chat.Turn
import com.fullskat.phone.keyboard.BoardLink
import com.fullskat.phone.keyboard.BoardRadio
import com.fullskat.phone.keyboard.BoardStatus
import com.fullskat.phone.keyboard.CodeKeyboard
import com.fullskat.phone.keyboard.FakeComputer
import com.fullskat.phone.keyboard.KeyboardStore
import com.fullskat.phone.ui.chat.VoiceInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/** What the phone answers FullSkat Lite, without a watch: the messages it sends are collected in [sent]. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class LiteSessionTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val container = PhoneApp.container(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val sent = CopyOnWriteArrayList<JSONObject>()

    /** Hears [words] in any sound. */
    private class Engine(val words: String) : SpeechEngine {
        override val loaded get() = true
        override suspend fun warmUp() = Unit
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = flow {
            audio.collect { }
            emit(ListenEvent.Final(words))
        }
    }

    private object Headset : WatchHeadset {
        override suspend fun find(address: String?): String? = null
        override val voiceSupported = true
        override fun startVoice() = true
        override fun stopVoice() = Unit
        override val audioOn = true
        override fun release() = Unit
    }

    private object NoCalls : CallAudio {
        override var mode = 0
        override fun devices() = emptyList<CallAudio.Dev>()
        override fun setDevice(d: CallAudio.Dev) = false
        override fun currentDevice(): CallAudio.Dev? = null
        override fun clear() = Unit
        override fun startLegacySco() = Unit
        override fun stopLegacySco() = Unit
        override val legacyScoOn = false
    }

    /** A board that types everything at once: [keys] is what it got. */
    private class Board : BoardRadio, BoardLink {
        val keys = java.io.ByteArrayOutputStream()
        var plugged = true
        private var job = 0
        override val status = MutableStateFlow<BoardStatus?>(now())
        override val chunk = 244
        private fun now() = BoardStatus(1, plugged, false, false, job, BoardStatus.Stop.NONE, keys.size() / 2L, keys.size() / 2L, 40_960, 1)
        override suspend fun refresh() = now().also { status.value = it }
        override suspend fun control(data: ByteArray) { if (data[0].toInt() == 1) { keys.reset(); job++ } }
        override suspend fun keys(data: ByteArray) { keys.write(data); status.value = now() }
        override fun close() = Unit
        override fun scan() = emptyFlow<KeyboardStore.Board>()
        override suspend fun connect(address: String, pair: Boolean): BoardLink = this
        override fun unpair(address: String) = Unit
    }

    private val board = Board()
    private val keyboardStore = KeyboardStore(app)
    private val keyboard = CodeKeyboard(keyboardStore, board, scope)

    private fun session(words: String): LiteSession {
        val frames = flow { while (true) { emit(AudioFrame(ByteArray(AudioCapture.FRAME_BYTES) { 1 }, 0.001f)); delay(1) } }
        val mic = HeadsetMic(app, NoCalls, Headset, { true }, { l -> VoiceInput(app, l) { Engine(words) } }, { frames }, { true }, settleMs = 0)
        return LiteSession(container, { sent += it; true }, mic, container.xiaomi.store, "AA:BB:CC:DD:EE:01", scope, keyboard = keyboard, signedIn = { true }) {}
    }

    private fun await(what: String, ok: () -> Boolean) {
        val until = System.currentTimeMillis() + 10_000
        while (!ok()) {
            assertTrue("$what; sent: $sent", System.currentTimeMillis() < until)
            shadowOf(Looper.getMainLooper()).idleFor(20, TimeUnit.MILLISECONDS)
            Thread.sleep(5)
        }
    }

    private fun types() = sent.map { it.getString("t") }.filter { it != "level" }
    private fun dialogs() = runBlocking { container.core.db.dao().observeDialogs().first() }

    @Before
    fun link() {
        shadowOf(app).grantPermissions(android.Manifest.permission.RECORD_AUDIO)
        container.xiaomi.store.linked = true
    }

    @After
    fun end() {
        container.turns.stopAll()
        scope.cancel()
    }

    @Test
    fun aNewDialogIsMadeOnlyWhenWordsWereHeard() {
        val before = dialogs().size
        runBlocking { session("").onMessage(JSONObject("""{"t":"listen","d":""}""")) }
        await("the empty result") { "heard" in types() }
        assertEquals(listOf("heard"), types())
        assertEquals("" to "", sent.last { it.getString("t") == "heard" }.let { it.getString("d") to it.getString("x") })
        assertEquals("no blank dialog is left", before, dialogs().size)

        sent.clear()
        runBlocking { session("какая погода").onMessage(JSONObject("""{"t":"listen","d":""}""")) }
        await("the words") { "heard" in types() }
        assertEquals("the id comes before the words", listOf("opened", "heard"), types().take(2))
        val id = sent.first { it.getString("t") == "opened" }.getString("d")
        val heard = sent.first { it.getString("t") == "heard" }
        assertEquals(listOf(id, "какая погода", true), listOf(heard.getString("d"), heard.getString("x"), heard.getBoolean("final")))
        assertEquals(before + 1, dialogs().size)
    }

    @Test
    fun anAnswerThatIsArrivingGoesOnAfterTheLinkReturns() {
        val d = runBlocking { container.core.sync.newDialog() }
        container.turns.show(d, Turn.Waiting("a1")) // asked before the link dropped
        val s = session("") // the new connection's session knows nothing of it
        runBlocking { s.onMessage(JSONObject().put("t", "open").put("d", d)) }
        assertEquals("messages", types().first())
        container.turns.show(d, Turn.Answering("a1", "Первые слова", ""))
        await("the answer so far") { "delta" in types() }
        assertEquals("Первые слова", sent.first { it.getString("t") == "delta" }.getString("x"))
        container.turns.stopAll() // the answer is complete
        await("the end of the answer") { "done" in types() }
        assertEquals("Первые слова", sent.last().getString("x"))

        // A question that failed on the phone is the phone's to show: nothing follows, and it is not dismissed there.
        sent.clear()
        container.turns.show(d, Turn.Failed(com.fullskat.phone.chat.ChatError.SERVER))
        runBlocking { s.onMessage(JSONObject().put("t", "open").put("d", d)) }
        assertEquals(listOf("messages"), types())
        assertTrue(container.turns.turns.value[d] is Turn.Failed)
        container.turns.dismiss(d)
    }

    @Test
    fun codeIsTypedOnTheComputer() {
        val d = runBlocking { container.core.sync.newDialog() }
        val dao = container.core.db.dao()
        runBlocking {
            dao.upsertMessage(MessageEntity(id = "a1", dialogId = d, role = Roles.ASSISTANT, createdAt = 1, content = "Run:\n```bash\nls -la\n```\n```figure\n{}\n```\n```c\nint a;\n```"))
        }
        val s = session("")
        val open = JSONObject().put("t", "open").put("d", d)
        runBlocking { s.onMessage(open) }
        fun item() = sent.last { it.getString("t") == "messages" }.getJSONArray("items").getJSONObject(0)
        assertEquals("no buttons without a board", false, item().has("k"))

        keyboardStore.setBoard(KeyboardStore.Board("AA:BB:CC:DD:EE:02", "FullSkat Keyboard"))
        runBlocking { s.onMessage(open) }
        assertEquals("a1" to 2, item().getString("i") to item().getInt("k"))

        fun type(n: Int): JSONObject {
            runBlocking { s.onMessage(JSONObject().put("t", "type").put("d", d).put("i", "a1").put("n", n)) }
            return sent.last().also { assertEquals("typed", it.getString("t")) }
        }
        assertTrue(type(1).isNull("x"))
        assertEquals("int a;", FakeComputer().play(board.keys.toByteArray()).toString())
        board.plugged = false
        assertEquals(app.getString(com.fullskat.core.R.string.kb_err_computer), type(0).getString("x"))
        assertEquals("a block that is not there", app.getString(com.fullskat.core.R.string.kb_err_nothing), type(5).getString("x"))
        keyboardStore.setBoard(null)
        assertEquals(app.getString(com.fullskat.core.R.string.kb_err_not_set_up), type(0).getString("x"))
    }
}
