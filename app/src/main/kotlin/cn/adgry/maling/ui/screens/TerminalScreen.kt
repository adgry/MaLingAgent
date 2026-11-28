package cn.adgry.maling.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.TerminalFeed
import cn.adgry.maling.shell.PRootUbuntu
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.shell.TermuxRuntime
import cn.adgry.maling.term.canvas.TerminalCanvasView
import cn.adgry.maling.term.emulator.TerminalEmulator
import cn.adgry.maling.util.AppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Keeps manual terminal scrollback & command history alive across tab/route switches (#70 P2 #23). */
private object TerminalSessionCache {
    val emulator = TerminalEmulator(cols = 80, rows = 24)
    val history = mutableStateListOf<String>()
    var initialized by mutableStateOf(false)
    var activeMode by mutableStateOf(ShellAccess.Mode.LOCAL_SANDBOX)
}

/** 将纯文本输出中的裸 LF 规范化为 CRLF，避免无 PTY ONLCR 时终端光标阶梯错位 */
internal fun normalizeTerminalNewlines(raw: String): String =
    raw.replace("\r\n", "\n").replace("\n", "\r\n")

/** 可视化终端：Agent 工具实时活动流 + ANSI 手动沙箱终端 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(vm: AppViewModel) {
    // 双 Tab：0 = Agent 活动实时输出流 / 1 = 手动终端（VT 模拟器）
    var tab by rememberSaveable { mutableIntStateOf(1) }
    val feed by TerminalFeed.lines.collectAsState()
    val agentListState = rememberLazyListState()
    val agentNearBottom by remember(agentListState) {
        derivedStateOf {
            val total = agentListState.layoutInfo.totalItemsCount
            val lastVisible = agentListState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            total == 0 || lastVisible >= total - 3
        }
    }

    val emulator = TerminalSessionCache.emulator
    val history = TerminalSessionCache.history
    var cmd by remember { mutableStateOf(TextFieldValue("")) }
    var busy by remember { mutableStateOf(false) }
    var runningJob by remember { mutableStateOf<Job?>(null) }
    var probing by remember { mutableStateOf(!TerminalSessionCache.initialized) }
    var activeMode by remember { mutableStateOf(TerminalSessionCache.activeMode) }
    var histIdx by remember { mutableIntStateOf(-1) }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    val clipboard = LocalClipboardManager.current

    fun modeLabelOf(mode: ShellAccess.Mode): String = when (mode) {
        ShellAccess.Mode.PROOT_UBUNTU -> "内置 Ubuntu 沙箱（PRoot，完整 Linux 工具链）"
        ShellAccess.Mode.TERMUX_EMBED -> "内置 Termux / BusyBox 引擎"
        ShellAccess.Mode.AXS -> "AXS 服务（用户配置 HTTP 桥接）"
        ShellAccess.Mode.LOCAL_SANDBOX -> "本地应用沙箱（工作区目录）"
    }

    LaunchedEffect(Unit) {
        if (TerminalSessionCache.initialized) {
            activeMode = TerminalSessionCache.activeMode
            probing = false
            return@LaunchedEffect
        }
        val green = "\u001B[32m"
        val yellow = "\u001B[33m"
        val reset = "\u001B[0m"
        val grey = "\u001B[90m"
        val cyan = "\u001B[36m"
        val (modeNow, bannerText) = withContext(Dispatchers.IO) {
            val termuxOk = runCatching { TermuxRuntime.ensure(ctx) }.getOrDefault(false)
            val ubEnsured = runCatching { PRootUbuntu.ensure(ctx) }.getOrDefault(false)
            if (ubEnsured) runCatching { PRootUbuntu.probe(ctx) }
            val rootfsReady = PRootUbuntu.rootfsDir(ctx).resolve("bin").exists()
            val (ubOk, ubReason) = PRootUbuntu.status(ctx)
            val mode = runCatching { ShellAccess.sandboxMode(ctx) }.getOrDefault(ShellAccess.Mode.LOCAL_SANDBOX)
            val text = buildString {
                appendLine("${AppConfig.APP_NAME} 终端 · 免提权多通道沙箱")
                appendLine(
                    cyan + "环境链: " + reset +
                        (if (ubOk) green + "Ubuntu(PRoot) 就绪" else if (rootfsReady) yellow + "Ubuntu rootfs 已就绪·PRoot 不可用" else grey + "Ubuntu 未初始化") + reset + " → " +
                        (if (termuxOk) green + "Termux/BusyBox 就绪" else yellow + "Termux:" + TermuxRuntime.lastError.take(30) + reset) +
                        (if (ShellAccess.axsUrl.isNotBlank()) " · " + cyan + "AXS 已配（Agent shell_exec 可用）" + reset else ""),
                )
                if (!ubOk && ubReason != null) appendLine(yellow + ubReason.take(90) + reset)
                appendLine(grey + "当前生效: ${modeLabelOf(mode)}" + reset)
                appendLine(grey + "输入命令直接操作沙箱（PRoot Ubuntu → 内嵌 Termux → 本地沙箱）· ↑↓ 历史 · 长按拖拽复制" + reset)
                append("$ ")
            }
            mode to text
        }
        TerminalSessionCache.activeMode = modeNow
        TerminalSessionCache.initialized = true
        activeMode = modeNow
        probing = false
        emulator.feed(normalizeTerminalNewlines(bannerText).toByteArray())
    }

    fun cancelRunningCommand() {
        val job = runningJob ?: return
        job.cancel()
        runningJob = null
        busy = false
        emulator.feed("\r\n\u001B[33m^C [已取消]\u001B[0m\r\n$ ".toByteArray())
    }

    fun runCommand(c: String) {
        if (busy || probing) return
        busy = true
        // Echo submitted command right after `$ ` so scrollback preserves full command history (#7 P0 #9, #13 P1-12)
        emulator.scrollOffset = 0
        emulator.feed((normalizeTerminalNewlines(c) + "\r\n").toByteArray())
        runningJob = scope.launch {
            try {
                val (out, modeNow) = withContext(Dispatchers.IO) {
                    val res = try {
                        ShellAccess.linuxExec(c)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        "ERROR: ${t.message}"
                    }
                    val m = runCatching { ShellAccess.sandboxMode(ctx) }.getOrDefault(activeMode)
                    res to m
                }
                val prevMode = activeMode
                TerminalSessionCache.activeMode = modeNow
                activeMode = modeNow
                if (modeNow != prevMode) {
                    emulator.feed(
                        normalizeTerminalNewlines("\u001B[36m[通道已切换: ${modeLabelOf(modeNow)}]\u001B[0m\n").toByteArray(),
                    )
                }
                if (out.isNotEmpty()) {
                    emulator.feed(normalizeTerminalNewlines(out).toByteArray())
                    if (!out.endsWith("\n") && !out.endsWith("\r")) {
                        emulator.feed("\r\n".toByteArray())
                    }
                }
                emulator.feed("$ ".toByteArray())
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                runningJob = null
                busy = false
            }
        }
    }

    fun submitCommand() {
        val c = cmd.text
        if (busy || probing || c.isBlank()) return
        history.add(c)
        histIdx = -1
        cmd = TextFieldValue("")
        runCommand(c)
    }

    fun insertAtCursor(insert: String, cursorOffset: Int = insert.length) {
        val t = cmd.text
        val start = cmd.selection.min.coerceIn(0, t.length)
        val end = cmd.selection.max.coerceIn(start, t.length)
        val updated = t.substring(0, start) + insert + t.substring(end)
        val newCursor = (start + cursorOffset).coerceIn(0, updated.length)
        cmd = TextFieldValue(updated, TextRange(newCursor))
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("终端") },
                navigationIcon = {
                    IconButton(onClick = { vm.navRequest.value = "back" }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    // Single context-appropriate clear action per active tab (#13 P1-12, #7 P2 #34)
                    if (tab == 0) {
                        TextButton(
                            enabled = feed.isNotEmpty(),
                            onClick = { TerminalFeed.clear() },
                        ) { Text("清空记录", style = MaterialTheme.typography.labelMedium) }
                    } else {
                        TextButton(
                            enabled = !probing,
                            onClick = {
                                emulator.scrollOffset = 0
                                emulator.feed("\u001b[2J\u001b[H$ ".toByteArray())
                            },
                        ) { Text("清屏", style = MaterialTheme.typography.labelMedium) }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Agent 活动") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("手动终端") })
            }

            if (tab == 0) {
                // Smart-scroll only when already near bottom so manual upward scrolling is never hijacked (#70 P2 #23).
                LaunchedEffect(feed.size) {
                    if (feed.isNotEmpty() && agentNearBottom) {
                        agentListState.animateScrollToItem(feed.size - 1)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0A0E14))) {
                    if (feed.isEmpty()) {
                        Text(
                            "Agent 尚未执行工具。\n在对话里让 Agent 运行命令或读写文件时，这里会实时显示它的终端输出。",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8B949E),
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        )
                    } else {
                        LazyColumn(
                            state = agentListState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            items(feed.size) { i ->
                                val line = feed[i]
                                Text(
                                    line,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                    ),
                                    color = when {
                                        line.contains("] \$ ") -> Color(0xFF7EE787)
                                        line.contains("ERROR") -> Color(0xFFFF7B72)
                                        else -> Color(0xFFC9D1D9)
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 0.5.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                val badgeBg = when {
                    probing -> MaterialTheme.colorScheme.surfaceContainerHigh
                    activeMode == ShellAccess.Mode.LOCAL_SANDBOX -> MaterialTheme.colorScheme.tertiaryContainer
                    else -> MaterialTheme.colorScheme.primaryContainer
                }
                val badgeFg = when {
                    probing -> MaterialTheme.colorScheme.onSurfaceVariant
                    activeMode == ShellAccess.Mode.LOCAL_SANDBOX -> MaterialTheme.colorScheme.onTertiaryContainer
                    else -> MaterialTheme.colorScheme.onPrimaryContainer
                }
                Surface(
                    color = badgeBg,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(
                        if (probing) "通道：正在初始化内置沙箱环境…" else "通道：${modeLabelOf(activeMode)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = badgeFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }

                // ANSI terminal canvas: directly observes emulator.version (NO key(rev) recreation!)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    TerminalCanvasView(
                        emulator = emulator,
                        modifier = Modifier.fillMaxSize(),
                        onResize = { c, r -> emulator.resize(c, r) },
                        onCopySelection = { selected ->
                            clipboard.setText(AnnotatedString(selected))
                            vm.toast.value = "已复制终端选中文本"
                        },
                    )
                }

                // Horizontally scrollable compact shortcut strip (bypasses M3 58dp button minWidth so HOME/END never clip halfway)
                val keys = remember {
                    listOf("ESC", "TAB", "↑", "↓", "←", "→", "HOME", "END", "|", "/", "~", "-", "''", "&&")
                }
                val keysEnabled = !busy && !probing
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(keys.size) { i ->
                        val label = keys[i]
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(
                                1.dp,
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (keysEnabled) 0.9f else 0.4f),
                            ),
                            modifier = Modifier
                                .height(30.dp)
                                .defaultMinSize(minWidth = 34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = keysEnabled) {
                                    if (busy || probing) return@clickable
                                    when (label) {
                                        "↑" -> {
                                            if (history.isNotEmpty()) {
                                                histIdx = if (histIdx < 0) history.size - 1 else (histIdx - 1).coerceAtLeast(0)
                                                val h = history[histIdx]
                                                cmd = TextFieldValue(h, TextRange(h.length))
                                            }
                                        }
                                        "↓" -> {
                                            if (history.isNotEmpty() && histIdx >= 0) {
                                                if (histIdx + 1 >= history.size) {
                                                    histIdx = -1
                                                    cmd = TextFieldValue("")
                                                } else {
                                                    histIdx += 1
                                                    val h = history[histIdx]
                                                    cmd = TextFieldValue(h, TextRange(h.length))
                                                }
                                            }
                                        }
                                        "←" -> {
                                            val nextPos = (cmd.selection.start - 1).coerceAtLeast(0)
                                            cmd = cmd.copy(selection = TextRange(nextPos))
                                        }
                                        "→" -> {
                                            val nextPos = (cmd.selection.end + 1).coerceAtMost(cmd.text.length)
                                            cmd = cmd.copy(selection = TextRange(nextPos))
                                        }
                                        "HOME" -> {
                                            cmd = cmd.copy(selection = TextRange(0))
                                        }
                                        "END" -> {
                                            cmd = cmd.copy(selection = TextRange(cmd.text.length))
                                        }
                                        "ESC" -> {
                                            emulator.clearSelectionRect()
                                            if (cmd.text.isNotEmpty()) {
                                                cmd = TextFieldValue("")
                                                histIdx = -1
                                            } else {
                                                emulator.feed("\u001b".toByteArray())
                                            }
                                        }
                                        "TAB" -> {
                                            insertAtCursor("  ")
                                        }
                                        "''" -> {
                                            insertAtCursor("''", cursorOffset = 1)
                                        }
                                        else -> {
                                            insertAtCursor(label)
                                        }
                                    }
                                },
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier.padding(horizontal = 8.dp),
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (keysEnabled) MaterialTheme.colorScheme.onSurface
                                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                }

                // Command input row
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("$ ", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                    OutlinedTextField(
                        value = cmd,
                        onValueChange = { cmd = it },
                        modifier = Modifier.weight(1f),
                        singleLine = true,
                        enabled = !busy && !probing,
                        textStyle = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
                        placeholder = {
                            Text(
                                when {
                                    probing -> "正在初始化内置沙箱环境…"
                                    busy -> "执行中…"
                                    else -> "输入命令（支持管道与工作区相对路径）"
                                },
                                fontSize = 13.sp,
                            )
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                    )
                    if (busy) {
                        IconButton(onClick = { cancelRunningCommand() }) {
                            Icon(Icons.Filled.Stop, "取消运行", tint = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        IconButton(
                            enabled = !probing && cmd.text.isNotBlank(),
                            onClick = { submitCommand() },
                        ) { Icon(Icons.Filled.PlayArrow, "执行") }
                    }
                }
            }
        }
    }
}
