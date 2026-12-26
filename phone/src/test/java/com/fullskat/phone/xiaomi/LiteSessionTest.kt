package com.fullskat.phone.xiaomi

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.MessageStatus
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
import kotlinx.coroutines.withContext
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

    /** Hears [words] in any sound, after saying [partials] one by one. */
    private class Engine(val words: String, val partials: List<String> = emptyList()) : SpeechEngine {
        override val loaded get() = true
        override suspend fun warmUp() = Unit
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = flow {
            partials.forEach { emit(ListenEvent.Partial(it)); withContext(Dispatchers.Default) { delay(300) } } // real time, not the main thread's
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

    private fun session(words: String, partials: List<String> = emptyList()): LiteSession {
        val frames = flow { while (true) { emit(AudioFrame(ByteArray(AudioCapture.FRAME_BYTES) { 1 }, 0.001f)); delay(1) } }
        val mic = HeadsetMic(app, NoCalls, Headset, { true }, { l -> VoiceInput(app, l) { Engine(words, partials) } }, { frames }, { true }, settleMs = 0)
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
        assertEquals("the watch is told when it may speak and when recording ended", listOf("ready", "ended", "heard"), types())
        assertEquals("" to "", sent.last { it.getString("t") == "heard" }.let { it.getString("d") to it.getString("x") })
        assertEquals("no blank dialog is left", before, dialogs().size)

        sent.clear()
        runBlocking { session("какая погода").onMessage(JSONObject("""{"t":"listen","d":""}""")) }
        await("the words") { "heard" in types() }
        assertEquals("the id comes before the words", listOf("ready", "ended", "opened", "heard"), types().take(4))
        val id = sent.first { it.getString("t") == "opened" }.getString("d")
        val heard = sent.first { it.getString("t") == "heard" }
        assertEquals(listOf(id, "какая погода", true), listOf(heard.getString("d"), heard.getString("x"), heard.getBoolean("final")))
        assertEquals(before + 1, dialogs().size)
    }

    @Test
    fun aLongDictationSendsOnlyTheNewWords() {
        val said = "Расскажи подробно " + "как приготовить борщ ".repeat(30).trim()
        val partials = listOf(said.take(20), said.take(300), said.take(310) + "другое")
        fun heard(v: Int): List<JSONObject> {
            sent.clear()
            runBlocking { session("", partials).onMessage(JSONObject().put("t", "listen").put("d", "").put("v", v)) }
            await("the end") { sent.any { it.optString("t") == "heard" && it.getBoolean("final") } }
            return sent.filter { it.getString("t") == "heard" && !it.getBoolean("final") }
        }
        val pieces = heard(2)
        assertEquals(listOf(0, 20, 300), pieces.map { it.getInt("at") })
        assertEquals(partials.last(), pieces.fold("") { have, m -> have.take(m.getInt("at")) + m.getString("x") })
        assertEquals("an older watch app shows the last words", partials.map { it.takeLast(200) }, heard(1).map { it.getString("x") })
    }

    @Test
    fun thePhoneStaysAwakeWhileItListens() {
        fun held() = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()?.isHeld
        runBlocking { session("").onMessage(JSONObject("""{"t":"listen","d":""}""")) }
        assertEquals("awake from the first moment, before the sound is open", true, held())
        await("the empty result") { "heard" in types() }
        await("asleep again") { held() == false }
    }

    @Test
    fun aRefusedMicrophoneIsSaidAtOnce() {
        val mic = HeadsetMic(app, NoCalls, Headset, { true }, { l -> VoiceInput(app, l) { Engine("слова") } }, { emptyFlow() }, { true }, refused = { true })
        LiteSession(container, { sent += it; true }, mic, container.xiaomi.store, "AA:BB:CC:DD:EE:01", scope, keyboard = keyboard, signedIn = { true }) {}
            .let { runBlocking { it.onMessage(JSONObject("""{"t":"listen","d":""}""")) } }
        await("the reason") { "error" in types() }
        assertEquals(app.getString(com.fullskat.phone.R.string.lite_mic_background), sent.last().getString("x"))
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

    /** A long answer with marks that disappear once they close, a code block and emoji. */
    private val long = (1..400).joinToString("\n\n") { "**Пункт $it.** Текст 🙂 с `кодом` и [ссылкой](https://example.com/$it)." } + "\n```c\nint a;\n```\nКонец"

    /** What the watch makes of `delta` and `done` (chat.ux, setAnswer). */
    private fun shownOnWatch(from: List<JSONObject>): String = from.filter { it.getString("t") == "delta" || it.getString("t") == "done" }
        .fold("") { have, m -> have.take(m.getInt("at")).also { assertEquals(m.getInt("at"), it.length) } + m.getString("x") }

    @Test
    fun aLongAnswerArrivesInPiecesAndNothingIsLost() {
        val d = runBlocking { container.core.sync.newDialog() }
        val full = com.fullskat.phone.ui.plainText(long, app.getString(com.fullskat.phone.R.string.preview_figure), app.getString(com.fullskat.phone.R.string.preview_code))
        assertTrue(full.length > LiteSession.LIVE + LiteSession.MORE)
        container.turns.show(d, Turn.Waiting("a1"))
        val s = session("")
        runBlocking { s.onMessage(JSONObject().put("t", "open").put("d", d).put("v", 2)) }
        for (end in listOf(5, 60, 700, 3_000, 20_000)) {
            val before = sent.size
            container.turns.show(d, Turn.Answering("a1", long.take(end), "Думаю"))
            await("a delta for $end") { sent.size > before }
            Thread.sleep(LiteSession.DELTA_EVERY_MS)
        }
        assertTrue("only what changed travels", sent.last().getInt("at") > 1_000)
        assertEquals("the thinking is said once", 1, sent.count { it.has("th") })
        runBlocking { container.core.db.dao().upsertMessage(MessageEntity(id = "a1", dialogId = d, role = Roles.ASSISTANT, createdAt = 1, content = long, thinking = "Думаю")) }
        container.turns.stopAll()
        await("the end of the answer") { "done" in types() }
        var x = shownOnWatch(sent)
        assertTrue("${x.length}", x.length in LiteSession.LIVE / 2..LiteSession.LIVE && full.startsWith(x))
        assertEquals(full.length, sent.last().getInt("n"))
        assertEquals("a1", sent.last().getString("i"))

        fun more() {
            runBlocking { s.onMessage(JSONObject().put("t", "more").put("d", d).put("i", "a1").put("at", x.length).put("v", 2)) }
            val m = sent.last()
            assertEquals(listOf("more", "a1", x.length, full.length), listOf(m.getString("t"), m.getString("i"), m.getInt("at"), m.getInt("n")))
            assertTrue(m.getString("x").isNotEmpty() && m.getString("x").length <= LiteSession.MORE)
            x += m.getString("x")
        }
        while (x.length < full.length) more()
        assertEquals(full, x)

        // Opened again: the first piece, and the newest message's next one by itself.
        sent.clear()
        runBlocking { s.onMessage(JSONObject().put("t", "open").put("d", d).put("v", 2)) }
        assertEquals(listOf("messages", "more"), types())
        val item = sent[0].getJSONArray("items").getJSONObject(0)
        assertEquals("a1" to full.length, item.getString("i") to item.getInt("n"))
        assertEquals(item.getString("x").length, sent[1].getInt("at"))
        assertTrue(item.getString("x").length <= LiteSession.PART && full.startsWith(item.getString("x") + sent[1].getString("x")))

        // A message that is gone: the watch hears it, so its button goes.
        runBlocking { s.onMessage(JSONObject().put("t", "more").put("d", d).put("i", "gone").put("at", 9).put("v", 2)) }
        assertEquals("" to 0, sent.last().getString("x") to sent.last().getInt("n"))
    }

    /**
     * The phone saves an answer while it arrives. The watch takes the last message of a reopened dialog for complete when
     * it is an answer, so that half must not be among the messages: its rest would never be shown.
     */
    @Test
    fun aDialogReopenedWhileTheAnswerArrivesGetsAllOfIt() {
        val d = runBlocking { container.core.sync.newDialog() }
        fun save(text: String, status: String) = runBlocking { container.core.db.dao().upsertMessage(MessageEntity(id = "a1", dialogId = d, role = Roles.ASSISTANT, createdAt = 2, content = text, status = status)) }
        runBlocking { container.core.db.dao().upsertMessage(MessageEntity(id = "q1", dialogId = d, role = Roles.USER, createdAt = 1, content = "Вопрос")) }
        val s = session("")
        fun open() = runBlocking { s.onMessage(JSONObject().put("t", "open").put("d", d).put("v", 2)) }
        val half = "Первая половина ответа"
        save(half, MessageStatus.STREAMING)
        container.turns.show(d, Turn.Answering("a1", half, ""))
        open()
        await("the answer so far") { "delta" in types() }

        sent.clear() // the watch closed the app and it is opened again
        open()
        val items = sent.first { it.getString("t") == "messages" }.getJSONArray("items")
        assertEquals("only the question", listOf("u"), List(items.length()) { items.getJSONObject(it).getString("r") })
        Thread.sleep(LiteSession.DELTA_EVERY_MS)
        val full = "$half и вторая"
        container.turns.show(d, Turn.Answering("a1", full, ""))
        await("the next words") { "delta" in types() }
        save(full, MessageStatus.DONE)
        container.turns.stopAll()
        await("the end of the answer") { "done" in types() }
        assertEquals(full, shownOnWatch(sent))

        sent.clear()
        open()
        assertEquals("complete, it is a message like any other", full, sent.first().getJSONArray("items").getJSONObject(1).getString("x"))
    }

    /** A FullSkat Lite from before the pieces shows `x` as the whole text. */
    @Test
    fun anOlderWatchAppGetsWholeTextsCutShort() {
        val d = runBlocking { container.core.sync.newDialog() }
        runBlocking { container.core.db.dao().upsertMessage(MessageEntity(id = "a1", dialogId = d, role = Roles.ASSISTANT, createdAt = 1, content = long)) }
        runBlocking { session("").onMessage(JSONObject().put("t", "open").put("d", d)) }
        assertEquals(listOf("messages"), types())
        val x = sent[0].getJSONArray("items").getJSONObject(0).getString("x")
        assertTrue(x.length <= LiteSession.PART && x.endsWith("…"))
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
