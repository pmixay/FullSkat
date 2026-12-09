package com.fullskat.watch.ui.link

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.fullskat.core.Probe
import com.fullskat.core.ServerEndpoint
import com.fullskat.core.ServerProbe
import com.fullskat.core.net.ApiException
import com.fullskat.watch.AppContainer
import com.fullskat.watch.tile.FullSkatTileService
import com.fullskat.watch.ui.AppViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class AddressError { INVALID, UNREACHABLE, NOT_FULLSKAT }

sealed interface CodeError {
    data object Wrong : CodeError
    data object Offline : CodeError
    data class Locked(val retryAfterSec: Int) : CodeError
    data object Server : CodeError
}

/** Linking this watch with a code: the server's address, its certificate when no CA signed it, then the code. */
sealed interface CodeLinkState {
    data class Address(val text: String, val checking: Boolean = false, val error: AddressError? = null) : CodeLinkState

    /** The certificate to compare with the phone's Link a device screen before trusting it. */
    data class Trust(val address: String, val url: String, val pin: String, val checking: Boolean = false) : CodeLinkState

    data class Code(
        val address: String,
        val endpoint: ServerEndpoint,
        val digits: String = "",
        val joining: Boolean = false,
        val error: CodeError? = null,
    ) : CodeLinkState

    data object Linked : CodeLinkState
}

/**
 * The watch joins an account with a linking code from a signed-in device (the phone's Settings → Link a device), as
 * a phone would at sign-in, when the phone cannot find it over Bluetooth. The phone's own search keeps running.
 */
class CodeLinkViewModel(private val container: AppContainer) : ViewModel() {
    private val core get() = container.core

    private val _state = MutableStateFlow<CodeLinkState>(
        CodeLinkState.Address(core.api.endpoint?.url?.removePrefix("https://").orEmpty()),
    )
    val state: StateFlow<CodeLinkState> = _state.asStateFlow()

    fun onAddress(text: String) {
        _state.value = CodeLinkState.Address(text.trim())
    }

    fun checkAddress() {
        val s = _state.value as? CodeLinkState.Address ?: return
        if (s.text.isBlank() || s.checking) return
        _state.value = s.copy(checking = true, error = null)
        viewModelScope.launch {
            _state.value = when (val p = ServerProbe.probe(core.api, s.text)) {
                is Probe.Found -> CodeLinkState.Code(s.text, p.endpoint)
                is Probe.Untrusted -> CodeLinkState.Trust(s.text, p.url, p.pin)
                Probe.Invalid -> s.copy(error = AddressError.INVALID)
                Probe.NotFullSkat -> s.copy(error = AddressError.NOT_FULLSKAT)
                Probe.Unreachable -> s.copy(error = AddressError.UNREACHABLE)
            }
        }
    }

    fun trust() {
        val s = _state.value as? CodeLinkState.Trust ?: return
        if (s.checking) return
        _state.value = s.copy(checking = true)
        viewModelScope.launch {
            val endpoint = ServerProbe.trust(core.api, s.url, s.pin)
            _state.value = if (endpoint != null) CodeLinkState.Code(s.address, endpoint)
            else CodeLinkState.Address(s.address, error = AddressError.NOT_FULLSKAT)
        }
    }

    fun digit(d: Char) {
        val s = _state.value as? CodeLinkState.Code ?: return
        if (s.joining || s.digits.length >= DIGITS || !d.isDigit()) return
        _state.value = s.copy(digits = s.digits + d, error = null)
    }

    fun deleteDigit() {
        val s = _state.value as? CodeLinkState.Code ?: return
        if (s.joining) return
        _state.value = s.copy(digits = s.digits.dropLast(1), error = null)
    }

    /** Redeems the code on that server: this watch gets its own session on the code's account. */
    fun join() {
        val s = _state.value as? CodeLinkState.Code ?: return
        if (s.joining || s.digits.length != DIGITS) return
        _state.value = s.copy(joining = true, error = null)
        viewModelScope.launch {
            val before = core.api.endpoint
            core.useServer(s.endpoint)
            try {
                core.account.signInWithCode(s.digits, AppViewModel.deviceName())
                container.phoneLink.reset()
                FullSkatTileService.requestUpdate(container.appContext)
                _state.value = CodeLinkState.Linked
            } catch (e: CancellationException) {
                throw e
            } catch (e: ApiException) {
                core.useServer(before)
                val error = when (e) {
                    is ApiException.WrongCode -> CodeError.Wrong
                    is ApiException.Network -> CodeError.Offline
                    is ApiException.Locked -> CodeError.Locked(e.retryAfterSec)
                    is ApiException.RateLimited -> CodeError.Locked(e.retryAfterSec)
                    else -> CodeError.Server
                }
                // A wrong code is typed again from scratch.
                _state.value = s.copy(joining = false, error = error, digits = if (error == CodeError.Wrong) "" else s.digits)
            }
        }
    }

    /** One step back; false when there is none here (leave the screen). */
    fun back(): Boolean {
        _state.value = when (val s = _state.value) {
            is CodeLinkState.Trust -> CodeLinkState.Address(s.address)
            is CodeLinkState.Code -> if (s.joining) return true else CodeLinkState.Address(s.address)
            else -> return false
        }
        return true
    }

    internal fun show(state: CodeLinkState) {
        _state.value = state
    }

    class Factory(private val container: AppContainer) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = CodeLinkViewModel(container) as T
    }

    companion object {
        const val DIGITS = 8
    }
}
