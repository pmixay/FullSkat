package com.fullskat.core.link

import com.fullskat.core.speech.ListenEvent

/**
 * The watch's "Better transcription": its microphone is recognised by GigaAM-v4 on the phone, over a Wear OS data-layer
 * channel ([PATH], opened by the watch to a node with [WatchLink.PHONE_CAPABILITY]).
 *
 * * watch → phone: the audio, 16 kHz mono PCM16 little-endian, as it is recorded. The watch decides when the user is
 *   done (its end-of-speech detector or a tap) and closes its side: that ends the utterance.
 * * phone → watch: one UTF-8 line per event: `R` ready (the model is loaded), `P <text>` the words so far,
 *   `F <text>` the final text (then the phone closes), `E <code> <message>` it cannot (then it closes); codes:
 *   [NO_MODEL] (GigaAM is not downloaded on the phone), `model` (it failed to load), `failed`.
 *
 * [WARM_UP] is a message (no channel), sent when the watch app opens: the phone loads the model, which takes it seconds,
 * before the first question. It has no answer.
 *
 * Anything else, or no answer in time, and the watch recognises the utterance itself (it keeps the audio for that).
 */
object SpeechLink {
    const val PATH = "/fullskat/speech"
    const val WARM_UP = "/fullskat/speech-warm-up"

    /** The phone has no GigaAM (Settings → Speech recognition downloads it). */
    const val NO_MODEL = "no_model"

    fun encode(event: ListenEvent): String = when (event) {
        ListenEvent.Ready -> "R"
        is ListenEvent.Partial -> "P " + oneLine(event.text)
        is ListenEvent.Final -> "F " + oneLine(event.text)
        is ListenEvent.Error -> "E " + oneLine(event.code).replace(' ', '_') + " " + oneLine(event.message)
    }

    fun decode(line: String): ListenEvent? {
        val text = line.drop(2)
        return when {
            line == "R" -> ListenEvent.Ready
            line.startsWith("P ") || line == "P" -> ListenEvent.Partial(text)
            line.startsWith("F ") || line == "F" -> ListenEvent.Final(text)
            line.startsWith("E ") -> ListenEvent.Error(text.substringBefore(' '), text.substringAfter(' ', ""))
            else -> null
        }
    }

    private fun oneLine(s: String) = s.replace('\n', ' ').replace('\r', ' ')
}
