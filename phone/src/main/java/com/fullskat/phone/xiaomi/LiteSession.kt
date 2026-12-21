package com.fullskat.phone.xiaomi

import com.fullskat.core.net.Roles
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.net.Prefs
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.R
import com.fullskat.phone.chat.ChatError
import com.fullskat.phone.chat.Draft
import com.fullskat.phone.chat.Turn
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
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Answers FullSkat Lite on a Xiaomi watch for as long as one Bluetooth connection lasts (docs/XIAOMI.md, Messages).
 * The watch has no internet and no account of its own: the phone's account, dialogs and chat serve it, and only
 * short plain texts travel (at most [DIALOGS] dialogs, [MESSAGES] messages, answers cut to [ANSWER] characters).
 */
class LiteSession(
    private val container: PhoneContainer,
    private val channel: QuickAppChannel,
    private val mic: HeadsetMic,
    private val store: XiaomiStore,
    private val watchAddress: String,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
) {
    private val core = container.core
    private val ctx = container.appContext
    private var listening: Job? = null
    private var turn: Job? = null

    private suspend fun send(vararg pairs: Pair<String, Any?>) {
        val o = JSONObject()
        pairs.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        if (!channel.send(o)) log("FullSkat Lite is not installed on the watch")
    }

    suspend fun onMessage(m: JSONObject) {
        val t = m.optString("t")
        val d = m.optString("d")
        when (t) {
            "hello" -> sendState()
            // FullSkat Lite started on the watch: it shows "link needed" until it hears from the phone, and its own
            // `hello` and `list` may never arrive, so the phone says what it would answer to both.
            QuickAppChannel.STARTED -> {
                sendState()
                if (linked()) sendDialogs()
            }
            "list" -> sendDialogs()
            "open" -> sendMessages(d)
            "del" -> if (d.isNotEmpty()) core.sync.deleteDialog(d)
            "listen" -> listen(d)
            "stop" -> mic.finish()
            "cancel" -> {
                listening?.cancel()
                mic.cancel()
                if (d.isNotEmpty()) container.turns.stop(d)
            }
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

    private suspend fun linked(): Boolean = store.linked && core.session.current().signedIn

    suspend fun sendState() {
        val session = core.session.current()
        val reason = if (!session.signedIn) "signedOut" else null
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

    private fun text(content: String, max: Int = ANSWER) =
        plainText(content, ctx.getString(R.string.preview_figure), ctx.getString(R.string.preview_code), max)

    private suspend fun sendMessages(dialogId: String) {
        if (!linked() || dialogId.isEmpty()) return
        val items = JSONArray()
        core.db.dao().messages(dialogId).takeLast(MESSAGES).forEach { msg ->
            val user = msg.role == Roles.USER
            val o = JSONObject().put("r", if (user) "u" else "a").put("x", text(msg.content))
            if (!user && msg.thinking.isNotBlank()) o.put("th", text(msg.thinking, THINKING))
            if (user && msg.status == MessageStatus.ERROR) o.put("err", true)
            items.put(o)
        }
        send("t" to "messages", "d" to dialogId, "items" to items)
    }

    private fun listen(requested: String) {
        val previous = listening
        listening = scope.launch {
            // The earlier one releases the call audio route first, so its cleanup cannot undo this one's.
            previous?.cancelAndJoin()
            var dialogId = requested
            try {
                if (!linked()) return@launch sendState()
                dialogId = requested.ifEmpty { core.sync.newDialog().also { send("t" to "opened", "d" to it) } }
                var lastLevel = 0L
                var lastPartial = 0L
                val heard = mic.listen(
                    watchAddress,
                    onPartial = { text ->
                        val now = System.currentTimeMillis()
                        if (now - lastPartial > 250) {
                            lastPartial = now
                            scope.launch { send("t" to "heard", "d" to dialogId, "x" to text.takeLast(200), "final" to false) }
                        }
                    },
                    onLevel = { v ->
                        val now = System.currentTimeMillis()
                        if (now - lastLevel > 200) {
                            lastLevel = now
                            scope.launch { send("t" to "level", "v" to (Math.round(v * 100) / 100.0)) }
                        }
                    },
                )
                send("t" to "heard", "d" to dialogId, "x" to heard, "final" to true)
                if (heard.isNotBlank()) ask(dialogId, heard)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Whatever went wrong, the watch must leave "listening": it gets an error, and Details says why.
                val f = e as? HeadsetMic.Failure
                log("mic: ${f?.code ?: "error"} - ${f?.detail ?: e}")
                withContext(NonCancellable) {
                    runCatching {
                        val (code, text) = micError(e, ctx::getString)
                        send("t" to "error", "d" to dialogId, "code" to code, "x" to text)
                    }
                }
            }
        }
    }

    private fun ask(dialogId: String, question: String) {
        turn?.cancel()
        if (!container.turns.send(dialogId, Draft(question))) {
            scope.launch { send("t" to "error", "d" to dialogId, "code" to "busy", "x" to null) }
            return
        }
        turn = scope.launch {
            var answerId: String? = null
            var lastSent = 0L
            var lastText = ""
            var failure: Turn.Failed? = null
            container.turns.turn(dialogId).takeWhile { it != null }.collect { t ->
                when (t) {
                    is Turn.Waiting -> answerId = t.answerId ?: answerId
                    is Turn.Answering -> {
                        answerId = t.answerId
                        val now = System.currentTimeMillis()
                        if (now - lastSent >= DELTA_EVERY_MS && t.text != lastText) {
                            lastSent = now
                            lastText = t.text
                            send("t" to "delta", "d" to dialogId, "x" to text(t.text), "th" to text(t.thinking, THINKING).ifEmpty { null })
                        }
                    }
                    is Turn.Failed -> {
                        failure = t
                        container.turns.dismiss(dialogId)
                    }
                    else -> Unit
                }
            }
            val f = failure
            if (f != null) {
                send("t" to "error", "d" to dialogId, "code" to errorCode(f.error), "wait" to f.retryAfterSec, "x" to null)
                return@launch
            }
            val final = answerId?.let { core.db.dao().message(it) }
            send("t" to "done", "d" to dialogId, "x" to text(final?.content ?: lastText), "th" to final?.thinking?.let { text(it, THINKING) }?.ifEmpty { null })
        }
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

        const val DIALOGS = 20
        const val MESSAGES = 8
        const val ANSWER = 1200
        const val THINKING = 400
        const val DELTA_EVERY_MS = 600L
    }
}
