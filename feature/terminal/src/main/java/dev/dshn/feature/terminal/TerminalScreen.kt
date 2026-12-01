package dev.dshn.feature.terminal

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardReturn
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.dshn.app.bridge.RootAuthStatus
import dev.dshn.core.ui.LocalDshnColors
import dev.dshn.core.ui.PillTone
import dev.dshn.core.ui.SecondaryScaffold
import dev.dshn.core.ui.StatusPill
import dev.dshn.core.ui.tr
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow

@Composable
fun TerminalScreen(
    vm: TerminalViewModel,
    onBack: () -> Unit
) {
    val terminalMode by vm.terminalMode.collectAsStateWithLifecycle()
    val containerRunning by vm.terminalRunning.collectAsStateWithLifecycle()
    val hostRootRunning by vm.hostRootTerminalRunning.collectAsStateWithLifecycle()
    val rootAuth by vm.rootAuthState.collectAsStateWithLifecycle()
    val isRoot = terminalMode == TerminalShellMode.HOST_ROOT_SU
    val running = if (isRoot) hostRootRunning else containerRunning
    val rootAuthorized = rootAuth.status == RootAuthStatus.AUTHORIZED

    SecondaryScaffold(
        title = tr("终端", "Terminal"),
        subtitle = if (isRoot) tr("宿主机 Root · uid=0", "Host Root · uid=0") else tr("Ubuntu 容器 · 独立 DSH_HOME", "Ubuntu container · separate DSH_HOME"),
        onBack = onBack,
        actions = {
            IconButton(onClick = { vm.clearTerminal() }, modifier = Modifier.testTag("terminal_clear_button")) {
                Icon(Icons.Rounded.CleaningServices, contentDescription = tr("清屏", "Clear"))
            }
            IconButton(onClick = { vm.startTerminal() }, modifier = Modifier.testTag("terminal_start_button")) {
                Icon(
                    if (running) Icons.Rounded.RestartAlt else Icons.Rounded.PlayArrow,
                    contentDescription = if (running) tr("重启 Shell", "Restart shell") else tr("启动 Shell", "Start shell")
                )
            }
        }
    ) { inner ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(inner)
                .consumeWindowInsets(inner)
                .imePadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = !isRoot,
                    onClick = { vm.setTerminalMode(TerminalShellMode.CONTAINER_UBUNTU) },
                    label = { Text(tr("Ubuntu 容器", "Ubuntu")) },
                    modifier = Modifier.testTag("terminal_mode_ubuntu")
                )
                FilterChip(
                    selected = isRoot,
                    enabled = rootAuthorized,
                    onClick = { vm.setTerminalMode(TerminalShellMode.HOST_ROOT_SU) },
                    label = { Text(if (rootAuthorized) tr("宿主机 Root", "Host Root") else tr("Root（未授权）", "Root (locked)")) },
                    modifier = Modifier.testTag("terminal_mode_root")
                )
                Spacer(Modifier.weight(1f))
                StatusPill(
                    text = if (running) tr("运行中", "Running") else tr("未启动", "Stopped"),
                    tone = if (running) (if (isRoot) PillTone.ERROR else PillTone.SUCCESS) else PillTone.NEUTRAL,
                    showDot = true
                )
            }

            // Isolated viewport composable: typing in the input dock never recomposes output lines,
            // and LazyColumn virtualizes scrollback lines instead of re-laying out one monolithic Text.
            TerminalOutputViewport(
                linesFlow = vm.terminalLines,
                versionFlow = vm.terminalOutputVersion,
                running = running,
                isRoot = isRoot,
                onStart = { vm.startTerminal() },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            )

            // Isolated input dock: lineDraft / lastRawField keystrokes only recompose this subtree.
            TerminalInputDock(
                terminalMode = terminalMode,
                running = running,
                onSendInput = { vm.sendTerminalInput(it) }
            )
        }
    }
}

@Composable
private fun TerminalOutputViewport(
    linesFlow: StateFlow<List<String>>,
    versionFlow: StateFlow<Long>,
    running: Boolean,
    isRoot: Boolean,
    onStart: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalDshnColors.current
    val lines by linesFlow.collectAsStateWithLifecycle()
    val outputVersion by versionFlow.collectAsStateWithLifecycle()
    val listState = rememberLazyListState()

    LaunchedEffect(outputVersion, lines.size) {
        if (lines.isNotEmpty()) {
            listState.scrollToItem(lines.lastIndex)
        }
    }

    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(16.dp),
        color = semantic.terminalBg,
        border = if (isRoot) BorderStroke(1.5.dp, MaterialTheme.colorScheme.error) else null
    ) {
        if (lines.isEmpty() && !running) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text(
                        if (isRoot) tr("Root Shell 会以 uid=0 运行在安卓宿主机上，请谨慎操作。", "The Root shell runs as uid=0 on the Android host. Be careful.")
                        else tr("在容器里打开一个独立的 bash，与 DSH 的对话互不干扰。", "Open a separate bash in the container, isolated from DSH chats."),
                        color = semantic.terminalFg.copy(alpha = 0.7f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Button(
                        onClick = onStart,
                        modifier = Modifier.testTag("terminal_start_hero_button")
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(tr("启动 Shell", "Start shell"))
                    }
                }
            }
        } else if (lines.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(12.dp)
            ) {
                Text(
                    text = tr("Shell 已启动，输入命令试试…", "Shell is running. Type a command…"),
                    color = semantic.terminalFg,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 17.sp
                )
            }
        } else {
            SelectionContainer {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp)
                ) {
                    itemsIndexed(
                        items = lines,
                        key = { index, _ -> index }
                    ) { _, line ->
                        Text(
                            text = line.ifEmpty { " " },
                            color = semantic.terminalFg,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TerminalInputDock(
    terminalMode: TerminalShellMode,
    running: Boolean,
    onSendInput: (String) -> Unit
) {
    var ctrlSticky by remember { mutableStateOf(false) }
    var rawKeys by remember(terminalMode) { mutableStateOf(terminalMode == TerminalShellMode.CONTAINER_UBUNTU) }
    var lineDraft by remember { mutableStateOf("") }
    var lastRawField by remember { mutableStateOf(TextFieldValue(RAW_KEY_SENTINEL, selection = TextRange(1))) }
    var rawKeyState by remember { mutableStateOf(RawKeyState()) }

    // Reset the rolling live-mode buffer cleanly back to the one-space sentinel once typing pauses,
    // without racing Android's async InputConnection during rapid keystrokes or ADB batch injection.
    LaunchedEffect(rawKeyState.committedText, rawKeyState.hadComposition, running, rawKeys) {
        if (!running || !rawKeys) {
            rawKeyState = RawKeyState()
            lastRawField = TextFieldValue(RAW_KEY_SENTINEL, selection = TextRange(1), composition = null)
            return@LaunchedEffect
        }
        if (!rawKeyState.hadComposition && rawKeyState.committedText != RAW_KEY_SENTINEL) {
            delay(400L)
            if (!rawKeyState.hadComposition && rawKeyState.committedText != RAW_KEY_SENTINEL) {
                rawKeyState = rawKeyState.resetToSentinel()
                lastRawField = TextFieldValue(RAW_KEY_SENTINEL, selection = TextRange(1), composition = null)
            }
        }
    }

    fun sendKey(raw: String) {
        if (!running) return
        val toSend = if (ctrlSticky && raw.length == 1) {
            val ch = raw[0].lowercaseChar()
            ctrlSticky = false
            if (ch in 'a'..'z') String(charArrayOf((ch - 'a' + 1).toChar())) else raw
        } else {
            raw
        }
        onSendInput(toSend)
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            ExtraKeyButton("ESC") { sendKey("\u001B") }
            ExtraKeyButton("TAB") { sendKey("\t") }
            ExtraKeyButton("CTRL", highlighted = ctrlSticky) { ctrlSticky = !ctrlSticky }
            ExtraKeyButton("^C") { sendKey("\u0003") }
            ExtraKeyButton("^D") { sendKey("\u0004") }
            ExtraKeyButton("↑") { sendKey("\u001B[A") }
            ExtraKeyButton("↓") { sendKey("\u001B[B") }
            ExtraKeyButton("←") { sendKey("\u001B[D") }
            ExtraKeyButton("→") { sendKey("\u001B[C") }
            ExtraKeyButton("|") { sendKey("|") }
            ExtraKeyButton("/") { sendKey("/") }
            ExtraKeyButton("~") { sendKey("~") }
            ExtraKeyButton("-") { sendKey("-") }
            ExtraKeyButton(":wq") { sendKey("\u001B:wq\r") }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (rawKeys) {
                OutlinedTextField(
                    value = lastRawField,
                    onValueChange = { next ->
                        if (!running) {
                            lastRawField = TextFieldValue(RAW_KEY_SENTINEL, selection = TextRange(1))
                            rawKeyState = RawKeyState()
                            return@OutlinedTextField
                        }
                        val composing = next.composition != null
                        val transition = reduceRawKeyEvent(
                            state = rawKeyState,
                            newText = next.text,
                            hasActiveComposition = composing
                        )
                        rawKeyState = transition.nextState
                        transition.bytesToSend?.let { sendKey(it) }
                        lastRawField = if (transition.resetField) {
                            TextFieldValue(RAW_KEY_SENTINEL, selection = TextRange(1), composition = null)
                        } else {
                            next
                        }
                    },
                    enabled = running,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(tr("实时按键模式（适合 vim）", "Live keys (good for vim)")) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("terminal_raw_input"),
                    visualTransformation = VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Send
                    ),
                    keyboardActions = KeyboardActions(onSend = { sendKey("\r") })
                )
            } else {
                OutlinedTextField(
                    value = lineDraft,
                    onValueChange = { lineDraft = it },
                    enabled = running,
                    shape = RoundedCornerShape(16.dp),
                    placeholder = { Text(tr("输入一行命令后回车", "Type a command, then Enter")) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("terminal_line_input"),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onSend = {
                        val cmd = lineDraft
                        lineDraft = ""
                        sendKey("$cmd\r")
                    })
                )
                IconButton(
                    enabled = running,
                    onClick = {
                        val cmd = lineDraft
                        lineDraft = ""
                        sendKey("$cmd\r")
                    },
                    modifier = Modifier.testTag("terminal_send_line_button")
                ) { Icon(Icons.AutoMirrored.Rounded.KeyboardReturn, contentDescription = tr("回车", "Enter")) }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Switch(checked = rawKeys, onCheckedChange = { rawKeys = it })
                Text(tr("实时", "Live"), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ExtraKeyButton(label: String, highlighted: Boolean = false, onClick: () -> Unit) {
    val semantic = LocalDshnColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (highlighted) MaterialTheme.colorScheme.primary else semantic.cardBorder)
    ) {
        Text(
            text = label,
            modifier = Modifier
                .background(Color.Transparent)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
