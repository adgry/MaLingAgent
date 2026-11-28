package cn.adgry.maling.ui.components

import android.content.ClipData
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.preview.DiagramPreviewRenderer
import cn.adgry.maling.preview.WorkspaceWebInterceptor
import cn.adgry.maling.shell.ShellAccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

private enum class CodeRunPhase {
    RUNNING,
    DONE,
    CANCELLED,
    ERROR,
}

/**
 * 识别沙箱缺少解释器/退出码 127 的输出，并返回面向用户的可操作引导提示（供 UI 展示与 JVM 单测）。
 */
internal fun detectMissingRuntimeHint(language: String, output: String): String? {
    if (output.isBlank()) return null
    val lower = output.lowercase(Locale.ROOT)
    val isMissingRuntime = output.contains("沙箱未安装") ||
        lower.contains("command not found") ||
        lower.contains("exit=127") ||
        lower.contains("exit code 127") ||
        lower.contains("exit status 127") ||
        (lower.contains("not found") && (
            lower.contains("python") ||
                lower.contains("node") ||
                lower.contains("bash") ||
                lower.contains("zsh") ||
                lower.contains("sh:")
            ))
    if (!isMissingRuntime) return null
    return when (language.trim().lowercase(Locale.ROOT).substringBefore(' ')) {
        "python", "py", "python3" ->
            "提示：可在「终端」安装 python3（如 apt install python3），或在「扩展」中安装静态 Python / 工具链"
        "js", "javascript", "node", "mjs", "cjs" ->
            "提示：可在「终端」安装 Node.js（如 apt install nodejs），或在「扩展」中安装静态工具链"
        else ->
            "提示：可在「终端」安装运行环境，或在「扩展」中安装静态 Python / 工具链"
    }
}

/**
 * A3 交互式沙箱代码运行抽屉：
 * - 使用 `DiagramPreviewRenderer.buildSandboxRunCommand` 构造零注入命令并通过 `ShellAccess.execSandbox` 在 IO 线程运行；
 * - 实时计时器、可随时取消（`job.cancel()`）、可重跑、等宽可自由选词输出卡片、复制输出与保存到工作区。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeRunResultSheet(
    language: String,
    code: String,
    onSaveOutputToWorkspace: ((suggestedName: String, content: String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var runEpoch by remember { mutableIntStateOf(0) }
    var phase by remember { mutableStateOf(CodeRunPhase.RUNNING) }
    var output by remember { mutableStateOf("") }
    var elapsedMs by remember { mutableLongStateOf(0L) }
    var sandboxLabel by remember { mutableStateOf("沙箱") }
    var softWrap by remember { mutableStateOf(true) }
    var expandCode by remember { mutableStateOf(false) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    var activeTimerJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(Unit) {
        sandboxLabel = withContext(Dispatchers.IO) {
            when (ShellAccess.sandboxMode(context)) {
                ShellAccess.Mode.PROOT_UBUNTU -> "PRoot Ubuntu"
                ShellAccess.Mode.TERMUX_EMBED -> "内嵌 Termux"
                ShellAccess.Mode.LOCAL_SANDBOX -> "本地沙箱"
                ShellAccess.Mode.AXS -> "AXS"
            }
        }
    }

    LaunchedEffect(language, code, runEpoch) {
        activeTimerJob?.cancel()
        activeTimerJob = null
        activeJob?.cancel()
        activeJob = null
        val cmd = DiagramPreviewRenderer.buildSandboxRunCommand(language, code)
        if (cmd == null) {
            phase = CodeRunPhase.ERROR
            output = if (code.isBlank()) {
                "代码内容为空，无法运行。"
            } else {
                "暂不支持在沙箱中直接运行该语言（${language.ifBlank { "未知" }}）或代码超过 64KB 限制。"
            }
            elapsedMs = 0L
            return@LaunchedEffect
        }

        phase = CodeRunPhase.RUNNING
        output = ""
        elapsedMs = 0L
        val startMs = System.currentTimeMillis()

        val timerJob = launch {
            while (isActive) {
                elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                delay(100L)
            }
        }
        activeTimerJob = timerJob

        val job = launch(Dispatchers.IO) {
            val result = try {
                val raw = ShellAccess.execSandbox(command = cmd, timeoutSec = 60)
                val isErr = raw.startsWith("ERROR") || detectMissingRuntimeHint(language, raw) != null
                raw to if (isErr) CodeRunPhase.ERROR else CodeRunPhase.DONE
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                "ERROR: ${t.message ?: "执行失败"}" to CodeRunPhase.ERROR
            }
            withContext(Dispatchers.Main.immediate) {
                output = result.first
                phase = result.second
                elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            }
        }
        activeJob = job
        try {
            job.join()
        } finally {
            timerJob.cancel()
            if (activeTimerJob === timerJob) activeTimerJob = null
            if (activeJob === job) activeJob = null
            if (phase == CodeRunPhase.RUNNING) {
                elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            activeTimerJob?.cancel()
            activeTimerJob = null
            activeJob?.cancel()
            activeJob = null
        }
    }

    val terminalBg = if (darkTheme) Color(0xFF0D1117) else Color(0xFFF6F8FA)
    val terminalFg = if (darkTheme) Color(0xFFE6EDF3) else Color(0xFF1F2328)
    val langBadge = language.trim().uppercase(Locale.ROOT).ifBlank { "CODE" }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            // 顶部标题、语言与状态栏
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.Terminal,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "沙箱运行",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.width(8.dp))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Text(
                        text = langBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                Spacer(Modifier.width(6.dp))
                Text(
                    text = sandboxLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = String.format(Locale.US, "%.1fs", elapsedMs / 1000.0),
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.primary,
                )
            }

            Spacer(Modifier.height(8.dp))

            // 折叠代码摘要条
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { expandCode = !expandCode },
            ) {
                Column(Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = if (expandCode) "收起代码" else "查看运行代码（${code.lines().size} 行）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = if (softWrap) "不换行" else "换行",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable { softWrap = !softWrap }
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (expandCode) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = code,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.5.sp,
                                lineHeight = 17.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 12,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 状态提示条
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (phase) {
                    CodeRunPhase.RUNNING -> {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("正在沙箱中执行…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    }
                    CodeRunPhase.DONE -> {
                        Icon(Icons.Filled.CheckCircle, null, Modifier.size(15.dp), tint = Color(0xFF16A34A))
                        Text("执行完成", style = MaterialTheme.typography.labelMedium, color = Color(0xFF16A34A))
                    }
                    CodeRunPhase.CANCELLED -> {
                        Icon(Icons.Filled.Stop, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.tertiary)
                        Text("已取消执行", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.tertiary)
                    }
                    CodeRunPhase.ERROR -> {
                        Icon(Icons.Filled.ErrorOutline, null, Modifier.size(15.dp), tint = MaterialTheme.colorScheme.error)
                        Text("执行出错", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error)
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // 等宽输出卡片
            val vScroll = rememberScrollState()
            val hScroll = rememberScrollState()
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = terminalBg,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 320.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(vScroll)
                        .then(if (softWrap) Modifier else Modifier.horizontalScroll(hScroll))
                        .padding(12.dp),
                ) {
                    val displayText = when {
                        output.isNotEmpty() -> output
                        phase == CodeRunPhase.RUNNING -> "等待输出…"
                        phase == CodeRunPhase.CANCELLED -> "（任务已被用户终止）"
                        else -> "（无标准输出）"
                    }
                    SelectionContainer {
                        Text(
                            text = displayText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.5.sp,
                                lineHeight = 19.sp,
                            ),
                            color = if (output.isEmpty()) MaterialTheme.colorScheme.onSurfaceVariant else terminalFg,
                            softWrap = softWrap,
                        )
                    }
                }
            }

            val runtimeHint = remember(language, output, phase) {
                if (phase == CodeRunPhase.RUNNING || phase == CodeRunPhase.CANCELLED) null
                else detectMissingRuntimeHint(language, output)
            }
            if (runtimeHint != null) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Info,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = runtimeHint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            // 操作按钮栏
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (phase == CodeRunPhase.RUNNING) {
                    Button(
                        onClick = {
                            activeTimerJob?.cancel()
                            activeTimerJob = null
                            activeJob?.cancel()
                            activeJob = null
                            phase = CodeRunPhase.CANCELLED
                            if (output.isEmpty()) output = "已取消执行"
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("取消运行")
                    }
                } else {
                    OutlinedButton(
                        onClick = { runEpoch++ },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重跑", style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("run_output", output)))
                                Toast.makeText(context, "已复制输出", Toast.LENGTH_SHORT).show()
                            }
                        },
                        enabled = output.isNotBlank(),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制输出", style = MaterialTheme.typography.labelMedium)
                    }
                    if (onSaveOutputToWorkspace != null) {
                        Button(
                            onClick = {
                                val name = DiagramPreviewRenderer.suggestedOutputFileName(language)
                                onSaveOutputToWorkspace(name, output)
                            },
                            enabled = output.isNotBlank(),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("存工作区", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

/**
 * A3 全屏离线 SVG / Mermaid 图表预览弹窗：
 * - 完全断网沙箱 WebView（`allowFileAccess = false`、`blockNetworkLoads = true`、`shouldInterceptRequest` 拦截一切外链）；
 * - 正确销毁 `WebView` 防内存泄漏；支持浅/深色系统栏适配、源码/渲染切换、复制与保存 SVG/HTML 到工作区。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiagramPreviewDialog(
    kind: String,
    source: String,
    darkTheme: Boolean,
    onSaveSvgOrHtml: ((fileName: String, content: String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()

    val resolvedKind = remember(kind, source) {
        DiagramPreviewRenderer.normalizeDiagramKind(kind, source) ?: "mermaid"
    }
    val renderedHtml = remember(resolvedKind, source, darkTheme) {
        DiagramPreviewRenderer.renderHtml(resolvedKind, source, darkTheme)
    }
    var showSource by remember(resolvedKind, source) { mutableStateOf(false) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dialogView = LocalView.current
        SideEffect {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0f)
                val controller = WindowCompat.getInsetsController(dialogWindow, dialogView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        },
                        title = {
                            Column {
                                Text(
                                    text = if (resolvedKind == "svg") "SVG 矢量预览" else "Mermaid 图表预览",
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "离线沙箱渲染 · 无外部网络请求",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                )
                            }
                        },
                        actions = {
                            TextButton(
                                onClick = { showSource = !showSource },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(
                                    imageVector = if (showSource) Icons.Filled.Visibility else Icons.Filled.Code,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = if (showSource) "渲染" else "源码",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val contentToCopy = if (resolvedKind == "svg") {
                                        DiagramPreviewRenderer.sanitizeSvg(source)
                                    } else {
                                        source
                                    }
                                    scope.launch {
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(resolvedKind, contentToCopy)))
                                        Toast.makeText(context, "已复制源码", Toast.LENGTH_SHORT).show()
                                    }
                                },
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "复制源码")
                            }
                            if (onSaveSvgOrHtml != null) {
                                IconButton(
                                    onClick = {
                                        val suffix = System.currentTimeMillis() % 100000
                                        if (resolvedKind == "svg") {
                                            onSaveSvgOrHtml("diagram_$suffix.svg", DiagramPreviewRenderer.sanitizeSvg(source))
                                        } else {
                                            onSaveSvgOrHtml("diagram_$suffix.html", renderedHtml)
                                        }
                                    },
                                ) {
                                    Icon(Icons.Filled.Save, contentDescription = "保存到工作区")
                                }
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (showSource) {
                        val vScroll = rememberScrollState()
                        val hScroll = rememberScrollState()
                        Column(Modifier.fillMaxSize()) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            SelectionContainer {
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(vScroll)
                                        .horizontalScroll(hScroll)
                                        .padding(16.dp),
                                ) {
                                    Text(
                                        text = source.ifEmpty { " " },
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.5.sp,
                                            lineHeight = 19.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onBackground,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    } else {
                        OfflineDiagramWebView(
                            html = renderedHtml,
                            darkTheme = darkTheme,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineDiagramWebView(
    html: String,
    darkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val overlayBg = if (darkTheme) Color(0xFF0D1117) else Color(0xFFF8FAFC)
    // 先让弹窗首帧完成绘制并展示加载指示器，再构造 Chromium WebView，消除冷启动约 2-3s 黑屏等待
    var allowWebViewCreate by remember(darkTheme) { mutableStateOf(false) }
    var isWebLoading by remember(html, darkTheme) { mutableStateOf(true) }

    LaunchedEffect(darkTheme) {
        withFrameNanos { }
        allowWebViewCreate = true
    }

    Box(modifier = modifier.background(overlayBg)) {
        if (allowWebViewCreate) {
            OfflineDiagramWebViewHost(
                html = html,
                darkTheme = darkTheme,
                onLoadFinished = { isWebLoading = false },
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isWebLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(overlayBg),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(32.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "正在渲染离线图表…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun OfflineDiagramWebViewHost(
    html: String,
    darkTheme: Boolean,
    onLoadFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val loadIssued = remember(darkTheme) { AtomicBoolean(false) }
    val disposed = remember(darkTheme) { AtomicBoolean(false) }
    val latestOnLoadFinished = remember { mutableStateOf(onLoadFinished) }
    latestOnLoadFinished.value = onLoadFinished

    val webView = remember(darkTheme) {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(if (darkTheme) 0xFF0D1117.toInt() else 0xFFF8FAFC.toInt())
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
                blockNetworkLoads = true
                blockNetworkImage = true
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): WebResourceResponse? {
                    val url = request?.url?.toString() ?: return forbiddenResponse()
                    return when (WorkspaceWebInterceptor.decideForOfflineOfficePreview(url)) {
                        WorkspaceWebInterceptor.InterceptDecision.PassThrough -> null
                        else -> forbiddenResponse()
                    }
                }

                override fun shouldOverrideUrlLoading(
                    view: WebView?,
                    request: WebResourceRequest?,
                ): Boolean = true

                override fun onPageCommitVisible(view: WebView?, url: String?) {
                    if (!disposed.get() && loadIssued.get()) {
                        latestOnLoadFinished.value()
                    }
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (!disposed.get() && loadIssued.get()) {
                        latestOnLoadFinished.value()
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    if (!disposed.get() && request?.isForMainFrame == true) {
                        latestOnLoadFinished.value()
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    if (!disposed.get()) {
                        latestOnLoadFinished.value()
                    }
                    return true
                }
            }
        }
    }

    DisposableEffect(webView) {
        onDispose {
            disposed.set(true)
            loadIssued.set(false)
            runCatching {
                webView.stopLoading()
                webView.webViewClient = WebViewClient()
                webView.onPause()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }

    LaunchedEffect(webView, html) {
        awaitDiagramViewReady(webView)
        if (!disposed.get()) {
            loadIssued.set(true)
            webView.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null)
        }
    }

    key(webView) {
        AndroidView(
            factory = { webView },
            modifier = modifier,
        )
    }
}

private fun forbiddenResponse(): WebResourceResponse =
    WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

private suspend fun awaitDiagramViewReady(view: View) {
    if (view.isAttachedToWindow && view.width > 0 && view.height > 0) return
    suspendCancellableCoroutine { cont ->
        val done = AtomicBoolean(false)
        lateinit var layoutListener: View.OnLayoutChangeListener
        lateinit var attachListener: View.OnAttachStateChangeListener

        fun cleanup() {
            view.removeOnLayoutChangeListener(layoutListener)
            view.removeOnAttachStateChangeListener(attachListener)
        }

        fun check() {
            if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                if (done.compareAndSet(false, true)) {
                    cleanup()
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }

        layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> check() }
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = check()
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        view.addOnLayoutChangeListener(layoutListener)
        view.addOnAttachStateChangeListener(attachListener)
        cont.invokeOnCancellation {
            done.set(true)
            cleanup()
        }
        check()
    }
}
