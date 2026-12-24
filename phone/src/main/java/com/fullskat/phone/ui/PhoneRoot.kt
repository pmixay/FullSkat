package com.fullskat.phone.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.fullskat.core.net.AttachmentRef
import com.fullskat.core.ui.rich.LocalCodeTyper
import com.fullskat.core.ui.rich.LocalFigureOpener
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.R
import com.fullskat.phone.ui.admin.CodexAccountsScreen
import com.fullskat.phone.ui.admin.CodexAccountsViewModel
import com.fullskat.phone.ui.admin.GatewayScreen
import com.fullskat.phone.ui.admin.GatewayViewModel
import com.fullskat.phone.ui.chat.ChatScreen
import com.fullskat.phone.ui.chat.ChatViewModel
import com.fullskat.phone.ui.chat.ImageViewer
import com.fullskat.phone.ui.dialogs.DialogsScreen
import com.fullskat.phone.ui.dialogs.DialogsViewModel
import com.fullskat.phone.ui.figure.FigureViewer
import com.fullskat.phone.ui.keyboard.KeyboardScreen
import com.fullskat.phone.ui.keyboard.KeyboardViewModel
import com.fullskat.phone.ui.onboarding.OnboardingScreen
import com.fullskat.phone.ui.onboarding.OnboardingViewModel
import com.fullskat.phone.ui.settings.DevicesScreen
import com.fullskat.phone.ui.settings.DevicesViewModel
import com.fullskat.phone.ui.settings.InstallWatchScreen
import com.fullskat.phone.ui.settings.InstallWatchViewModel
import com.fullskat.phone.ui.settings.XiaomiSetupViewModel
import com.fullskat.phone.ui.settings.LinkViewModel
import com.fullskat.phone.ui.settings.LinkDeviceScreen
import com.fullskat.phone.ui.settings.SettingsScreen
import com.fullskat.phone.ui.settings.SettingsViewModel
import com.fullskat.phone.ui.theme.PhoneTheme
import kotlinx.coroutines.flow.filterNotNull

private object Routes {
    const val ONBOARDING = "onboarding"
    const val DIALOGS = "dialogs"
    const val CHAT = "chat/{id}"
    const val SETTINGS = "settings"
    const val LINK = "settings/link"
    const val DEVICES = "settings/devices"
    const val INSTALL_WATCH = "settings/install-watch"
    const val CODEX = "settings/codex?first={first}"
    const val GATEWAY = "settings/gateway"
    const val KEYBOARD = "settings/keyboard"
    const val FIGURE = "figure"
    const val IMAGE = "image/{id}?w={w}&h={h}"

    fun chat(id: String) = "chat/$id"
    fun codex(first: Boolean = false) = "settings/codex?first=$first"
    fun image(ref: AttachmentRef) = "image/${ref.id}?w=${ref.width}&h=${ref.height}"
}

/** The app: theme and renderer locals, navigation, and the way back to onboarding when the account goes away. */
@Composable
fun PhoneRoot(app: PhoneContainer) {
    PhoneTheme(app.core.attachments) {
        val session by app.core.session.state.collectAsStateWithLifecycle(initialValue = null)
        val s = session
        if (s == null) {
            Box(Modifier.fillMaxSize().background(Ember.background)) // the session loads in a moment
            return@PhoneTheme
        }
        val start = rememberSaveable { if (s.signedIn) Routes.DIALOGS else Routes.ONBOARDING }
        val nav = rememberNavController()
        var figureJson by rememberSaveable { mutableStateOf<String?>(null) }

        // Signed out here, or unlinked from another device (sync.onSignedOut, or the session simply lost its token).
        LaunchedEffect(nav) { app.signedOut.collect { nav.toOnboarding() } }
        LaunchedEffect(s.signedIn) { if (!s.signedIn) nav.toOnboarding() }
        // Shared into the app (also on a cold start): open the dialog made for it once signed in.
        LaunchedEffect(nav, s.signedIn) {
            if (s.signedIn) {
                app.pendingShare.filterNotNull().collect { share ->
                    if (nav.currentBackStackEntry?.arguments?.getString("id") != share.dialogId) nav.navigate(Routes.chat(share.dialogId))
                }
            }
        }

        val openFigure: (String) -> Unit = { json ->
            figureJson = json
            nav.navigate(Routes.FIGURE)
        }
        // Code blocks get their "Type" button once a keyboard board is set up.
        val board by app.keyboard.board.collectAsStateWithLifecycle()
        val typer: ((String, String) -> Unit)? = remember(board != null) { if (board != null) app.keyboard::start else null }
        CompositionLocalProvider(LocalFigureOpener provides openFigure, LocalCodeTyper provides typer) {
            NavHost(nav, startDestination = start, modifier = Modifier.fillMaxSize().background(Ember.background)) {
                composable(Routes.ONBOARDING) {
                    val context = LocalContext.current
                    OnboardingScreen(viewModel { OnboardingViewModel(app) }) { firstSetup, addAccounts ->
                        if (firstSetup && !addAccounts) Toast.makeText(context, R.string.onboarding_first_done, Toast.LENGTH_LONG).show()
                        nav.navigate(Routes.DIALOGS) { popUpTo(Routes.ONBOARDING) { inclusive = true } }
                        // A new server with its own Codex LB and no accounts yet: add one before the first question.
                        if (addAccounts) nav.navigate(Routes.codex(first = true))
                    }
                }
                composable(Routes.DIALOGS) {
                    DialogsScreen(
                        viewModel { DialogsViewModel(app) },
                        onOpen = { nav.navigate(Routes.chat(it)) },
                        onSettings = { nav.navigate(Routes.SETTINGS) },
                    )
                }
                composable(Routes.CHAT, arguments = listOf(navArgument("id") { type = NavType.StringType })) { entry ->
                    val id = entry.arguments?.getString("id").orEmpty()
                    ChatScreen(
                        viewModel { ChatViewModel(app, id) },
                        onBack = { nav.popBackStack() },
                        onImage = { nav.navigate(Routes.image(it)) },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        viewModel { SettingsViewModel(app) },
                        onBack = { nav.popBackStack() },
                        onLinkDevice = { nav.navigate(Routes.LINK) },
                        onDevices = { nav.navigate(Routes.DEVICES) },
                        onInstallWatch = { nav.navigate(Routes.INSTALL_WATCH) },
                        onCodexAccounts = { nav.navigate(Routes.codex()) },
                        onGateway = { nav.navigate(Routes.GATEWAY) },
                        onKeyboard = { nav.navigate(Routes.KEYBOARD) },
                    )
                }
                composable(Routes.CODEX, arguments = listOf(navArgument("first") { type = NavType.BoolType; defaultValue = false })) { entry ->
                    CodexAccountsScreen(
                        viewModel { CodexAccountsViewModel(app) },
                        firstRun = entry.arguments?.getBoolean("first") ?: false,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.GATEWAY) { GatewayScreen(viewModel { GatewayViewModel(app) }, onBack = { nav.popBackStack() }) }
                composable(Routes.KEYBOARD) { KeyboardScreen(viewModel { KeyboardViewModel(app) }, onBack = { nav.popBackStack() }) }
                composable(Routes.INSTALL_WATCH) {
                    InstallWatchScreen(
                        viewModel { InstallWatchViewModel(app) },
                        onBack = { nav.popBackStack() },
                        // Installed: link it next, in place of the installer.
                        onLinkWatch = { nav.navigate(Routes.LINK) { popUpTo(Routes.INSTALL_WATCH) { inclusive = true } } },
                    )
                }
                composable(Routes.LINK) {
                    LinkDeviceScreen(
                        viewModel { LinkViewModel(app) },
                        viewModel { XiaomiSetupViewModel(app) },
                        onBack = { nav.popBackStack() },
                        onInstallWatch = { nav.navigate(Routes.INSTALL_WATCH) { popUpTo(Routes.LINK) { inclusive = true } } },
                    )
                }
                composable(Routes.DEVICES) {
                    DevicesScreen(
                        viewModel { DevicesViewModel(app) },
                        onBack = { nav.popBackStack() },
                        onLinkDevice = { nav.navigate(Routes.LINK) },
                    )
                }
                composable(Routes.FIGURE) { FigureViewer(figureJson.orEmpty(), onClose = { nav.popBackStack() }) }
                composable(
                    Routes.IMAGE,
                    arguments = listOf(
                        navArgument("id") { type = NavType.StringType },
                        navArgument("w") { type = NavType.IntType; defaultValue = 0 },
                        navArgument("h") { type = NavType.IntType; defaultValue = 0 },
                    ),
                ) { entry ->
                    val args = entry.arguments
                    val ref = AttachmentRef(args?.getString("id").orEmpty(), width = args?.getInt("w") ?: 0, height = args?.getInt("h") ?: 0)
                    ImageViewer(ref, onClose = { nav.popBackStack() })
                }
            }
        }
    }
}

private fun NavHostController.toOnboarding() {
    if (currentDestination?.route == Routes.ONBOARDING) return
    navigate(Routes.ONBOARDING) {
        popUpTo(graph.id) { inclusive = true }
        launchSingleTop = true
    }
}
