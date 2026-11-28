package cn.adgry.maling.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Schema
import androidx.compose.material.icons.filled.ViewSidebar
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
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
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.preview.ArtifactExtractor
import cn.adgry.maling.preview.ArtifactKind
import cn.adgry.maling.preview.ChatArtifact
import cn.adgry.maling.preview.WorkspaceWebInterceptor
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private enum class StudioViewMode(val label: String) {
    PREVIEW("预览"),
    SOURCE("源码"),
    MOBILE_390("390dp"),
    SPLIT("分屏"),
}

private const val MAX_ARTIFACT_SHOT_WIDTH_PX = 1440
private const val MAX_ARTIFACT_SHOT_HEIGHT_PX = 4096

/**
 * Wave 10 统一 Artifact Studio（全屏 / >=840dp 双栏分屏工作台）。
 *
 * - 支持在会话提取的所有 HTML / SVG / Mermaid / Markdown / Code Artifact 间切换，并按 `v1 / v2 / v3` 回看历史版本；
 * - 严格离线沙箱 WebView（`WorkspaceWebInterceptor.decideForOfflineOfficePreview`、`allowFileAccess = false`、
 *   `blockNetworkLoads = true`、`DisposableEffect` 安全销毁），支持 `390dp` 手机视口、保存至工作区、安全尺寸截屏 PNG 分享与一键继续迭代。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtifactStudioDialog(
    artifacts: List<ChatArtifact>,
    initialArtifactId: String? = null,
    isDark: Boolean,
    onSaveToWorkspace: (ChatArtifact, String) -> Unit,
    onIteratePrompt: (ChatArtifact) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val hostView = LocalView.current
    val scope = rememberCoroutineScope()

    var selectedId by remember(artifacts, initialArtifactId) {
        val validInit = initialArtifactId?.takeIf { id -> artifacts.any { it.id == id } }
        mutableStateOf(validInit ?: artifacts.lastOrNull()?.id.orEmpty())
    }
    var activeWebView by remember { mutableStateOf<WebView?>(null) }
    var capturingShot by remember { mutableStateOf(false) }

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
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            if (artifacts.isEmpty()) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(onClick = onDismiss) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                                }
                            },
                            title = { Text("Artifact 预览工坊") },
                        )
                    },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "当前会话暂无可预览的 HTML / SVG / Mermaid / 文档产物",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                return@Surface
            }

            val activeArtifact = remember(artifacts, selectedId) {
                artifacts.firstOrNull { it.id == selectedId } ?: artifacts.last()
            }
            val uniqueGroups = remember(artifacts) {
                val byGroup = LinkedHashMap<String, ChatArtifact>()
                for (a in artifacts) {
                    byGroup[a.groupKey] = a // 每组保留最新版本作为入口代表
                }
                byGroup.values.toList()
            }
            val activeVersions = remember(artifacts, activeArtifact.groupKey) {
                artifacts
                    .filter { it.groupKey == activeArtifact.groupKey }
                    .sortedBy { it.versionNumber }
            }
            val previewHtml = remember(activeArtifact.id, isDark) {
                ArtifactExtractor.buildPreviewHtml(activeArtifact, isDark)
            }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val isWideScreen = maxWidth >= 840.dp
                var viewMode by remember(isWideScreen) {
                    mutableStateOf(if (isWideScreen) StudioViewMode.SPLIT else StudioViewMode.PREVIEW)
                }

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
                                        text = activeArtifact.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = buildString {
                                            append(activeArtifact.kind.displayLabel)
                                            if (activeArtifact.totalVersions > 1) {
                                                append(" · v")
                                                append(activeArtifact.versionNumber)
                                                append("/")
                                                append(activeArtifact.totalVersions)
                                            }
                                            append(" · 离线安全沙箱")
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            },
                            actions = {
                                IconButton(
                                    onClick = {
                                        Haptics.tick(hostView)
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                ClipEntry(ClipData.newPlainText("artifact_source", activeArtifact.content)),
                                            )
                                            onToast("已复制源码")
                                        }
                                    },
                                ) {
                                    Icon(Icons.Filled.ContentCopy, contentDescription = "复制源码")
                                }
                            },
                        )
                    },
                    bottomBar = {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            tonalElevation = 2.dp,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(Modifier.navigationBarsPadding()) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            Haptics.confirm(hostView)
                                            val name = ArtifactExtractor.suggestedFileName(activeArtifact)
                                            onSaveToWorkspace(activeArtifact, name)
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("存到工作区", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                    }

                                    OutlinedButton(
                                        enabled = !capturingShot,
                                        onClick = {
                                            val wv = activeWebView
                                            if (wv == null || viewMode == StudioViewMode.SOURCE) {
                                                onToast("请先切换到预览视图再截图")
                                                return@OutlinedButton
                                            }
                                            capturingShot = true
                                            Haptics.tick(hostView)
                                            scope.launch {
                                                try {
                                                    val bmp = captureWebViewBitmapSafely(wv, isDark)
                                                    if (bmp == null) {
                                                        onToast("当前页面尚未完成渲染，请稍后再试")
                                                        return@launch
                                                    }
                                                    val pngFile = try {
                                                        withContext(Dispatchers.IO) {
                                                            saveArtifactScreenshotPng(context, bmp)
                                                        }
                                                    } finally {
                                                        bmp.recycle()
                                                    }
                                                    shareArtifactScreenshot(context, pngFile)
                                                        .onSuccess { onToast("已生成 PNG 截图") }
                                                        .onFailure { err -> onToast("分享截图失败：${err.message ?: "未知错误"}") }
                                                } catch (ce: CancellationException) {
                                                    throw ce
                                                } catch (err: Throwable) {
                                                    onToast("截图失败：${err.message ?: "未知错误"}")
                                                } finally {
                                                    capturingShot = false
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (capturingShot) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                        }
                                        Spacer(Modifier.width(4.dp))
                                        Text("截图 PNG", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                    }

                                    FilledTonalButton(
                                        onClick = {
                                            Haptics.tick(hostView)
                                            onIteratePrompt(activeArtifact)
                                        },
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("继续迭代", maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    },
                ) { innerPadding ->
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .imePadding(),
                    ) {
                        // 1. Artifact 切换条（多产物时显示）
                        if (uniqueGroups.size > 1) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                for (groupRep in uniqueGroups) {
                                    val selected = groupRep.groupKey == activeArtifact.groupKey
                                    FilterChip(
                                        selected = selected,
                                        onClick = {
                                            Haptics.tick(hostView)
                                            selectedId = groupRep.id
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = iconForArtifactKind(groupRep.kind),
                                                contentDescription = null,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = if (groupRep.totalVersions > 1) {
                                                    "${groupRep.title} (v${groupRep.totalVersions})"
                                                } else {
                                                    groupRep.title
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.widthIn(max = 168.dp),
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        // 2. 视图模式切换 + v1/v2/v3 版本丸子条
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            val availableModes = if (isWideScreen) {
                                listOf(StudioViewMode.SPLIT, StudioViewMode.PREVIEW, StudioViewMode.SOURCE, StudioViewMode.MOBILE_390)
                            } else {
                                listOf(StudioViewMode.PREVIEW, StudioViewMode.SOURCE, StudioViewMode.MOBILE_390)
                            }
                            for (mode in availableModes) {
                                FilterChip(
                                    selected = viewMode == mode,
                                    onClick = {
                                        Haptics.tick(hostView)
                                        viewMode = mode
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = when (mode) {
                                                StudioViewMode.PREVIEW -> Icons.Filled.Visibility
                                                StudioViewMode.SOURCE -> Icons.Filled.Code
                                                StudioViewMode.MOBILE_390 -> Icons.Filled.PhoneAndroid
                                                StudioViewMode.SPLIT -> Icons.Filled.ViewSidebar
                                            },
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    },
                                    label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) },
                                )
                            }

                            if (activeVersions.size > 1) {
                                Spacer(Modifier.width(6.dp))
                                for (ver in activeVersions) {
                                    FilterChip(
                                        selected = ver.id == activeArtifact.id,
                                        onClick = {
                                            Haptics.tick(hostView)
                                            selectedId = ver.id
                                        },
                                        label = {
                                            Text(
                                                text = "v${ver.versionNumber}",
                                                style = MaterialTheme.typography.labelMedium,
                                                fontFamily = FontFamily.Monospace,
                                                fontWeight = FontWeight.SemiBold,
                                            )
                                        },
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                        // 3. 主画布区域
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            when (viewMode) {
                                StudioViewMode.SOURCE -> {
                                    LaunchedEffect(Unit) { activeWebView = null }
                                    ArtifactSourcePane(
                                        source = activeArtifact.content,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                StudioViewMode.PREVIEW -> {
                                    ArtifactOfflineWebView(
                                        html = previewHtml,
                                        isDark = isDark,
                                        onWebViewReady = { activeWebView = it },
                                        onWebViewDisposed = { wv -> if (activeWebView === wv) activeWebView = null },
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                StudioViewMode.MOBILE_390 -> {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                                            .padding(vertical = 12.dp, horizontal = 8.dp),
                                        contentAlignment = Alignment.TopCenter,
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(18.dp),
                                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                            shadowElevation = 2.dp,
                                            modifier = Modifier
                                                .widthIn(max = 390.dp)
                                                .fillMaxWidth()
                                                .fillMaxHeight(),
                                        ) {
                                            Column(Modifier.fillMaxSize()) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                                        .padding(vertical = 4.dp),
                                                ) {
                                                    Text(
                                                        text = "390dp 手机视口预览",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                ArtifactOfflineWebView(
                                                    html = previewHtml,
                                                    isDark = isDark,
                                                    onWebViewReady = { activeWebView = it },
                                                    onWebViewDisposed = { wv -> if (activeWebView === wv) activeWebView = null },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .fillMaxWidth(),
                                                )
                                            }
                                        }
                                    }
                                }
                                StudioViewMode.SPLIT -> {
                                    Row(Modifier.fillMaxSize()) {
                                        ArtifactOfflineWebView(
                                            html = previewHtml,
                                            isDark = isDark,
                                            onWebViewReady = { activeWebView = it },
                                            onWebViewDisposed = { wv -> if (activeWebView === wv) activeWebView = null },
                                            modifier = Modifier
                                                .weight(1.15f)
                                                .fillMaxHeight(),
                                        )
                                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        ArtifactSourcePane(
                                            source = activeArtifact.content,
                                            modifier = Modifier
                                                .weight(0.85f)
                                                .fillMaxHeight(),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun iconForArtifactKind(kind: ArtifactKind): ImageVector = when (kind) {
    ArtifactKind.HTML -> Icons.Filled.Language
    ArtifactKind.SVG -> Icons.Filled.Draw
    ArtifactKind.MERMAID -> Icons.Filled.Schema
    ArtifactKind.MARKDOWN -> Icons.Filled.Description
    ArtifactKind.CODE -> Icons.Filled.Code
}

@Composable
private fun ArtifactSourcePane(
    source: String,
    modifier: Modifier = Modifier,
) {
    val vScroll = rememberScrollState()
    val hScroll = rememberScrollState()
    SelectionContainer(modifier = modifier) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surfaceContainerLowest)
                .verticalScroll(vScroll)
                .horizontalScroll(hScroll)
                .padding(14.dp),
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

@Composable
private fun ArtifactOfflineWebView(
    html: String,
    isDark: Boolean,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: (WebView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val overlayBg = if (isDark) Color(0xFF0B0E14) else Color(0xFFF8FAFC)
    var allowCreate by remember(isDark) { mutableStateOf(false) }
    var isLoading by remember(html, isDark) { mutableStateOf(true) }

    LaunchedEffect(isDark) {
        withFrameNanos { }
        allowCreate = true
    }

    Box(modifier = modifier.background(overlayBg)) {
        if (allowCreate) {
            ArtifactOfflineWebViewHost(
                html = html,
                isDark = isDark,
                onLoadFinished = { isLoading = false },
                onWebViewReady = onWebViewReady,
                onWebViewDisposed = onWebViewDisposed,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (isLoading) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(overlayBg),
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 3.dp)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "正在离线沙箱中渲染…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun ArtifactOfflineWebViewHost(
    html: String,
    isDark: Boolean,
    onLoadFinished: () -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: (WebView) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val disposed = remember(isDark) { AtomicBoolean(false) }
    val lastLoadedHtml = remember(isDark) { mutableStateOf("") }
    val latestOnFinished = remember { mutableStateOf(onLoadFinished) }
    latestOnFinished.value = onLoadFinished
    val latestOnReady = remember { mutableStateOf(onWebViewReady) }
    latestOnReady.value = onWebViewReady
    val latestOnDisposed = remember { mutableStateOf(onWebViewDisposed) }
    latestOnDisposed.value = onWebViewDisposed

    val webView = remember(isDark) {
        WebView(context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor((if (isDark) Color(0xFF0B0E14) else Color(0xFFF8FAFC)).toArgb())
            settings.apply {
                javaScriptEnabled = true
                blockNetworkLoads = true
                domStorageEnabled = false
                databaseEnabled = false
                allowFileAccess = false
                allowContentAccess = false
                builtInZoomControls = true
                displayZoomControls = false
                useWideViewPort = true
                loadWithOverviewMode = true
                @Suppress("DEPRECATION")
                allowFileAccessFromFileURLs = false
                @Suppress("DEPRECATION")
                allowUniversalAccessFromFileURLs = false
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

                override fun onPageFinished(view: WebView?, url: String?) {
                    super.onPageFinished(view, url)
                    if (!disposed.get()) {
                        latestOnFinished.value()
                    }
                }
            }
        }
    }

    DisposableEffect(webView) {
        latestOnReady.value(webView)
        onDispose {
            disposed.set(true)
            latestOnDisposed.value(webView)
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                webView.removeAllViews()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.destroy()
            }
        }
    }

    LaunchedEffect(webView, html) {
        if (!disposed.get() && lastLoadedHtml.value != html) {
            lastLoadedHtml.value = html
            webView.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null)
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
    )
}

private fun forbiddenResponse(): WebResourceResponse = WebResourceResponse(
    "text/plain",
    "UTF-8",
    403,
    "Forbidden",
    emptyMap(),
    ByteArrayInputStream(ByteArray(0)),
)

private fun captureWebViewBitmapSafely(webView: WebView, isDark: Boolean): Bitmap? {
    val w = webView.width.coerceIn(0, MAX_ARTIFACT_SHOT_WIDTH_PX)
    val h = webView.height.coerceIn(0, MAX_ARTIFACT_SHOT_HEIGHT_PX)
    if (w <= 0 || h <= 0) return null
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(if (isDark) 0xFF0B0E14.toInt() else 0xFFFFFFFF.toInt())
    webView.draw(canvas)
    return bmp
}

private fun saveArtifactScreenshotPng(context: Context, bitmap: Bitmap): File {
    val shareDir = File(context.cacheDir, "preview_share").apply { mkdirs() }
    cleanupExpiredShareFiles(shareDir)
    val outFile = File(shareDir, "artifact_${System.currentTimeMillis()}.png")
    outFile.outputStream().buffered().use { out ->
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) { "PNG 压缩写入失败" }
        out.flush()
    }
    return outFile
}

private fun shareArtifactScreenshot(context: Context, pngFile: File): Result<Unit> = runCatching {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", pngFile)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "image/png"
        putExtra(Intent.EXTRA_STREAM, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "分享 Artifact 截图").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}
