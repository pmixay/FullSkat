package com.fullskat.phone.ui.admin

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.CodexAccount
import com.fullskat.core.net.CodexSignIn
import com.fullskat.phone.PhoneContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

sealed interface AccountsState {
    data object Loading : AccountsState
    data class Loaded(val accounts: List<CodexAccount>) : AccountsState

    /** This server has no Codex LB of its own (an external gateway is used without managing it, or none). */
    data object NotManaged : AccountsState

    /** Only the server's owner manages its accounts. */
    data object NotOwner : AccountsState
    data object Offline : AccountsState
    data class Failed(val message: String) : AccountsState
}

/** Adding an account: the sign-in started on the server and where it stands. */
sealed interface SignInState {
    data object Starting : SignInState
    data class Waiting(val signIn: CodexSignIn, val startedAt: Long = System.currentTimeMillis()) : SignInState
    data object Done : SignInState
    data class Failed(val message: String) : SignInState
}

/** The owner's ChatGPT accounts in the server's Codex LB, with their 5-hour and weekly limits. */
class CodexAccountsViewModel(private val app: PhoneContainer) : ViewModel() {
    var state by mutableStateOf<AccountsState>(AccountsState.Loading)
        private set
    var signIn by mutableStateOf<SignInState?>(null)
        private set
    var actionFailed by mutableStateOf<String?>(null)
        private set
    private var poll: Job? = null

    init {
        load()
    }

    fun load() = viewModelScope.launch {
        val token = app.core.session.token() ?: return@launch
        if (state !is AccountsState.Loaded) state = AccountsState.Loading
        state = try {
            AccountsState.Loaded(app.core.api.codexAccounts(token))
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            stateFor(e)
        }
    }

    /** [method]: "device" (a code to enter on OpenAI's page) or "browser" (a sign-in link). */
    fun start(method: String) {
        poll?.cancel()
        signIn = SignInState.Starting
        poll = viewModelScope.launch {
            val token = app.core.session.token() ?: return@launch
            try {
                val started = app.core.api.codexSignIn(token, method)
                signIn = SignInState.Waiting(started)
                if (started.method == "device") follow(token, started)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                signIn = SignInState.Failed(e.message.orEmpty())
            }
        }
    }

    /** The browser method: the address the sign-in ended on (it cannot load: it points at the server's localhost). */
    fun submitCallback(url: String) {
        val waiting = signIn as? SignInState.Waiting ?: return
        if (url.isBlank()) return
        poll?.cancel()
        poll = viewModelScope.launch {
            val token = app.core.session.token() ?: return@launch
            try {
                val (status, error) = app.core.api.codexSignInCallback(token, waiting.signIn.flowId, url.trim())
                finish(status, error)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                signIn = SignInState.Failed(e.message.orEmpty())
            }
        }
    }

    fun closeSignIn() {
        poll?.cancel()
        signIn = null
    }

    /** [action]: "pause", "resume" or "delete". */
    fun act(account: CodexAccount, action: String) = viewModelScope.launch {
        val token = app.core.session.token() ?: return@launch
        try {
            app.core.api.codexAccountAction(token, account.id, action)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException) {
            actionFailed = e.message.orEmpty()
        }
        load()
    }

    fun dismissError() {
        actionFailed = null
    }

    private suspend fun follow(token: String, started: CodexSignIn) {
        val deadline = System.currentTimeMillis() + (started.expiresIn.takeIf { it > 0 } ?: 900) * 1000L
        while (System.currentTimeMillis() < deadline) {
            delay(started.interval * 1000L)
            val (status, error) = try {
                app.core.api.codexSignInStatus(token, started.flowId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                continue // a dropped connection: keep waiting
            }
            if (status != "pending") {
                finish(status, error)
                return
            }
        }
        signIn = SignInState.Failed("")
    }

    private fun finish(status: String, error: String) {
        if (status == "success") {
            signIn = SignInState.Done
            load()
        } else {
            signIn = SignInState.Failed(error)
        }
    }

    private fun stateFor(e: ApiException): AccountsState = when {
        e is ApiException.NotFound && e.code == "not_configured" -> AccountsState.NotManaged
        e is ApiException.Forbidden -> AccountsState.NotOwner
        e is ApiException.Network -> AccountsState.Offline
        else -> AccountsState.Failed(e.message.orEmpty())
    }

    internal fun show(state: AccountsState, signIn: SignInState? = null) {
        this.state = state
        this.signIn = signIn
    }
}
