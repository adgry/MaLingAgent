package cn.adgry.maling.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.util.AppConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 将纯文本输出中的裸 LF 规范化为 CRLF，避免无 PTY ONLCR 时终端光标阶梯错位 */
internal fun normalizeTerminalNewlines(raw: String): String =
    raw.replace("\r\n", "\n").replace("\n", "\r\n")

/** 可视化终端：Agent 工具实时活动流 + ANSI 手动沙箱终端 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(vm: cn.adgry.maling.AppViewModel) {
    // 双 Tab：Agent 活动实时输出流 / 手动终端（VT 模拟器）
    var tab by remember { mutableStateOf(1) }
    val feed by cn.adgry.maling.data.TerminalFeed.lines.collectAsState()

    val emulator = remember { cn.adgry.maling.term.emulator.TerminalEmulator(cols = 80, rows = 24) }
    var rev by remember { mutableStateOf(0) }   // 重绘触发
    var cmd by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var probing by remember { mutableStateOf(true) }
    var activeMode by remember { mutableStateOf(ShellAccess.Mode.LOCAL_SANDBOX) }
    var history by remember { mutableStateOf(mutableListOf<String>()) }
    var histIdx by remember { mutableStateOf(-1) }
    val scope = rememberCoroutineScope()
    val ctx = androidx.compose.ui.platform.LocalContext.current

    fun modeLabelOf(mode: ShellAccess.Mode): String = when (mode) {
        ShellAccess.Mode.PROOT_UBUNTU -> "内置 Ubuntu 沙箱（PRoot，完整 Linux 工具链）"
        ShellAccess.Mode.TERMUX_EMBED -> "内置 Termux / BusyBox 引擎"
        ShellAccess.Mode.AXS -> "AXS 服务（用户配置 HTTP 桥接）"
        ShellAccess.Mode.LOCAL_SANDBOX -> "本地应用沙箱（工作区目录）"
    }

    LaunchedEffect(Unit) {
        val green = "\u001B[32m"; val yellow = "\u001B[33m"; val reset = "\u001B[0m"; val grey = "\u001B[90m"; val cyan = "\u001B[36m"
        val (modeNow, bannerText) = withContext(Dispatchers.IO) {
            val termuxOk = runCatching { cn.adgry.maling.shell.TermuxRuntime.ensure(ctx) }.getOrDefault(false)
            val ubEnsured = runCatching { cn.adgry.maling.shell.PRootUbuntu.ensure(ctx) }.getOrDefault(false)
            if (ubEnsured) runCatching { cn.adgry.maling.shell.PRootUbuntu.probe(ctx) }
            val rootfsReady = cn.adgry.maling.shell.PRootUbuntu.rootfsDir(ctx).resolve("bin").exists()
            val (ubOk, ubReason) = cn.adgry.maling.shell.PRootUbuntu.status(ctx)
            val mode = runCatching { ShellAccess.sandboxMode(ctx) }.getOrDefault(ShellAccess.Mode.LOCAL_SANDBOX)
            val text = buildString {
                appendLine("${AppConfig.APP_NAME} 终端 · 免提权多通道沙箱")
                appendLine(
                    cyan + "环境链: " + reset +
                        (if (ubOk) green + "Ubuntu(PRoot) 就绪" else if (rootfsReady) yellow + "Ubuntu rootfs 已就绪·PRoot 不可用" else grey + "Ubuntu 未初始化") + reset + " → " +
                        (if (termuxOk) green + "Termux/BusyBox 就绪" else yellow + "Termux:" + cn.adgry.maling.shell.TermuxRuntime.lastError.take(30) + reset) +
                        (if (ShellAccess.axsUrl.isNotBlank()) " · " + cyan + "AXS 已配（Agent shell_exec 可用）" + reset else ""),
                )
                if (!ubOk && ubReason != null) appendLine(yellow + ubReason.take(90) + reset)
                appendLine(grey + "当前生效: ${modeLabelOf(mode)}" + reset)
                appendLine(grey + "输入命令直接操作沙箱（PRoot Ubuntu → 内嵌 Termux → 本地沙箱）· ↑↓ 历史" + reset)
                append("$ ")
            }
            mode to text
        }
        activeMode = modeNow
        probing = false
        emulator.feed(normalizeTerminalNewlines(bannerText).toByteArray())
        rev++
    }

    fun runCommand(c: String) {
        if (busy || probing) return
        busy = true
        emulator.feed("\r\n".toByteArray()); rev++
        scope.launch(Dispatchers.IO) {
            // 终端直操沙箱——与 Agent 的 linux_exec 同链（PRoot Ubuntu → 内嵌 Termux → 本地沙箱）
            val out = runCatching { ShellAccess.linuxExec(c) }
                .getOrElse { "ERROR: ${it.message}" }
            val modeNow = runCatching { ShellAccess.sandboxMode(ctx) }.getOrDefault(activeMode)
            withContext(Dispatchers.Main) {
                val prevMode = activeMode
                activeMode = modeNow
                if (modeNow != prevMode) {
                    emulator.feed(
                        normalizeTerminalNewlines("\u001B[36m[通道已切换: ${modeLabelOf(modeNow)}]\u001B[0m\n").toByteArray(),
                    )
                }
                emulator.feed(normalizeTerminalNewlines(out).toByteArray())
                emulator.feed("\r\n$ ".toByteArray())
                rev++
                busy = false
            }
        }
    }

    fun submitCommand() {
        val c = cmd
        if (busy || probing || c.isBlank()) return
        history.add(c); histIdx = -1
        cmd = ""
        runCommand(c)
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
                    // 清屏
                    TextButton(
                        enabled = !probing,
                        onClick = {
                            emulator.feed("\u001b[2J\u001b[H".toByteArray())
                            emulator.feed("$ ".toByteArray())
                            rev++
                        },
                    ) { Text("清屏", style = MaterialTheme.typography.labelMedium) }
                },
            )
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).imePadding()) {
            // v0.4.7 OpenManus 虚拟屏：Tab 切换（Agent 活动 / 手动终端）
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("Agent 活动") })
                androidx.compose.material3.FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("手动终端") })
            }
            if (tab == 0) {
                // Agent 活动流（OpenManus 风格：黑底实时输出，命令绿色、时间戳灰）
                val feedList = feed
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                LaunchedEffect(feedList.size) {
                    if (feedList.isNotEmpty()) listState.animateScrollToItem(feedList.size - 1)
                }
                Box(Modifier.weight(1f).fillMaxWidth().background(androidx.compose.ui.graphics.Color(0xFF0A0E14))) {
                    if (feedList.isEmpty()) {
                        Text(
                            "Agent 尚未执行工具。\n在对话里让 Agent 运行命令或读写文件时，这里会实时显示它的终端输出。",
                            style = MaterialTheme.typography.bodySmall,
                            color = androidx.compose.ui.graphics.Color(0xFF8B949E),
                            modifier = Modifier.align(androidx.compose.ui.Alignment.Center).padding(24.dp),
                        )
                    } else {
                        androidx.compose.foundation.lazy.LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            items(feedList.size) { i ->
                                val line = feedList[i]
                                Text(
                                    line,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace, fontSize = MaterialTheme.typography.bodySmall.fontSize * 0.9f),
                                    color = when {
                                        line.contains("] \$ ") -> androidx.compose.ui.graphics.Color(0xFF7EE787)
                                        line.contains("ERROR") -> androidx.compose.ui.graphics.Color(0xFFFF7B72)
                                        else -> androidx.compose.ui.graphics.Color(0xFFC9D1D9)
                                    },
                                    modifier = Modifier.fillMaxWidth().padding(vertical = 0.5.dp),
                                )
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { cn.adgry.maling.data.TerminalFeed.clear() }) { Text("清空", style = MaterialTheme.typography.labelMedium) }
                }
            } else {
            // 通道指示徽章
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
            // ANSI 终端渲染区（颜色/光标/转义全支持）
            Box(Modifier.weight(1f).fillMaxWidth()) {
                key(rev) {
                    cn.adgry.maling.term.canvas.TerminalCanvasView(
                        emulator = emulator,
                        modifier = Modifier.fillMaxSize(),
                        // v0.4.8 修终端文字截断：Canvas 已算出真实 cols/rows，此前回调被丢弃——
                        // 模拟器永远 80 列，超宽行右侧丢失。接上 resize 后按屏宽自适应
                        onResize = { c, r -> emulator.resize(c, r); rev++ },
                    )
                }
            }
            // 快捷键栏（终端专用键）
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val keys = listOf(
                    "ESC" to "\u001b", "TAB" to "\t", "↑" to "\u001b[A", "↓" to "\u001b[B",
                    "←" to "\u001b[D", "→" to "\u001b[C", "HOME" to "\u001b[H", "END" to "\u001b[F",
                    "|" to "|", "/" to "/", "~" to "~", "-" to "-", "''" to "''", "&&" to "&&",
                )
                androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(keys.size) { i ->
                        val (label, seq) = keys[i]
                        OutlinedButton(
                            enabled = !busy && !probing,
                            onClick = {
                                if (busy || probing) return@OutlinedButton
                                if (label == "↑" || label == "↓") {
                                    // 历史导航
                                    if (history.isNotEmpty()) {
                                        histIdx = if (label == "↑")
                                            (if (histIdx < 0) history.size - 1 else (histIdx - 1).coerceAtLeast(0))
                                        else (if (histIdx < 0) -1 else (histIdx + 1).coerceAtMost(history.size - 1))
                                        cmd = if (histIdx >= 0) history[histIdx] else ""
                                    }
                                } else if (label == "ESC" || label == "TAB") {
                                    // 控制序列直接发到模拟器
                                    emulator.feed(seq.toByteArray())
                                    rev++
                                } else {
                                    cmd += seq
                                }
                            },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                            modifier = Modifier.height(30.dp),
                        ) { Text(label, style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
            // 输入行（等宽）
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$ ", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                OutlinedTextField(
                    value = cmd, onValueChange = { cmd = it },
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    enabled = !busy && !probing,
                    textStyle = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontSize = 14.sp),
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
                    keyboardOptions = KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitCommand() }),
                )
                IconButton(
                    enabled = !busy && !probing && cmd.isNotBlank(),
                    onClick = { submitCommand() },
                ) { Icon(Icons.Filled.PlayArrow, "执行") }
            }
            }
        }
    }
}
