package cn.adgry.maling.ui.components

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

private enum class StudioViewMode(val label: String) {
    PREVIEW("预览"),
    SOURCE("源码"),
    MOBILE_390("390dp"),
    SPLIT("分屏"),
}

private const val MAX_ARTIFACT_SHOT_WIDTH_PX = 1440
private const val MAX_ARTIFACT_SHOT_HEIGHT_PX = 4096
private const val WEBVIEW_LOAD_TIMEOUT_MS = 5_000L

/**
 * Wave 10 / Wave 11 统一 Artifact Studio（全屏 / >=840dp 双栏分屏工作台）。
 *
 * - 支持在会话提取的所有 HTML / SVG / Mermaid / Markdown / Code Artifact 间切换，并按 `v1 / v2 / v3` 回看历史版本；
 * - 内置独立 `SnackbarHost`，确保复制/保存/截图提示直接显示在全屏弹窗内而不会被遮挡；
 * - 严格离线沙箱 WebView（`WorkspaceWebInterceptor.decideForOfflineOfficePreview`、布局就绪后加载、单调加载令牌、
 *   错误/渲染进程崩溃/超时兜底、`DisposableEffect` 安全销毁），支持滚动偏移校正 PNG 截图分享与防竞态锁。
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
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedId by remember(initialArtifactId) {
        val validInit = initialArtifactId?.takeIf { id -> artifacts.any { it.id == id } }
        mutableStateOf(validInit ?: artifacts.lastOrNull()?.id.orEmpty())
    }
    LaunchedEffect(artifacts) {
        if (artifacts.isNotEmpty() && artifacts.none { it.id == selectedId }) {
            selectedId = artifacts.last().id
        }
    }

    var activeWebView by remember { mutableStateOf<WebView?>(null) }
    var isPreviewLoading by remember { mutableStateOf(false) }
    var capturingShot by remember { mutableStateOf(false) }

    fun showLocalFeedback(message: String, mirrorToHost: Boolean = false) {
        if (mirrorToHost) {
            onToast(message)
        }
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    fun requestDismiss() {
        if (capturingShot) {
            showLocalFeedback("正在生成截图，请稍候…")
        } else {
            onDismiss()
        }
    }

    Dialog(
        onDismissRequest = { requestDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(enabled = capturingShot) {
            showLocalFeedback("正在生成截图，请稍候…")
        }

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
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(onClick = { requestDismiss() }) {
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
                    byGroup[a.groupKey] = a
                }
                byGroup.values.toList()
            }
            val activeVersions = remember(artifacts, activeArtifact.groupKey) {
                artifacts
                    .filter { it.groupKey == activeArtifact.groupKey }
                    .sortedBy { it.versionNumber }
            }
            val previewHtml = remember(activeArtifact.id, activeArtifact.content, isDark) {
                ArtifactExtractor.buildPreviewHtml(activeArtifact, isDark)
            }

            BoxWithConstraints(Modifier.fillMaxSize()) {
                val isWideScreen = maxWidth >= 840.dp
                var viewMode by remember(isWideScreen) {
                    mutableStateOf(if (isWideScreen) StudioViewMode.SPLIT else StudioViewMode.PREVIEW)
                }

                Scaffold(
                    containerColor = Color.Transparent,
                    snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                    topBar = {
                        TopAppBar(
                            navigationIcon = {
                                IconButton(onClick = { requestDismiss() }) {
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
                                            showLocalFeedback("已复制源码")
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
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 9.dp),
                                ) {
                                    OutlinedButton(
                                        enabled = !capturingShot,
                                        onClick = {
                                            Haptics.confirm(hostView)
                                            val name = ArtifactExtractor.suggestedFileName(activeArtifact)
                                            onSaveToWorkspace(activeArtifact, name)
                                            showLocalFeedback("已保存到工作区：artifacts/$name")
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text(
                                            text = "存工作区",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 12.sp,
                                        )
                                    }

                                    val canShoot = !capturingShot && !(viewMode != StudioViewMode.SOURCE && isPreviewLoading)
                                    OutlinedButton(
                                        enabled = canShoot,
                                        onClick = {
                                            if (viewMode == StudioViewMode.SOURCE) {
                                                showLocalFeedback("请先切换到预览视图再截图")
                                                return@OutlinedButton
                                            }
                                            val wv = activeWebView
                                            if (wv == null || !wv.isAttachedToWindow || isPreviewLoading) {
                                                showLocalFeedback("当前页面尚未完成渲染，请稍后再试")
                                                return@OutlinedButton
                                            }
                                            // 在主线程同步完成 WebView 绘制，彻底避免销毁竞态与滚动偏移空白
                                            val bmp = captureWebViewBitmapSafely(wv, isDark)
                                            if (bmp == null) {
                                                showLocalFeedback("当前页面尚未完成渲染，请稍后再试")
                                                return@OutlinedButton
                                            }
                                            capturingShot = true
                                            Haptics.tick(hostView)
                                            scope.launch {
                                                try {
                                                    val pngFile = try {
                                                        withContext(Dispatchers.IO) {
                                                            saveArtifactScreenshotPng(context, bmp)
                                                        }
                                                    } finally {
                                                        bmp.recycle()
                                                    }
                                                    shareArtifactScreenshot(context, pngFile)
                                                        .onSuccess { showLocalFeedback("已生成 PNG 截图") }
                                                        .onFailure { err -> showLocalFeedback("分享截图失败：${err.message ?: "未知错误"}") }
                                                } catch (ce: CancellationException) {
                                                    throw ce
                                                } catch (err: Throwable) {
                                                    showLocalFeedback("截图失败：${err.message ?: "未知错误"}")
                                                } finally {
                                                    capturingShot = false
                                                }
                                            }
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        if (capturingShot) {
                                            CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                                        } else {
                                            Icon(Icons.Filled.CameraAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                                        }
                                        Spacer(Modifier.width(3.dp))
                                        Text(
                                            text = "截图",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 12.sp,
                                        )
                                    }

                                    FilledTonalButton(
                                        enabled = !capturingShot,
                                        onClick = {
                                            Haptics.tick(hostView)
                                            onIteratePrompt(activeArtifact)
                                        },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                        modifier = Modifier.weight(1f),
                                    ) {
                                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(15.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text(
                                            text = "继续迭代",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            fontSize = 12.sp,
                                        )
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
                                        enabled = !capturingShot,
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
                                    enabled = !capturingShot,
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
                                        enabled = !capturingShot,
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
                                    LaunchedEffect(Unit) {
                                        activeWebView = null
                                        isPreviewLoading = false
                                    }
                                    ArtifactSourcePane(
                                        artifactId = activeArtifact.id,
                                        source = activeArtifact.content,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                }
                                StudioViewMode.PREVIEW -> {
                                    ArtifactOfflineWebView(
                                        html = previewHtml,
                                        isDark = isDark,
                                        onWebViewReady = { activeWebView = it },
                                        onWebViewDisposed = { wv ->
                                            if (activeWebView === wv) activeWebView = null
                                        },
                                        onLoadingChanged = { isPreviewLoading = it },
                                        onRenderError = { msg -> showLocalFeedback(msg) },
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
                                                    onWebViewDisposed = { wv ->
                                                        if (activeWebView === wv) activeWebView = null
                                                    },
                                                    onLoadingChanged = { isPreviewLoading = it },
                                                    onRenderError = { msg -> showLocalFeedback(msg) },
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
                                            onWebViewDisposed = { wv ->
                                                if (activeWebView === wv) activeWebView = null
                                            },
                                            onLoadingChanged = { isPreviewLoading = it },
                                            onRenderError = { msg -> showLocalFeedback(msg) },
                                            modifier = Modifier
                                                .weight(1.15f)
                                                .fillMaxHeight(),
                                        )
                                        VerticalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                        ArtifactSourcePane(
                                            artifactId = activeArtifact.id,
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
    artifactId: String,
    source: String,
    modifier: Modifier = Modifier,
) {
    key(artifactId) {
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
}

@Composable
private fun ArtifactOfflineWebView(
    html: String,
    isDark: Boolean,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: (WebView) -> Unit,
    onLoadingChanged: (Boolean) -> Unit,
    onRenderError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val overlayBg = if (isDark) Color(0xFF0B0E14) else Color(0xFFF8FAFC)
    var allowCreate by remember(isDark) { mutableStateOf(false) }
    var isLoading by remember(html, isDark) { mutableStateOf(true) }

    LaunchedEffect(isLoading) {
        onLoadingChanged(isLoading)
    }

    LaunchedEffect(isDark) {
        withFrameNanos { }
        allowCreate = true
    }

    Box(modifier = modifier.background(overlayBg)) {
        if (allowCreate) {
            ArtifactOfflineWebViewHost(
                html = html,
                isDark = isDark,
                onLoadStateChanged = { loading -> isLoading = loading },
                onWebViewReady = onWebViewReady,
                onWebViewDisposed = onWebViewDisposed,
                onRenderError = onRenderError,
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
    onLoadStateChanged: (Boolean) -> Unit,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: (WebView) -> Unit,
    onRenderError: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val disposed = remember(isDark) { AtomicBoolean(false) }
    val activeLoadToken = remember(isDark) { AtomicLong(0L) }
    val inFlightToken = remember(isDark) { AtomicLong(0L) }
    val lastLoadedHtml = remember(isDark) { mutableStateOf("") }
    val latestOnLoadState = remember { mutableStateOf(onLoadStateChanged) }
    latestOnLoadState.value = onLoadStateChanged
    val latestOnReady = remember { mutableStateOf(onWebViewReady) }
    latestOnReady.value = onWebViewReady
    val latestOnDisposed = remember { mutableStateOf(onWebViewDisposed) }
    latestOnDisposed.value = onWebViewDisposed
    val latestOnError = remember { mutableStateOf(onRenderError) }
    latestOnError.value = onRenderError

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
                    val cur = activeLoadToken.get()
                    if (!disposed.get() && cur > 0L && inFlightToken.get() == cur) {
                        latestOnLoadState.value(false)
                    }
                }

                override fun onReceivedError(
                    view: WebView?,
                    request: WebResourceRequest?,
                    error: WebResourceError?,
                ) {
                    super.onReceivedError(view, request, error)
                    if (request?.isForMainFrame == false) return
                    val cur = activeLoadToken.get()
                    if (!disposed.get() && cur > 0L && inFlightToken.get() == cur) {
                        latestOnLoadState.value(false)
                        latestOnError.value("离线预览加载失败，可切换源码查看")
                    }
                }

                override fun onRenderProcessGone(
                    view: WebView?,
                    detail: RenderProcessGoneDetail?,
                ): Boolean {
                    if (!disposed.get()) {
                        latestOnLoadState.value(false)
                        latestOnError.value("预览渲染进程已重置，请切换源码或重新打开")
                    }
                    return true
                }
            }
        }
    }

    DisposableEffect(webView) {
        latestOnReady.value(webView)
        onDispose {
            disposed.set(true)
            activeLoadToken.incrementAndGet()
            latestOnDisposed.value(webView)
            runCatching {
                webView.stopLoading()
                webView.loadUrl("about:blank")
                webView.clearHistory()
                (webView.parent as? ViewGroup)?.removeView(webView)
                webView.removeAllViews()
                webView.destroy()
            }
        }
    }

    LaunchedEffect(webView, html) {
        if (disposed.get() || lastLoadedHtml.value == html) return@LaunchedEffect
        val token = activeLoadToken.incrementAndGet()
        latestOnLoadState.value(true)
        awaitArtifactWebViewLaidOut(webView)
        if (disposed.get() || activeLoadToken.get() != token) return@LaunchedEffect
        lastLoadedHtml.value = html
        inFlightToken.set(token)
        webView.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null)
        // 超时兜底：防止极少数异常页面永久卡住不透明加载遮罩
        delay(WEBVIEW_LOAD_TIMEOUT_MS)
        if (!disposed.get() && activeLoadToken.get() == token) {
            latestOnLoadState.value(false)
        }
    }

    AndroidView(
        factory = { webView },
        modifier = modifier,
    )
}

private suspend fun awaitArtifactWebViewLaidOut(view: View) {
    if (view.isAttachedToWindow && view.width > 0 && view.height > 0) return
    suspendCancellableCoroutine { cont ->
        val done = AtomicBoolean(false)
        lateinit var layoutListener: View.OnLayoutChangeListener
        lateinit var attachListener: View.OnAttachStateChangeListener

        fun cleanup() {
            view.removeOnLayoutChangeListener(layoutListener)
            view.removeOnAttachStateChangeListener(attachListener)
        }

        fun checkReady() {
            if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                if (done.compareAndSet(false, true)) {
                    cleanup()
                    if (cont.isActive) cont.resume(Unit)
                }
            }
        }

        layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> checkReady() }
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = checkReady()
            override fun onViewDetachedFromWindow(v: View) = Unit
        }
        view.addOnLayoutChangeListener(layoutListener)
        view.addOnAttachStateChangeListener(attachListener)
        cont.invokeOnCancellation {
            done.set(true)
            cleanup()
        }
        checkReady()
    }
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
    if (!webView.isAttachedToWindow) return null
    val w = webView.width.coerceIn(0, MAX_ARTIFACT_SHOT_WIDTH_PX)
    val h = webView.height.coerceIn(0, MAX_ARTIFACT_SHOT_HEIGHT_PX)
    if (w <= 0 || h <= 0) return null
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bmp)
    canvas.drawColor(if (isDark) 0xFF0B0E14.toInt() else 0xFFFFFFFF.toInt())
    canvas.translate(-webView.scrollX.toFloat(), -webView.scrollY.toFloat())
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
