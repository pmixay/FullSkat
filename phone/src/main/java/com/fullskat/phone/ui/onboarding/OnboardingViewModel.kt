package com.fullskat.phone.ui.onboarding

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.core.ServerEndpoint
import com.fullskat.core.net.ApiException
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.setup.InstallException
import com.fullskat.phone.setup.InstallStep
import com.fullskat.phone.setup.VdsInstaller
import com.fullskat.phone.setup.VdsLogin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** The screens of the first launch, in order. */
enum class SetupStep {
    /** The server's address, or the way to install one. */
    SERVER,

    /** The server's certificate is not signed by a CA (a server our installer made): compare and trust it. */
    TRUST,

    /** Address, user and password of a VDS to install FullSkat on. */
    VDS,

    /** Installing; the steps tick off. */
    INSTALLING,

    /** FullSkat runs: install Codex LB next to it? */
    CODEX_OFFER,

    /** Create the account (the first one sets the server's passcode). */
    SIGN_UP,
}

/** How this device joins: a new account with the server passcode, or another device's account with its linking code. */
enum class JoinMode { PASSCODE, CODE }

/** Why the address did not lead to a server. */
enum class ServerError { INVALID, UNREACHABLE, NOT_FULLSKAT }

/** Why sign-up failed. */
sealed interface SignUpError {
    data object WrongPasscode : SignUpError
    data object WrongCode : SignUpError
    data class Locked(val retryAfterSec: Int) : SignUpError
    data object Offline : SignUpError
    data class Server(val message: String) : SignUpError
}

class OnboardingViewModel(private val app: PhoneContainer) : ViewModel() {
    var step by mutableStateOf(if (app.core.api.endpoint != null) SetupStep.SIGN_UP else SetupStep.SERVER)
        private set

    // ---- the address
    var address by mutableStateOf("")
        private set
    var checking by mutableStateOf(false)
        private set
    var serverError by mutableStateOf<ServerError?>(null)
        private set

    /** The certificate to trust: the address and the SHA-256 of the certificate (also its pin). */
    var untrusted by mutableStateOf<Pair<String, String>?>(null)
        private set

    // ---- the installer
    var vdsHost by mutableStateOf("")
        private set
    var vdsUser by mutableStateOf("root")
        private set
    var vdsPassword by mutableStateOf("")
        private set
    var installSteps by mutableStateOf<List<InstallStep>>(emptyList())
        private set

    /** The step running now (the last of [installSteps]) or null when nothing runs. */
    var installing by mutableStateOf<InstallStep?>(null)
        private set
    var installError by mutableStateOf<InstallException?>(null)
        private set

    /** Codex LB was installed in this run: after sign-up, offer to add accounts. */
    var codexInstalled by mutableStateOf(false)
        private set
    private var installer: VdsInstaller? = null
    private var job: Job? = null

    // ---- sign-up
    var joinMode by mutableStateOf(JoinMode.PASSCODE)
        private set
    var passcode by mutableStateOf("")
        private set

    /** The linking code's digits as typed (shown as "1234 5678"). */
    var linkCode by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var error by mutableStateOf<SignUpError?>(null)
        private set

    val serverUrl: String? get() = app.core.api.endpoint?.url

    val canSubmit: Boolean get() = !busy && when (joinMode) {
        JoinMode.PASSCODE -> passcode.length in 4..8
        JoinMode.CODE -> linkCode.length == LINK_CODE_DIGITS
    }
    val canCheck: Boolean get() = !checking && address.isNotBlank()
    val canInstall: Boolean get() = vdsHost.isNotBlank() && vdsUser.isNotBlank() && vdsPassword.isNotEmpty() && installing == null

    fun onAddress(value: String) {
        address = value.trim()
        serverError = null
    }

    /** Checks the address: a FullSkat server there becomes this install's server. */
    fun checkAddress() {
        if (!canCheck) return
        val url = ServerEndpoint.normalize(address)
        if (url == null) {
            serverError = ServerError.INVALID
            return
        }
        checking = true
        serverError = null
        viewModelScope.launch {
            try {
                if (app.core.api.check(ServerEndpoint(url))) {
                    app.core.useServer(ServerEndpoint(url))
                    step = SetupStep.SIGN_UP
                } else {
                    serverError = ServerError.NOT_FULLSKAT
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                // A certificate no CA signed (made by our installer)? Show it, so the user can trust it.
                val cert = runCatching { app.core.api.peekCertificate(url) }.getOrNull()
                if (cert != null && e is ApiException.Network && looksLikeTls(e.message.orEmpty())) {
                    untrusted = url to ServerEndpoint.pinOf(cert)
                    step = SetupStep.TRUST
                } else {
                    serverError = ServerError.UNREACHABLE
                }
            } finally {
                checking = false
            }
        }
    }

    /** The user compared the fingerprint: pin this certificate for the address. */
    fun trust() {
        val (url, pin) = untrusted ?: return
        checking = true
        viewModelScope.launch {
            val endpoint = ServerEndpoint(url, pin)
            val ok = try {
                app.core.api.check(endpoint)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                false
            }
            checking = false
            if (ok) {
                app.core.useServer(endpoint)
                step = SetupStep.SIGN_UP
            } else {
                serverError = ServerError.NOT_FULLSKAT
                step = SetupStep.SERVER
            }
        }
    }

    fun openInstaller() {
        step = SetupStep.VDS
    }

    fun onVdsHost(value: String) {
        vdsHost = value.trim()
        installError = null
    }

    fun onVdsUser(value: String) {
        vdsUser = value.trim()
        installError = null
    }

    fun onVdsPassword(value: String) {
        vdsPassword = value
        installError = null
    }

    /** Connects to the VDS, installs the server, and makes it this install's server. */
    fun install() {
        if (!canInstall) return
        val (host, port) = VdsLogin.parseAddress(vdsHost) ?: run {
            installError = InstallException(InstallStep.CONNECT, InstallException.Reason.UNREACHABLE, "")
            return
        }
        installError = null
        installSteps = emptyList()
        step = SetupStep.INSTALLING
        job = viewModelScope.launch {
            val run = VdsInstaller(app.appContext, VdsLogin(host, port, vdsUser, vdsPassword))
            installer?.close()
            installer = run
            try {
                onStep(InstallStep.CONNECT)
                run.connect()
                val endpoint = run.installServer(::onStep)
                if (!app.core.api.check(endpoint)) {
                    throw InstallException(InstallStep.SERVICE, InstallException.Reason.FAILED, "the server does not answer from outside (firewall?)")
                }
                app.core.useServer(endpoint)
                installing = null
                step = SetupStep.CODEX_OFFER
            } catch (e: CancellationException) {
                run.close()
                throw e
            } catch (e: InstallException) {
                installError = e
                installing = null
                run.close()
            } catch (e: ApiException) {
                installError = InstallException(InstallStep.SERVICE, InstallException.Reason.FAILED, "the server does not answer from outside (firewall?)")
                installing = null
                run.close()
            }
        }
    }

    /** Installs Codex LB on the same VDS (still connected), then on to the account. */
    fun installCodex() {
        val run = installer ?: return skipCodex()
        installError = null
        step = SetupStep.INSTALLING
        job = viewModelScope.launch {
            try {
                run.installCodexLb(::onStep)
                codexInstalled = true
                finishInstaller()
            } catch (e: CancellationException) {
                throw e
            } catch (e: InstallException) {
                installError = e
                installing = null
            }
        }
    }

    fun skipCodex() = finishInstaller()

    /** Back from a failed step: the form again (the installer can be run again, it picks up where things are). */
    fun backToForm() {
        job?.cancel()
        installer?.close()
        installer = null
        installing = null
        installError = null
        step = if (app.core.api.endpoint != null && installSteps.contains(InstallStep.CODEX_LB)) SetupStep.SIGN_UP else SetupStep.VDS
    }

    fun back() {
        when (step) {
            SetupStep.TRUST, SetupStep.VDS -> step = SetupStep.SERVER
            SetupStep.SIGN_UP -> changeServer()
            else -> Unit
        }
    }

    /** Sign-up screen → a different server. */
    fun changeServer() {
        app.core.useServer(null)
        error = null
        step = SetupStep.SERVER
    }

    private fun finishInstaller() {
        installer?.close()
        installer = null
        installing = null
        vdsPassword = ""
        step = SetupStep.SIGN_UP
    }

    private fun onStep(s: InstallStep) {
        installing = s
        if (s !in installSteps) installSteps = installSteps + s
    }

    fun onPasscode(value: String) {
        passcode = value.filter { it.isDigit() }.take(8)
        error = null
    }

    fun onJoinMode(mode: JoinMode) {
        joinMode = mode
        error = null
    }

    fun onLinkCode(value: String) {
        linkCode = value.filter { it.isDigit() }.take(LINK_CODE_DIGITS)
        error = null
    }

    /** Signs in with the passcode or the linking code, whichever [joinMode] says. */
    fun submit(onDone: (firstSetup: Boolean, addAccounts: Boolean) -> Unit) = when (joinMode) {
        JoinMode.PASSCODE -> register(onDone)
        JoinMode.CODE -> joinWithCode(onDone)
    }

    /**
     * Joins the account of the device that shows the linking code: its dialogs sync here. Nothing to set up after,
     * so [onDone] gets (false, false).
     */
    fun joinWithCode(onDone: (firstSetup: Boolean, addAccounts: Boolean) -> Unit) {
        if (!canSubmit) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                app.core.account.signInWithCode(linkCode, app.deviceName)
                app.onSignedIn()
                onDone(false, false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException.WrongCode) {
                error = SignUpError.WrongCode
            } catch (e: ApiException) {
                error = failure(e)
            } finally {
                busy = false
            }
        }
    }

    private fun failure(e: ApiException): SignUpError = when (e) {
        is ApiException.Locked -> SignUpError.Locked(e.retryAfterSec)
        is ApiException.RateLimited -> SignUpError.Locked(e.retryAfterSec)
        is ApiException.Network -> SignUpError.Offline
        else -> SignUpError.Server(e.message.orEmpty())
    }

    /**
     * Creates the account; [onDone] gets whether this was the first account on the server (the passcode was set) and
     * whether to offer adding ChatGPT accounts next (the owner of a server with an empty Codex LB).
     */
    fun register(onDone: (firstSetup: Boolean, addAccounts: Boolean) -> Unit) {
        if (!canSubmit) return
        busy = true
        error = null
        viewModelScope.launch {
            try {
                val session = app.core.account.register(passcode, app.deviceName)
                app.onSignedIn()
                val addAccounts = session.owner && runCatching {
                    val token = session.token
                    app.core.api.gateway(token).managed && app.core.api.codexAccounts(token).isEmpty()
                }.getOrDefault(codexInstalled)
                onDone(session.firstSetup, addAccounts)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException.WrongPasscode) {
                error = SignUpError.WrongPasscode
            } catch (e: ApiException) {
                error = failure(e)
            } finally {
                busy = false
            }
        }
    }

    override fun onCleared() {
        installer?.close()
    }

    internal fun show(step: SetupStep, error: SignUpError? = null, mode: JoinMode = JoinMode.PASSCODE, code: String = "") {
        this.step = step
        this.error = error
        joinMode = mode
        linkCode = code
    }

    internal fun showInstall(steps: List<InstallStep>, running: InstallStep?, failed: InstallException? = null) {
        step = SetupStep.INSTALLING
        installSteps = steps
        installing = running
        installError = failed
    }

    internal fun showUntrusted(url: String, pin: String) {
        untrusted = url to pin
        step = SetupStep.TRUST
    }

    internal fun showServerError(e: ServerError?, typed: String = "") {
        address = typed
        serverError = e
        step = SetupStep.SERVER
    }

    internal fun showVds(host: String, user: String, error: InstallException? = null) {
        vdsHost = host
        vdsUser = user
        vdsPassword = "secret"
        installError = error
        step = SetupStep.VDS
    }

    private companion object {
        const val LINK_CODE_DIGITS = 8

        fun looksLikeTls(message: String): Boolean {
            val m = message.lowercase()
            return "certificate" in m || "trust anchor" in m || "ssl" in m || "handshake" in m || "pkix" in m
        }
    }
}
