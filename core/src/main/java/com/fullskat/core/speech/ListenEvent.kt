package com.fullskat.core.speech

import kotlinx.coroutines.flow.Flow

/** What the speech engine reports while an utterance is being recognised. */
sealed interface ListenEvent {
    data object Ready : ListenEvent
    data class Partial(val text: String) : ListenEvent
    data class Final(val text: String) : ListenEvent
    data class Error(val code: String, val message: String) : ListenEvent
}

/** A speech recogniser: the watch's own model, GigaAM-v4 on the phone (also for the watch through it), a fake in tests. */
interface SpeechEngine {
    /** The recogniser can run at all (a model that has to be downloaded first is not there yet: false). */
    val available: Boolean get() = true

    /** The model is in memory: listening starts without delay. */
    val loaded: Boolean

    /** Loads the model, so the next utterance starts without delay. */
    suspend fun warmUp()

    /**
     * Recognises one utterance. [audio] is 16 kHz mono PCM16 little-endian; collection of it stops (and the final
     * transcript is produced) when [stopSignal] emits or [audio] completes.
     */
    fun listen(audio: Flow<ByteArray>, stopSignal: Flow<Unit>): Flow<ListenEvent>
}
