package com.fullskat.phone.ui.onboarding

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.setup.InstallException
import com.fullskat.phone.setup.InstallStep
import com.fullskat.phone.ui.durationText

/** First launch: choose (or install) the server, then create the account. */
@Composable
fun OnboardingScreen(vm: OnboardingViewModel, onDone: (firstSetup: Boolean, addAccounts: Boolean) -> Unit) {
    BackHandler(enabled = vm.step == SetupStep.TRUST || vm.step == SetupStep.VDS) { vm.back() }
    Page {
        when (vm.step) {
            SetupStep.SERVER -> ServerStep(vm)
            SetupStep.TRUST -> TrustStep(vm)
            SetupStep.VDS -> VdsStep(vm)
            SetupStep.INSTALLING -> InstallingStep(vm)
            SetupStep.CODEX_OFFER -> CodexOfferStep(vm)
            SetupStep.SIGN_UP -> SignUpStep(vm, onDone)
        }
    }
}

@Composable
private fun Page(content: @Composable ColumnScope.() -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .safeDrawingPadding()
            .imePadding(),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .widthIn(max = 480.dp)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            content = content,
        )
    }
}

@Composable
private fun Header(title: String, body: String?, icon: Painter = painterResource(R.drawable.ic_mic)) {
    Box(Modifier.size(88.dp).background(Ember.accent.copy(alpha = 0.16f), CircleShape), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = Ember.accent, modifier = Modifier.size(44.dp))
    }
    Spacer(Modifier.height(20.dp))
    Text(title, style = MaterialTheme.typography.headlineMedium, color = Ember.accent, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    if (body != null) {
        Spacer(Modifier.height(8.dp))
        Text(body, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
    Spacer(Modifier.height(32.dp))
}

@Composable
private fun PrimaryButton(text: String, enabled: Boolean, busy: Boolean = false, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled && !busy, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        if (busy) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.onPrimary)
        else Text(text, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun ErrorText(text: String) {
    Spacer(Modifier.height(8.dp))
    Text(text, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
}

// ---------------------------------------------------------------- the server

@Composable
private fun ServerStep(vm: OnboardingViewModel) {
    val focus = LocalFocusManager.current
    Header(stringResource(R.string.app_name), stringResource(R.string.setup_server_intro))
    // No example address and no hint: the person running the server knows where it is.
    OutlinedTextField(
        value = vm.address,
        onValueChange = vm::onAddress,
        label = { Text(stringResource(R.string.setup_server_address)) },
        singleLine = true,
        enabled = !vm.checking,
        isError = vm.serverError != null,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
        keyboardActions = KeyboardActions(onGo = {
            focus.clearFocus()
            vm.checkAddress()
        }),
        modifier = Modifier.fillMaxWidth(),
    )
    vm.serverError?.let { e ->
        ErrorText(
            stringResource(
                when (e) {
                    ServerError.INVALID -> R.string.setup_server_invalid
                    ServerError.UNREACHABLE -> R.string.setup_server_unreachable
                    ServerError.NOT_FULLSKAT -> R.string.setup_server_not_fullskat
                },
            ),
        )
    }
    Spacer(Modifier.height(20.dp))
    PrimaryButton(stringResource(R.string.setup_continue), enabled = vm.canCheck, busy = vm.checking) {
        focus.clearFocus()
        vm.checkAddress()
    }
    Spacer(Modifier.height(28.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = Ember.outline)
        Text(stringResource(R.string.setup_or), modifier = Modifier.padding(horizontal = 16.dp), color = Ember.label, style = MaterialTheme.typography.labelLarge)
        HorizontalDivider(Modifier.weight(1f), color = Ember.outline)
    }
    Spacer(Modifier.height(28.dp))
    OutlinedButton(onClick = vm::openInstaller, enabled = !vm.checking, modifier = Modifier.fillMaxWidth().height(52.dp)) {
        Text(stringResource(R.string.setup_install_vds), style = MaterialTheme.typography.titleMedium)
    }
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.setup_install_vds_desc), style = MaterialTheme.typography.bodySmall, color = Ember.label, textAlign = TextAlign.Center)
}

@Composable
private fun TrustStep(vm: OnboardingViewModel) {
    val (url, pin) = vm.untrusted ?: return
    Header(stringResource(R.string.setup_trust_title), stringResource(R.string.setup_trust_body, url.removePrefix("https://")), painterResource(R.drawable.ic_devices))
    Text(
        fingerprint(pin),
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodyMedium,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(12.dp)).padding(16.dp),
    )
    Spacer(Modifier.height(12.dp))
    Text(stringResource(R.string.setup_trust_where), style = MaterialTheme.typography.bodySmall, color = Ember.label, textAlign = TextAlign.Center)
    Spacer(Modifier.height(24.dp))
    PrimaryButton(stringResource(R.string.setup_trust_button), enabled = true, busy = vm.checking, onClick = vm::trust)
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = vm::back) { Text(stringResource(R.string.back)) }
}

/** "AB12 CD34 …": the SHA-256 in groups of four, four groups a line. */
internal fun fingerprint(pin: String): String =
    pin.uppercase().chunked(4).chunked(4).joinToString("\n") { it.joinToString(" ") }

// ---------------------------------------------------------------- the installer

@Composable
private fun VdsStep(vm: OnboardingViewModel) {
    val focus = LocalFocusManager.current
    Header(stringResource(R.string.setup_vds_title), stringResource(R.string.setup_vds_body), painterResource(R.drawable.ic_install))
    OutlinedTextField(
        value = vm.vdsHost,
        onValueChange = vm::onVdsHost,
        label = { Text(stringResource(R.string.setup_vds_ip)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = vm.vdsUser,
        onValueChange = vm::onVdsUser,
        label = { Text(stringResource(R.string.setup_vds_user)) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Next, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
    Spacer(Modifier.height(12.dp))
    OutlinedTextField(
        value = vm.vdsPassword,
        onValueChange = vm::onVdsPassword,
        label = { Text(stringResource(R.string.setup_vds_password)) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            focus.clearFocus()
            vm.install()
        }),
        modifier = Modifier.fillMaxWidth(),
    )
    vm.installError?.let { ErrorText(installErrorText(it)) }
    Spacer(Modifier.height(20.dp))
    PrimaryButton(stringResource(R.string.setup_vds_install), enabled = vm.canInstall) {
        focus.clearFocus()
        vm.install()
    }
    Spacer(Modifier.height(16.dp))
    Note(stringResource(R.string.setup_vds_note))
    Spacer(Modifier.height(8.dp))
    TextButton(onClick = vm::back) { Text(stringResource(R.string.back)) }
}

@Composable
private fun InstallingStep(vm: OnboardingViewModel) {
    val failed = vm.installError
    val codex = InstallStep.CODEX_LB in vm.installSteps
    Header(
        stringResource(if (codex) R.string.setup_codex_installing else R.string.setup_installing),
        stringResource(if (failed != null) R.string.setup_install_failed else R.string.setup_installing_body),
        painterResource(R.drawable.ic_install),
    )
    val steps = if (codex) listOf(InstallStep.CODEX_LB)
    else listOf(InstallStep.CONNECT, InstallStep.PACKAGES, InstallStep.SERVER, InstallStep.CERTIFICATE, InstallStep.SERVICE)
    Column(Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(16.dp)).padding(vertical = 8.dp)) {
        steps.forEach { s ->
            val state = when {
                failed?.step == s -> StepState.FAILED
                vm.installing == s -> StepState.RUNNING
                s in vm.installSteps -> StepState.DONE
                else -> StepState.WAITING
            }
            StepRow(stepName(s), state)
        }
    }
    if (failed != null) {
        Spacer(Modifier.height(16.dp))
        Text(installErrorText(failed), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.fillMaxWidth())
        if (failed.reason == InstallException.Reason.FAILED && failed.message.orEmpty().isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text(
                failed.message.orEmpty(),
                fontFamily = FontFamily.Monospace,
                style = MaterialTheme.typography.bodySmall,
                color = Ember.label,
                modifier = Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(12.dp)).padding(12.dp),
            )
        }
        Spacer(Modifier.height(20.dp))
        if (codex) {
            PrimaryButton(stringResource(R.string.setup_retry), enabled = true, onClick = vm::installCodex)
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = vm::skipCodex, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.setup_codex_skip)) }
        } else {
            PrimaryButton(stringResource(R.string.setup_retry), enabled = true, onClick = vm::install)
            Spacer(Modifier.height(8.dp))
            TextButton(onClick = vm::backToForm) { Text(stringResource(R.string.back)) }
        }
    } else {
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.setup_installing_wait), style = MaterialTheme.typography.bodySmall, color = Ember.label, textAlign = TextAlign.Center)
    }
}

private enum class StepState { WAITING, RUNNING, DONE, FAILED }

@Composable
private fun StepRow(name: String, state: StepState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when (state) {
                StepState.RUNNING -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Ember.accent)
                StepState.DONE -> Icon(Icons.Default.Check, contentDescription = null, tint = Ember.accent)
                StepState.FAILED -> Icon(Icons.Default.Warning, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                StepState.WAITING -> Box(Modifier.size(8.dp).background(Ember.outline, CircleShape))
            }
        }
        Text(
            name,
            style = MaterialTheme.typography.bodyLarge,
            color = if (state == StepState.WAITING) Ember.label else MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun stepName(s: InstallStep): String = stringResource(
    when (s) {
        InstallStep.CONNECT -> R.string.setup_step_connect
        InstallStep.PACKAGES -> R.string.setup_step_packages
        InstallStep.SERVER -> R.string.setup_step_server
        InstallStep.CERTIFICATE -> R.string.setup_step_certificate
        InstallStep.SERVICE -> R.string.setup_step_service
        InstallStep.CODEX_LB -> R.string.setup_step_codex
    },
)

@Composable
private fun installErrorText(e: InstallException): String = when (e.reason) {
    InstallException.Reason.UNREACHABLE -> stringResource(R.string.setup_err_unreachable)
    InstallException.Reason.LOGIN -> stringResource(R.string.setup_err_login)
    InstallException.Reason.NO_SUDO -> stringResource(R.string.setup_err_sudo)
    InstallException.Reason.FAILED -> stringResource(R.string.setup_err_failed, stepName(e.step))
}

@Composable
private fun CodexOfferStep(vm: OnboardingViewModel) {
    Header(stringResource(R.string.setup_installed_title), stringResource(R.string.setup_installed_body, vm.serverUrl.orEmpty().removePrefix("https://")), painterResource(R.drawable.ic_sync))
    Column(Modifier.fillMaxWidth().background(Ember.surface, RoundedCornerShape(16.dp)).padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.setup_codex_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Text(stringResource(R.string.setup_codex_body), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Spacer(Modifier.height(24.dp))
    PrimaryButton(stringResource(R.string.setup_codex_install), enabled = true, onClick = vm::installCodex)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = vm::skipCodex, modifier = Modifier.fillMaxWidth().height(52.dp)) { Text(stringResource(R.string.setup_codex_skip)) }
}

// ---------------------------------------------------------------- the account

@Composable
private fun SignUpStep(vm: OnboardingViewModel, onDone: (firstSetup: Boolean, addAccounts: Boolean) -> Unit) {
    val focus = LocalFocusManager.current
    Header(stringResource(R.string.app_name), stringResource(R.string.onboarding_intro))
    OutlinedTextField(
        value = vm.passcode,
        onValueChange = vm::onPasscode,
        label = { Text(stringResource(R.string.onboarding_passcode)) },
        supportingText = { Text(stringResource(R.string.onboarding_passcode_hint)) },
        singleLine = true,
        enabled = !vm.busy,
        isError = vm.error is SignUpError.WrongPasscode,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = {
            focus.clearFocus()
            vm.register(onDone)
        }),
        modifier = Modifier.fillMaxWidth(),
    )
    vm.error?.let { ErrorText(signUpErrorText(it)) }
    Spacer(Modifier.height(20.dp))
    PrimaryButton(stringResource(R.string.onboarding_sign_up), enabled = vm.canSubmit, busy = vm.busy) {
        focus.clearFocus()
        vm.register(onDone)
    }
    Spacer(Modifier.height(28.dp))
    Note(stringResource(R.string.onboarding_first_note))
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            stringResource(R.string.onboarding_server, vm.serverUrl.orEmpty().removePrefix("https://")),
            style = MaterialTheme.typography.bodySmall,
            color = Ember.label,
            modifier = Modifier.weight(1f, fill = false),
        )
        TextButton(onClick = vm::changeServer, enabled = !vm.busy) { Text(stringResource(R.string.setup_change_server)) }
    }
}

@Composable
private fun Note(text: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceContainer, RoundedCornerShape(16.dp))
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Default.Info, contentDescription = null, tint = Ember.label, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun signUpErrorText(e: SignUpError): String = when (e) {
    SignUpError.WrongPasscode -> stringResource(R.string.onboarding_wrong)
    is SignUpError.Locked -> stringResource(R.string.onboarding_locked, durationText(e.retryAfterSec))
    SignUpError.Offline -> stringResource(R.string.onboarding_offline)
    is SignUpError.Server -> stringResource(R.string.onboarding_server_error, e.message)
}
