package com.fullskat.phone.ui.keyboard

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.fullskat.core.ui.theme.Ember
import com.fullskat.phone.R
import com.fullskat.phone.keyboard.CodeKeyboard
import com.fullskat.phone.keyboard.KeyStrokes
import com.fullskat.phone.keyboard.KeyboardStore
import com.fullskat.phone.keyboard.LayoutKeys
import com.fullskat.phone.keyboard.TypingPattern
import com.fullskat.phone.ui.ConfirmDialog
import com.fullskat.phone.ui.SectionHeader
import com.fullskat.phone.ui.durationText
import com.fullskat.phone.ui.settings.RowIcon
import com.fullskat.phone.ui.settings.Searching
import com.fullskat.phone.ui.settings.listColors
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
fun KeyboardScreen(vm: KeyboardViewModel, onBack: () -> Unit) {
    val board by vm.board.collectAsStateWithLifecycle()
    val pattern by vm.pattern.collectAsStateWithLifecycle()
    val search by vm.search.collectAsStateWithLifecycle()
    val state by vm.keyboard.state.collectAsStateWithLifecycle()
    val pcScreen by vm.pcScreen.collectAsStateWithLifecycle()
    // Both are asked as one question ("nearby devices").
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        if (granted.values.all { it }) vm.look() else vm.denied()
    }
    val sample = stringResource(R.string.kb_test_text)
    KeyboardContent(
        board = board,
        search = search,
        state = state,
        pattern = pattern,
        onPattern = vm::setPattern,
        onLook = { permission.launch(arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)) },
        onPair = vm::pair,
        onForget = vm::forget,
        onTest = { vm.test(sample) },
        pcScreen = pcScreen,
        onPcScreen = vm::setPcScreen,
        onBack = onBack,
        bar = { TypingBar(vm.keyboard, Modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 10.dp)) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun KeyboardContent(
    board: KeyboardStore.Board?,
    search: BoardSearch,
    state: CodeKeyboard.State,
    pattern: TypingPattern,
    onPattern: (TypingPattern) -> Unit,
    onLook: () -> Unit,
    onPair: (KeyboardStore.Board) -> Unit,
    onForget: () -> Unit,
    onTest: () -> Unit,
    pcScreen: Boolean = false,
    onPcScreen: (Boolean) -> Unit = {},
    onBack: () -> Unit,
    bar: @Composable () -> Unit = {},
) {
    var forgetting by remember { mutableStateOf(false) }
    var choosingLayout by remember { mutableStateOf(false) }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.kb_title)) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back)) } },
            )
        },
        bottomBar = { bar() },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            if (board == null) {
                item { SetupCard(search, onLook, onPair) }
            } else {
                item {
                    ListItem(
                        leadingContent = { RowIcon(painterResource(com.fullskat.core.R.drawable.ic_keyboard)) },
                        headlineContent = { Text(board.name) },
                        supportingContent = { Text(stringResource(R.string.kb_ready)) },
                        colors = listColors(),
                    )
                }
                item {
                    Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val typing = state is CodeKeyboard.State.Typing || state is CodeKeyboard.State.Connecting
                        Button(onClick = onTest, enabled = !typing) { Text(stringResource(R.string.kb_test)) }
                        TextButton(onClick = { forgetting = true }) { Text(stringResource(R.string.kb_forget), color = Ember.error) }
                    }
                }
            }

            item { SectionHeader(stringResource(R.string.kb_rhythm)) }
            item {
                Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Preset(R.string.kb_fast, TypingPattern.FAST, pattern, onPattern)
                    Preset(R.string.kb_normal, TypingPattern.NORMAL, pattern, onPattern)
                    Preset(R.string.kb_human, TypingPattern.HUMAN, pattern, onPattern)
                }
            }
            item {
                val secs = remember(pattern) { (KeyStrokes(pattern.copy(startDelayMs = 0, variation = 0)).build(SAMPLE, "c").durationMs / 1000).toInt() }
                Text(
                    stringResource(R.string.kb_estimate, durationText(secs.coerceAtLeast(1))),
                    style = MaterialTheme.typography.bodySmall,
                    color = Ember.label,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            item {
                StepSlider(stringResource(R.string.kb_delay), DELAYS, pattern.delayMs, { msText(it) }) { onPattern(pattern.copy(delayMs = it)) }
            }
            item {
                StepSlider(stringResource(R.string.kb_at_once), AT_ONCE, pattern.atOnce, { it.toString() }, stringResource(R.string.kb_at_once_desc)) {
                    onPattern(pattern.copy(atOnce = it))
                }
            }
            item {
                StepSlider(stringResource(R.string.kb_variation), VARIATIONS, pattern.variation, { if (it == 0) stringResource(R.string.kb_even) else "±$it%" }) {
                    onPattern(pattern.copy(variation = it))
                }
            }
            item {
                StepSlider(stringResource(R.string.kb_line_pause), LINE_PAUSES, pattern.linePauseMs, { msText(it) }) { onPattern(pattern.copy(linePauseMs = it)) }
            }
            item {
                StepSlider(stringResource(R.string.kb_hold), HOLDS, pattern.holdMs, { msText(it) }, stringResource(R.string.kb_hold_desc)) {
                    onPattern(pattern.copy(holdMs = it))
                }
            }

            if (board != null) {
                item { SectionHeader(stringResource(R.string.scr_title)) }
                item {
                    SwitchRow(R.string.scr_title, R.string.scr_desc, pcScreen, onPcScreen)
                }
                if (pcScreen) item {
                    Text(
                        stringResource(R.string.scr_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = Ember.label,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            item { SectionHeader(stringResource(R.string.kb_computer)) }
            item {
                StepSlider(stringResource(R.string.kb_start), STARTS, pattern.startDelayMs, { msText(it) }, stringResource(R.string.kb_start_desc)) {
                    onPattern(pattern.copy(startDelayMs = it))
                }
            }
            item {
                SwitchRow(R.string.kb_editor, R.string.kb_editor_desc, pattern.editor) { onPattern(pattern.copy(editor = it)) }
            }
            item {
                SwitchRow(R.string.kb_enter, R.string.kb_enter_desc, pattern.enterAtEnd) { onPattern(pattern.copy(enterAtEnd = it)) }
            }
            item {
                ListItem(
                    headlineContent = { Text(stringResource(R.string.kb_layout)) },
                    supportingContent = {
                        Column {
                            Text(stringResource(layoutName(pattern.layoutKeys)), color = Ember.accent)
                            Text(stringResource(R.string.kb_layout_desc))
                        }
                    },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = Ember.label) },
                    colors = listColors(),
                    modifier = Modifier.clickable { choosingLayout = true },
                )
            }
        }
    }

    if (forgetting) {
        ConfirmDialog(
            title = stringResource(R.string.kb_forget_q),
            text = null,
            confirm = stringResource(R.string.kb_forget),
            onDismiss = { forgetting = false },
            onConfirm = {
                forgetting = false
                onForget()
            },
        )
    }
    if (choosingLayout) {
        LayoutDialog(pattern.layoutKeys, onDismiss = { choosingLayout = false }) {
            choosingLayout = false
            onPattern(pattern.copy(layoutKeys = it))
        }
    }
}

/** No board yet: what is needed, the search and what it found. */
@Composable
private fun SetupCard(search: BoardSearch, onLook: () -> Unit, onPair: (KeyboardStore.Board) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(stringResource(R.string.kb_intro), style = MaterialTheme.typography.bodyMedium)
        when (search) {
            is BoardSearch.Looking -> {
                for (b in search.found) {
                    ListItem(
                        leadingContent = { RowIcon(painterResource(com.fullskat.core.R.drawable.ic_keyboard)) },
                        headlineContent = { Text(b.name) },
                        supportingContent = { Text(stringResource(R.string.kb_tap_to_pair)) },
                        colors = listColors(),
                        modifier = Modifier.clickable { onPair(b) },
                    )
                }
                if (search.found.isEmpty()) Searching(stringResource(R.string.kb_looking))
            }
            is BoardSearch.Pairing -> Searching(stringResource(R.string.kb_pairing))
            is BoardSearch.Failed -> {
                Text(stringResource(search.error.text), color = Ember.error, style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(onClick = onLook) { Text(stringResource(R.string.retry)) }
            }
            BoardSearch.Off -> Button(onClick = onLook) { Text(stringResource(R.string.kb_find)) }
        }
    }
}

@Composable
private fun Preset(name: Int, preset: TypingPattern, pattern: TypingPattern, onPattern: (TypingPattern) -> Unit) {
    val selected = pattern == pattern.withRhythm(preset)
    FilterChip(
        selected = selected,
        onClick = { onPattern(pattern.withRhythm(preset)) },
        label = { Text(stringResource(name)) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Ember.userBubble, selectedLabelColor = Ember.onUserBubble),
        border = FilterChipDefaults.filterChipBorder(enabled = true, selected = selected, borderColor = Ember.outline, selectedBorderColor = Ember.accentDim),
    )
}

/** A slider over [steps]; a value between two of them shows at the nearest. */
@Composable
private fun StepSlider(title: String, steps: List<Int>, value: Int, text: @Composable (Int) -> String, description: String? = null, onChange: (Int) -> Unit) {
    val index = steps.indices.minBy { abs(steps[it] - value) }
    val shown = text(value)
    Column(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            Text(shown, style = MaterialTheme.typography.bodyLarge, color = Ember.accent)
        }
        if (description != null) Text(description, style = MaterialTheme.typography.bodySmall, color = Ember.label)
        Slider(
            value = index.toFloat(),
            onValueChange = { f ->
                val v = steps[f.roundToInt().coerceIn(steps.indices)]
                if (v != steps[index]) onChange(v)
            },
            valueRange = 0f..steps.lastIndex.toFloat(),
            steps = steps.size - 2,
            modifier = Modifier.semantics {
                contentDescription = title
                stateDescription = shown
            },
        )
    }
}

@Composable
private fun SwitchRow(title: Int, description: Int, on: Boolean, onChange: (Boolean) -> Unit) {
    ListItem(
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(description)) },
        trailingContent = { Switch(checked = on, onCheckedChange = null) },
        colors = listColors(),
        modifier = Modifier.toggleable(value = on, role = Role.Switch, onValueChange = onChange),
    )
}

@Composable
private fun LayoutDialog(current: LayoutKeys, onDismiss: () -> Unit, onPick: (LayoutKeys) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.kb_layout)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                LayoutKeys.entries.forEach { k ->
                    Row(
                        Modifier.fillMaxWidth().selectable(selected = k == current, role = Role.RadioButton) { onPick(k) }.padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = k == current, onClick = null)
                        Text(stringResource(layoutName(k)), style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private fun layoutName(k: LayoutKeys): Int = when (k) {
    LayoutKeys.NONE -> R.string.kb_layout_none
    LayoutKeys.ALT_SHIFT -> R.string.kb_layout_alt_shift
    LayoutKeys.CTRL_SHIFT -> R.string.kb_layout_ctrl_shift
    LayoutKeys.WIN_SPACE -> R.string.kb_layout_win_space
    LayoutKeys.CTRL_SPACE -> R.string.kb_layout_ctrl_space
    LayoutKeys.CAPS_LOCK -> R.string.kb_layout_caps
}

@Composable
private fun msText(ms: Int): String = when {
    ms == 0 -> stringResource(R.string.kb_no_pause)
    ms >= 1000 && ms % 1000 == 0 -> stringResource(R.string.kb_s, (ms / 1000).toString())
    ms >= 1000 -> stringResource(R.string.kb_s, (ms / 100 / 10f).toString())
    else -> stringResource(R.string.kb_ms, ms)
}

private val DELAYS = listOf(0, 2, 5, 10, 15, 20, 30, 40, 50, 70, 90, 120, 150, 200, 300, 500)
private val AT_ONCE = listOf(1, 2, 3, 4, 5, 6, 8, 10, 15, 20, 30, 50)
private val VARIATIONS = (0..100 step 10).toList()
private val LINE_PAUSES = listOf(0, 50, 100, 200, 350, 500, 750, 1000, 1500, 2000, 3000)
private val HOLDS = listOf(1, 2, 5, 10, 20, 35, 50, 75, 100)
private val STARTS = listOf(0, 1000, 2000, 3000, 5000, 7000, 10_000)

/** A thousand characters of code in 33 lines, for the estimate. */
private val SAMPLE = ("a".repeat(29) + "\n").repeat(33) + "a".repeat(10)
