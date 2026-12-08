package com.fullskat.phone.ui.admin

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.fullskat.core.net.ApiException
import com.fullskat.core.net.Gateway
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.PhoneContainer
import com.fullskat.phone.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The server's OpenAI-compatible gateway: a Codex LB on another machine (used, not managed) or any OpenAI Responses
 * endpoint. Empty: the server's own configuration (for example its local Codex LB).
 */
class GatewayViewModel(private val app: PhoneContainer) : ViewModel() {
    var gateway by mutableStateOf<Gateway?>(null)
        private set
    var baseUrl by mutableStateOf("")
        private set
    var apiKey by mutableStateOf("")
        private set
    var models by mutableStateOf("")
        private set
    var busy by mutableStateOf(true)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var saved by mutableStateOf(false)
        private set

    init {
        viewModelScope.launch {
            call { app.core.api.gateway(it) }?.let(::fill)
            busy = false
        }
    }

    fun onBaseUrl(v: String) { baseUrl = v.trim(); saved = false }
    fun onApiKey(v: String) { apiKey = v.trim(); saved = false }
    fun onModels(v: String) { models = v; saved = false }

    fun save() = put(baseUrl, apiKey.ifBlank { null }, models)

    /** Back to the server's own configuration. */
    fun reset() = put("", null, "")

    private fun put(url: String, key: String?, models: String) {
        busy = true
        viewModelScope.launch {
            call { app.core.api.putGateway(it, url, key, models) }?.let {
                fill(it)
                apiKey = ""
                saved = true
                app.core.account.refresh() // the model list changes with the gateway
            }
            busy = false
        }
    }

    private fun fill(g: Gateway) {
        gateway = g
        baseUrl = if (g.source == "app") g.baseUrl else ""
        models = g.models
    }

    private suspend fun <T> call(block: suspend (String) -> T): T? {
        val token = app.core.session.token() ?: return null
        error = null
        return try {
            block(token)
        } catch (e: CancellationException) {
            throw e
        } catch (e: ApiException.Forbidden) {
            error = FORBIDDEN
            null
        } catch (e: ApiException.Network) {
            error = OFFLINE
            null
        } catch (e: ApiException) {
            error = e.message.orEmpty()
            null
        }
    }

    internal fun show(g: Gateway, url: String = "", error: String? = null) {
        gateway = g
        baseUrl = url
        busy = false
        this.error = error
    }

    companion object {
        const val FORBIDDEN = "\u0000forbidden"
        const val OFFLINE = "\u0000offline"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GatewayScreen(vm: GatewayViewModel, onBack: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.gateway_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.gateway_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val g = vm.gateway
            if (g != null) Status(g)
            OutlinedTextField(
                value = vm.baseUrl,
                onValueChange = vm::onBaseUrl,
                label = { Text(stringResource(R.string.gateway_url)) },
                singleLine = true,
                enabled = !vm.busy,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.apiKey,
                onValueChange = vm::onApiKey,
                label = { Text(stringResource(R.string.gateway_key)) },
                supportingText = { Text(stringResource(if (g?.hasKey == true && g.source == "app") R.string.gateway_key_kept else R.string.gateway_key_hint)) },
                singleLine = true,
                enabled = !vm.busy,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = vm.models,
                onValueChange = vm::onModels,
                label = { Text(stringResource(R.string.gateway_models)) },
                supportingText = { Text(stringResource(R.string.gateway_models_hint)) },
                singleLine = true,
                enabled = !vm.busy,
                modifier = Modifier.fillMaxWidth(),
            )
            vm.error?.let {
                Text(
                    when (it) {
                        GatewayViewModel.FORBIDDEN -> stringResource(R.string.admin_not_owner)
                        GatewayViewModel.OFFLINE -> stringResource(R.string.err_network)
                        else -> stringResource(R.string.codex_failed, it)
                    },
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (vm.saved) Text(stringResource(R.string.gateway_saved), color = Ember.accent)
            Button(onClick = vm::save, enabled = !vm.busy && vm.baseUrl.isNotBlank(), modifier = Modifier.fillMaxWidth().height(52.dp)) {
                if (vm.busy) CircularProgressIndicator(color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp, modifier = Modifier.height(22.dp))
                else Text(stringResource(R.string.gateway_save))
            }
            if (g?.source == "app") {
                TextButton(onClick = vm::reset, enabled = !vm.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.gateway_reset)) }
            }
        }
    }
}

@Composable
private fun Status(g: Gateway) {
    val text = when (g.source) {
        "app" -> stringResource(R.string.gateway_using_app, g.baseUrl)
        "env" -> if (g.managed) stringResource(R.string.gateway_using_local) else stringResource(R.string.gateway_using_env, g.baseUrl)
        else -> stringResource(R.string.gateway_none)
    }
    val health = when (g.providerOk) {
        true -> stringResource(R.string.gateway_ok)
        false -> stringResource(R.string.gateway_failing, g.providerReason)
        null -> null
    }
    Box(Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(16.dp)).padding(14.dp), contentAlignment = Alignment.CenterStart) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            if (health != null) Text(health, style = MaterialTheme.typography.bodySmall, color = if (g.providerOk == true) Ember.accent else Ember.error)
        }
    }
    Spacer(Modifier.height(4.dp))
}
