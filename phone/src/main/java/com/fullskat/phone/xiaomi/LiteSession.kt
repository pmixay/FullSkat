package com.fullskat.phone.xiaomi

import com.fullskat.core.link.KeyboardError
import com.fullskat.core.net.Roles
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.net.Prefs
import com.fullskat.core.richtext.markdown.Markdown
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.R
import com.fullskat.phone.keepAwake
import com.fullskat.phone.chat.ChatError
import com.fullskat.phone.chat.Draft
import com.fullskat.phone.chat.Turn
import com.fullskat.phone.keyboard.CodeKeyboard
import com.fullskat.phone.ui.ALL_EFFORTS
import com.fullskat.phone.ui.modelDisplayName
import com.fullskat.phone.ui.plainText
import com.fullskat.phone.ui.providerGroups
import com.fullskat.phone.ui.providerName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Answers FullSkat Lite on a Xiaomi watch for as long as one Bluetooth connection lasts (docs/XIAOMI.md, Messages).
 * The watch has no internet and no account of its own: the phone's account, dialogs and chat serve it, and only
 * plain texts travel (at most [DIALOGS] dialogs, [MESSAGES] messages). A long message arrives in pieces: [PART]
 * characters in a list of messages, [LIVE] of an answer as it is written; the watch asks for the rest ("Show more").
 */
class LiteSession(
    private val container: PhoneContainer,
    /** Sends one message to FullSkat Lite; false when it is not installed on the watch. */
    private val toWatch: suspend (JSONObject) -> Boolean,
    private val mic: HeadsetMic,
    private val store: XiaomiStore,
    private val watchAddress: String,
    private val scope: CoroutineScope,
    private val keyboard: CodeKeyboard = container.keyboard,
    private val signedIn: suspend () -> Boolean = { container.core.session.current().signedIn },
    private val log: (String) -> Unit,
) {
    private val core = container.core
    private val ctx = container.appContext
    private var listening: Job? = null
    private var turn: Job? = null
    /** The dialog whose answer [turn] sends to the watch. */
    private var following: String? = null
    /** FullSkat Lite takes long texts in pieces (its messages say `v` 2); an older one gets them cut to [PART]. */
    @Volatile private var pieces = false
    /** The answer in [following] as the watch has it: the next `delta` says only what changed. */
    @Volatile private var shown = Shown()

    private class Shown(val x: String = "", val th: String = "")

    private suspend fun send(vararg pairs: Pair<String, Any?>) {
        val o = JSONObject()
        pairs.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        if (!toWatch(o)) log("FullSkat Lite is not installed on the watch")
    }

    suspend fun onMessage(m: JSONObject) {
        val t = m.optString("t")
        val d = m.optString("d")
        if (m.optInt("v") >= 2) pieces = true
        when (t) {
            "hello" -> {
                warmUp()
                sendState()
            }
            // FullSkat Lite started on the watch: it shows "link needed" until it hears from the phone, and its own
            // `hello` and `list` may never arrive, so the phone says what it would answer to both.
            QuickAppChannel.STARTED -> {
                warmUp()
                sendState()
                if (linked()) sendDialogs()
            }
            "list" -> sendDialogs()
            "open" -> {
                warmUp()
                shown = Shown() // the page has nothing of an answer that is arriving
                sendMessages(d)
                shown = Shown() // nor of what came before its messages
                // An answer still arriving, asked before the link dropped (the earlier session went with it) or on
                // the phone: its words go to the watch too.
                val arriving = container.turns.turns.value[d].let { it != null && it !is Turn.Failed }
                if (arriving && (turn?.isActive != true || following != d)) follow(d, own = false)
            }
            "more" -> sendMore(d, m.optString("i"), m.optInt("at"), MORE)
            "del" -> if (d.isNotEmpty()) core.sync.deleteDialog(d)
            "listen" -> {
                warmUp() // while the watch's sound opens
                listen(d)
            }
            "stop" -> mic.finish()
            "cancel" -> {
                listening?.cancel()
                mic.cancel()
                if (d.isNotEmpty()) container.turns.stop(d)
            }
            "type" -> type(d, m.optString("i"), m.optInt("n"))
            "settings" -> sendSettings()
            "set" -> set(m.optString("k"), m.opt("v"))
            "unlink" -> {
                store.linked = false
                sendState()
            }
            "new" -> Unit // the dialog is made when the first question is asked
            else -> log("watch: $m")
        }
    }

    /**
     * The speech model takes seconds to load on a phone: it does so while the user is still finding the mic button.
     * Loaded already, this only keeps it for the next minutes.
     */
    private fun warmUp() {
        if (store.linked && container.speech.available) scope.launch { container.speech.warmUp() }.keepAwake(ctx, MESSAGE_AWAKE_MS)
    }

    private suspend fun linked(): Boolean = store.linked && signedIn()

    suspend fun sendState() {
        val session = core.session.current()
        val reason = if (!signedIn()) "signedOut" else null
        send("t" to "state", "linked" to linked(), "name" to (session.serverName ?: "FullSkat"), "reason" to reason)
        if (linked()) sendSettings()
    }

    private suspend fun sendDialogs() {
        if (!linked()) return sendState()
        val items = JSONArray()
        core.db.dao().observeDialogs().first().take(DIALOGS).forEach {
            items.put(JSONObject().put("id", it.id).put("title", it.title.take(60)).put("at", it.updatedAt))
        }
        send("t" to "dialogs", "items" to items)
    }

    private fun text(content: String, max: Int = Int.MAX_VALUE) =
        plainText(content, ctx.getString(R.string.preview_figure), ctx.getString(R.string.preview_code), max)

    private suspend fun sendMessages(dialogId: String) {
        if (!linked() || dialogId.isEmpty()) return
        val items = JSONArray()
        // Not the answer that is arriving, which is saved as it grows: last in the list the watch takes it for complete
        // and drops the rest. It comes as `delta`.
        val arriving = when (val t = container.turns.turns.value[dialogId]) {
            is Turn.Waiting -> t.answerId
            is Turn.Answering -> t.answerId
            else -> null
        }
        val messages = core.db.dao().messages(dialogId).filter { it.id != arriving }.takeLast(MESSAGES)
        messages.forEach { msg ->
            val user = msg.role == Roles.USER
            val o = JSONObject().put("r", if (user) "u" else "a")
            if (pieces) {
                val x = text(msg.content)
                val end = LongText.cut(x, 0, PART)
                o.put("x", x.substring(0, end))
                if (end < x.length) o.put("i", msg.id).put("n", x.length)
            } else {
                o.put("x", text(msg.content, PART))
            }
            if (!user) codes(msg.content).let { if (it > 0) o.put("i", msg.id).put("k", it) }
            if (!user && msg.thinking.isNotBlank()) o.put("th", text(msg.thinking, thinkingMax()))
            if (user && msg.status == MessageStatus.ERROR) o.put("err", true)
            items.put(o)
        }
        send("t" to "messages", "d" to dialogId, "items" to items)
        // The newest one is what the dialog was opened for: its next piece comes by itself.
        if (pieces) messages.lastOrNull()?.let { last ->
            val end = LongText.cut(text(last.content), 0, PART)
            if (end < text(last.content).length) sendMore(dialogId, last.id, end, LIVE - PART)
        }
    }

    /** The piece of message [id] from character [at] on, at most [max] long: the watch puts it after what it has. */
    private suspend fun sendMore(dialogId: String, id: String, at: Int, max: Int) {
        if (!linked()) return sendState()
        val x = core.db.dao().message(id)?.let { text(it.content) }.orEmpty()
        val from = at.coerceIn(0, x.length)
        send("t" to "more", "d" to dialogId, "i" to id, "at" to at, "x" to x.substring(from, LongText.cut(x, from, max)), "n" to x.length)
    }

    private fun thinkingMax() = if (pieces) PART else THINKING

    /** What `delta` and `done` say of an answer: all of it (cut) to an older FullSkat Lite, else what changed since the last one. */
    private fun answer(content: String, thinking: String): Array<Pair<String, Any?>> {
        val th = text(thinking, thinkingMax())
        if (!pieces) return arrayOf("x" to text(content, PART), "th" to th.ifEmpty { null })
        val before = shown
        val full = text(content)
        val x = full.substring(0, LongText.cut(full, 0, LIVE))
        shown = Shown(x, th)
        val at = LongText.common(before.x, x)
        return listOfNotNull(
            "at" to at,
            "x" to x.substring(at),
            ("n" to full.length).takeIf { x.length < full.length },
            ("th" to th).takeIf { th != before.th },
        ).toTypedArray()
    }

    /** How many blocks of code in [content] the watch may have typed: none without a keyboard board. */
    private fun codes(content: String): Int = if (keyboard.board.value == null) 0 else Markdown.codeBlocks(content).size

    /** Types code block [n] (from 0) of message [id] on the computer: the watch has only its label, the phone the code. */
    private suspend fun type(dialogId: String, id: String, n: Int) {
        if (!linked()) return sendState()
        val block = core.db.dao().message(id)?.let { Markdown.codeBlocks(it.content).getOrNull(n) }
        val error = if (block == null) KeyboardError.NOTHING else keyboard.type(block.code, block.language)
        if (error != null) log("keyboard: ${error.code}")
        send("t" to "typed", "d" to dialogId, "x" to error?.let { ctx.getString(it.text) })
    }

    private fun listen(requested: String) {
        val previous = listening
        listening = scope.launch {
            // The earlier one releases the call audio route first, so its cleanup cannot undo this one's.
            previous?.cancelAndJoin()
            var dialogId = requested
            var opening: Job? = null
            // One queue for what the watch gets while listening, so it arrives in the order it happened.
            val live = Channel<Array<Pair<String, Any?>>>(Channel.UNLIMITED)
            val sender = scope.launch { for (m in live) send(*m) }
            try {
                if (!linked()) return@launch sendState()
                var lastLevel = 0L
                var lastPartial = 0L
                var partial = "" // as the watch has it
                // Opening the sound can take longer than the watch waits for a sign of life (15 s).
                opening = scope.launch {
                    while (true) {
                        delay(ALIVE_EVERY_MS)
                        live.trySend(arrayOf("t" to "level", "v" to 0))
                    }
                }
                val heard = mic.listen(
                    watchAddress,
                    onPartial = { text ->
                        val now = System.currentTimeMillis()
                        if (now - lastPartial > 250) {
                            lastPartial = now
                            val at = LongText.common(partial, text)
                            partial = text
                            val words = if (pieces) arrayOf("at" to at, "x" to text.substring(at)) else arrayOf<Pair<String, Any?>>("x" to text.takeLast(200))
                            live.trySend(arrayOf("t" to "heard", "d" to dialogId, *words, "final" to false))
                        }
                    },
                    onLevel = { v ->
                        opening.cancel()
                        val now = System.currentTimeMillis()
                        if (now - lastLevel > 200) {
                            lastLevel = now
                            live.trySend(arrayOf("t" to "level", "v" to (Math.round(v * 100) / 100.0)))
                        }
                    },
                    onOpen = { live.trySend(arrayOf("t" to "ready")) },
                    onEnd = { live.trySend(arrayOf("t" to "ended")) },
                )
                live.close()
                sender.join()
                // A new dialog is made only for words that were heard: a failed try leaves no blank one in the list.
                if (dialogId.isEmpty() && heard.isNotBlank()) {
                    dialogId = core.sync.newDialog()
                    send("t" to "opened", "d" to dialogId)
                }
                send("t" to "heard", "d" to dialogId, "x" to heard, "final" to true)
                if (heard.isNotBlank()) ask(dialogId, heard)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Whatever went wrong, the watch must leave "listening": it gets an error, and Details says why.
                val f = e as? HeadsetMic.Failure
                log("mic: ${f?.code ?: "error"} - ${f?.detail ?: e}")
                withContext(NonCancellable) {
                    live.close()
                    sender.join()
                    runCatching {
                        val (code, text) = micError(e, ctx::getString)
                        send("t" to "error", "d" to dialogId, "code" to code, "x" to text)
                    }
                }
            } finally {
                opening?.cancel()
                sender.cancel()
            }
        }.keepAwake(ctx, LISTEN_AWAKE_MS)
    }

    private fun ask(dialogId: String, question: String) {
        if (!container.turns.send(dialogId, Draft(question))) {
            scope.launch { send("t" to "error", "d" to dialogId, "code" to "busy", "x" to null) }
            return
        }
        follow(dialogId, own = true)
    }

    /** Sends the answer in [dialogId] to the watch as it arrives. [own]: asked here, so its failure is only shown here. */
    private fun follow(dialogId: String, own: Boolean) {
        turn?.cancel()
        following = dialogId
        shown = Shown()
        turn = scope.launch {
            var answerId: String? = null
            var lastSent = 0L
            var lastText = ""
            var failure: Turn.Failed? = null
            container.turns.turn(dialogId).first { t ->
                when (t) {
                    is Turn.Waiting -> answerId = t.answerId ?: answerId
                    is Turn.Answering -> {
                        answerId = t.answerId
                        val now = System.currentTimeMillis()
                        if (now - lastSent >= DELTA_EVERY_MS && t.text != lastText) {
                            lastSent = now
                            lastText = t.text
                            send("t" to "delta", "d" to dialogId, *answer(t.text, t.thinking))
                        }
                    }
                    is Turn.Failed -> {
                        failure = t
                        if (own) container.turns.dismiss(dialogId)
                    }
                    else -> Unit
                }
                t == null || t is Turn.Failed
            }
            val f = failure
            if (f != null) {
                send("t" to "error", "d" to dialogId, "code" to errorCode(f.error), "wait" to f.retryAfterSec, "x" to null)
                return@launch
            }
            val final = answerId?.let { core.db.dao().message(it) }
            val k = final?.let { codes(it.content) } ?: 0
            val more = listOfNotNull(("i" to answerId).takeIf { k > 0 || pieces }, ("k" to k).takeIf { k > 0 }).toTypedArray()
            send("t" to "done", "d" to dialogId, *answer(final?.content ?: lastText, final?.thinking.orEmpty()), *more)
        }.keepAwake(ctx, ANSWER_AWAKE_MS)
    }

    private fun errorCode(e: ChatError): String = when (e) {
        ChatError.NO_CONNECTION -> "offline"
        ChatError.SIGNED_OUT -> "signed_out"
        ChatError.RATE_LIMITED -> "limit_rate"
        ChatError.DAILY_LIMIT -> "limit_daily"
        ChatError.QUOTA -> "limit_quota"
        ChatError.PROVIDER_BUSY -> "limit_busy"
        else -> "server"
    }

    private suspend fun sendSettings() {
        val s = core.session.current()
        val info = s.info
        val models = JSONArray()
        providerGroups(info).forEach { g ->
            g.models.forEach { id -> models.put(JSONObject().put("id", id).put("name", modelDisplayName(id)).put("group", providerName(g.id))) }
        }
        val efforts = JSONArray()
        (s.supportedEfforts ?: ALL_EFFORTS).forEach { e -> efforts.put(JSONObject().put("id", e).put("name", effortName(e))) }
        send(
            "t" to "settings",
            "model" to (s.prefs.model ?: info.model),
            "models" to models,
            "effort" to s.effectiveEffort,
            "efforts" to efforts,
            "haptics" to store.haptics,
        )
    }

    private fun effortName(e: String): String = when (e) {
        "none" -> ctx.getString(R.string.effort_none)
        "minimal" -> ctx.getString(R.string.effort_minimal)
        "low" -> ctx.getString(R.string.effort_low)
        "medium" -> ctx.getString(R.string.effort_medium)
        "high" -> ctx.getString(R.string.effort_high)
        "xhigh" -> ctx.getString(R.string.effort_xhigh)
        "max" -> ctx.getString(R.string.effort_max)
        else -> e.replaceFirstChar { it.uppercase() }
    }

    private suspend fun set(key: String, value: Any?) {
        when (key) {
            "model" -> {
                val model = value as? String
                if (model == null || model == core.session.current().info.model) core.sync.putPrefs(Prefs(), clear = setOf("model"))
                else core.sync.putPrefs(Prefs(model = model))
            }
            "effort" -> {
                val effort = value as? String
                if (effort == null) core.sync.putPrefs(Prefs(), clear = setOf("effort")) else core.sync.putPrefs(Prefs(effort = effort))
            }
            "haptics" -> store.haptics = value == true
        }
        sendSettings()
    }

    fun close() {
        listening?.cancel()
        turn?.cancel()
        mic.cancel()
    }

    companion object {
        /** The watch's `error` for a failed listen: its code and the text it shows (a "voice" error shows [text] as it is). */
        fun micError(e: Throwable, text: (Int) -> String): Pair<String, String?> {
            val f = e as? HeadsetMic.Failure
            return when (f?.code) {
                HeadsetMic.NO_MIC -> "no_mic" to null
                HeadsetMic.NO_MODEL -> "voice" to text(R.string.lite_no_speech_model)
                else -> "voice" to (f?.watchText ?: text(R.string.lite_mic_error))
            }
        }

        /** The phone is kept awake ([keepAwake]) this long at most for one message, one question, one answer. */
        const val MESSAGE_AWAKE_MS = 60_000L
        const val LISTEN_AWAKE_MS = 3 * 60_000L
        const val ANSWER_AWAKE_MS = 10 * 60_000L

        const val DIALOGS = 20
        const val MESSAGES = 8

        /** Characters of one message sent at first. */
        const val PART = 1200

        /** Characters of an answer sent as it is written, and of the newest message of a dialog. */
        const val LIVE = 6000

        /** Characters more for each "Show more". */
        const val MORE = 3000

        /** Of an answer's thinking, to a FullSkat Lite that does not take pieces. */
        const val THINKING = 400
        const val DELTA_EVERY_MS = 600L
        const val ALIVE_EVERY_MS = 5_000L
    }
}
