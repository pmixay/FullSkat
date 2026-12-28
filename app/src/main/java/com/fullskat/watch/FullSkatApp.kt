package com.fullskat.watch

import android.app.Application
import android.content.Context
import com.fullskat.core.FullSkatCore
import com.fullskat.core.net.DeviceKind
import com.fullskat.core.audio.AudioCapture
import com.fullskat.watch.data.prefs.SettingsRepository
import com.fullskat.watch.domain.AssistantTurn
import com.fullskat.watch.link.PhoneKeyboard
import com.fullskat.watch.link.PhoneLink
import com.fullskat.watch.ui.AppViewModel
import com.fullskat.watch.speech.LocalSpeech
import com.fullskat.watch.speech.PhoneSpeech
import com.fullskat.core.speech.FallbackSpeech
import com.fullskat.core.speech.SpeechEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/** Hand-rolled dependency container: the app is small enough that a DI framework would only add APK size. */
class AppContainer(val appContext: Context) {
    private val context: Context get() = appContext

    /** Account, synced dialogs, chat and attachments, shared with the phone app's code. */
    val core: FullSkatCore by lazy { FullSkatCore(context, DeviceKind.WATCH) }

    /** Linking with the phone (the only setup): the phone hands over the server and this watch's session. */
    val phoneLink: PhoneLink by lazy { PhoneLink(context, core, AppViewModel::deviceName) }
    val settings: SettingsRepository by lazy { SettingsRepository(context, core.session) }
    /** The watch's own recogniser (small-ru-vosk): the default, and the fallback of Better transcription. */
    val speech: LocalSpeech by lazy { LocalSpeech(context) }
    private val phoneSpeech: PhoneSpeech by lazy { PhoneSpeech(context) }
    /** The ESP32 keyboard set up on the phone: types code from the chats on a computer. */
    val phoneKeyboard: PhoneKeyboard by lazy { PhoneKeyboard(context) }
    val audioCapture: AudioCapture by lazy { AudioCapture() }

    /** The recogniser for the next utterance: GigaAM on the phone first with Better transcription on, else the watch's. */
    suspend fun speechEngine(): SpeechEngine =
        if (settings.current().betterTranscription) FallbackSpeech(phoneSpeech, speech) else speech

    /** The app came on screen: with Better transcription on, the phone loads its model now, before the first question. */
    suspend fun warmUpPhoneSpeech() {
        if (settings.current().betterTranscription) phoneSpeech.warmUp()
    }

    fun newTurn(): AssistantTurn = AssistantTurn(context, core, settings, ::speechEngine) { audioCapture.frames() }
}

class FullSkatApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        // Before v2 the dialogs lived only in this watch's own database; they now come from the account on the server.
        if (getDatabasePath(LEGACY_DB).exists()) deleteDatabase(LEGACY_DB)
        // Start loading the speech model as early as possible, in parallel with the activity and
        // Compose start-up, so a cold start after the app was swiped away is not waiting on it.
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch { container.speech.warmUp() }
    }

    companion object {
        private const val LEGACY_DB = "fullskat.db"

        fun container(context: Context): AppContainer = (context.applicationContext as FullSkatApp).container
    }
}
