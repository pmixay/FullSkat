package com.fullskat.core.link

import androidx.annotation.StringRes
import com.fullskat.core.R
import org.json.JSONObject

/** Why code was not typed. [code] travels to the watches. */
enum class KeyboardError(val code: String, @param:StringRes val text: Int) {
    NOT_SET_UP("not_set_up", R.string.kb_err_not_set_up),
    NO_PERMISSION("no_permission", R.string.kb_err_permission),
    BLUETOOTH_OFF("bluetooth_off", R.string.kb_err_bluetooth),

    /** The board does not answer: no power or too far. */
    NOT_FOUND("not_found", R.string.kb_err_not_found),

    /** The board does not know this phone (or the pairing was declined). */
    PAIRING("pairing", R.string.kb_err_pairing),

    /** Nothing listens on the board's USB port. */
    NO_COMPUTER("no_computer", R.string.kb_err_computer),

    /** The link broke before everything was sent. */
    LOST("lost", R.string.kb_err_lost),

    /** Stopped with the board's button. */
    STOPPED("stopped", R.string.kb_err_stopped),

    /** Another block is being typed. */
    BUSY("busy", R.string.kb_err_busy),
    NOTHING("nothing", R.string.kb_err_nothing),

    /** The board's firmware speaks another protocol. */
    FIRMWARE("firmware", R.string.kb_err_firmware),

    /** Watch only: no phone in reach, or it did not answer. */
    NO_PHONE("no_phone", R.string.kb_err_no_phone);

    companion object {
        fun of(code: String): KeyboardError = entries.firstOrNull { it.code == code } ?: LOST
    }
}

/**
 * Typing code from the watch: the board is paired with the phone, so the watch sends it the code over the Wear OS data
 * layer and the phone types it.
 *
 * * phone → watch, data item [STATE] `{"on"}`: whether the phone has a board set up (the watch then shows Type).
 * * watch → phone, message [TYPE] [Request].
 * * phone → watch, message [TYPED] [Reply]: the board has the code and types it, or why not.
 */
object KeyboardLink {
    const val STATE = "/fullskat/keyboard"
    const val STATE_ON = "on"
    const val TYPE = "/fullskat/type"
    const val TYPED = "/fullskat/typed"

    data class Request(val id: String, val code: String, val language: String) {
        fun bytes(): ByteArray = JSONObject().put("id", id).put("code", code).put("language", language).toString().toByteArray()
    }

    /** [error] is null when the board is typing. */
    data class Reply(val id: String, val error: KeyboardError?) {
        fun bytes(): ByteArray = JSONObject().put("id", id).apply { error?.let { put("error", it.code) } }.toString().toByteArray()
    }

    fun request(bytes: ByteArray): Request? = runCatching {
        val o = JSONObject(String(bytes))
        Request(o.getString("id"), o.getString("code"), o.optString("language"))
    }.getOrNull()

    fun reply(bytes: ByteArray): Reply? = runCatching {
        val o = JSONObject(String(bytes))
        Reply(o.getString("id"), o.optString("error").takeIf { it.isNotEmpty() }?.let(KeyboardError::of))
    }.getOrNull()
}
