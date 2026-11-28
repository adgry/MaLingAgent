package cn.adgry.maling.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.WorkspaceConfig
import cn.adgry.maling.preview.ChatExportOptions
import cn.adgry.maling.preview.ChatExportRenderer
import cn.adgry.maling.preview.ExportHtmlTheme
import cn.adgry.maling.preview.ShareCardTheme
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.theme.resolveNativeFontTypeface
import cn.adgry.maling.util.AppConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

private const val EXPORT_SHARE_DIR = "preview_share"
private const val MAX_EXPORT_SHARE_FILES = 20
private const val PDF_LOAD_TIMEOUT_MS = 15_000L

private class PendingPdfPrintSession(
    val webView: WebView,
    val completed: AtomicBoolean = AtomicBoolean(false),
    var timeoutJob: Job? = null,
) {
    fun abortAndDestroy() {
        completed.set(true)
        timeoutJob?.cancel()
        timeoutJob = null
        destroyOffscreenWebView(webView)
    }
}

/**
 * Wave 6A/7 多格式导出与打印弹窗（支持整场会话或单条消息）：
 * - 原生 PDF 打印（离线 `WebView` + `PrintManager`，零网络加载、零第三方 PDF SDK、安全 Activity/生命周期防线）
 * - 独立精美 HTML（离线单文件，原子落盘 + `FileProvider` 分享）
 * - 高清长图卡片 PNG（`StaticLayout` 限高防 OOM，原子落盘 + `FileProvider` 分享）
 * - Markdown / JSON 原文导出
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatExportSheet(
    session: ChatSession,
    singleMessage: Message? = null,
    onDismiss: () -> Unit,
    onMessage: ((String) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val isAmoledTheme = MaterialTheme.colorScheme.background == Color.Black
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var includeThinking by remember { mutableStateOf(false) }
    var includeToolSummary by remember { mutableStateOf(true) }
    var htmlTheme by remember(isDarkTheme) {
        mutableStateOf(if (isDarkTheme) ExportHtmlTheme.DARK else ExportHtmlTheme.PAPER)
    }
    var shareCardTheme by remember(isDarkTheme, isAmoledTheme) {
        mutableStateOf(
            when {
                isAmoledTheme -> ShareCardTheme.AMOLED
                isDarkTheme -> ShareCardTheme.CHARCOAL
                else -> ShareCardTheme.PARCHMENT
            }
        )
    }
    var busyFormat by remember { mutableStateOf<String?>(null) }
    var inlineError by remember { mutableStateOf<String?>(null) }
    var inlineNotice by remember { mutableStateOf<String?>(null) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Track offscreen PDF WebView + completion latch + timeout so dispose/error never leaks or touches destroyed WebView
    var pendingPdfSession by remember { mutableStateOf<PendingPdfPrintSession?>(null) }
    DisposableEffect(Unit) {
        onDispose {
            pendingPdfSession?.abortAndDestroy()
            pendingPdfSession = null
        }
    }

    fun notify(msg: String) {
        inlineNotice = null
        inlineError = msg
        if (onMessage != null) {
            onMessage(msg)
        } else {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun notifySuccess(msg: String) {
        inlineError = null
        inlineNotice = msg
        if (onMessage != null) {
            onMessage(msg)
        } else {
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    fun currentOptions() = ChatExportOptions(
        includeThinking = includeThinking,
        includeToolSummary = includeToolSummary,
        theme = htmlTheme,
    )

    val displayTitle = session.title.ifBlank { "未命名对话" }
    val subtitle = if (singleMessage != null) {
        val speaker = singleMessage.model?.takeIf { it.isNotBlank() }
            ?: if (singleMessage.role == "user") "我" else AppConfig.APP_NAME
        "$displayTitle · 单条消息 ($speaker)"
    } else {
        val msgCount = session.messages.count { it.role == "user" || it.role == "assistant" }
        "$displayTitle · $msgCount 条消息"
    }

    fun exportNativePdf() {
        if (busyFormat != null) return
        val initialHost = context.findHostActivity()
        if (initialHost == null || initialHost.isFinishing || initialHost.isDestroyed) {
            notify("当前页面已关闭，无法启动系统 PDF 打印")
            return
        }
        val printManager = initialHost.getSystemService(Context.PRINT_SERVICE) as? PrintManager
        if (printManager == null) {
            notify("当前设备不支持系统 PDF 打印服务")
            return
        }

        busyFormat = "pdf"
        inlineError = null
        val opts = currentOptions()
        scope.launch {
            var createdSession: PendingPdfPrintSession? = null
            try {
                val html = withContext(Dispatchers.IO) {
                    if (singleMessage != null) {
                        ChatExportRenderer.renderMessageHtml(displayTitle, singleMessage, opts)
                    } else {
                        ChatExportRenderer.renderSessionHtml(session, opts)
                    }
                }
                val liveHost = context.findHostActivity()
                if (liveHost == null || liveHost.isFinishing || liveHost.isDestroyed) {
                    busyFormat = null
                    return@launch
                }
                val jobName = ChatExportRenderer.sanitizeExportFileName(
                    rawTitle = displayTitle,
                    ext = "pdf",
                    suffix = session.id.take(6),
                ).removeSuffix(".pdf")

                val webView = WebView(liveHost)
                val pdfSession = PendingPdfPrintSession(webView = webView)
                createdSession = pdfSession

                fun finishWithError(view: WebView?, message: String) {
                    if (!pdfSession.completed.compareAndSet(false, true)) return
                    pdfSession.timeoutJob?.cancel()
                    pdfSession.timeoutJob = null
                    if (pendingPdfSession === pdfSession) pendingPdfSession = null
                    busyFormat = null
                    destroyOffscreenWebView(view ?: webView)
                    notify(message)
                }

                webView.settings.apply {
                    blockNetworkLoads = true
                    allowFileAccess = false
                    allowContentAccess = false
                    javaScriptEnabled = false
                    domStorageEnabled = false
                    @Suppress("DEPRECATION")
                    allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    allowUniversalAccessFromFileURLs = false
                }
                webView.webViewClient = object : WebViewClient() {
                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse = WebResourceResponse(
                        "text/plain",
                        "UTF-8",
                        403,
                        "Forbidden",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0)),
                    )

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean = true

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request == null || request.isForMainFrame) {
                            finishWithError(view, "PDF 页面加载失败：${error?.description ?: "未知错误"}")
                        }
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        finishWithError(view, "PDF 渲染进程异常退出，请重试")
                        return true
                    }

                    override fun onPageFinished(view: WebView, url: String?) {
                        if (!pdfSession.completed.compareAndSet(false, true)) return
                        pdfSession.timeoutJob?.cancel()
                        pdfSession.timeoutJob = null
                        if (pendingPdfSession === pdfSession) pendingPdfSession = null
                        busyFormat = null

                        val currentActivity = context.findHostActivity()
                        if (currentActivity == null || currentActivity.isFinishing || currentActivity.isDestroyed) {
                            destroyOffscreenWebView(view)
                            return
                        }
                        runCatching {
                            val rawAdapter = view.createPrintDocumentAdapter(jobName)
                            val lifecycleAdapter = CleanupPrintAdapter(rawAdapter, view)
                            val attrs = PrintAttributes.Builder()
                                .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
                                .build()
                            printManager.print(jobName, lifecycleAdapter, attrs)
                        }.onFailure { err ->
                            destroyOffscreenWebView(view)
                            notify("拉起系统打印失败：${err.message ?: "未知错误"}")
                        }
                    }
                }

                pendingPdfSession?.abortAndDestroy()
                pendingPdfSession = pdfSession
                pdfSession.timeoutJob = scope.launch {
                    delay(PDF_LOAD_TIMEOUT_MS)
                    finishWithError(webView, "PDF 排版超时，请重试或改用独立 HTML 导出")
                }
                webView.loadDataWithBaseURL("about:blank", html, "text/html", "UTF-8", null)
            } catch (ce: CancellationException) {
                createdSession?.abortAndDestroy()
                if (pendingPdfSession === createdSession) pendingPdfSession = null
                busyFormat = null
                throw ce
            } catch (err: Throwable) {
                createdSession?.abortAndDestroy()
                if (pendingPdfSession === createdSession) pendingPdfSession = null
                busyFormat = null
                notify("生成 PDF 失败：${err.message ?: "未知错误"}")
            }
        }
    }

    fun exportStandaloneHtml() {
        if (busyFormat != null) return
        busyFormat = "html"
        inlineError = null
        val opts = currentOptions()
        scope.launch {
            try {
                val outFile = withContext(Dispatchers.IO) {
                    val html = if (singleMessage != null) {
                        ChatExportRenderer.renderMessageHtml(displayTitle, singleMessage, opts)
                    } else {
                        ChatExportRenderer.renderSessionHtml(session, opts)
                    }
                    val shareDir = File(context.cacheDir, EXPORT_SHARE_DIR).apply { mkdirs() }
                    pruneExportShareDir(shareDir)
                    val suffix = "${session.id.take(6)}_${System.currentTimeMillis() % 100_000L}"
                    val fileName = ChatExportRenderer.sanitizeExportFileName(displayTitle, "html", suffix = suffix)
                    writeUtf8Atomically(File(shareDir, fileName), html)
                }
                shareFileViaProvider(
                    context = context,
                    file = outFile,
                    mimeType = "text/html",
                    subject = displayTitle,
                    chooserTitle = "分享离线 HTML 网页",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                notify("导出 HTML 失败：${err.message ?: "未知错误"}")
            } finally {
                busyFormat = null
            }
        }
    }

    fun buildCardPayload(opts: ChatExportOptions): Pair<String?, String> {
        val cardModel = singleMessage?.model ?: session.modelId
        val cardContent = if (singleMessage != null) {
            buildString {
                if (opts.includeThinking && !singleMessage.thinking.isNullOrBlank()) {
                    append("【思考过程】\n").append(singleMessage.thinking.trim()).append("\n\n")
                }
                if (opts.includeToolSummary && singleMessage.toolCalls.isNotEmpty()) {
                    append("【工具调用】").append(singleMessage.toolCalls.joinToString(" · ") { it.name })
                        .append("\n\n")
                }
                append(singleMessage.content)
            }
        } else {
            ChatExportRenderer.buildSessionCardDigest(session, opts)
        }
        return cardModel to cardContent
    }

    fun exportShareCardPng() {
        if (busyFormat != null) return
        busyFormat = "png"
        inlineError = null
        inlineNotice = null
        val opts = currentOptions()
        val chosenCardTheme = shareCardTheme
        val cardDark = chosenCardTheme != ShareCardTheme.PARCHMENT
        scope.launch {
            try {
                val outFile = withContext(Dispatchers.IO) {
                    val shareDir = File(context.cacheDir, EXPORT_SHARE_DIR).apply { mkdirs() }
                    pruneExportShareDir(shareDir)
                    val (cardModel, cardContent) = buildCardPayload(opts)
                    val editorialTf = resolveNativeFontTypeface(context, "anthropic")
                    val monoTf = resolveNativeFontTypeface(context, "mono")
                    ChatExportRenderer.saveShareCardPng(
                        context = context,
                        title = displayTitle,
                        model = cardModel,
                        content = cardContent,
                        darkTheme = cardDark,
                        cardTheme = chosenCardTheme,
                        editorialTypeface = editorialTf,
                        monoTypeface = monoTf,
                    )
                }
                shareFileViaProvider(
                    context = context,
                    file = outFile,
                    mimeType = "image/png",
                    subject = displayTitle,
                    chooserTitle = "分享高清长图卡片",
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                notify("生成长图卡片失败：${err.message ?: "未知错误"}")
            } finally {
                busyFormat = null
            }
        }
    }

    fun saveShareCardDirect(toGallery: Boolean) {
        if (busyFormat != null) return
        busyFormat = if (toGallery) "gallery" else "workspace"
        inlineError = null
        inlineNotice = null
        val opts = currentOptions()
        val chosenCardTheme = shareCardTheme
        val cardDark = chosenCardTheme != ShareCardTheme.PARCHMENT
        scope.launch {
            try {
                val savedResult = withContext(Dispatchers.IO) {
                    val (cardModel, cardContent) = buildCardPayload(opts)
                    val editorialTf = resolveNativeFontTypeface(context, "anthropic")
                    val monoTf = resolveNativeFontTypeface(context, "mono")
                    val bmp = ChatExportRenderer.renderShareCardBitmap(
                        title = displayTitle,
                        model = cardModel,
                        content = cardContent,
                        darkTheme = cardDark,
                        cardTheme = chosenCardTheme,
                        editorialTypeface = editorialTf,
                        monoTypeface = monoTf,
                    )
                    try {
                        if (toGallery) {
                            ChatExportRenderer.saveShareCardToGallery(context, bmp, displayTitle)
                        } else {
                            val wsDir = WorkspaceConfig.dir.trim().takeIf { it.isNotEmpty() }?.let(::File)
                                ?: File(context.filesDir, "workspace")
                            ChatExportRenderer.saveShareCardToWorkspace(wsDir, bmp, displayTitle)
                        }
                    } finally {
                        if (!bmp.isRecycled) bmp.recycle()
                    }
                }
                savedResult.fold(
                    onSuccess = { path ->
                        notifySuccess(if (toGallery) "已保存到 $path" else "已保存到工作区：$path")
                    },
                    onFailure = { err ->
                        notify("保存长图失败：${err.message ?: "未知错误"}")
                    },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                notify("保存长图失败：${err.message ?: "未知错误"}")
            } finally {
                busyFormat = null
            }
        }
    }

    fun exportRawText(asJson: Boolean) {
        if (busyFormat != null) return
        busyFormat = if (asJson) "json" else "md"
        inlineError = null
        val opts = currentOptions()
        scope.launch {
            try {
                val (outFile, textPayload) = withContext(Dispatchers.IO) {
                    val text = when {
                        asJson && singleMessage != null -> ChatExportRenderer.renderMessageJson(singleMessage)
                        asJson -> ChatExportRenderer.renderSessionJson(session)
                        singleMessage != null -> ChatExportRenderer.renderMessageMarkdown(displayTitle, singleMessage, opts)
                        else -> ChatExportRenderer.renderSessionMarkdown(session, opts)
                    }
                    val ext = if (asJson) "json" else "md"
                    val shareDir = File(context.cacheDir, EXPORT_SHARE_DIR).apply { mkdirs() }
                    pruneExportShareDir(shareDir)
                    val suffix = "${session.id.take(6)}_${System.currentTimeMillis() % 100_000L}"
                    val fileName = ChatExportRenderer.sanitizeExportFileName(displayTitle, ext, suffix = suffix)
                    val f = writeUtf8Atomically(File(shareDir, fileName), text)
                    f to text
                }
                shareFileViaProvider(
                    context = context,
                    file = outFile,
                    mimeType = if (asJson) "application/json" else "text/markdown",
                    subject = displayTitle,
                    chooserTitle = if (asJson) "导出 JSON" else "导出 Markdown",
                    extraText = textPayload.takeIf { it.length <= 32_000 },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                notify("导出${if (asJson) " JSON" else " Markdown"} 失败：${err.message ?: "未知错误"}")
            } finally {
                busyFormat = null
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (busyFormat == null) onDismiss() },
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = if (singleMessage != null) "导出与分享卡片" else "导出与打印对话",
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = LocalEditorialFontFamily.current,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            // 弹窗内可见状态横幅（成功 / 错误），杜绝反馈被遮挡在 ModalBottomSheet 蒙层后
            if (inlineNotice != null) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = inlineNotice.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { inlineNotice = null },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭提示",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }
            if (inlineError != null) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = inlineError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { inlineError = null },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "关闭错误提示",
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            // Options Card: thinking, tool summary, visual theme
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "包含思考过程",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "导出模型的深度推理折叠区",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = includeThinking,
                            onCheckedChange = { includeThinking = it },
                            enabled = busyFormat == null,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "包含工具调用摘要",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "附带 Agent 执行的工具名称、耗时与结果摘要",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(
                            checked = includeToolSummary,
                            onCheckedChange = { includeToolSummary = it },
                            enabled = busyFormat == null,
                        )
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "长图卡片风格",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        ShareCardMiniPreview(
                            title = displayTitle,
                            model = singleMessage?.model ?: session.modelId,
                            theme = shareCardTheme,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ClaudeFilterChip(
                                selected = shareCardTheme == ShareCardTheme.PARCHMENT,
                                onClick = { if (busyFormat == null) shareCardTheme = ShareCardTheme.PARCHMENT },
                                label = "暖纸",
                            )
                            ClaudeFilterChip(
                                selected = shareCardTheme == ShareCardTheme.CHARCOAL,
                                onClick = { if (busyFormat == null) shareCardTheme = ShareCardTheme.CHARCOAL },
                                label = "暖炭",
                            )
                            ClaudeFilterChip(
                                selected = shareCardTheme == ShareCardTheme.AMOLED,
                                onClick = { if (busyFormat == null) shareCardTheme = ShareCardTheme.AMOLED },
                                label = "纯黑",
                            )
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "网页与打印配色",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            ClaudeFilterChip(
                                selected = htmlTheme == ExportHtmlTheme.PAPER,
                                onClick = { if (busyFormat == null) htmlTheme = ExportHtmlTheme.PAPER },
                                label = "浅色纸感",
                            )
                            ClaudeFilterChip(
                                selected = htmlTheme == ExportHtmlTheme.LIGHT,
                                onClick = { if (busyFormat == null) htmlTheme = ExportHtmlTheme.LIGHT },
                                label = "纯净白底",
                            )
                            ClaudeFilterChip(
                                selected = htmlTheme == ExportHtmlTheme.DARK,
                                onClick = { if (busyFormat == null) htmlTheme = ExportHtmlTheme.DARK },
                                label = "深色暖炭",
                            )
                        }
                    }
                }
            }

            // Format 1: Native PDF Print
            ExportActionCard(
                icon = Icons.Filled.Print,
                title = "原生 PDF 打印",
                subtitle = "调用系统打印服务生成 A4 排版 PDF（100% 离线，无需额外插件）",
                loading = busyFormat == "pdf",
                enabled = busyFormat == null,
                onClick = { exportNativePdf() },
            )

            // Format 2: Standalone HTML
            ExportActionCard(
                icon = Icons.Filled.Language,
                title = "独立精美 HTML",
                subtitle = "单文件离线网页，含代码高亮排版与表格，支持浏览器直接打开",
                loading = busyFormat == "html",
                enabled = busyFormat == null,
                onClick = { exportStandaloneHtml() },
            )

            // Format 3: Shareable PNG Long Card + 1-Tap Gallery & Workspace Save
            ExportActionCard(
                icon = Icons.Filled.Image,
                title = "高清长图卡片 PNG",
                subtitle = "原生排版生成高清分享卡片，自动安全限高防 OOM，适合发微信",
                loading = busyFormat == "png",
                enabled = busyFormat == null,
                onClick = { exportShareCardPng() },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { saveShareCardDirect(toGallery = true) },
                    enabled = busyFormat == null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (busyFormat == "gallery") {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.PhotoLibrary, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "存相册",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = { saveShareCardDirect(toGallery = false) },
                    enabled = busyFormat == null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (busyFormat == "workspace") {
                        CircularProgressIndicator(Modifier.size(15.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "存工作区",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Format 4: Markdown & JSON
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = { exportRawText(asJson = false) },
                    enabled = busyFormat == null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (busyFormat == "md") {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Description, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "Markdown (.md)",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = { exportRawText(asJson = true) },
                    enabled = busyFormat == null,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    if (busyFormat == "json") {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Filled.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "JSON (.json)",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun ShareCardMiniPreview(
    title: String,
    model: String?,
    theme: ShareCardTheme,
) {
    val outerBg: Color
    val cardBg: Color
    val strokeColor: Color
    val accentColor: Color
    val titleColor: Color
    val mutedColor: Color
    when (theme) {
        ShareCardTheme.PARCHMENT -> {
            outerBg = Color(0xFFFAF9F5)
            cardBg = Color(0xFFFFFFFF)
            strokeColor = Color(0xFFE5E1D6)
            accentColor = Color(0xFFB85635)
            titleColor = Color(0xFF141413)
            mutedColor = Color(0xFF6E6A63)
        }
        ShareCardTheme.CHARCOAL -> {
            outerBg = Color(0xFF1F1E1D)
            cardBg = Color(0xFF262624)
            strokeColor = Color(0xFF3E3D3A)
            accentColor = Color(0xFFD97757)
            titleColor = Color(0xFFECEBE6)
            mutedColor = Color(0xFF9E9C96)
        }
        ShareCardTheme.AMOLED -> {
            outerBg = Color(0xFF000000)
            cardBg = Color(0xFF121210)
            strokeColor = Color(0xFF292826)
            accentColor = Color(0xFFD97757)
            titleColor = Color(0xFFF2F1EC)
            mutedColor = Color(0xFF96948E)
        }
    }
    Surface(
        color = outerBg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(0.6.dp, strokeColor),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Box(modifier = Modifier.padding(8.dp)) {
            Surface(
                color = cardBg,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(0.6.dp, strokeColor),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(accentColor),
                    )
                    Column(
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            ClaudeStarburstMark(
                                size = 12.dp,
                                animate = false,
                                color = accentColor,
                            )
                            Text(
                                text = AppConfig.APP_NAME,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = LocalEditorialFontFamily.current,
                                fontWeight = FontWeight.SemiBold,
                                color = accentColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = title.ifBlank { AppConfig.APP_NAME },
                            style = MaterialTheme.typography.bodyMedium,
                            fontFamily = LocalEditorialFontFamily.current,
                            fontWeight = FontWeight.SemiBold,
                            color = titleColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${model?.takeIf { it.isNotBlank() } ?: "本地离线"} · Anthropic Serif 长图预览",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = LocalCodeFontFamily.current,
                            color = mutedColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExportActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    loading: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.size(40.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    if (loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    } else {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

private tailrec fun Context.findHostActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext?.findHostActivity()
    else -> null
}

/** 清理过期或超出上限的导出分享缓存文件，避免 cacheDir/preview_share 无限增长 */
private fun pruneExportShareDir(shareDir: File) {
    cleanupExpiredShareFiles(shareDir)
    runCatching {
        val files = shareDir.listFiles()?.filter { it.isFile } ?: return
        if (files.size > MAX_EXPORT_SHARE_FILES) {
            files.sortedByDescending { it.lastModified() }
                .drop(MAX_EXPORT_SHARE_FILES)
                .forEach { runCatching { it.delete() } }
        }
    }
}

private fun writeUtf8Atomically(target: File, content: String): File {
    val parent = target.parentFile?.apply { mkdirs() }
    val tmp = File(parent, ".${target.name}.${System.nanoTime()}.tmp")
    var moved = false
    try {
        FileOutputStream(tmp).use { fos ->
            fos.write(content.toByteArray(Charsets.UTF_8))
            fos.flush()
            runCatching { fos.fd.sync() }
        }
        if (!tmp.renameTo(target)) {
            if (target.exists()) target.delete()
            if (!tmp.renameTo(target)) {
                throw IOException("无法保存导出文件：${target.name}")
            }
        }
        moved = true
        return target
    } finally {
        if (!moved && tmp.exists()) {
            runCatching { tmp.delete() }
        }
    }
}

private fun shareFileViaProvider(
    context: Context,
    file: File,
    mimeType: String,
    subject: String,
    chooserTitle: String,
    extraText: String? = null,
) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_STREAM, uri)
        if (!extraText.isNullOrBlank()) {
            putExtra(Intent.EXTRA_TEXT, extraText)
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, chooserTitle))
}

/**
 * Delegates Android print callbacks to [delegate] and destroys the offscreen [WebView]
 * cleanly inside [onFinish] so Print Spooler never reads from a prematurely destroyed WebView.
 */
private class CleanupPrintAdapter(
    private val delegate: PrintDocumentAdapter,
    private val webView: WebView,
) : PrintDocumentAdapter() {
    private val cleaned = AtomicBoolean(false)

    override fun onStart() {
        delegate.onStart()
    }

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes?,
        cancellationSignal: CancellationSignal?,
        callback: LayoutResultCallback?,
        extras: android.os.Bundle?,
    ) {
        delegate.onLayout(oldAttributes, newAttributes, cancellationSignal, callback, extras)
    }

    override fun onWrite(
        pages: Array<out PageRange>?,
        destination: ParcelFileDescriptor?,
        cancellationSignal: CancellationSignal?,
        callback: WriteResultCallback?,
    ) {
        delegate.onWrite(pages, destination, cancellationSignal, callback)
    }

    override fun onFinish() {
        try {
            delegate.onFinish()
        } finally {
            if (cleaned.compareAndSet(false, true)) {
                Handler(Looper.getMainLooper()).post {
                    destroyOffscreenWebView(webView)
                }
            }
        }
    }
}

private fun destroyOffscreenWebView(webView: WebView) {
    runCatching {
        webView.webViewClient = WebViewClient()
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        webView.removeAllViews()
        webView.destroy()
    }
}
