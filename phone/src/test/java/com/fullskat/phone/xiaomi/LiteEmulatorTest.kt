package com.fullskat.phone.xiaomi

import android.Manifest
import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.FakeAndroidKeyStore
import com.fullskat.core.ServerEndpoint
import com.fullskat.core.audio.AudioCapture
import com.fullskat.core.audio.AudioFrame
import com.fullskat.core.speech.ListenEvent
import com.fullskat.core.speech.SpeechEngine
import com.fullskat.phone.BuildConfig
import com.fullskat.phone.PhoneApp
import com.fullskat.phone.ScreenshotApp
import com.fullskat.phone.ui.chat.VoiceInput
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * FullSkat Lite on the Vela emulator, asked by voice twice, against this app's own code: [LiteSession], [HeadsetMic],
 * [VoiceInput], GigaAM and the chat. Only the ends are stand-ins: HTTP for the Bluetooth link, a WAV file played at
 * its real pace for the watch's microphone, a scripted model behind the real server. The second question is asked
 * while the speech model still loads ([SLOW_LOAD_MS], as on a phone) and ended with a tap. It taps the emulator's
 * screen itself; screenshots and a timeline of every message go to phone/build/emulator.
 *
 *     (cd vela && node tools/emulator/vvd.js start &)            # see vela/tools/emulator/vvd.js for the set-up
 *     python3 tools/interop/fake_server.py 8765 <empty dir> &
 *     (cd vela && tools/emulator/run.sh --phone)
 *     ./gradlew :phone:testDebugUnitTest --rerun -Pemulator=<speech, 16 kHz mono .wav> -Pgigaam=<model dir> \
 *         -Pinterop=http://127.0.0.1:8765 --tests '*LiteEmulatorTest*'
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = ScreenshotApp::class)
class LiteEmulatorTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val container = PhoneApp.container(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val background = Executors.newCachedThreadPool()
    private val out = File("build/emulator").apply { mkdirs() }
    private val started = System.nanoTime()

    /** A message that passed: [at] in seconds, [up] from the watch. */
    private class Passed(val at: Double, val up: Boolean, val m: JSONObject) {
        val t: String get() = m.optString("t")
    }

    private val passed = CopyOnWriteArrayList<Passed>()
    private val timeline = CopyOnWriteArrayList<String>()
    private val toWatch = LinkedBlockingQueue<String>()

    private fun now() = (System.nanoTime() - started) / 1e9
    private fun note(line: String) {
        timeline += String.format(java.util.Locale.US, "%6.2f  %s", now(), line)
    }

    private fun pass(up: Boolean, m: JSONObject) {
        val p = Passed(now(), up, m)
        passed += p
        if (p.t != "level") note((if (up) "watch -> " else "  phone -> ") + m.toString().take(260))
    }

    private object Headset : WatchHeadset {
        override suspend fun find(address: String?): String? = null
        override val voiceSupported = true
        override var audioOn = false
        override fun startVoice() = true.also { audioOn = true }
        override fun stopVoice() { audioOn = false }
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

    /** The phone's recogniser, which until [readyAt] behaves as if it were still loading. */
    private inner class Loading(private val real: SpeechEngine) : SpeechEngine {
        @Volatile var readyAt = 0.0
        override val available get() = real.available
        override val loaded get() = now() >= readyAt && real.loaded
        override suspend fun warmUp() {
            while (now() < readyAt) delay(20)
            real.warmUp()
        }
        override fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent> = flow {
            warmUp()
            emitAll(real.listen(audio, stopSignal))
        }
    }

    /** The watch's microphone: a second of the call opening (exact zeros), [speech] at its real pace, then a quiet room. */
    private fun microphone(speech: ByteArray) = flow {
        val random = Random(1)
        val quiet = { ByteArray(AudioCapture.FRAME_BYTES) { if (it % 2 == 0) (random.nextInt(20) + 1).toByte() else 0 } }
        val begin = System.nanoTime()
        var n = 0
        while (true) {
            val at = (n - 10) * AudioCapture.FRAME_BYTES
            if (at == 0) note("microphone: speech begins")
            if (at in speech.size until speech.size + AudioCapture.FRAME_BYTES) note("microphone: speech ends")
            val pcm = when {
                at < 0 -> ByteArray(AudioCapture.FRAME_BYTES)
                at + AudioCapture.FRAME_BYTES <= speech.size -> speech.copyOfRange(at, at + AudioCapture.FRAME_BYTES)
                else -> quiet()
            }
            n++
            delay((n * AudioCapture.FRAME_MS - (System.nanoTime() - begin) / 1_000_000).coerceAtLeast(0))
            emit(AudioFrame(pcm, rms(pcm)))
        }
    }

    private fun rms(pcm: ByteArray): Float {
        var sum = 0.0
        for (i in 0 until pcm.size - 1 step 2) {
            val s = ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xff)) / 32768.0
            sum += s * s
        }
        return sqrt(sum / (pcm.size / 2)).toFloat()
    }

    /** Robolectric's main thread stands still unless it is run, and so does its clock. */
    private fun pump(seconds: Double, what: String? = null, done: () -> Boolean): Boolean {
        val until = now() + seconds
        var last = System.nanoTime()
        while (!done()) {
            if (now() > until) {
                if (what != null) throw AssertionError("$what did not happen in $seconds s:\n${timeline.joinToString("\n")}")
                return false
            }
            Thread.sleep(5)
            val t = System.nanoTime()
            shadowOf(Looper.getMainLooper()).idleFor((t - last) / 1_000_000, TimeUnit.MILLISECONDS)
            last = t - (t - last) % 1_000_000
        }
        return true
    }

    private fun emulator(vararg args: String) {
        val job = background.submit(Callable {
            val p = ProcessBuilder("node", "tools/emulator/vvd.js", *args).directory(File("../vela")).redirectErrorStream(true).start()
            val said = p.inputStream.bufferedReader().readText()
            check(p.waitFor() == 0) { "vvd.js ${args.toList()}: $said" }
        })
        pump(20.0, "vvd.js ${args.toList()}") { job.isDone }
        job.get()
    }

    private fun tap(what: String, x: Int, y: Int) {
        note("TAP $what")
        emulator("tap", "$x", "$y")
    }

    private fun shot(name: String) {
        note("screenshot $name")
        emulator("shot", File(out, "$name.png").absolutePath)
    }

    private fun after(from: Int, t: String, up: Boolean = false, ok: (JSONObject) -> Boolean = { true }): Passed? =
        passed.drop(from).firstOrNull { it.up == up && it.t == t && ok(it.m) }

    @Test
    fun asksByVoiceTwice() {
        val wav = System.getProperty("fullskat.emulator.wav")
        val model = System.getProperty("fullskat.gigaam.dir")
        val server = System.getProperty("fullskat.interop.url")
        assumeTrue("set -Pemulator, -Pgigaam and -Pinterop", wav != null && model != null && server != null)
        val speech = File(wav!!).readBytes().let { it.copyOfRange(44, it.size) }

        FakeAndroidKeyStore.install() // the token is stored encrypted with a Keystore key
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val place = File(app.noBackupFilesDir, "gigaam/${BuildConfig.GIGAAM_TAG}")
        place.parentFile!!.mkdirs()
        Files.createSymbolicLink(place.toPath(), File(model!!).toPath())
        container.xiaomi.store.linked = true
        container.core.useServer(ServerEndpoint(server!!))
        runBlocking { container.core.account.register("2468", "Emulator's phone") }

        val engine = Loading(container.speech)
        val mic = HeadsetMic(app, NoCalls, Headset, { true }, { l -> VoiceInput(app, l) { engine } }, { microphone(speech) }, { true }, log = ::note)
        val session = LiteSession(container, { pass(false, it); toWatch.put(it.toString()); true }, mic, container.xiaomi.store, "AA:BB:CC:DD:EE:01", scope, log = ::note)

        var polled = false
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 8766), 0).apply { executor = background }
        fun answer(path: String, body: (String) -> String) = http.createContext(path) { x ->
            val reply = body(x.requestBody.readBytes().toString(Charsets.UTF_8)).toByteArray()
            x.responseHeaders.add("Content-Type", "text/plain; charset=utf-8")
            x.sendResponseHeaders(200, reply.size.toLong())
            x.responseBody.use { it.write(reply) }
        }
        answer("/to-phone") { said ->
            val m = JSONObject(said)
            pass(true, m)
            runBlocking { session.onMessage(m) }
            "ok"
        }
        answer("/to-watch") {
            polled = true
            val items = JSONArray()
            toWatch.poll(5, TimeUnit.SECONDS)?.let { items.put(it) }
            while (true) items.put(toWatch.poll() ?: break)
            items.toString()
        }
        http.start()
        try {
            pump(20.0, "the watch app's first request (is run.sh --phone's build on the screen?)") { polled }
            runBlocking { session.onMessage(JSONObject().put("t", QuickAppChannel.STARTED)) }
            pump(1.5) { false }
            tap("new dialog", 152, 134)
            pump(1.5) { false }

            // 1. The model is loaded: words arrive while the user speaks, a pause ends the question.
            var from = passed.size
            tap("microphone", 216, 492)
            pump(10.0, "the microphone opens") { after(from, "ready") != null }
            pump(4.0) { passed.drop(from).count { !it.up && it.t == "heard" } >= 4 }
            shot("1-words-while-speaking")
            pump(20.0, "recording ends by itself") { after(from, "ended") != null }
            pump(10.0, "the answer") { after(from, "done") != null }
            pump(1.0) { false }
            shot("2-answer")
            val first = passed.drop(from).filter { !it.up && it.t == "heard" }
            assertTrue("words before the end: $first", first.count { it.at < after(from, "ended")!!.at } >= 5)
            val question = first.last().m.getString("x")
            assertTrue(first.last().m.getBoolean("final"))

            // 2. Asked again in the same dialog while the model still loads: the tap ends the recording at once, and
            // what was said until then is recognised once the model is there.
            engine.readyAt = now() + SLOW_LOAD_MS / 1000.0
            from = passed.size
            tap("microphone", 216, 492)
            pump(10.0, "the microphone opens again") { after(from, "level") { it.optDouble("v") > 0.3 } != null }
            pump(3.0) { false }
            assertEquals("no words yet", null, after(from, "heard"))
            shot("3-model-still-loading")
            tap("to send", 216, 250)
            pump(3.0, "the watch says stop") { after(from, "stop", up = true) != null }
            pump(1.0) { after(from, "ended") != null }
            shot("4-tapped")
            pump(20.0, "the words") { after(from, "heard") { it.getBoolean("final") } != null }
            pump(10.0, "the second answer") { after(from, "done") != null }
            pump(1.0) { false }
            shot("5-second-answer")
            val stop = after(from, "stop", up = true)!!
            val ended = after(from, "ended")
            assertTrue("recording ends at the tap, not when the model is there", ended != null && ended.at - stop.at < 0.5)
            val second = after(from, "heard") { it.getBoolean("final") }!!.m.getString("x")
            assertTrue("the first words are there: '$second' of '$question'", second.isNotBlank() && question.lowercase().startsWith(second.lowercase().take(12)))
            assertEquals("the same dialog", null, after(from, "opened"))
        } finally {
            File(out, "timeline.txt").writeText(timeline.joinToString("\n", postfix = "\n"))
            http.stop(0)
            session.close()
            scope.cancel()
            background.shutdownNow()
        }
    }

    private companion object {
        const val SLOW_LOAD_MS = 9_000
    }
}
