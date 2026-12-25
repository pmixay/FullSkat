package com.fullskat.phone

import com.fullskat.phone.xiaomi.MiFitnessLog
import com.fullskat.phone.xiaomi.MiAccount
import com.fullskat.phone.ui.settings.MiAccountState
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.fullskat.core.db.DialogEntity
import com.fullskat.core.db.MessageEntity
import com.fullskat.core.net.AttachmentRef
import com.fullskat.core.net.Device
import com.fullskat.core.net.DeviceKind
import com.fullskat.core.net.JsonModels
import com.fullskat.core.net.MessageStatus
import com.fullskat.core.net.ModelEfforts
import com.fullskat.core.net.ModelInfo
import com.fullskat.core.net.Prefs
import com.fullskat.core.net.ProviderInfo
import com.fullskat.core.net.UsageWindow
import com.fullskat.core.net.Roles
import com.fullskat.core.net.Session
import com.fullskat.core.net.User
import com.fullskat.core.net.WebSource
import com.fullskat.core.net.WebSources
import com.fullskat.core.ui.rich.LocalFigureOpener
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.chat.ChatError
import com.fullskat.phone.chat.Draft
import com.fullskat.phone.chat.Turn
import com.fullskat.phone.ui.chat.ChatScreen
import com.fullskat.phone.ui.chat.Composer
import com.fullskat.phone.ui.chat.ComposerAction
import com.fullskat.phone.ui.chat.MicState
import com.fullskat.phone.ui.chat.ChatViewModel
import com.fullskat.phone.ui.chat.ImageViewer
import com.fullskat.phone.ui.dialogs.DialogsScreen
import com.fullskat.phone.ui.dialogs.DialogsViewModel
import com.fullskat.phone.ui.figure.FigureViewer
import com.fullskat.phone.ui.onboarding.OnboardingScreen
import com.fullskat.phone.ui.onboarding.JoinMode
import com.fullskat.phone.ui.onboarding.OnboardingViewModel
import com.fullskat.phone.ui.onboarding.ServerError
import com.fullskat.phone.ui.onboarding.SetupStep
import com.fullskat.phone.ui.onboarding.SignUpError
import com.fullskat.phone.ui.admin.AccountsState
import com.fullskat.phone.ui.admin.CodexAccountsScreen
import com.fullskat.phone.ui.admin.CodexAccountsViewModel
import com.fullskat.phone.ui.admin.GatewayScreen
import com.fullskat.phone.ui.admin.GatewayViewModel
import com.fullskat.phone.ui.admin.SignInState
import com.fullskat.phone.setup.InstallException
import com.fullskat.phone.setup.InstallStep
import com.fullskat.core.net.CodexAccount
import com.fullskat.core.net.CodexSignIn
import com.fullskat.core.net.Gateway
import com.fullskat.phone.ui.settings.ConnectionStatus
import com.fullskat.phone.ui.settings.DevicesContent
import com.fullskat.phone.ui.settings.DevicesState
import com.fullskat.phone.ui.settings.InstallStage
import com.fullskat.phone.ui.settings.InstallStatus
import com.fullskat.phone.ui.settings.InstallWatchContent
import com.fullskat.phone.ui.settings.XiaomiSection
import com.fullskat.phone.ui.settings.XiaomiActions
import com.fullskat.phone.ui.settings.XiaomiSetupContent
import com.fullskat.phone.ui.settings.XiaomiSetupState
import com.fullskat.phone.ui.settings.XiaomiWatchChoice
import com.fullskat.phone.xiaomi.XiaomiBridge
import com.fullskat.phone.xiaomi.XiaomiStore
import com.fullskat.phone.ui.settings.InstallerActions
import com.fullskat.phone.ui.settings.InstallerState
import com.fullskat.phone.ui.settings.PairStatus
import com.fullskat.phone.watchinstall.AdbProblem
import com.fullskat.phone.watchinstall.AppVersion
import com.fullskat.phone.watchinstall.BundledApk
import com.fullskat.phone.watchinstall.InstallError
import com.fullskat.phone.watchinstall.PairedWatch
import com.fullskat.phone.watchinstall.WatchInfo
import com.fullskat.phone.watchinstall.WatchService
import com.fullskat.phone.ui.settings.LinkState
import com.fullskat.phone.ui.settings.CodeState
import com.fullskat.phone.ui.settings.LinkDeviceContent
import com.fullskat.phone.ui.settings.SettingsScreen
import com.fullskat.phone.ui.settings.SettingsViewModel
import com.fullskat.phone.ui.theme.PhoneTheme
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the real phone screens on the JVM (Robolectric native graphics) at 411 x 891 dp, xxhdpi (a Pixel-sized
 * phone). Skipped unless run with `-Pscreenshots`; PNGs go to phone/build/screenshots.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi", application = ScreenshotApp::class)
class PhoneScreenshotTest {
    companion object {
        @BeforeClass
        @JvmStatic
        fun enabled() = assumeTrue(System.getProperty("fullskat.screenshots") != null)

        private const val RICH = """На первом фото — рыжий кот на подоконнике, на втором — чашка капучино с рисунком на пене.

**Площадь круга** радиусом §r = 3§ см:

§§S = \pi r^2 = 9\pi \approx 28{,}27\ \text{см}^2§§

```figure
{"title":"Круг радиусом §r = 3§","equal":true,"x_range":[-4,4],"y_range":[-3.6,3.6],"items":[{"type":"circle","center":[0,0],"r":3,"fill":true,"label":"§S = 9\\pi§"},{"type":"segment","from":[0,0],"to":[3,0],"color":"amber","label":"§r = 3§"},{"type":"point","at":[0,0]}]}
```

Для сравнения:

| величина | формула | значение |
|---|---|---|
| площадь | §\pi r^2§ | 28,27 см² |
| длина окружности | §2\pi r§ | 18,85 см |

```kotlin
val area = PI * r * r // 28.27
```"""

        private const val THINKING = "Два фото и вопрос про круг. Сначала коротко опишу фото, потом формула S = πr² при r = 3: " +
            "S = 9π ≈ 28,27 см². Добавлю рисунок круга и таблицу для сравнения с длиной окружности."

        private const val SINE = """{"title":"§y = \\sin x§ и §y = \\cos x§","x_range":[-6.28319,6.28319],"items":[{"type":"function","expr":"sin(x)","label":"§\\sin x§"},{"type":"function","expr":"cos(x)","label":"§\\cos x§","dash":true}]}"""
    }

    @get:Rule
    val compose = createComposeRule()

    private val app get() = PhoneApp.container(ApplicationProvider.getApplicationContext())
    private val dir = File(System.getProperty("fullskat.screenshots.dir") ?: "build/screenshots").also { it.mkdirs() }

    private fun shot(name: String, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false // typing dots and spinners animate forever
        compose.setContent {
            PhoneTheme(app.core.attachments) {
                CompositionLocalProvider(LocalFigureOpener provides {}) {
                    Box(Modifier.fillMaxSize().background(Ember.background)) { content() }
                }
            }
        }
        settle()
        capture(name)
    }

    /** Lets Room, DataStore and image loading finish on their threads, then advances the frame clock. */
    private fun settle(ms: Long = 800) {
        repeat(12) {
            compose.waitForIdle()
            Thread.sleep(40)
            compose.mainClock.advanceTimeBy(ms / 12)
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) = compose.onRoot().captureRoboImage(File(dir, "$name.png").path)

    private fun d(s: String) = s.replace('§', '$')

    // ---------------------------------------------------------------- seeds

    private fun seedSession() = runBlocking {
        val now = System.currentTimeMillis()
        val info = ModelInfo(
            model = "claude-haiku-5-5",
            models = listOf("claude-haiku-5-5", "claude-sonnet-5-5", "claude-opus-5-5", "claude-fable-5-1", "moonshotai/kimi-k3", "gpt-6.1-terra", "gpt-6-luna"),
            effort = "medium",
            modelEfforts = mapOf(
                "claude-haiku-5-5" to ModelEfforts(listOf("low", "medium", "high"), "medium"),
                "claude-sonnet-5-5" to ModelEfforts(listOf("low", "medium", "high", "xhigh", "max"), "high"),
            ),
            providers = listOf(
                ProviderInfo("anthropic", listOf("claude-haiku-5-5", "claude-sonnet-5-5", "claude-opus-5-5", "claude-fable-5-1"), 0.62f, "$31.00"),
                ProviderInfo("openrouter", listOf("moonshotai/kimi-k3"), 0.08f, "$0.40"),
                ProviderInfo(
                    "openai", listOf("gpt-6.1-terra", "gpt-6-luna"), 0.2f, "20%",
                    listOf(UsageWindow(18_000, 0.2f, now / 1000 + 2 * 3600 + 600), UsageWindow(604_800, 0.64f, now / 1000 + 3 * 86_400 + 4 * 3600)),
                ),
            ),
        )
        app.core.session.save(
            Session(
                token = "", // a real token needs the Android Keystore, which Robolectric lacks; the screens do not need it
                serverName = "FullSkat",
                user = User("u_1", "Миша", now),
                device = Device("p1", DeviceKind.PHONE, "Pixel 9", now, now, current = true),
                info = info,
                owner = true,
            ),
        )
        app.core.session.savePrefs(Prefs(model = "claude-sonnet-5-5", effort = "high", webSearch = true, figures = true))
    }

    private fun seedDialogs() = runBlocking {
        val dao = app.core.db.dao()
        val now = System.currentTimeMillis()
        val items = listOf(
            Triple("Что на фото и площадь круга", d("**Площадь** круга: §S = \\pi r^2 \\approx 28{,}27§ см²"), 20_000L),
            Triple("Какая завтра погода в Москве?", "Завтра облачно, днём около +8, к вечеру небольшой дождь. Зонт пригодится.", 50L * 60_000),
            Triple("График синуса и косинуса", "```figure\n{\"items\":[{\"type\":\"function\",\"expr\":\"sin(x)\"}]}\n```\nСинус и косинус сдвинуты на π/2.", 3L * 3_600_000),
            Triple("Напиши функцию на Kotlin для факториала", "```kotlin\nfun fact(n: Int): Long = if (n < 2) 1 else n * fact(n - 1)\n```\nРекурсивно, с Long.", 26L * 3_600_000),
            Triple("Переведи на английский: где ближайшая аптека", "Where is the nearest pharmacy?", 2L * 86_400_000),
            Triple("Почему небо голубое?", "Из-за рассеяния Рэлея: короткие синие волны рассеиваются в атмосфере сильнее красных.", 3L * 86_400_000),
            Triple("Рецепт блинов без молока", "1. Смешайте 2 яйца, 500 мл воды и щепотку соли.\n2. Добавьте 250 г муки…", 5L * 86_400_000),
            Triple("Столица Австралии", "Канберра.", 9L * 86_400_000),
        )
        items.forEachIndexed { i, (title, answer, ago) ->
            val t = now - ago
            dao.upsertDialog(DialogEntity("l$i", title, t - 5_000, t))
            dao.upsertMessage(MessageEntity("lq$i", "l$i", Roles.USER, title, t - 5_000))
            dao.upsertMessage(MessageEntity("la$i", "l$i", Roles.ASSISTANT, answer, t))
        }
    }

    /** A small JPEG in the attachment cache, as if it had been downloaded before. */
    private fun cacheImage(name: String, w: Int, h: Int, from: Int, to: Int): File {
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), from, to, Shader.TileMode.CLAMP) })
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
        canvas.drawCircle(w * 0.62f, h * 0.42f, minOf(w, h) * 0.22f, p)
        p.color = 0x55000000
        canvas.drawRect(0f, h * 0.72f, w.toFloat(), h.toFloat(), p)
        val dir = File(app.appContext.cacheDir, "attachments").apply { mkdirs() }
        val file = File(dir, name)
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return file
    }

    private fun seedChat(): String = runBlocking {
        val dao = app.core.db.dao()
        val now = System.currentTimeMillis()
        cacheImage("a_1_thumb.jpg", 320, 240, 0xFFB86B2B.toInt(), 0xFF2B1A10.toInt())
        cacheImage("a_2_thumb.jpg", 240, 320, 0xFF3C2A20.toInt(), 0xFFD9B48A.toInt())
        dao.upsertDialog(DialogEntity("d1", "Что на фото и площадь круга", now - 60_000, now - 30_000))
        dao.upsertMessage(
            MessageEntity(
                id = "m1", dialogId = "d1", role = Roles.USER, createdAt = now - 60_000,
                content = "Что на этих фото? И посчитай площадь круга радиусом 3 см.",
                attachments = JsonModels.attachmentsJson(listOf(AttachmentRef("a_1", width = 1568, height = 1176), AttachmentRef("a_2", width = 1176, height = 1568))),
            ),
        )
        dao.upsertMessage(
            MessageEntity(
                id = "m2", dialogId = "d1", role = Roles.ASSISTANT, createdAt = now - 55_000, model = "claude-sonnet-5-5",
                content = d(RICH),
                thinking = THINKING,
                sources = WebSources.encode(
                    listOf(
                        WebSource("https://ru.wikipedia.org/wiki/Круг", "Круг — Википедия"),
                        WebSource("https://www.mathsisfun.com/geometry/circle-area.html", "Area of a Circle"),
                        WebSource("https://xn--80aswg.xn--p1ai/formuly", "Формулы площади и длины окружности"),
                    ),
                ),
            ),
        )
        "d1"
    }

    private fun seedStates(): String = runBlocking {
        val dao = app.core.db.dao()
        val now = System.currentTimeMillis()
        dao.upsertDialog(DialogEntity("d2", "Курс доллара сегодня", now - 600_000, now))
        dao.upsertMessage(MessageEntity("s1", "d2", Roles.USER, "Какой курс доллара сегодня?", now - 600_000, status = MessageStatus.ERROR, error = "No connection"))
        dao.upsertMessage(MessageEntity("s2", "d2", Roles.USER, "Какой курс доллара сегодня?", now - 300_000))
        dao.upsertMessage(
            MessageEntity("s3", "d2", Roles.ASSISTANT, "По данным ЦБ на сегодня курс составляет", now - 299_000, status = MessageStatus.ERROR, error = "upstream_quota"),
        )
        dao.upsertMessage(MessageEntity("s4", "d2", Roles.USER, "А евро?", now - 2_000))
        dao.upsertMessage(MessageEntity("s5", "d2", Roles.ASSISTANT, "", now - 1_000, status = MessageStatus.STREAMING))
        "d2"
    }

    // ---------------------------------------------------------------- onboarding and the list

    @Test fun onboarding() {
        val vm = OnboardingViewModel(app)
        shot("01_onboarding") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_server_error() {
        val vm = OnboardingViewModel(app)
        vm.showServerError(ServerError.UNREACHABLE, "skat.example.org")
        shot("01b_onboarding_unreachable") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_trust() {
        val vm = OnboardingViewModel(app)
        vm.showUntrusted("https://203.0.113.7:8443", "3f9a1c0b7d2e4f6a8b1c3d5e7f9a0b2c4d6e8f0a1b3c5d7e9f1a3b5c7d9e1f3a")
        shot("01c_onboarding_trust") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_vds() {
        val vm = OnboardingViewModel(app)
        vm.showVds("203.0.113.7", "root")
        shot("01d_setup_vds") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_installing() {
        val vm = OnboardingViewModel(app)
        vm.showInstall(listOf(InstallStep.CONNECT, InstallStep.PACKAGES, InstallStep.SERVER), InstallStep.SERVER)
        shot("01e_setup_installing") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_install_failed() {
        val vm = OnboardingViewModel(app)
        vm.showInstall(
            listOf(InstallStep.CONNECT, InstallStep.PACKAGES),
            null,
            InstallException(InstallStep.PACKAGES, InstallException.Reason.FAILED, "E: Unable to locate package curl\nE: dpkg was interrupted"),
        )
        shot("01f_setup_failed") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_codex_offer() {
        val vm = OnboardingViewModel(app)
        app.core.useServer(com.fullskat.core.ServerEndpoint("https://203.0.113.7:8443", "3f9a1c0b"))
        vm.show(SetupStep.CODEX_OFFER)
        shot("01g_setup_codex_offer") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun onboarding_error() {
        val vm = OnboardingViewModel(app)
        vm.onPasscode("4821")
        vm.show(SetupStep.SIGN_UP, SignUpError.WrongPasscode)
        shot("02_onboarding_wrong") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Test fun dialogs() {
        seedDialogs()
        val vm = DialogsViewModel(app)
        shot("03_dialogs") { DialogsScreen(vm, {}, {}) }
    }

    @Test fun dialogs_empty() {
        val vm = DialogsViewModel(app)
        shot("04_dialogs_empty") { DialogsScreen(vm, {}, {}) }
    }

    // ---------------------------------------------------------------- chat

    @Test fun chat_rich() {
        seedSession()
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        shot("05_chat_rich_top") { ChatScreen(vm, {}, {}) }
        compose.onNode(hasScrollAction()).performScrollToIndex(0)
        settle()
        capture("05_chat_rich_top")
    }

    @Test fun chat_rich_expanded() {
        seedSession()
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        shot("06_chat_rich_bottom") { ChatScreen(vm, {}, {}) }
        compose.onNodeWithText("Sources (3)").performClick()
        settle()
        compose.onNode(hasScrollAction()).performScrollToIndex(2)
        settle()
        capture("06_chat_rich_bottom")
    }

    @Test fun chat_thinking_expanded() {
        seedSession()
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        shot("07_chat_thinking") { ChatScreen(vm, {}, {}) }
        compose.onNode(hasScrollAction()).performScrollToIndex(1)
        settle()
        compose.onNodeWithText("Thinking").performClick()
        settle()
        capture("07_chat_thinking")
    }

    @Test fun chat_composer() {
        seedSession()
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        val a = cacheImage("pick_1.jpg", 400, 300, 0xFF6B8E23.toInt(), 0xFF1E3A14.toInt())
        val b = cacheImage("pick_2.jpg", 300, 400, 0xFF2B4C7E.toInt(), 0xFF0E1A2B.toInt())
        vm.addImages(listOf(Uri.fromFile(a), Uri.fromFile(b)))
        vm.setText("А здесь что? Сравни с первыми двумя фото")
        shot("08_chat_composer") { ChatScreen(vm, {}, {}) }
    }

    /** The composer: ready with a draft, recording (the mic is the stop button), recognising (the field locked). */
    @Test fun chat_dictation() {
        shot("08b_chat_dictation") {
            Column(verticalArrangement = Arrangement.spacedBy(24.dp)) {
                listOf(
                    Triple("Сравни эти два", MicState.IDLE, 0f),
                    Triple("Сравни эти два", MicState.RECORDING, 0.7f),
                    Triple("Сравни эти два", MicState.RECOGNISING, 0f),
                    Triple("", MicState.IDLE, 0f),
                ).forEach { (text, mic, level) ->
                    Composer(
                        input = androidx.compose.ui.text.input.TextFieldValue(text), onInput = {}, images = emptyList(), onRemoveImage = {},
                        uploading = null, action = ComposerAction.SEND, canSend = text.isNotEmpty(), mic = mic, level = level,
                        canAttach = true, onGallery = {}, onCamera = {}, onAction = {}, onMic = {},
                    )
                }
            }
        }
    }

    @Test fun chat_uploading() {
        seedSession()
        val id = seedChat()
        val files = listOf(
            cacheImage("up_1.jpg", 400, 300, 0xFF8E2341.toInt(), 0xFF2B0E14.toInt()),
            cacheImage("up_2.jpg", 400, 300, 0xFF23768E.toInt(), 0xFF0E222B.toInt()),
            cacheImage("up_3.jpg", 400, 300, 0xFF8E7A23.toInt(), 0xFF2B250E.toInt()),
        ).map { Uri.fromFile(it) }
        app.turns.show(id, Turn.Uploading(Draft("Что общего у этих снимков?", files), done = 1))
        val vm = ChatViewModel(app, id)
        shot("09_chat_uploading") { ChatScreen(vm, {}, {}) }
    }

    @Test fun chat_limit() {
        seedSession()
        val id = seedChat()
        app.turns.show(id, Turn.Failed(ChatError.DAILY_LIMIT, retryAfterSec = 3 * 3600))
        val vm = ChatViewModel(app, id)
        shot("10_chat_limit") { ChatScreen(vm, {}, {}) }
    }

    @Test fun chat_states() {
        seedSession()
        val id = seedStates()
        val vm = ChatViewModel(app, id)
        shot("11_chat_states") { ChatScreen(vm, {}, {}) }
    }

    @Test fun chat_empty() {
        seedSession()
        val id = runBlocking { app.core.sync.newDialog() }
        val vm = ChatViewModel(app, id)
        shot("12_chat_empty") { ChatScreen(vm, {}, {}) }
    }

    @Test fun figure_viewer() {
        shot("13_figure_viewer") { FigureViewer(d(SINE)) {} }
        compose.mainClock.advanceTimeBy(5_000) // the drawing animation
        settle()
        capture("13_figure_viewer")
    }

    @Test fun figure_viewer_circle() {
        val json = d(RICH).substringAfter("```figure\n").substringBefore("\n```")
        shot("14_figure_viewer_circle") { FigureViewer(json) {} }
        compose.mainClock.advanceTimeBy(5_000)
        settle()
        capture("14_figure_viewer_circle")
    }

    @Test fun image_viewer() {
        cacheImage("a_1_full.jpg", 1200, 900, 0xFFB86B2B.toInt(), 0xFF2B1A10.toInt())
        shot("15_image_viewer") { ImageViewer(AttachmentRef("a_1", width = 1200, height = 900)) {} }
    }

    // ---------------------------------------------------------------- settings

    @Test fun settings() {
        seedSession()
        val vm = SettingsViewModel(app)
        shot("16_settings") { SettingsScreen(vm, {}, {}, {}, {}) }
    }

    @Test fun model_menu_chat() {
        seedSession()
        val vm = ChatViewModel(app, seedChat())
        shot("17_model_menu_chat") { ChatScreen(vm, {}, {}) }
        compose.onNodeWithText("Sonnet 5.5").performClick() // the model under the title opens the list in place
        settle()
        captureScreen("17_model_menu_chat")
    }

    @Test fun model_menu_settings() {
        seedSession()
        val vm = SettingsViewModel(app)
        shot("18_model_menu_settings") { SettingsScreen(vm, {}, {}, {}, {}) }
        compose.onNodeWithText("Sonnet 5.5").performClick()
        settle()
        captureScreen("18_model_menu_settings")
    }

    @Test fun model_menu_limits() {
        seedSession()
        val vm = SettingsViewModel(app)
        shot("18b_model_menu_limits") { SettingsScreen(vm, {}, {}, {}, {}) }
        compose.onNodeWithText("Sonnet 5.5").performClick()
        settle()
        compose.onNodeWithText("20%").performClick() // the OpenAI ring unfolds its 5-hour and weekly quotas
        settle()
        captureScreen("18b_model_menu_limits")
    }

    private fun linkShot(name: String, state: LinkState, code: CodeState = CodeState.Shown("48207316", System.currentTimeMillis() + 9 * 60_000L + 30_000L), joined: Device? = null, pin: String? = null) =
        shot(name) {
            LinkDeviceContent(state, code, joined, "chat.example.org", serverPin = pin, onNewCode = {}, onAgain = {}, onBack = {}, onInstallWatch = {})
        }

    @Test fun link_watch() = linkShot("19_link_device", LinkState.Waiting("Galaxy Watch7"), pin = "3b44d3f09af3619e5a36efa86debc2807158e077457d41f683b9155ca7bd5f19")

    @Test fun link_watch_searching() = linkShot("19b_link_device_no_answer", LinkState.Searching(noAnswer = true))

    @Test fun link_watch_none() = linkShot("20_link_device_no_watch", LinkState.NoWatch(), CodeState.Expired)

    @Test fun link_watch_done() = linkShot("21_link_watch_done", LinkState.Linked("Galaxy Watch7"))

    @Test fun link_device_joined() = linkShot("21a_link_device_joined", LinkState.Searching(), joined = Device("d2", "phone", "Pixel 11"))

    @Test fun onboarding_code() {
        val vm = OnboardingViewModel(app)
        vm.show(SetupStep.SIGN_UP, mode = JoinMode.CODE, code = "482073")
        shot("02b_onboarding_code") { OnboardingScreen(vm) { _, _ -> } }
    }

    // ---------------------------------------------------------------- the server owner: Codex LB and the gateway

    private fun codexAccounts(): List<CodexAccount> {
        val now = System.currentTimeMillis() / 1000
        return listOf(
            CodexAccount("a1", "misha@example.org", "Misha", "pro", "active", "",
                listOf(UsageWindow(18_000, 0.72f, now + 3 * 3600 + 1200), UsageWindow(604_800, 0.41f, now + 4 * 86_400)), requests = 412),
            CodexAccount("a2", "team@example.org", "Team", "plus", "rate_limited", "",
                listOf(UsageWindow(18_000, 0f, now + 1500), UsageWindow(604_800, 0.18f, now + 2 * 86_400 + 5 * 3600)), requests = 980),
            CodexAccount("a3", "old@example.org", "", "plus", "reauth_required", "token expired", emptyList()),
        )
    }

    @Test fun codex_accounts() {
        val vm = CodexAccountsViewModel(app)
        vm.show(AccountsState.Loaded(codexAccounts()))
        shot("21b_codex_accounts") { CodexAccountsScreen(vm, firstRun = false, onBack = {}) }
    }

    @Test fun codex_first_run() {
        val vm = CodexAccountsViewModel(app)
        vm.show(AccountsState.Loaded(emptyList()))
        shot("21c_codex_first_run") { CodexAccountsScreen(vm, firstRun = true, onBack = {}) }
    }

    @Test fun codex_device_code() {
        val vm = CodexAccountsViewModel(app)
        vm.show(
            AccountsState.Loaded(emptyList()),
            SignInState.Waiting(CodexSignIn("f1", "device", "https://auth.openai.com/codex/device", "QX7M-4KPD", "", 900, 5)),
        )
        shot("21d_codex_device_code") { CodexAccountsScreen(vm, firstRun = true, onBack = {}) }
    }

    @Test fun codex_link() {
        val vm = CodexAccountsViewModel(app)
        vm.show(
            AccountsState.Loaded(codexAccounts().take(1)),
            SignInState.Waiting(CodexSignIn("f2", "browser", "", "", "https://auth.openai.com/oauth/authorize?client_id=x", 900, 0)),
        )
        shot("21e_codex_link") { CodexAccountsScreen(vm, firstRun = false, onBack = {}) }
    }

    @Test fun gateway() {
        val vm = GatewayViewModel(app)
        vm.show(Gateway("app", "https://lb.example.org/v1", hasKey = true, models = "gpt-6.1-terra, gpt-6-luna", managed = false, providerOk = true, providerReason = ""), "https://lb.example.org/v1")
        shot("21f_gateway") { GatewayScreen(vm, onBack = {}) }
    }

    @Test fun devices() {
        val now = System.currentTimeMillis()
        val list = listOf(
            Device("p1", DeviceKind.PHONE, "Pixel 9", now - 86_400_000L * 40, now, current = true),
            Device("w1", DeviceKind.WATCH, "Galaxy Watch7", now - 86_400_000L * 30, now - 5 * 60_000),
            Device("t1", DeviceKind.OTHER, "Galaxy Tab S10", now - 86_400_000L * 20, now - 3 * 86_400_000L),
        )
        shot("22_devices") { DevicesContent(DevicesState.Loaded(list), false, {}, {}, {}, {}, {}) }
    }

    // ---------------------------------------------------------------- popups (own windows: the whole screen is captured)

    @OptIn(ExperimentalRoborazziApi::class)
    private fun captureScreen(name: String) = captureScreenRoboImage(File(dir, "$name.png").path)

    @Test fun effort_dialog() {
        seedSession()
        val vm = SettingsViewModel(app)
        shot("23_effort_dialog") { SettingsScreen(vm, {}, {}, {}, {}) }
        compose.onNodeWithText("Thinking effort").performClick()
        settle()
        captureScreen("23_effort_dialog")
    }

    @Test fun attach_menu() {
        seedSession()
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        shot("24_attach_menu") { ChatScreen(vm, {}, {}) }
        compose.onNodeWithContentDescription("Attach images").performClick()
        settle()
        captureScreen("24_attach_menu")
    }

    /** The in-app camera over a chat: two shots already in the message, then the message full (5 of 5). */
    @Test fun camera_popup() = cameraShot("26_camera_popup", 2)

    @Test fun camera_popup_full() = cameraShot("26b_camera_full", 5)

    /** "Send at once" is on: the shutter sends its one photo with the typed text. */
    @Test fun camera_popup_instant() = cameraShot("26c_camera_instant", 0, instant = true)

    private fun cameraShot(name: String, photos: Int, instant: Boolean = false) {
        seedSession()
        app.photoPrefs.setInstantSend(instant)
        val id = seedChat()
        val vm = ChatViewModel(app, id)
        if (instant) vm.setText("Что здесь написано?")
        val colors = listOf(0xFF6B8E23, 0xFF2B4C7E, 0xFF8E2341, 0xFF23768E, 0xFF8E7A23)
        val uris = (0 until photos).map { i -> Uri.fromFile(cacheImage("cam_$i.jpg", 300, 400, colors[i].toInt(), 0xFF101010.toInt())) }
        // A full message cannot open the camera (the attach button is off): the last photo comes while it is open.
        vm.addImages(uris.take(minOf(photos, ChatViewModel.MAX_IMAGES - 1)))
        org.robolectric.Shadows.shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>())
            .grantPermissions(android.Manifest.permission.CAMERA)
        shot(name) {
            CompositionLocalProvider(com.fullskat.phone.camera.LocalViewfinderStandIn provides { m -> ViewfinderScene(m) }) {
                ChatScreen(vm, {}, {})
            }
        }
        compose.onNodeWithContentDescription("Attach images").performClick()
        settle()
        compose.onNodeWithText("Camera").performClick()
        settle()
        vm.addImages(uris)
        settle()
        captureScreen(name)
    }

    // ---------------------------------------------------------------- the ESP32 keyboard

    private val esp = com.fullskat.phone.keyboard.KeyboardStore.Board("AA:BB:CC:DD:EE:02", "FullSkat Keyboard")

    private fun keyboard(
        name: String,
        board: com.fullskat.phone.keyboard.KeyboardStore.Board?,
        search: com.fullskat.phone.ui.keyboard.BoardSearch = com.fullskat.phone.ui.keyboard.BoardSearch.Off,
        toEnd: Boolean = false,
    ) {
        shot(name) {
            com.fullskat.phone.ui.keyboard.KeyboardContent(
                board, search, com.fullskat.phone.keyboard.CodeKeyboard.State.Idle, com.fullskat.phone.keyboard.TypingPattern(),
                onPattern = {}, onLook = {}, onPair = {}, onForget = {}, onTest = {}, pcScreen = board != null, onPcScreen = {}, onBack = {},
            )
        }
        if (toEnd) {
            compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToIndex(if (board == null) 13 else 17)
            settle()
            capture(name)
        }
    }

    @Test fun keyboard_setup() = keyboard("70_keyboard_setup", null)

    @Config(qualifiers = "+ru")
    @Test fun keyboard_pc_screen_ru() {
        shot("73_keyboard_pc_ru") {
            com.fullskat.phone.ui.keyboard.KeyboardContent(
                esp, com.fullskat.phone.ui.keyboard.BoardSearch.Off, com.fullskat.phone.keyboard.CodeKeyboard.State.Idle, com.fullskat.phone.keyboard.TypingPattern(),
                onPattern = {}, onLook = {}, onPair = {}, onForget = {}, onTest = {}, pcScreen = true, onPcScreen = {}, onBack = {},
            )
        }
        compose.onNode(androidx.compose.ui.test.hasScrollAction()).performScrollToIndex(16)
        settle()
        capture("73_keyboard_pc_ru")
    }

    @Test fun keyboard_found() = keyboard("70b_keyboard_found", null, com.fullskat.phone.ui.keyboard.BoardSearch.Looking(listOf(esp)))

    @Test fun keyboard_settings() = keyboard("71_keyboard", esp)

    @Config(qualifiers = "+ru")
    @Test fun keyboard_settings_ru() = keyboard("71b_keyboard_ru", esp)

    @Config(qualifiers = "+ru")
    @Test fun keyboard_settings_end_ru() = keyboard("71c_keyboard_end_ru", esp, toEnd = true)

    /** Code in an answer with its Type button, and the bar while the board types and when it fails. */
    @Config(qualifiers = "+ru")
    @Test fun keyboard_code_ru() = shot("72_keyboard_code_ru") {
        val code = "Готово:\n\n```python\ndef area(r):\n    # площадь круга\n    return 3.14 * r ** 2\n```\n\nЗапуск:\n\n```\npython area.py\n```"
        androidx.compose.foundation.layout.Column(verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            CompositionLocalProvider(com.fullskat.core.ui.rich.LocalCodeTyper provides { _, _ -> }) {
                com.fullskat.core.ui.rich.RichText(code, com.fullskat.core.ui.theme.Ember.onAssistantBubble)
            }
            for (st in listOf(
                com.fullskat.phone.keyboard.CodeKeyboard.State.Connecting,
                com.fullskat.phone.keyboard.CodeKeyboard.State.Typing(37, 100),
                com.fullskat.phone.keyboard.CodeKeyboard.State.Done(0),
                com.fullskat.phone.keyboard.CodeKeyboard.State.Done(3),
                com.fullskat.phone.keyboard.CodeKeyboard.State.Failed(com.fullskat.core.link.KeyboardError.NO_COMPUTER),
            )) com.fullskat.phone.ui.keyboard.TypingBarContent(st, {}, {})
        }
    }

    /** A stand-in for the camera's picture: a sheet of paper on a desk. */
    @Composable
    private fun ViewfinderScene(modifier: Modifier) {
        androidx.compose.foundation.Canvas(modifier.background(androidx.compose.ui.graphics.Color(0xFF3B342C))) {
            val w = size.width
            val h = size.height
            rotate(-4f) {
                drawRect(androidx.compose.ui.graphics.Color(0xFFEDE8DF), topLeft = androidx.compose.ui.geometry.Offset(w * 0.18f, h * 0.12f),
                    size = androidx.compose.ui.geometry.Size(w * 0.64f, h * 0.64f))
                for (i in 0 until 5) {
                    drawRect(androidx.compose.ui.graphics.Color(0xFF2B3A67), topLeft = androidx.compose.ui.geometry.Offset(w * 0.24f, h * (0.18f + i * 0.07f)),
                        size = androidx.compose.ui.geometry.Size(w * (0.5f - (i % 3) * 0.08f), h * 0.012f))
                }
            }
        }
    }

    @Test fun dialog_menu() {
        seedDialogs()
        val vm = DialogsViewModel(app)
        shot("25_dialog_menu") { DialogsScreen(vm, {}, {}) }
        compose.onNodeWithText("Какая завтра погода в Москве?").performTouchInput { longClick() }
        settle()
        captureScreen("25_dialog_menu")
    }

    // ---------------------------------------------------------------- Russian

    @Config(qualifiers = "+ru")
    @Test fun onboarding_ru() {
        val vm = OnboardingViewModel(app)
        shot("26_onboarding_ru") { OnboardingScreen(vm) { _, _ -> } }
    }

    @Config(qualifiers = "+ru")
    @Test fun settings_ru() {
        seedSession()
        val vm = SettingsViewModel(app)
        shot("27_settings_ru") { SettingsScreen(vm, {}, {}, {}, {}) }
    }

    @Config(qualifiers = "+ru")
    @Test fun chat_uploading_ru() {
        seedSession()
        val id = seedStates()
        val files = listOf(cacheImage("ru_1.jpg", 400, 300, 0xFF8E2341.toInt(), 0xFF2B0E14.toInt())).map { Uri.fromFile(it) }
        app.turns.show(id, Turn.Uploading(Draft("Что на этом снимке?", files), done = 0))
        val vm = ChatViewModel(app, id)
        shot("28_chat_uploading_ru") { ChatScreen(vm, {}, {}) }
    }

    @Config(qualifiers = "+ru")
    @Test fun link_watch_ru() = linkShot("29_link_device_ru", LinkState.Failed("signed_out"))

    @Config(qualifiers = "+ru")
    @Test fun codex_accounts_ru() {
        val vm = CodexAccountsViewModel(app)
        vm.show(AccountsState.Loaded(codexAccounts()))
        shot("29b_codex_accounts_ru") { CodexAccountsScreen(vm, firstRun = false, onBack = {}) }
    }

    // ---------------------------------------------------------------- install the watch app

    private val bundled = BundledApk.Ready(AppVersion("1.0.42", 42), minSdk = 33, file = File("fullskat-watch.apk"), size = 43_400_000)
    private val pairService = WatchService("adb-R5CT1234567-AbCdEf", "192.168.1.23", 37145)
    private val connectService = WatchService("adb-R5CT1234567-AbCdEf", "192.168.1.23", 41235)
    private val watch = WatchInfo(
        "SM-L305F", "samsung", "16", 36, listOf("arm64-v8a", "armeabi-v7a", "armeabi"), AppVersion("1.0.41", 41),
        serial = "R5CT1234567", deviceName = "Galaxy Watch7 (D4F2)",
    )
    private val savedWatch = PairedWatch("w1", "adb-R5CT1234567-AbCdEf", "R5CT1234567", "Galaxy Watch7 (D4F2)", "192.168.1.23", 41235, 0, 0)
    private val savedOther = PairedWatch("w2", "adb-R9XA7654321-QwErTy", "R9XA7654321", "Galaxy Watch6 Classic (8B1C)", "192.168.1.31", 38411, 0, 0)
    private val connecting = InstallerState(bundled = bundled, step = InstallStage.CONNECT, saved = listOf(savedWatch))
    private val connected = connecting.copy(target = savedWatch, connectAddress = connectService.address, connection = ConnectionStatus.Connected(watch))

    /**
     * [toEnd]: shown scrolled to the bottom. (A scroll state that starts past the end settles on it; scrolling by test
     * actions animates, and with the frozen clock that never finishes.)
     */
    private fun installer(name: String, state: InstallerState, toEnd: Boolean = false) = shot(name) {
        val scroll = if (toEnd) remember { ScrollState(Int.MAX_VALUE) } else rememberScrollState()
        InstallWatchContent(state, object : InstallerActions {}, onAllowNetwork = {}, onBack = {}, onLinkWatch = {}, scrollState = scroll)
    }

    // ---------------------------------------------------------------- Xiaomi HyperOS (FullSkat Lite)

    private val xiaomiActions = object : XiaomiActions {
        override fun select(address: String) = Unit
        override fun setKey(text: String) = Unit
        override fun connect() = Unit
        override fun retry() = Unit
        override fun install() = Unit
        override fun link() = Unit
        override fun unlink() = Unit
        override fun forget() = Unit
    }
    private val redmi = XiaomiWatchChoice("D4:3B:04:A1:7C:2E", "Redmi Watch 6 7C2E")
    private val redmiSaved = XiaomiStore.Watch(redmi.address, redmi.name, ByteArray(16))

    /** The Xiaomi part of Link a device: its status in the watch card and, with [setup], the setup steps below it. */
    private fun xiaomi(name: String, state: XiaomiSetupState, toEnd: Boolean = false, setup: Boolean = true) = shot(name) {
        LinkDeviceContent(
            LinkState.NoWatch(), CodeState.Shown("48207316", Long.MAX_VALUE), null, "chat.example.org",
            onNewCode = {}, onAgain = {}, onBack = {}, onInstallWatch = {},
            xiaomi = { XiaomiSection(state, xiaomiActions, setupOpen = setup, onToggleSetup = {}) },
            xiaomiSetup = { if (setup) XiaomiSetupContent(state, xiaomiActions, onAllowPermissions = {}) },
            scrollState = if (toEnd) remember { ScrollState(Int.MAX_VALUE) } else rememberScrollState(),
        )
    }

    @Test fun xiaomi_working() = xiaomi(
        "53b_xiaomi_working",
        XiaomiSetupState(
            saved = redmiSaved, linked = true,
            bridge = XiaomiBridge.Status(XiaomiBridge.Phase.CONNECTED, appInstalled = true, battery = 82, appHeardAt = 1_765_270_000_000L),
        ),
        setup = false,
    )

    @Test fun xiaomi_not_set_up() = xiaomi("53c_xiaomi_not_set_up", XiaomiSetupState(), setup = false)

    @Test fun xiaomi_key() = xiaomi(
        "50_xiaomi_key",
        XiaomiSetupState(watches = listOf(redmi), selected = redmi.address, key = "7f3a 9c21 0b8e 44d1 a6c2 3e90 5b7d 18f4"),
    )

    @Test fun xiaomi_key_help() = xiaomi(
        "56_xiaomi_key_help",
        XiaomiSetupState(watches = listOf(redmi), selected = redmi.address),
    )

    @Test fun xiaomi_log_pair() = xiaomi(
        "59_xiaomi_log_pair",
        XiaomiSetupState(
            watches = listOf(redmi), selected = redmi.address, miLogOpen = true, pairCode = "4829",
            miLog = MiFitnessLog.State(MiFitnessLog.Phase.NEEDS_PAIRING, debugging = true, pairingOpen = true),
        ),
        toEnd = true,
    )

    @Test fun xiaomi_log_found() = xiaomi(
        "60_xiaomi_log_found",
        XiaomiSetupState(
            watches = listOf(redmi), selected = redmi.address, key = "7f3a9c210b8e44d1a6c23e905b7d18f4", keyFromLog = true,
            miLog = MiFitnessLog.State(MiFitnessLog.Phase.DONE, keys = listOf(MiFitnessLog.LogKey("7f3a9c210b8e44d1a6c23e905b7d18f4", redmi.address))),
        ),
    )

    @Config(qualifiers = "+ru")
    @Test fun xiaomi_log_denied_ru() = xiaomi(
        "61_xiaomi_log_denied_ru",
        XiaomiSetupState(
            watches = listOf(redmi), selected = redmi.address, miLogOpen = true,
            miLog = MiFitnessLog.State(MiFitnessLog.Phase.FAILED, debugging = true, error = "denied"),
        ),
    )

    @Test fun xiaomi_account_captcha() = xiaomi(
        "57_xiaomi_account_captcha",
        XiaomiSetupState(
            watches = listOf(redmi), selected = redmi.address,
            account = MiAccountState(open = true, user = "me@example.com", password = "secret-pass", captcha = captchaPng(), captchaText = "x7k"),
        ),
        toEnd = false,
    )

    @Test fun xiaomi_account_found() = xiaomi(
        "58_xiaomi_account_found",
        XiaomiSetupState(
            watches = listOf(redmi), selected = redmi.address, key = "7f3a9c210b8e44d1a6c23e905b7d18f4",
            account = MiAccountState(
                user = "me@example.com", used = "Redmi Watch 6",
                found = listOf(
                    MiAccount.AccountWatch("Redmi Watch 6", redmi.address, "7f3a9c210b8e44d1a6c23e905b7d18f4"),
                    MiAccount.AccountWatch("Xiaomi Smart Band 9", "5C:E5:0C:12:34:56", "00112233445566778899aabbccddeeff"),
                ),
            ),
        ),
    )

    /** A stand-in for the captcha picture the account site sends. */
    private fun captchaPng(): ByteArray {
        val bitmap = android.graphics.Bitmap.createBitmap(132, 48, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bitmap)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint().apply { color = android.graphics.Color.rgb(40, 60, 140); textSize = 34f; isAntiAlias = true; textSkewX = -0.25f }
        canvas.drawText("x7kQ", 18f, 36f, paint)
        paint.strokeWidth = 2f
        canvas.drawLine(6f, 30f, 126f, 14f, paint)
        return java.io.ByteArrayOutputStream().also { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    @Test fun xiaomi_wrong_key() = xiaomi(
        "51_xiaomi_wrong_key",
        XiaomiSetupState(saved = redmiSaved, bridge = XiaomiBridge.Status(XiaomiBridge.Phase.FAILED, code = "wrong_key")),
    )

    @Test fun xiaomi_install() = xiaomi(
        "52_xiaomi_install",
        XiaomiSetupState(saved = redmiSaved, bridge = XiaomiBridge.Status(XiaomiBridge.Phase.CONNECTED, appInstalled = false, battery = 82, installProgress = 0.46f)),
    )

    @Test fun xiaomi_done() = xiaomi(
        "53_xiaomi_done",
        XiaomiSetupState(
            saved = redmiSaved, linked = true,
            bridge = XiaomiBridge.Status(XiaomiBridge.Phase.CONNECTED, appInstalled = true, battery = 82),
            log = listOf("09:21:04 connecting to Redmi Watch 6 7C2E", "09:21:05 protocol version: 2", "09:21:06 authenticated", "09:21:06 FullSkat Lite is installed"),
        ),
        toEnd = true,
    )

    @Test fun xiaomi_update() = xiaomi(
        "55_xiaomi_update",
        XiaomiSetupState(saved = redmiSaved, linked = true, bridge = XiaomiBridge.Status(XiaomiBridge.Phase.CONNECTED, appInstalled = true, appOutdated = true, battery = 82)),
    )

    @Config(qualifiers = "+ru")
    @Test fun xiaomi_link_ru() = xiaomi(
        "54_xiaomi_link_ru",
        XiaomiSetupState(saved = redmiSaved, bridge = XiaomiBridge.Status(XiaomiBridge.Phase.CONNECTED, appInstalled = true, battery = 64)),
    )

    // Stage 1: pair (a new watch; the how-to is open until the watch shows up on the Wi-Fi).
    @Test fun install_pair_first() = installer("30_install_pair_first", InstallerState(bundled = bundled))

    @Test fun install_pair() = installer(
        "31_install_pair",
        InstallerState(bundled = bundled, pairServices = listOf(pairService), pairHost = pairService.host, pairPort = pairService.port.toString(), pairCode = "4829"),
        toEnd = true,
    )

    @Test fun install_pair_wrong() = installer(
        "32_install_pair_wrong",
        InstallerState(
            bundled = bundled,
            saved = listOf(savedOther), // pairing another watch: the way back to the paired one is offered
            pairServices = listOf(pairService),
            pairHost = pairService.host,
            pairPort = pairService.port.toString(),
            pair = PairStatus.Failed(AdbProblem.WRONG_CODE),
        ),
        toEnd = true,
    )

    // Stage 2: connect, by itself, to the watch paired before.
    @Test fun install_connect() = installer("33_install_connect", connecting)

    @Test fun install_connect_list_slow() = installer("34_install_connect_list_slow", connecting.copy(saved = listOf(savedWatch, savedOther), slow = true))

    @Test fun install_connecting() = installer(
        "35_install_connecting",
        connecting.copy(target = savedWatch, connection = ConnectionStatus.Working, connectAddress = connectService.address),
    )

    @Test fun install_not_paired() = installer(
        "36_install_not_paired",
        connecting.copy(target = savedWatch, connection = ConnectionStatus.Failed(AdbProblem.NOT_PAIRED), notPaired = true),
    )

    // Stage 3: install on the button, then open it on the watch.
    @Test fun install_ready() = installer("37_install_ready", connected)

    @Test fun install_progress() = installer("38_install_progress", connected.copy(install = InstallStatus.Uploading(18_200_000, bundled.size)))

    @Test fun install_opening() = installer("39_install_opening", connected.copy(install = InstallStatus.Opening))

    @Test fun install_mismatch() = installer(
        "40_install_mismatch",
        connected.copy(
            install = InstallStatus.Failed(
                InstallError.UPDATE_INCOMPATIBLE,
                "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package com.fullskat.watch signatures do not match newer version; ignoring!",
            ),
        ),
        toEnd = true,
    )

    @Test fun install_done() = installer(
        "41_install_done",
        connected.copy(install = InstallStatus.Done(AppVersion("1.0.42", 42), relink = true, opened = true)),
    )

    @Test fun install_not_bundled() = installer("42_install_not_bundled", InstallerState(bundled = BundledApk.NotBundled))

    @Test fun install_permission() = installer("43_install_permission", InstallerState(bundled = bundled, needsPermission = true))

    @Config(qualifiers = "+ru")
    @Test fun install_pair_ru() = installer(
        "44_install_pair_ru",
        InstallerState(bundled = bundled, pairServices = listOf(pairService), pairHost = pairService.host, pairPort = pairService.port.toString(), pairCode = "482913", pair = PairStatus.Working),
        toEnd = true,
    )

    @Config(qualifiers = "+ru")
    @Test fun install_connect_ru() = installer("45_install_connect_ru", connecting.copy(saved = listOf(savedWatch, savedOther), slow = true))

    @Config(qualifiers = "+ru")
    @Test fun install_mismatch_ru() = installer(
        "46_install_mismatch_ru",
        connected.copy(install = InstallStatus.Failed(InstallError.UPDATE_INCOMPATIBLE, "INSTALL_FAILED_UPDATE_INCOMPATIBLE")),
        toEnd = true,
    )
}
