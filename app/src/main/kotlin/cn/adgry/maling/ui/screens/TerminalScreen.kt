package cn.adgry.maling.ui.screens

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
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

private const val TERMINAL_PREFS_NAME = "terminal_prefs"
private const val PREF_FONT_SIZE_SP = "font_size_sp"
private const val MIN_FONT_SIZE_SP = 10f
private const val MAX_FONT_SIZE_SP = 18f
private const val DEFAULT_FONT_SIZE_SP = 13f

private val TERMINAL_QUICK_SNIPPETS: List<Pair<String, String>> = listOf(
    "ls -la" to "列出当前目录详细文件",
    "pwd" to "查看当前工作目录",
    "python3 --version" to "检查 Python 版本",
    "df -h" to "查看磁盘占用",
    "git status" to "查看 Git 仓库状态",
    "clear" to "清空终端画面",
)

/** Keeps manual terminal scrollback & command history alive across tab/route switches (#70 P2 #23). */
private object TerminalSessionCache {
    val emulator = TerminalEmulator(cols = 80, rows = 24)
    val history = mutableStateListOf<String>()
    var initialized by mutableStateOf(false)
    var activeMode by mutableStateOf(ShellAccess.Mode.LOCAL_SANDBOX)
    var fontSizeSp by mutableFloatStateOf(DEFAULT_FONT_SIZE_SP)
    var fontPrefLoaded by mutableStateOf(false)
}

/** 将纯文本输出中的裸 LF 规范化为 CRLF，避免无 PTY ONLCR 时终端光标阶梯错位 */
internal fun normalizeTerminalNewlines(raw: String): String =
    raw.replace("\r\n", "\n").replace("\n", "\r\n")

private fun isAgentErrorLine(line: String): Boolean =
    line.contains("ERROR", ignoreCase = true) ||
        line.contains("Exception") ||
        line.contains("FAIL", ignoreCase = true) ||
        line.contains("✗")

/** 可视化终端：Agent 工具实时活动流 + ANSI 手动沙箱终端 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(vm: AppViewModel) {
    // 双 Tab：0 = Agent 活动实时输出流 / 1 = 手动终端（VT 模拟器）
    var tab by rememberSaveable { mutableIntStateOf(1) }
    var onlyErrors by rememberSaveable { mutableStateOf(false) }
    var confirmClearFeed by remember { mutableStateOf(false) }
    var showSnippetsMenu by remember { mutableStateOf(false) }

    val ctx = LocalContext.current
    val appCtx = remember(ctx) { ctx.applicationContext }
    val scope = rememberCoroutineScope()
    var fontSizeSp by remember { mutableFloatStateOf(TerminalSessionCache.fontSizeSp) }

    LaunchedEffect(appCtx) {
        if (!TerminalSessionCache.fontPrefLoaded) {
            val saved = withContext(Dispatchers.IO) {
                appCtx.getSharedPreferences(TERMINAL_PREFS_NAME, Context.MODE_PRIVATE)
                    .getFloat(PREF_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP)
                    .coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
            }
            if (!TerminalSessionCache.fontPrefLoaded) {
                TerminalSessionCache.fontSizeSp = saved
                TerminalSessionCache.fontPrefLoaded = true
                fontSizeSp = saved
            }
        } else {
            fontSizeSp = TerminalSessionCache.fontSizeSp
        }
    }

    fun adjustFontSize(delta: Float) {
        val next = (fontSizeSp + delta).coerceIn(MIN_FONT_SIZE_SP, MAX_FONT_SIZE_SP)
        if (next != fontSizeSp) {
            fontSizeSp = next
            TerminalSessionCache.fontSizeSp = next
            TerminalSessionCache.fontPrefLoaded = true
            scope.launch(Dispatchers.IO) {
                appCtx.getSharedPreferences(TERMINAL_PREFS_NAME, Context.MODE_PRIVATE)
                    .edit()
                    .putFloat(PREF_FONT_SIZE_SP, next)
                    .apply()
            }
        }
    }

    val feed by TerminalFeed.lines.collectAsState()
    val errorCount = remember(feed) { feed.count { isAgentErrorLine(it) } }
    val displayedFeed = remember(feed, onlyErrors) {
        if (onlyErrors) feed.filter { isAgentErrorLine(it) } else feed
    }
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
        emulator.feed("\u0003\r\n\u001B[33m^C [已取消]\u001B[0m\r\n$ ".toByteArray())
    }

    fun sendCtrlC() {
        if (busy) {
            cancelRunningCommand()
        } else {
            emulator.clearSelectionRect()
            cmd = TextFieldValue("")
            histIdx = -1
            emulator.feed("\u0003^C\r\n$ ".toByteArray())
        }
    }

    fun clearManualScreen() {
        emulator.scrollOffset = 0
        emulator.feed("\u001b[2J\u001b[H$ ".toByteArray())
    }

    fun runCommand(c: String) {
        if (busy || probing) return
        if (c.trim() == "clear") {
            clearManualScreen()
            return
        }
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
                if (runningJob == coroutineContext[Job]) {
                    runningJob = null
                    busy = false
                }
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

    fun pasteFromClipboard() {
        val rawClip = clipboard.getText()?.text
            ?.replace("\r\n", "\n")
            ?.replace('\r', '\n')
            ?.trimEnd('\n')
        if (rawClip.isNullOrEmpty()) {
            vm.toast.value = "剪贴板为空"
        } else {
            val truncated = rawClip.length > 4096
            val safeText = if (truncated) rawClip.take(4096) else rawClip
            insertAtCursor(safeText)
            if (truncated) {
                vm.toast.value = "剪贴板内容过长，已截断至 4096 字符"
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "终端",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { vm.navRequest.value = "back" }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                    }
                },
                actions = {
                    if (tab == 0) {
                        IconButton(
                            enabled = displayedFeed.isNotEmpty(),
                            onClick = {
                                clipboard.setText(AnnotatedString(displayedFeed.joinToString("\n")))
                                vm.toast.value = "已复制 ${displayedFeed.size} 行日志"
                            },
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = "复制全部日志")
                        }
                        TextButton(
                            enabled = feed.isNotEmpty(),
                            onClick = { confirmClearFeed = true },
                        ) { Text("清空记录", style = MaterialTheme.typography.labelMedium) }
                    } else {
                        TextButton(
                            enabled = fontSizeSp > MIN_FONT_SIZE_SP,
                            onClick = { adjustFontSize(-1f) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "A-",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            enabled = fontSizeSp < MAX_FONT_SIZE_SP,
                            onClick = { adjustFontSize(1f) },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(
                                "A+",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                        TextButton(
                            enabled = !probing,
                            onClick = { clearManualScreen() },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        ) { Text("清屏", style = MaterialTheme.typography.labelMedium) }
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    label = {
                        Text(
                            if (feed.isNotEmpty()) "Agent 活动 (${feed.size})" else "Agent 活动",
                            maxLines = 1,
                        )
                    },
                )
                FilterChip(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    label = { Text("手动终端", maxLines = 1) },
                )
                if (tab == 0) {
                    FilterChip(
                        selected = onlyErrors,
                        onClick = { onlyErrors = !onlyErrors },
                        label = {
                            Text(
                                if (errorCount > 0) "仅看错误 ($errorCount)" else "仅看错误",
                                maxLines = 1,
                            )
                        },
                    )
                }
            }

            if (tab == 0) {
                // Smart-scroll only when already near bottom so manual upward scrolling is never hijacked (#70 P2 #23, #192 P1 #8).
                LaunchedEffect(displayedFeed.size, displayedFeed.lastOrNull(), onlyErrors) {
                    if (displayedFeed.isNotEmpty() && agentNearBottom) {
                        agentListState.animateScrollToItem(displayedFeed.lastIndex)
                    }
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(Color(0xFF0A0E14))) {
                    if (displayedFeed.isEmpty()) {
                        Text(
                            if (onlyErrors && feed.isNotEmpty()) {
                                "当前暂无 ERROR 错误日志。\n关闭「仅看错误」可查看全部 ${feed.size} 条 Agent 工具输出。"
                            } else {
                                "Agent 尚未执行工具。\n在对话里让 Agent 运行命令或读写文件时，这里会实时显示它的终端输出。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF8B949E),
                            modifier = Modifier.align(Alignment.Center).padding(24.dp),
                        )
                    } else {
                        LazyColumn(
                            state = agentListState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 6.dp),
                            contentPadding = PaddingValues(bottom = 52.dp),
                        ) {
                            items(displayedFeed.size) { i ->
                                val line = displayedFeed[i]
                                Text(
                                    line,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                    ),
                                    color = when {
                                        line.contains("] \$ ") -> Color(0xFF7EE787)
                                        isAgentErrorLine(line) -> Color(0xFFFF7B72)
                                        else -> Color(0xFFC9D1D9)
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 0.5.dp),
                                )
                            }
                        }

                        if (!agentNearBottom) {
                            FilledTonalButton(
                                onClick = {
                                    scope.launch {
                                        if (displayedFeed.isNotEmpty()) {
                                            agentListState.animateScrollToItem(displayedFeed.lastIndex)
                                        }
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(14.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowDownward,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("回到底部", style = MaterialTheme.typography.labelMedium)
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        color = badgeBg,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.weight(1f, fill = false),
                    ) {
                        Text(
                            if (probing) "通道：正在初始化内置沙箱环境…" else "通道：${modeLabelOf(activeMode)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeFg,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(8.dp),
                    ) {
                        Text(
                            text = "${fontSizeSp.toInt()}sp",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                }

                // ANSI terminal canvas: directly observes emulator.version + persisted fontSizeSp
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    TerminalCanvasView(
                        emulator = emulator,
                        modifier = Modifier.fillMaxSize(),
                        fontSizeSp = fontSizeSp,
                        onResize = { c, r -> emulator.resize(c, r) },
                        onCopySelection = { selected ->
                            clipboard.setText(AnnotatedString(selected))
                            vm.toast.value = "已复制终端选中文本"
                        },
                    )
                }

                // Horizontally scrollable compact shortcut strip (Ctrl+C, 粘贴, 常用命令 + navigation/symbol keys)
                val keys = remember {
                    listOf("Ctrl+C", "粘贴", "常用命令", "ESC", "TAB", "↑", "↓", "←", "→", "HOME", "END", "|", "/", "~", "-", "''", "&&")
                }
                val keysEnabled = !busy && !probing
                LazyRow(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentPadding = PaddingValues(start = 12.dp, end = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    items(keys.size) { i ->
                        val label = keys[i]
                        val isCtrlC = label == "Ctrl+C"
                        val isSnippets = label == "常用命令"
                        val isPaste = label == "粘贴"
                        val chipEnabled = if (isCtrlC) !probing else keysEnabled
                        val chipBg = when {
                            isCtrlC && busy -> MaterialTheme.colorScheme.errorContainer
                            isSnippets -> MaterialTheme.colorScheme.secondaryContainer
                            else -> MaterialTheme.colorScheme.surfaceContainerLow
                        }
                        val chipFg = when {
                            !chipEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
                            isCtrlC && busy -> MaterialTheme.colorScheme.onErrorContainer
                            isSnippets -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> MaterialTheme.colorScheme.onSurface
                        }

                        Box {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = chipBg,
                                border = BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (chipEnabled) 0.9f else 0.4f),
                                ),
                                modifier = Modifier
                                    .height(30.dp)
                                    .defaultMinSize(minWidth = 34.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .clickable(enabled = chipEnabled) {
                                        if (!chipEnabled) return@clickable
                                        when (label) {
                                            "Ctrl+C" -> sendCtrlC()
                                            "粘贴" -> pasteFromClipboard()
                                            "常用命令" -> showSnippetsMenu = true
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
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                ) {
                                    if (isPaste) {
                                        Icon(
                                            imageVector = Icons.Filled.ContentPaste,
                                            contentDescription = null,
                                            tint = chipFg,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    } else if (isSnippets) {
                                        Icon(
                                            imageVector = Icons.Filled.Bolt,
                                            contentDescription = null,
                                            tint = chipFg,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                    Text(
                                        label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = if (isCtrlC || isSnippets) FontWeight.SemiBold else FontWeight.Normal,
                                        color = chipFg,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }

                            if (isSnippets) {
                                DropdownMenu(
                                    expanded = showSnippetsMenu,
                                    onDismissRequest = { showSnippetsMenu = false },
                                ) {
                                    TERMINAL_QUICK_SNIPPETS.forEach { (snippet, desc) ->
                                        DropdownMenuItem(
                                            text = {
                                                Column {
                                                    Text(
                                                        text = snippet,
                                                        style = MaterialTheme.typography.bodyMedium,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.SemiBold,
                                                    )
                                                    Text(
                                                        text = desc,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            },
                                            onClick = {
                                                showSnippetsMenu = false
                                                if (snippet == "clear") {
                                                    clearManualScreen()
                                                } else {
                                                    cmd = TextFieldValue(snippet, TextRange(snippet.length))
                                                }
                                            },
                                        )
                                    }
                                }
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

    if (confirmClearFeed) {
        AlertDialog(
            onDismissRequest = { confirmClearFeed = false },
            title = { Text("清空 Agent 活动记录？") },
            text = {
                Text(
                    "确定要清空当前 ${feed.size} 条 Agent 终端活动日志吗？清空后无法恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        confirmClearFeed = false
                        TerminalFeed.clear()
                        onlyErrors = false
                        vm.toast.value = "已清空 Agent 活动日志"
                    },
                ) { Text("清空") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearFeed = false }) { Text("取消") }
            },
        )
    }
}
