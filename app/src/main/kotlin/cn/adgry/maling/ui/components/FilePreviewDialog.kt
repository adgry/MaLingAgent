package cn.adgry.maling.ui.components

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.ZoomIn
import androidx.compose.material.icons.filled.ZoomOut
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.FileProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.m3l.CodeBlockPalette
import cn.adgry.maling.m3l.LocalCodeBlockDark
import cn.adgry.maling.m3l.LocalCodeBlockHeader
import cn.adgry.maling.m3l.LocalCodeTheme
import cn.adgry.maling.m3l.LocalMarkdownRendererTheme
import cn.adgry.maling.m3l.MarkdownRendererTheme
import cn.adgry.maling.m3l.MixedMarkdownLatex
import cn.adgry.maling.m3l.darkPaletteForTheme
import cn.adgry.maling.m3l.highlightCodeLinesForLanguage
import cn.adgry.maling.m3l.lightPaletteForTheme
import cn.adgry.maling.preview.ConvertedHtml
import cn.adgry.maling.preview.DiagramPreviewRenderer
import cn.adgry.maling.preview.DocxToHtmlConverter
import cn.adgry.maling.preview.FilePreviewClassifier
import cn.adgry.maling.preview.FilePreviewType
import cn.adgry.maling.preview.PptxToHtmlConverter
import cn.adgry.maling.preview.SpreadsheetToHtmlConverter
import cn.adgry.maling.preview.StructuredDataPreviewRenderer
import cn.adgry.maling.preview.WorkspaceWebInterceptor
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.util.ChatDraftBridge
import cn.adgry.maling.util.ChatDraftPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.roundToInt

private const val SHARE_DIR_NAME = "preview_share"
private const val SHARE_CACHE_TTL_MS = 30L * 60L * 1000L
private const val PDF_MAX_WIDTH_PX = 1440
private const val PDF_MAX_HEIGHT_PX = 4096
private const val PDF_MAX_CACHED_PAGES = 6
private const val IMAGE_MAX_DIMENSION = 2048
private const val MAX_PREVIEW_TEXT_CHARS = 250_000
private const val MAX_PREVIEW_CODE_LINES = 4_000
private const val MAX_SVG_PREVIEW_BYTES = 2 * 1024 * 1024
private const val MAX_JS_CONSOLE_ENTRIES = 20

private val UTF8_EXTRA_MIMES = setOf(
    "image/svg+xml",
    "application/javascript",
    "text/javascript",
    "application/json",
    "application/xml",
    "application/xhtml+xml",
)

private val CODE_TOKEN_REGEX = Regex(
    """(?:"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`|//.*$|#.*$|<!--.*?-->|\b(?:fun|val|var|class|object|interface|if|else|for|while|when|return|import|package|public|private|protected|internal|static|final|void|def|let|const|struct|enum|fn|match|async|await|try|catch|throw|new|extends|implements|with|yield|lambda|export|default|from|function|type|suspend|override|data|sealed|open)\b|\b(?:true|false|null|None|nil|undefined|this|self|super)\b|\b(?:0x[0-9a-fA-F]+|\d+(?:\.\d+)?[fFlLdD]?)\b)""",
)
private val CODE_KEYWORD_REGEX = Regex(
    """^(?:fun|val|var|class|object|interface|if|else|for|while|when|return|import|package|public|private|protected|internal|static|final|void|def|let|const|struct|enum|fn|match|async|await|try|catch|throw|new|extends|implements|with|yield|lambda|export|default|from|function|type|suspend|override|data|sealed|open)$""",
)
private val CODE_BOOL_REGEX = Regex("""^(?:true|false|null|None|nil|undefined|this|self|super)$""")

internal enum class WebNavigationAction {
    ALLOW_IN_WEBVIEW,
    OPEN_EXTERNAL,
    BLOCK,
}

internal data class PreviewBadgeStyle(
    val label: String,
    val color: Color,
    val icon: ImageVector,
)

internal fun previewBadgeStyle(type: FilePreviewType, ext: String): PreviewBadgeStyle {
    val label = FilePreviewClassifier.badgeLabel(type, ext)
    return when (type) {
        FilePreviewType.DOCX -> PreviewBadgeStyle(label, Color(0xFF2563EB), Icons.Filled.Description)
        FilePreviewType.PPTX -> PreviewBadgeStyle(label, Color(0xFFEA580C), Icons.Filled.Slideshow)
        FilePreviewType.XLSX -> PreviewBadgeStyle(label, Color(0xFF16A34A), Icons.Filled.TableChart)
        FilePreviewType.CSV -> PreviewBadgeStyle(label, Color(0xFF15803D), Icons.Filled.TableChart)
        FilePreviewType.HTML -> PreviewBadgeStyle(label, Color(0xFF7C3AED), Icons.Filled.Language)
        FilePreviewType.SVG -> PreviewBadgeStyle(label, Color(0xFF0D9488), Icons.Filled.Image)
        FilePreviewType.MARKDOWN -> PreviewBadgeStyle(label, Color(0xFF0891B2), Icons.AutoMirrored.Filled.Article)
        FilePreviewType.PDF -> PreviewBadgeStyle(label, Color(0xFFDC2626), Icons.Filled.PictureAsPdf)
        FilePreviewType.IMAGE -> PreviewBadgeStyle(label, Color(0xFFDB2777), Icons.Filled.Image)
        FilePreviewType.ARCHIVE -> PreviewBadgeStyle(label, Color(0xFFD97706), Icons.Filled.Archive)
        FilePreviewType.DIFF -> PreviewBadgeStyle(label, Color(0xFFD97706), Icons.AutoMirrored.Filled.CompareArrows)
        FilePreviewType.CODE -> PreviewBadgeStyle(label, Color(0xFF4F46E5), Icons.Filled.Code)
        FilePreviewType.PLAIN_TEXT -> PreviewBadgeStyle(label, Color(0xFF64748B), Icons.AutoMirrored.Filled.TextSnippet)
        FilePreviewType.LEGACY_OFFICE -> PreviewBadgeStyle(label, Color(0xFF9333EA), Icons.Filled.Description)
        FilePreviewType.BINARY -> PreviewBadgeStyle(label, Color(0xFF6B7280), Icons.AutoMirrored.Filled.InsertDriveFile)
    }
}

internal fun sanitizeShareFileName(rawName: String): String {
    val leaf = rawName.trim()
        .substringAfterLast('/')
        .substringAfterLast('\\')
        .replace('\u0000', '_')
    val lastDot = leaf.lastIndexOf('.')
    val hasExt = lastDot > 0 && lastDot < leaf.length - 1
    val rawStem = if (hasExt) leaf.substring(0, lastDot) else leaf
    val rawExt = if (hasExt) leaf.substring(lastDot + 1) else ""

    val safeExt = rawExt.replace(Regex("[^A-Za-z0-9]"), "").take(16)
    val safeStem = rawStem
        .replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
        .replace(Regex("\\.{2,}"), "_")
        .replace(Regex("_+"), "_")
        .trim('.', '_', '-')
        .take(60)
        .ifBlank { "preview_file" }

    return if (safeExt.isNotEmpty()) "$safeStem.$safeExt" else safeStem
}

internal fun cleanupExpiredShareFiles(
    shareDir: File,
    nowMs: Long = System.currentTimeMillis(),
    maxAgeMs: Long = SHARE_CACHE_TTL_MS,
) {
    val cutoff = nowMs - maxAgeMs
    runCatching {
        shareDir.listFiles()?.forEach { candidate ->
            if (candidate.isFile && candidate.lastModified() < cutoff) {
                candidate.delete()
            }
        }
    }
}

internal fun charsetForMimeType(mimeType: String): String? {
    val normalized = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    return if (normalized.startsWith("text/") || normalized in UTF8_EXTRA_MIMES) "UTF-8" else null
}

internal fun computePdfTargetDimensions(
    pageWidth: Int,
    pageHeight: Int,
    maxWidthPx: Int = PDF_MAX_WIDTH_PX,
): Pair<Int, Int> {
    if (pageWidth <= 0 || pageHeight <= 0) return 1 to 1
    var w = maxWidthPx.coerceIn(1, PDF_MAX_WIDTH_PX)
    var h = (w.toDouble() * pageHeight / pageWidth).roundToInt().coerceAtLeast(1)
    if (h > PDF_MAX_HEIGHT_PX) {
        h = PDF_MAX_HEIGHT_PX
        w = (h.toDouble() * pageWidth / pageHeight).roundToInt().coerceIn(1, PDF_MAX_WIDTH_PX)
    }
    return w to h
}

internal fun computeInSampleSize(
    srcWidth: Int,
    srcHeight: Int,
    maxDimension: Int = IMAGE_MAX_DIMENSION,
): Int {
    if (srcWidth <= 0 || srcHeight <= 0 || maxDimension <= 0) return 1
    var sampleSize = 1
    while (srcWidth / sampleSize > maxDimension || srcHeight / sampleSize > maxDimension) {
        sampleSize *= 2
    }
    return sampleSize
}

internal fun resolveHtmlScopeRoot(file: File, workspaceRoot: File): File {
    val parent = file.parentFile ?: return workspaceRoot
    val wsCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return workspaceRoot
    val parentCanon = runCatching { parent.canonicalFile }.getOrNull() ?: return workspaceRoot
    val wsPrefix = if (wsCanon.path.endsWith(File.separator)) {
        wsCanon.path
    } else {
        wsCanon.path + File.separator
    }
    return if (parentCanon.path == wsCanon.path || parentCanon.path.startsWith(wsPrefix)) {
        parentCanon
    } else {
        wsCanon
    }
}

internal fun classifyHtmlNavigation(url: String?, workspaceRoot: File): WebNavigationAction {
    val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return WebNavigationAction.BLOCK
    if (
        raw.equals("about:blank", ignoreCase = true) ||
        raw.startsWith("about:blank#", ignoreCase = true) ||
        raw.startsWith("#")
    ) {
        return WebNavigationAction.ALLOW_IN_WEBVIEW
    }
    // Navigation check for user-tapped links: pass allowExternalNetwork = true so legitimate
    // external http(s) links open in system browser rather than being treated as blocked subresources.
    return when (WorkspaceWebInterceptor.decideForHtmlPreview(raw, workspaceRoot, allowExternalNetwork = true)) {
        is WorkspaceWebInterceptor.InterceptDecision.ServeFile,
        WorkspaceWebInterceptor.InterceptDecision.NotFound,
        -> WebNavigationAction.ALLOW_IN_WEBVIEW
        WorkspaceWebInterceptor.InterceptDecision.Forbidden -> WebNavigationAction.BLOCK
        WorkspaceWebInterceptor.InterceptDecision.PassThrough -> {
            if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) {
                WebNavigationAction.OPEN_EXTERNAL
            } else {
                WebNavigationAction.BLOCK
            }
        }
    }
}

internal fun classifyOfflineNavigation(url: String?): WebNavigationAction {
    val raw = url?.trim()?.takeIf { it.isNotEmpty() } ?: return WebNavigationAction.BLOCK
    if (raw.startsWith("#") || raw.startsWith("about:blank#", ignoreCase = true)) {
        return WebNavigationAction.ALLOW_IN_WEBVIEW
    }
    return if (
        raw.startsWith("http://", ignoreCase = true) ||
        raw.startsWith("https://", ignoreCase = true) ||
        raw.startsWith("mailto:", ignoreCase = true)
    ) {
        WebNavigationAction.OPEN_EXTERNAL
    } else {
        WebNavigationAction.BLOCK
    }
}

internal fun formatPreviewFileSize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
}

/**
 * 将工作区文件安全复制到 `cacheDir/preview_share/` 后调用系统应用打开。
 */
fun openWithExternalApp(context: Context, file: File) {
    CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).launch {
        openWithExternalAppSuspend(context, file)
    }
}

internal suspend fun openWithExternalAppSuspend(context: Context, file: File) {
    if (!file.exists() || !file.isFile) {
        withContext(Dispatchers.Main.immediate) {
            Toast.makeText(context, "文件不存在或已被移除", Toast.LENGTH_SHORT).show()
        }
        return
    }

    val copyResult = withContext(Dispatchers.IO) {
        runCatching {
            val shareDir = File(context.cacheDir, SHARE_DIR_NAME).apply { mkdirs() }
            cleanupExpiredShareFiles(shareDir)
            val shareDirCanon = shareDir.canonicalFile
            val sanitizedName = sanitizeShareFileName(file.name)
            val sharedFile = File(shareDirCanon, sanitizedName)
            val sharedCanon = sharedFile.canonicalFile
            val prefix = if (shareDirCanon.path.endsWith(File.separator)) {
                shareDirCanon.path
            } else {
                shareDirCanon.path + File.separator
            }
            require(sharedCanon.path.startsWith(prefix)) { "分享路径校验失败" }

            if (sharedCanon.exists()) {
                sharedCanon.delete()
            }
            file.inputStream().use { input ->
                sharedCanon.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            sharedCanon
        }
    }

    withContext(Dispatchers.Main.immediate) {
        val sharedFile = copyResult.getOrElse { err ->
            Toast.makeText(context, "准备外部打开失败：${err.message ?: "无法读取文件"}", Toast.LENGTH_LONG).show()
            return@withContext
        }
        try {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", sharedFile)
            val intent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, FilePreviewClassifier.mimeTypeFor(file))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(context, "未找到可打开此格式的应用（可安装 WPS 等）", Toast.LENGTH_LONG).show()
        } catch (err: Exception) {
            Toast.makeText(context, "无法打开此文件：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
        }
    }
}

/**
 * 全屏多格式文件预览弹窗：支持 HTML 沙箱、离线 Office、Markdown、PDF 分页、可缩放图片、
 * 源码/Diff 视图以及内置文本/代码编辑器模式。
 */
@Composable
fun FilePreviewDialog(
    file: File,
    workspaceRoot: File? = null,
    relativePath: String = file.name,
    codeTheme: String = "github",
    initialHighlightLine: Int? = null,
    onCopyRef: (() -> Unit)? = null,
    onSendToChat: (() -> Unit)? = null,
    onSendDraftToChat: ((ChatDraftPayload) -> Unit)? = null,
    onSaveText: (suspend (String) -> Result<Unit>)? = null,
    onDelete: (() -> Unit)? = null,
    onWorkspaceMutated: (() -> Unit)? = null,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val effectiveWorkspaceRoot = workspaceRoot ?: file.parentFile ?: context.filesDir
    val scope = rememberCoroutineScope()
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val webBgArgb = MaterialTheme.colorScheme.background.toArgb()

    var reloadTick by remember(file.absolutePath) { mutableIntStateOf(0) }
    var fileSizeBytes by remember(file.absolutePath, reloadTick) { mutableStateOf(0L) }

    var previewType by remember(file.absolutePath, reloadTick) {
        mutableStateOf(FilePreviewClassifier.classify(file))
    }
    LaunchedEffect(file.absolutePath, reloadTick) {
        val (size, isRegularFile, initialType) = withContext(Dispatchers.IO) {
            Triple(file.length(), file.isFile, FilePreviewClassifier.classify(file))
        }
        fileSizeBytes = size
        previewType = initialType
        val shouldProbeSample = isRegularFile && (
            initialType == FilePreviewType.PLAIN_TEXT ||
                (initialType == FilePreviewType.BINARY && size > 4096L)
            )
        if (shouldProbeSample) {
            val refined = withContext(Dispatchers.IO) {
                val sample = readHeadSample(file)
                if (sample != null) FilePreviewClassifier.classify(file, sample) else initialType
            }
            if (refined != previewType) {
                previewType = refined
            }
        }
    }

    val isInteractiveJson = previewType == FilePreviewType.CODE &&
        file.extension.equals("json", ignoreCase = true)
    val autoShowSourceForLine = initialHighlightLine != null &&
        (FilePreviewClassifier.supportsSourceToggle(previewType) || isInteractiveJson)
    var showSource by remember(file.absolutePath, previewType, initialHighlightLine) {
        mutableStateOf(autoShowSourceForLine)
    }
    var structuredFallback by remember(file.absolutePath, reloadTick, previewType) { mutableStateOf(false) }
    var archiveExtracting by remember(file.absolutePath) { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var isOpeningExternal by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }

    // S3 Built-in Editor state
    val isEditableType = previewType in setOf(
        FilePreviewType.CODE,
        FilePreviewType.PLAIN_TEXT,
        FilePreviewType.MARKDOWN,
        FilePreviewType.HTML,
        FilePreviewType.SVG,
        FilePreviewType.CSV,
        FilePreviewType.DIFF,
    )
    val canEdit = onSaveText != null && isEditableType && fileSizeBytes <= 1_000_000L
    var isEditing by remember(file.absolutePath) { mutableStateOf(false) }
    var editorInitial by remember(file.absolutePath) { mutableStateOf("") }
    var editorText by remember(file.absolutePath) { mutableStateOf("") }
    var editorLoading by remember(file.absolutePath) { mutableStateOf(false) }
    var editorSaving by remember(file.absolutePath) { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var closeAfterDiscard by remember { mutableStateOf(false) }
    val isDirty = isEditing && editorText != editorInitial

    fun enterEditMode() {
        if (!canEdit || editorLoading) return
        editorLoading = true
        scope.launch {
            val content = withContext(Dispatchers.IO) {
                runCatching { file.readText(Charsets.UTF_8) }
            }
            editorLoading = false
            content.onSuccess { raw ->
                editorInitial = raw
                editorText = raw
                isEditing = true
            }.onFailure { err ->
                Toast.makeText(context, "读取文件失败：${err.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun requestExitEdit(closeDialogAfter: Boolean = false) {
        if (isDirty) {
            closeAfterDiscard = closeDialogAfter
            showDiscardConfirm = true
        } else {
            isEditing = false
            if (closeDialogAfter) onClose()
        }
    }

    fun saveEditor() {
        val saver = onSaveText ?: return
        if (editorSaving) return
        editorSaving = true
        val contentToSave = editorText
        scope.launch {
            val res = runCatching { saver(contentToSave) }.getOrElse { Result.failure(it) }
            editorSaving = false
            res.onSuccess {
                editorInitial = contentToSave
                isEditing = false
                reloadTick++
                Toast.makeText(context, "已保存", Toast.LENGTH_SHORT).show()
            }.onFailure { err ->
                Toast.makeText(context, "保存失败：${err.message ?: "未知错误"}", Toast.LENGTH_LONG).show()
            }
        }
    }

    val badge = remember(previewType, file.extension) {
        previewBadgeStyle(previewType, file.extension)
    }
    val isInteractiveStructured = isInteractiveJson || previewType == FilePreviewType.CSV
    val supportsSourceToggle = !isEditing &&
        !structuredFallback &&
        (FilePreviewClassifier.supportsSourceToggle(previewType) || isInteractiveJson)
    val supportsWebFind = !isEditing &&
        !(showSource && supportsSourceToggle) &&
        previewType in setOf(
            FilePreviewType.HTML,
            FilePreviewType.DOCX,
            FilePreviewType.XLSX,
            FilePreviewType.PPTX,
        )
    var showFindBar by remember(file.absolutePath, previewType) { mutableStateOf(false) }
    val webFindController = remember(file.absolutePath, previewType) { WebViewFindController() }
    LaunchedEffect(supportsWebFind) {
        if (!supportsWebFind && (showFindBar || webFindController.query.isNotEmpty())) {
            showFindBar = false
            webFindController.clear()
        }
    }
    val subtitleText = remember(badge.label, fileSizeBytes, relativePath, isEditing, isDirty, editorText) {
        if (isEditing) {
            val linesCount = editorText.count { it == '\n' } + 1
            "编辑中 · $linesCount 行 · ${editorText.length} 字" + if (isDirty) " · 未保存" else ""
        } else {
            val sizeText = formatPreviewFileSize(fileSizeBytes)
            if (relativePath.isNotBlank() && relativePath != file.name) {
                "${badge.label} · $sizeText · $relativePath"
            } else {
                "${badge.label} · $sizeText"
            }
        }
    }

    val triggerExternalOpen: () -> Unit = {
        if (!isOpeningExternal) {
            isOpeningExternal = true
            scope.launch {
                try {
                    openWithExternalAppSuspend(context, file)
                } finally {
                    isOpeningExternal = false
                }
            }
        }
    }

    fun handleDismissOrClose() {
        when {
            archiveExtracting -> Toast.makeText(context, "正在解压，请稍候…", Toast.LENGTH_SHORT).show()
            isEditing -> requestExitEdit(closeDialogAfter = false)
            else -> onClose()
        }
    }

    Dialog(
        onDismissRequest = { handleDismissOrClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        // Match Dialog system bar icons & eliminate dark grey scrim behind Light-mode bars (#13 P0-7)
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

        BackHandler(enabled = isEditing || archiveExtracting || showFindBar) {
            if (showFindBar && !isEditing && !archiveExtracting) {
                showFindBar = false
                webFindController.clear()
            } else {
                handleDismissOrClose()
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    ClaudeTopBar(
                        title = file.name,
                        subtitle = subtitleText,
                        onBack = { handleDismissOrClose() },
                        actions = {
                            if (isEditing) {
                                TextButton(
                                    onClick = { requestExitEdit(closeDialogAfter = false) },
                                    enabled = !editorSaving,
                                ) { Text("取消") }
                                TextButton(
                                    onClick = { saveEditor() },
                                    enabled = !editorSaving,
                                ) {
                                    if (editorSaving) {
                                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Filled.Save, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("保存")
                                    }
                                }
                            } else {
                                val foldEditToOverflow = canEdit && supportsWebFind && supportsSourceToggle
                                val showOverflowMenu = onCopyRef != null ||
                                    onSendToChat != null ||
                                    onDelete != null ||
                                    foldEditToOverflow
                                if (supportsWebFind) {
                                    IconButton(
                                        onClick = {
                                            showFindBar = !showFindBar
                                            if (!showFindBar) webFindController.clear()
                                        },
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Search,
                                            contentDescription = "页内查找",
                                            tint = if (showFindBar) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurface
                                            },
                                        )
                                    }
                                }
                                if (canEdit && !foldEditToOverflow) {
                                    TextButton(
                                        onClick = { enterEditMode() },
                                        enabled = !editorLoading,
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(Icons.Filled.Edit, null, Modifier.size(16.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("编辑", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                                if (supportsSourceToggle) {
                                    TextButton(
                                        onClick = { showSource = !showSource },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (showSource) Icons.Filled.Visibility else Icons.Filled.Code,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = when {
                                                !showSource -> "源码"
                                                isInteractiveStructured -> "交互"
                                                else -> "渲染"
                                            },
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                }
                                if (!showOverflowMenu) {
                                    IconButton(
                                        onClick = triggerExternalOpen,
                                        enabled = !isOpeningExternal,
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = "用其他应用打开")
                                    }
                                } else {
                                    Box {
                                        IconButton(onClick = { showOverflow = true }) {
                                            Icon(Icons.Filled.MoreVert, contentDescription = "更多操作")
                                        }
                                        DropdownMenu(
                                            expanded = showOverflow,
                                            onDismissRequest = { showOverflow = false },
                                        ) {
                                            if (foldEditToOverflow) {
                                                DropdownMenuItem(
                                                    text = { Text("编辑") },
                                                    leadingIcon = { Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)) },
                                                    enabled = !editorLoading,
                                                    onClick = {
                                                        showOverflow = false
                                                        enterEditMode()
                                                    },
                                                )
                                            }
                                            if (onSendToChat != null) {
                                                DropdownMenuItem(
                                                    text = { Text("发送到对话 (@文件)") },
                                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        showOverflow = false
                                                        onSendToChat()
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("用其他应用打开") },
                                                leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    showOverflow = false
                                                    triggerExternalOpen()
                                                },
                                            )
                                            if (onCopyRef != null) {
                                                DropdownMenuItem(
                                                    text = { Text("复制引用") },
                                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        showOverflow = false
                                                        onCopyRef()
                                                    },
                                                )
                                            }
                                            if (onDelete != null) {
                                                DropdownMenuItem(
                                                    text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                                    leadingIcon = {
                                                        Icon(
                                                            Icons.Filled.Delete,
                                                            null,
                                                            Modifier.size(18.dp),
                                                            tint = MaterialTheme.colorScheme.error,
                                                        )
                                                    },
                                                    onClick = {
                                                        showOverflow = false
                                                        confirmDelete = true
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    if (showFindBar && supportsWebFind) {
                        WebViewFindBar(
                            controller = webFindController,
                            onClose = {
                                showFindBar = false
                                webFindController.clear()
                            },
                        )
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    ) {
                    when {
                        isEditing -> {
                            val palette = remember(codeTheme, darkTheme) {
                                if (darkTheme) darkPaletteForTheme(codeTheme) else lightPaletteForTheme(codeTheme)
                            }
                            val codeFont = LocalCodeFontFamily.current
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(palette.background)
                                    .imePadding(),
                            ) {
                                BasicTextField(
                                    value = editorText,
                                    onValueChange = { editorText = it },
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = codeFont,
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                        color = palette.text,
                                    ),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .verticalScroll(rememberScrollState())
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    decorationBox = { innerTextField ->
                                        Box(Modifier.fillMaxWidth()) {
                                            if (editorText.isEmpty()) {
                                                Text(
                                                    "在此输入文件内容…",
                                                    style = MaterialTheme.typography.bodySmall.copy(
                                                        fontFamily = codeFont,
                                                        fontSize = 13.sp,
                                                    ),
                                                    color = palette.muted,
                                                )
                                            }
                                            innerTextField()
                                        }
                                    },
                                )
                            }
                        }
                        showSource && supportsSourceToggle -> {
                            TextAndCodePreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                previewType = FilePreviewType.CODE,
                                codeTheme = codeTheme,
                                darkTheme = darkTheme,
                                highlightLine = initialHighlightLine,
                                onEdit = if (canEdit) ({ enterEditMode() }) else null,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.SVG -> {
                            OfflineSvgPreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                darkTheme = darkTheme,
                                isAmoled = isAmoled,
                                webBgArgb = webBgArgb,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.HTML -> {
                            HtmlPreviewContent(
                                file = file,
                                workspaceRoot = effectiveWorkspaceRoot,
                                relativePath = relativePath,
                                reloadTick = reloadTick,
                                darkTheme = darkTheme,
                                isAmoled = isAmoled,
                                webBgArgb = webBgArgb,
                                findController = webFindController,
                                onSendToChat = onSendToChat,
                                onSendDraftToChat = onSendDraftToChat,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.ARCHIVE -> {
                            ArchivePreviewContent(
                                file = file,
                                workspaceRoot = effectiveWorkspaceRoot,
                                reloadTick = reloadTick,
                                onBusyChanged = { archiveExtracting = it },
                                onExtracted = { _ -> onWorkspaceMutated?.invoke() },
                                onToast = { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() },
                            )
                        }
                        isInteractiveJson || previewType == FilePreviewType.CSV -> {
                            StructuredDataWebPreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                isJson = isInteractiveJson,
                                codeTheme = codeTheme,
                                darkTheme = darkTheme,
                                isAmoled = isAmoled,
                                webBgArgb = webBgArgb,
                                onEdit = if (canEdit) ({ enterEditMode() }) else null,
                                onOpenExternal = triggerExternalOpen,
                                onFallbackChanged = { structuredFallback = it },
                            )
                        }
                        previewType == FilePreviewType.DOCX ||
                        previewType == FilePreviewType.XLSX ||
                        previewType == FilePreviewType.PPTX -> {
                            OfflineOfficePreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                previewType = previewType,
                                darkTheme = darkTheme,
                                isAmoled = isAmoled,
                                webBgArgb = webBgArgb,
                                findController = webFindController,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.MARKDOWN -> {
                            MarkdownPreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                codeTheme = codeTheme,
                                darkTheme = darkTheme,
                                onEdit = if (canEdit) ({ enterEditMode() }) else null,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.PDF -> {
                            PdfPreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.IMAGE -> {
                            ImagePreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.DIFF ||
                        previewType == FilePreviewType.CODE ||
                        previewType == FilePreviewType.PLAIN_TEXT -> {
                            TextAndCodePreviewContent(
                                file = file,
                                reloadTick = reloadTick,
                                previewType = previewType,
                                codeTheme = codeTheme,
                                darkTheme = darkTheme,
                                highlightLine = initialHighlightLine,
                                onEdit = if (canEdit) ({ enterEditMode() }) else null,
                                onOpenExternal = triggerExternalOpen,
                            )
                        }
                        previewType == FilePreviewType.LEGACY_OFFICE -> {
                            UnsupportedFileCard(
                                badge = badge,
                                file = file,
                                relativePath = relativePath,
                                title = "旧版 Office 格式暂不支持内置渲染",
                                description = "当前文件为 .${file.extension.lowercase(Locale.ROOT)} 二进制旧格式，可使用 WPS Office 等设备应用直接查看。",
                                onOpenExternal = triggerExternalOpen,
                                onCopyRef = onCopyRef,
                            )
                        }
                        else -> {
                            UnsupportedFileCard(
                                badge = badge,
                                file = file,
                                relativePath = relativePath,
                                title = "暂不支持内置预览此文件",
                                description = "此文件为二进制或未知格式，可以通过设备上的其他应用打开。",
                                onOpenExternal = triggerExternalOpen,
                                onCopyRef = onCopyRef,
                            )
                        }
                    }
                    }
                }
            }
        }

        if (showDiscardConfirm) {
            AlertDialog(
                onDismissRequest = {
                    showDiscardConfirm = false
                    closeAfterDiscard = false
                },
                title = { Text("放弃未保存更改？") },
                text = { Text("当前编辑内容尚未保存，退出后修改将会丢失。") },
                confirmButton = {
                    TextButton(onClick = {
                        val shouldClose = closeAfterDiscard
                        showDiscardConfirm = false
                        closeAfterDiscard = false
                        isEditing = false
                        if (shouldClose) onClose()
                    }) { Text("放弃更改", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = {
                        showDiscardConfirm = false
                        closeAfterDiscard = false
                    }) { Text("继续编辑") }
                },
            )
        }

        if (confirmDelete && onDelete != null) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text("删除文件") },
                text = { Text("确定要删除「${file.name}」吗？此操作无法撤销。") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = false
                        onDelete()
                    }) { Text("删除", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmDelete = false }) { Text("取消") }
                },
            )
        }
    }
}

/**
 * 聊天消息及工具卡片内展示的紧凑工作区文件芯片组。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WorkspaceFileChips(
    files: List<File>,
    workspaceRoot: File,
    onPreview: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (files.isEmpty()) return

    val duplicateNames = remember(files) {
        files.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    }
    val displayNames by produceState<Map<String, String>>(
        initialValue = emptyMap(),
        files,
        duplicateNames,
        workspaceRoot.absolutePath,
    ) {
        value = if (duplicateNames.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return@withContext emptyMap()
                files.filter { it.name in duplicateNames }.associate { f ->
                    val label = runCatching { f.canonicalFile.relativeTo(rootCanon).invariantSeparatorsPath }
                        .getOrElse { f.name }
                    f.absolutePath to label
                }
            }
        }
    }

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        files.forEach { file ->
            // Pure path/extension classification: zero main-thread stat() calls inside composition (#70 P2 #21).
            val type = remember(file.absolutePath) {
                FilePreviewClassifier.classify(file)
            }
            val badge = remember(type, file.extension) {
                previewBadgeStyle(type, file.extension)
            }
            val displayName = displayNames[file.absolutePath] ?: file.name

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = androidx.compose.foundation.BorderStroke(
                    width = 1.dp,
                    color = badge.color.copy(alpha = 0.28f),
                ),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onPreview(file) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .background(badge.color.copy(alpha = 0.14f), RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = badge.label,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = badge.color,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 200.dp),
                    )
                }
            }
        }
    }
}

private class WebViewFindController {
    private var activeWebView: WebView? = null
    var query by mutableStateOf("")
    var activeMatchOrdinal by mutableIntStateOf(0)
    var totalMatches by mutableIntStateOf(0)
    var isDoneCounting by mutableStateOf(false)

    fun attach(webView: WebView) {
        activeWebView = webView
        webView.setFindListener { activeOrdinal, numberOfMatches, doneCounting ->
            activeMatchOrdinal = if (numberOfMatches > 0) activeOrdinal + 1 else 0
            totalMatches = numberOfMatches
            isDoneCounting = doneCounting
        }
        if (query.isNotEmpty()) {
            isDoneCounting = false
            runCatching { webView.findAllAsync(query) }
        }
    }

    fun detach(webView: WebView) {
        if (activeWebView === webView) {
            runCatching { webView.setFindListener(null) }
            activeWebView = null
        }
    }

    fun updateQuery(newQuery: String) {
        query = newQuery
        val wv = activeWebView ?: return
        if (newQuery.isEmpty()) {
            activeMatchOrdinal = 0
            totalMatches = 0
            isDoneCounting = false
            runCatching { wv.clearMatches() }
        } else {
            isDoneCounting = false
            runCatching { wv.findAllAsync(newQuery) }
        }
    }

    fun refreshIfActive() {
        val wv = activeWebView ?: return
        if (query.isNotEmpty()) {
            isDoneCounting = false
            runCatching { wv.findAllAsync(query) }
        }
    }

    fun findNext(forward: Boolean) {
        val wv = activeWebView ?: return
        if (query.isNotEmpty() && totalMatches > 0) {
            runCatching { wv.findNext(forward) }
        }
    }

    fun clear() {
        query = ""
        activeMatchOrdinal = 0
        totalMatches = 0
        isDoneCounting = false
        activeWebView?.let { wv -> runCatching { wv.clearMatches() } }
    }
}

@Composable
private fun WebViewFindBar(
    controller: WebViewFindController,
    onClose: () -> Unit,
) {
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val barColor = if (isAmoled) Color(0xFF121210) else MaterialTheme.colorScheme.surfaceContainerLow
    Surface(
        color = barColor,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                ClaudeSearchPill(
                    value = controller.query,
                    onValueChange = { controller.updateQuery(it) },
                    placeholder = "页内查找…",
                    onClear = { controller.updateQuery("") },
                    modifier = Modifier.weight(1f),
                )
                if (controller.query.isNotEmpty()) {
                    val showZeroError = controller.isDoneCounting &&
                        controller.totalMatches == 0 &&
                        controller.query.isNotBlank()
                    Text(
                        text = "${controller.activeMatchOrdinal} / ${controller.totalMatches}",
                        style = MaterialTheme.typography.labelMedium,
                        fontFamily = LocalCodeFontFamily.current,
                        color = if (showZeroError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                IconButton(
                    onClick = { controller.findNext(forward = false) },
                    enabled = controller.totalMatches > 0,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowUp,
                        contentDescription = "上一个匹配项",
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = { controller.findNext(forward = true) },
                    enabled = controller.totalMatches > 0,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.KeyboardArrowDown,
                        contentDescription = "下一个匹配项",
                        modifier = Modifier.size(20.dp),
                    )
                }
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "关闭查找",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
        }
    }
}

private enum class HtmlViewportMode(val label: String) {
    ADAPTIVE("自适应"),
    MOBILE_390("手机 390"),
    DESKTOP_1024("桌面 1024"),
}

private data class JsConsoleEntry(
    val isError: Boolean,
    val message: String,
    val source: String,
    val lineNumber: Int,
)

private sealed interface HtmlScopeState {
    data object Resolving : HtmlScopeState
    data class Ready(val scopeRoot: File, val virtualUrl: String) : HtmlScopeState
    data object Unavailable : HtmlScopeState
}

@Composable
private fun HtmlPreviewContent(
    file: File,
    workspaceRoot: File,
    relativePath: String,
    reloadTick: Int,
    darkTheme: Boolean,
    isAmoled: Boolean,
    webBgArgb: Int,
    findController: WebViewFindController,
    onSendToChat: (() -> Unit)?,
    onSendDraftToChat: ((ChatDraftPayload) -> Unit)?,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current

    val scopeState by produceState<HtmlScopeState>(
        initialValue = HtmlScopeState.Resolving,
        file.absolutePath,
        workspaceRoot.absolutePath,
        reloadTick,
    ) {
        value = withContext(Dispatchers.IO) {
            val scopeRoot = resolveHtmlScopeRoot(file, workspaceRoot)
            val url = WorkspaceWebInterceptor.buildVirtualUrl(scopeRoot, file)
            if (url != null) {
                HtmlScopeState.Ready(scopeRoot = scopeRoot, virtualUrl = url)
            } else {
                HtmlScopeState.Unavailable
            }
        }
    }

    when (val resolved = scopeState) {
        HtmlScopeState.Resolving -> {
            LoadingPreviewIndicator("正在准备沙箱预览…")
            return
        }
        HtmlScopeState.Unavailable -> {
            PreviewFallbackCard(
                message = "无法在沙箱中加载此 HTML 文件（文件不存在或不在当前工作区内）。",
                onOpenExternal = onOpenExternal,
            )
            return
        }
        is HtmlScopeState.Ready -> {
            val scopeRoot = resolved.scopeRoot
            val virtualUrl = resolved.virtualUrl

            var viewportMode by remember(file.absolutePath) { mutableStateOf(HtmlViewportMode.ADAPTIVE) }
            var allowExternalNetwork by remember(file.absolutePath) { mutableStateOf(false) }
            var localReloadTick by remember(file.absolutePath) { mutableIntStateOf(0) }
            var progress by remember(virtualUrl, reloadTick, localReloadTick, allowExternalNetwork, viewportMode) {
                mutableIntStateOf(0)
            }
            var loadError by remember(virtualUrl, reloadTick, localReloadTick, allowExternalNetwork, viewportMode) {
                mutableStateOf<String?>(null)
            }
            var consoleEntries by remember(virtualUrl, reloadTick, localReloadTick, allowExternalNetwork, viewportMode) {
                mutableStateOf<List<JsConsoleEntry>>(emptyList())
            }
            var consoleExpanded by remember(virtualUrl, reloadTick, localReloadTick) {
                mutableStateOf(false)
            }

            val barColor = if (isAmoled) Color(0xFF121210) else MaterialTheme.colorScheme.surfaceContainerLow
            val stageColor = if (isAmoled) Color(0xFF0A0A09) else MaterialTheme.colorScheme.surfaceContainerLowest

            Column(Modifier.fillMaxSize()) {
                // Compact Claude Pro Toolbar: Viewport pills + Network opt-in toggle + Reload
                Surface(
                    color = barColor,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        ) {
                            HtmlViewportMode.entries.forEach { mode ->
                                ClaudeFilterChip(
                                    selected = viewportMode == mode,
                                    onClick = { viewportMode = mode },
                                    label = mode.label,
                                )
                            }
                            ClaudeFilterChip(
                                selected = allowExternalNetwork,
                                onClick = { allowExternalNetwork = !allowExternalNetwork },
                                label = "联网",
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.Public,
                                        contentDescription = null,
                                        modifier = Modifier.size(14.dp),
                                    )
                                },
                            )
                            IconButton(
                                onClick = {
                                    consoleExpanded = false
                                    localReloadTick++
                                },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = "重新加载",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                        )
                    }
                }

                // Non-intrusive Terracotta JS Console Error Pill + Expandable Inline Log
                val errorCount = consoleEntries.count { it.isError }
                if (errorCount > 0) {
                    val warnCount = consoleEntries.size - errorCount
                    val terracotta = MaterialTheme.colorScheme.primary
                    Surface(
                        color = terracotta.copy(alpha = if (darkTheme) 0.14f else 0.08f),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { consoleExpanded = !consoleExpanded }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = terracotta.copy(alpha = if (darkTheme) 0.24f else 0.14f),
                                        border = BorderStroke(0.5.dp, terracotta.copy(alpha = 0.45f)),
                                    ) {
                                        Text(
                                            text = "⚠ $errorCount 条脚本报错" + if (warnCount > 0) " · $warnCount 警告" else "",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = terracotta,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                        )
                                    }
                                    Text(
                                        text = if (consoleExpanded) "收起日志" else "点击查看详情",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Icon(
                                    imageVector = if (consoleExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = if (consoleExpanded) "收起报错" else "展开报错",
                                    tint = terracotta,
                                    modifier = Modifier.size(18.dp),
                                )
                            }

                            if (consoleExpanded) {
                                val formattedLog = remember(consoleEntries, relativePath) {
                                    buildString {
                                        appendLine("HTML 脚本控制台日志（$relativePath）：")
                                        consoleEntries.forEach { entry ->
                                            val tag = if (entry.isError) "ERROR" else "WARN"
                                            val loc = if (entry.lineNumber > 0) "${entry.source}:${entry.lineNumber}" else entry.source
                                            appendLine("[$tag] $loc - ${entry.message}")
                                        }
                                    }.trimEnd()
                                }
                                val logBg = if (isAmoled) Color(0xFF0E0E0D) else MaterialTheme.colorScheme.surface
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 4.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(logBg)
                                        .border(
                                            width = 0.5.dp,
                                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
                                            shape = RoundedCornerShape(10.dp),
                                        )
                                        .padding(10.dp),
                                ) {
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(max = 160.dp)
                                            .verticalScroll(rememberScrollState()),
                                    ) {
                                        consoleEntries.forEach { entry ->
                                            val prefix = if (entry.isError) "[ERR]" else "[WARN]"
                                            val loc = if (entry.lineNumber > 0) "${entry.source}:${entry.lineNumber}" else entry.source
                                            Text(
                                                text = "$prefix $loc  ${entry.message}",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontFamily = LocalCodeFontFamily.current,
                                                    lineHeight = 16.sp,
                                                ),
                                                color = if (entry.isError) terracotta else MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        TextButton(
                                            onClick = {
                                                runCatching {
                                                    context.getSystemService(ClipboardManager::class.java)
                                                        ?.setPrimaryClip(ClipData.newPlainText("js_console_errors", formattedLog))
                                                }
                                                Toast.makeText(context, "已复制脚本报错日志", Toast.LENGTH_SHORT).show()
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        ) {
                                            Icon(Icons.Filled.ContentCopy, null, Modifier.size(14.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("复制报错", style = MaterialTheme.typography.labelMedium)
                                        }
                                        if (onSendDraftToChat != null || onSendToChat != null) {
                                            TextButton(
                                                onClick = {
                                                    val fixPrompt = "请帮我修复 @$relativePath 预览时出现的以下脚本报错：\n\n```\n$formattedLog\n```"
                                                    runCatching {
                                                        context.getSystemService(ClipboardManager::class.java)
                                                            ?.setPrimaryClip(ClipData.newPlainText("ai_fix_prompt", fixPrompt))
                                                    }
                                                    val payload = ChatDraftPayload(
                                                        text = fixPrompt,
                                                        fileRelPaths = listOf(relativePath),
                                                    )
                                                    Toast.makeText(context, "已填入修复提示词", Toast.LENGTH_SHORT).show()
                                                    if (onSendDraftToChat != null) {
                                                        onSendDraftToChat(payload)
                                                    } else {
                                                        onSendToChat?.invoke()
                                                        ChatDraftBridge.enqueue(payload)
                                                    }
                                                },
                                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            ) {
                                                Icon(Icons.Filled.AutoFixHigh, null, Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("让 AI 修复", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = terracotta.copy(alpha = 0.25f),
                            )
                        }
                    }
                }

                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(if (viewportMode == HtmlViewportMode.MOBILE_390) stageColor else Color.Transparent),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    val containerWidthPx = constraints.maxWidth
                    val webView = remember(
                        virtualUrl,
                        reloadTick,
                        localReloadTick,
                        allowExternalNetwork,
                        viewportMode,
                        darkTheme,
                        webBgArgb,
                    ) {
                        WebView(context).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT,
                            )
                            setBackgroundColor(webBgArgb)
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                allowFileAccess = false
                                allowContentAccess = false
                                @Suppress("DEPRECATION")
                                allowFileAccessFromFileURLs = false
                                @Suppress("DEPRECATION")
                                allowUniversalAccessFromFileURLs = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            }
                            if (viewportMode == HtmlViewportMode.DESKTOP_1024 && containerWidthPx > 0) {
                                setInitialScale(((containerWidthPx * 100f) / 1024f).roundToInt().coerceIn(25, 250))
                            } else {
                                setInitialScale(0)
                            }
                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    progress = newProgress
                                }

                                override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                    val msg = consoleMessage ?: return super.onConsoleMessage(consoleMessage)
                                    val level = msg.messageLevel()
                                    if (level == ConsoleMessage.MessageLevel.ERROR || level == ConsoleMessage.MessageLevel.WARNING) {
                                        val shortSource = msg.sourceId().orEmpty().substringAfterLast('/').ifBlank { file.name }
                                        val entry = JsConsoleEntry(
                                            isError = level == ConsoleMessage.MessageLevel.ERROR,
                                            message = msg.message().orEmpty().take(500),
                                            source = shortSource,
                                            lineNumber = msg.lineNumber(),
                                        )
                                        consoleEntries = (consoleEntries + entry).takeLast(MAX_JS_CONSOLE_ENTRIES)
                                    }
                                    return super.onConsoleMessage(consoleMessage)
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): WebResourceResponse? {
                                    val url = request?.url?.toString() ?: return emptyStatusResponse(403, "Forbidden")
                                    return when (
                                        val decision = WorkspaceWebInterceptor.decideForHtmlPreview(
                                            requestUrl = url,
                                            workspaceRoot = scopeRoot,
                                            allowExternalNetwork = allowExternalNetwork,
                                        )
                                    ) {
                                        is WorkspaceWebInterceptor.InterceptDecision.ServeFile -> {
                                            val forceDesktop = viewportMode == HtmlViewportMode.DESKTOP_1024 &&
                                                request.isForMainFrame
                                            serveWorkspaceFileResponse(
                                                file = decision.file,
                                                mimeType = decision.mimeType,
                                                forceDesktopViewport = forceDesktop,
                                            )
                                        }
                                        WorkspaceWebInterceptor.InterceptDecision.Forbidden -> emptyStatusResponse(403, "Forbidden")
                                        WorkspaceWebInterceptor.InterceptDecision.NotFound -> emptyStatusResponse(404, "Not Found")
                                        WorkspaceWebInterceptor.InterceptDecision.PassThrough -> null
                                    }
                                }

                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val url = request?.url?.toString()
                                    return when (classifyHtmlNavigation(url, scopeRoot)) {
                                        WebNavigationAction.ALLOW_IN_WEBVIEW -> false
                                        WebNavigationAction.OPEN_EXTERNAL -> {
                                            if (!url.isNullOrBlank()) openExternalLinkSafely(context, url)
                                            true
                                        }
                                        WebNavigationAction.BLOCK -> true
                                    }
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    findController.refreshIfActive()
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?,
                                ) {
                                    if (request?.isForMainFrame == true) {
                                        loadError = error?.description?.toString()?.ifBlank { null } ?: "页面加载失败"
                                    }
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?,
                                ): Boolean {
                                    loadError = "页面渲染进程已中断，可点击重新加载或用其他应用打开"
                                    return true
                                }
                            }
                        }
                    }

                    DisposableEffect(webView) {
                        findController.attach(webView)
                        onDispose {
                            findController.detach(webView)
                            destroyWebViewSafely(webView)
                        }
                    }

                    LaunchedEffect(webView, virtualUrl) {
                        loadError = null
                        progress = 10
                        awaitAttachedAndLaidOut(webView)
                        webView.loadUrl(virtualUrl)
                    }

                    if (loadError != null) {
                        PreviewFallbackCard(
                            message = "HTML 页面加载失败：${loadError}",
                            onOpenExternal = onOpenExternal,
                            onRetry = {
                                loadError = null
                                localReloadTick++
                            },
                        )
                    } else {
                        val webViewModifier = when (viewportMode) {
                            HtmlViewportMode.MOBILE_390 -> Modifier
                                .widthIn(max = 390.dp)
                                .fillMaxWidth()
                                .fillMaxHeight()
                                .border(
                                    width = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                )
                            HtmlViewportMode.ADAPTIVE,
                            HtmlViewportMode.DESKTOP_1024,
                            -> Modifier.fillMaxSize()
                        }
                        key(webView) {
                            AndroidView(
                                factory = { webView },
                                update = { it.setBackgroundColor(webBgArgb) },
                                modifier = webViewModifier,
                            )
                        }
                    }
                    if (progress in 1..99 && loadError == null) {
                        LinearProgressIndicator(
                            progress = { progress / 100f },
                            modifier = Modifier
                                .fillMaxWidth()
                                .align(Alignment.TopCenter),
                        )
                    }
                }
            }
        }
    }
}

private sealed interface SvgRenderState {
    data object Loading : SvgRenderState
    data class Ready(val html: String) : SvgRenderState
    data class Error(val message: String) : SvgRenderState
}

@Composable
private fun OfflineSvgPreviewContent(
    file: File,
    reloadTick: Int,
    darkTheme: Boolean,
    isAmoled: Boolean,
    webBgArgb: Int,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current
    var renderRetryTick by remember(file.absolutePath, reloadTick) { mutableIntStateOf(0) }
    var renderCrashed by remember(file.absolutePath, reloadTick, renderRetryTick) { mutableStateOf(false) }
    val renderState by produceState<SvgRenderState>(
        initialValue = SvgRenderState.Loading,
        file.absolutePath,
        reloadTick,
        darkTheme,
        isAmoled,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists() || !file.isFile) {
                    throw IllegalArgumentException("无法打开 SVG：文件不存在")
                }
                if (file.length() > MAX_SVG_PREVIEW_BYTES) {
                    throw IllegalArgumentException("SVG 文件超过 2MB，已跳过离线渲染，可切换源码查看或用其他应用打开")
                }
                val rawSvg = file.readText(Charsets.UTF_8)
                val html = DiagramPreviewRenderer.renderSvgHtml(
                    rawSvg = rawSvg,
                    darkTheme = darkTheme,
                    title = file.name,
                    amoled = isAmoled,
                    showToolbar = false,
                )
                SvgRenderState.Ready(html)
            }.getOrElse { err ->
                SvgRenderState.Error(err.message ?: "SVG 离线清洗与渲染失败")
            }
        }
    }

    if (renderCrashed) {
        PreviewFallbackCard(
            message = "SVG 渲染进程已中断，可点击重新加载或用其他应用打开",
            onOpenExternal = onOpenExternal,
            onRetry = {
                renderCrashed = false
                renderRetryTick++
            },
        )
        return
    }

    when (val state = renderState) {
        SvgRenderState.Loading -> LoadingPreviewIndicator("正在离线安全渲染 SVG…")
        is SvgRenderState.Error -> PreviewFallbackCard(
            message = state.message,
            onOpenExternal = onOpenExternal,
        )
        is SvgRenderState.Ready -> {
            val webView = remember(file.absolutePath, reloadTick, renderRetryTick, darkTheme, isAmoled, webBgArgb) {
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(webBgArgb)
                    settings.apply {
                        javaScriptEnabled = false
                        blockNetworkLoads = true
                        domStorageEnabled = false
                        builtInZoomControls = true
                        displayZoomControls = false
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        allowFileAccess = false
                        allowContentAccess = false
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
                            val url = request?.url?.toString() ?: return emptyStatusResponse(403, "Forbidden")
                            return when (WorkspaceWebInterceptor.decideForOfflineOfficePreview(url)) {
                                WorkspaceWebInterceptor.InterceptDecision.PassThrough -> null
                                else -> emptyStatusResponse(403, "Forbidden")
                            }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val url = request?.url?.toString()
                            return when (classifyOfflineNavigation(url)) {
                                WebNavigationAction.ALLOW_IN_WEBVIEW -> false
                                WebNavigationAction.OPEN_EXTERNAL -> {
                                    if (!url.isNullOrBlank()) openExternalLinkSafely(context, url)
                                    true
                                }
                                WebNavigationAction.BLOCK -> true
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            renderCrashed = true
                            return true
                        }
                    }
                }
            }

            DisposableEffect(webView) {
                onDispose { destroyWebViewSafely(webView) }
            }

            LaunchedEffect(webView, state.html) {
                awaitAttachedAndLaidOut(webView)
                webView.loadDataWithBaseURL("about:blank", state.html, "text/html", "UTF-8", null)
            }

            key(webView) {
                AndroidView(
                    factory = { webView },
                    update = { it.setBackgroundColor(webBgArgb) },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}

private sealed interface OfficeRenderState {
    data object Loading : OfficeRenderState
    data class Ready(val doc: ConvertedHtml) : OfficeRenderState
    data class Error(val message: String) : OfficeRenderState
}

@Composable
private fun OfflineOfficePreviewContent(
    file: File,
    reloadTick: Int,
    previewType: FilePreviewType,
    darkTheme: Boolean,
    isAmoled: Boolean,
    webBgArgb: Int,
    findController: WebViewFindController,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current
    var renderRetryTick by remember(file.absolutePath, reloadTick, previewType) { mutableIntStateOf(0) }
    var renderCrashed by remember(file.absolutePath, reloadTick, previewType, renderRetryTick) { mutableStateOf(false) }
    var renderState by remember(file.absolutePath, reloadTick, darkTheme, isAmoled, previewType) {
        mutableStateOf<OfficeRenderState>(OfficeRenderState.Loading)
    }

    LaunchedEffect(file.absolutePath, reloadTick, darkTheme, isAmoled, previewType) {
        renderState = OfficeRenderState.Loading
        val result = withContext(Dispatchers.IO) {
            when (previewType) {
                FilePreviewType.DOCX -> DocxToHtmlConverter.convert(
                    file = file,
                    darkTheme = darkTheme,
                    amoled = isAmoled,
                )
                FilePreviewType.XLSX -> SpreadsheetToHtmlConverter.convertXlsx(
                    file = file,
                    darkTheme = darkTheme,
                    amoled = isAmoled,
                )
                FilePreviewType.CSV -> SpreadsheetToHtmlConverter.convertCsv(
                    file = file,
                    darkTheme = darkTheme,
                    amoled = isAmoled,
                )
                FilePreviewType.PPTX -> PptxToHtmlConverter.convert(
                    file = file,
                    darkTheme = darkTheme,
                    amoled = isAmoled,
                )
                else -> Result.failure(IllegalArgumentException("不支持的文档格式"))
            }
        }
        renderState = result.fold(
            onSuccess = { OfficeRenderState.Ready(it) },
            onFailure = { OfficeRenderState.Error(it.message ?: "文档解析失败") },
        )
    }

    if (renderCrashed) {
        PreviewFallbackCard(
            message = "文档渲染进程已中断，可点击重新加载或用其他应用打开",
            onOpenExternal = onOpenExternal,
            onRetry = {
                renderCrashed = false
                renderRetryTick++
            },
        )
        return
    }

    when (val state = renderState) {
        OfficeRenderState.Loading -> {
            LoadingPreviewIndicator("正在离线解析文档…")
        }
        is OfficeRenderState.Error -> {
            PreviewFallbackCard(
                message = state.message,
                onOpenExternal = onOpenExternal,
            )
        }
        is OfficeRenderState.Ready -> {
            val webView = remember(file.absolutePath, reloadTick, renderRetryTick, previewType, darkTheme, webBgArgb) {
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(webBgArgb)
                    settings.apply {
                        javaScriptEnabled = (previewType == FilePreviewType.XLSX)
                        blockNetworkLoads = true
                        domStorageEnabled = false
                        builtInZoomControls = true
                        displayZoomControls = false
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        allowFileAccess = false
                        allowContentAccess = false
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
                            val url = request?.url?.toString() ?: return emptyStatusResponse(403, "Forbidden")
                            return when (WorkspaceWebInterceptor.decideForOfflineOfficePreview(url)) {
                                WorkspaceWebInterceptor.InterceptDecision.PassThrough -> null
                                else -> emptyStatusResponse(403, "Forbidden")
                            }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val url = request?.url?.toString()
                            return when (classifyOfflineNavigation(url)) {
                                WebNavigationAction.ALLOW_IN_WEBVIEW -> false
                                WebNavigationAction.OPEN_EXTERNAL -> {
                                    if (!url.isNullOrBlank()) openExternalLinkSafely(context, url)
                                    true
                                }
                                WebNavigationAction.BLOCK -> true
                            }
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            findController.refreshIfActive()
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            renderCrashed = true
                            return true
                        }
                    }
                }
            }

            DisposableEffect(webView) {
                findController.attach(webView)
                onDispose {
                    findController.detach(webView)
                    destroyWebViewSafely(webView)
                }
            }

            LaunchedEffect(webView, state.doc.html) {
                awaitAttachedAndLaidOut(webView)
                webView.loadDataWithBaseURL("about:blank", state.doc.html, "text/html", "UTF-8", null)
            }

            Column(Modifier.fillMaxSize()) {
                if (state.doc.truncated) {
                    val suffix = state.doc.summary.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                    TruncationInfoBanner("文档规模较大，已按安全上限截断预览$suffix")
                }
                key(webView) {
                    AndroidView(
                        factory = { webView },
                        update = { it.setBackgroundColor(webBgArgb) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun StructuredDataWebPreviewContent(
    file: File,
    reloadTick: Int,
    isJson: Boolean,
    codeTheme: String,
    darkTheme: Boolean,
    isAmoled: Boolean,
    webBgArgb: Int,
    onEdit: (() -> Unit)?,
    onOpenExternal: () -> Unit,
    onFallbackChanged: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    var renderRetryTick by remember(file.absolutePath, reloadTick, isJson) { mutableIntStateOf(0) }
    var renderCrashed by remember(file.absolutePath, reloadTick, isJson, renderRetryTick) { mutableStateOf(false) }
    var renderState by remember(file.absolutePath, reloadTick, darkTheme, isAmoled, isJson) {
        mutableStateOf<OfficeRenderState>(OfficeRenderState.Loading)
    }

    LaunchedEffect(file.absolutePath, reloadTick, darkTheme, isAmoled, isJson) {
        renderState = OfficeRenderState.Loading
        onFallbackChanged(false)
        val result = try {
            withContext(Dispatchers.IO) {
                if (isJson) {
                    StructuredDataPreviewRenderer.renderJsonFileHtml(
                        file = file,
                        darkTheme = darkTheme,
                        amoled = isAmoled,
                    )
                } else {
                    StructuredDataPreviewRenderer.renderInteractiveCsvHtml(
                        file = file,
                        darkTheme = darkTheme,
                        amoled = isAmoled,
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
        renderState = result.fold(
            onSuccess = {
                onFallbackChanged(false)
                OfficeRenderState.Ready(it)
            },
            onFailure = {
                onFallbackChanged(true)
                OfficeRenderState.Error(it.message ?: "交互预览解析失败")
            },
        )
    }

    if (renderCrashed) {
        PreviewFallbackCard(
            message = "交互视图渲染进程已中断，可点击重新加载或用其他应用打开",
            onOpenExternal = onOpenExternal,
            onRetry = {
                renderCrashed = false
                renderRetryTick++
            },
        )
        return
    }

    when (val state = renderState) {
        OfficeRenderState.Loading -> {
            LoadingPreviewIndicator(if (isJson) "正在构建交互式 JSON 树…" else "正在解析可筛选表格…")
        }
        is OfficeRenderState.Error -> {
            // Graceful fallback to raw syntax-highlighted code / text preview on invalid or oversized data
            val cleanReason = state.message
                .replace(Regex("[，,]?\\s*请(?:使用|切换)源码视图查看?"), "")
                .trimEnd('，', ',', '。', ' ')
            val bannerText = if (cleanReason.isNotBlank()) {
                "$cleanReason，已自动展示源码视图"
            } else {
                "交互预览不可用，已自动展示源码视图"
            }
            Column(Modifier.fillMaxSize().imePadding()) {
                TruncationInfoBanner(bannerText)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    TextAndCodePreviewContent(
                        file = file,
                        reloadTick = reloadTick,
                        previewType = if (isJson) FilePreviewType.CODE else FilePreviewType.PLAIN_TEXT,
                        codeTheme = codeTheme,
                        darkTheme = darkTheme,
                        onEdit = onEdit,
                        onOpenExternal = onOpenExternal,
                    )
                }
            }
        }
        is OfficeRenderState.Ready -> {
            val webView = remember(file.absolutePath, reloadTick, renderRetryTick, isJson, darkTheme, webBgArgb) {
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    setBackgroundColor(webBgArgb)
                    settings.apply {
                        javaScriptEnabled = true
                        blockNetworkLoads = true
                        domStorageEnabled = false
                        builtInZoomControls = true
                        displayZoomControls = false
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        allowFileAccess = false
                        allowContentAccess = false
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
                            val url = request?.url?.toString() ?: return emptyStatusResponse(403, "Forbidden")
                            return when (WorkspaceWebInterceptor.decideForOfflineOfficePreview(url)) {
                                WorkspaceWebInterceptor.InterceptDecision.PassThrough -> null
                                else -> emptyStatusResponse(403, "Forbidden")
                            }
                        }

                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?,
                        ): Boolean {
                            val url = request?.url?.toString()
                            return when (classifyOfflineNavigation(url)) {
                                WebNavigationAction.ALLOW_IN_WEBVIEW -> false
                                WebNavigationAction.OPEN_EXTERNAL -> {
                                    if (!url.isNullOrBlank()) openExternalLinkSafely(context, url)
                                    true
                                }
                                WebNavigationAction.BLOCK -> true
                            }
                        }

                        override fun onRenderProcessGone(
                            view: WebView?,
                            detail: RenderProcessGoneDetail?,
                        ): Boolean {
                            renderCrashed = true
                            return true
                        }
                    }
                }
            }

            DisposableEffect(webView) {
                onDispose { destroyWebViewSafely(webView) }
            }

            LaunchedEffect(webView, state.doc.html) {
                awaitAttachedAndLaidOut(webView)
                webView.loadDataWithBaseURL("about:blank", state.doc.html, "text/html", "UTF-8", null)
            }

            Column(Modifier.fillMaxSize().imePadding()) {
                if (state.doc.truncated) {
                    val suffix = state.doc.summary.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
                    TruncationInfoBanner("数据规模较大，已按安全上限截断预览$suffix")
                }
                key(webView) {
                    AndroidView(
                        factory = { webView },
                        update = { it.setBackgroundColor(webBgArgb) },
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownPreviewContent(
    file: File,
    reloadTick: Int,
    codeTheme: String,
    darkTheme: Boolean,
    onEdit: (() -> Unit)?,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val textState by loadPreviewTextState(file, reloadTick)

    when (val state = textState) {
        TextLoadUiState.Loading -> LoadingPreviewIndicator("正在读取 Markdown…")
        is TextLoadUiState.Error -> PreviewFallbackCard(state.message, onOpenExternal)
        is TextLoadUiState.Ready -> {
            if (state.text.isEmpty()) {
                EmptyFilePlaceholder(fileName = file.name, onEdit = onEdit)
                return
            }
            val codeHeader: @Composable (cn.adgry.maling.m3l.CodeBlockContent) -> Unit = remember(clipboard, context) {
                { block ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = block.language.ifBlank { "code" },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = LocalCodeFontFamily.current,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                scope.launch {
                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("code", block.code)))
                                    Toast.makeText(context, "已复制代码", Toast.LENGTH_SHORT).show()
                                }
                            },
                        ) {
                            Text("复制", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
            Column(Modifier.fillMaxSize()) {
                if (state.textTruncated) {
                    TruncationInfoBanner("文档超过 ${MAX_PREVIEW_TEXT_CHARS / 1000}K 字符，已截断显示前段内容")
                }
                CompositionLocalProvider(
                    LocalCodeTheme provides codeTheme,
                    LocalCodeBlockDark provides darkTheme,
                    LocalMarkdownRendererTheme provides MarkdownRendererTheme(
                        primary = MaterialTheme.colorScheme.primary,
                        surface = MaterialTheme.colorScheme.surfaceContainerLow,
                        outlineVariant = MaterialTheme.colorScheme.outlineVariant,
                    ),
                    LocalCodeBlockHeader provides codeHeader,
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 10.dp),
                    ) {
                        MixedMarkdownLatex(
                            text = state.text,
                            textColor = MaterialTheme.colorScheme.onBackground,
                        )
                        Spacer(Modifier.height(32.dp))
                    }
                }
            }
        }
    }
}

private class PdfSessionHolder(
    val pfd: ParcelFileDescriptor,
    val renderer: PdfRenderer,
) {
    val pageCount: Int = renderer.pageCount
    private val mutex = Mutex()

    @Volatile
    private var closed = false
    private var nativeClosed = false

    suspend fun renderPage(pageIndex: Int, maxWidthPx: Int): Pair<Bitmap, Float>? = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (closed || nativeClosed || pageIndex < 0 || pageIndex >= pageCount) return@withContext null
            renderer.openPage(pageIndex).use { page ->
                val rawWidth = page.width.coerceAtLeast(1)
                val rawHeight = page.height.coerceAtLeast(1)
                val (targetW, targetH) = computePdfTargetDimensions(rawWidth, rawHeight, maxWidthPx)
                val bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
                val canvas = android.graphics.Canvas(bitmap)
                canvas.drawColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap to (rawWidth.toFloat() / rawHeight.toFloat())
            }
        }
    }

    fun closeInBackground() {
        closed = true
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            mutex.withLock {
                closeNativeLocked()
            }
        }
    }

    private fun closeNativeLocked() {
        if (!nativeClosed) {
            nativeClosed = true
            runCatching { renderer.close() }
            runCatching { pfd.close() }
        }
    }
}

private sealed interface PdfOpenState {
    data object Loading : PdfOpenState
    data class Ready(val holder: PdfSessionHolder) : PdfOpenState
    data class Error(val message: String) : PdfOpenState
}

@Composable
private fun PdfPreviewContent(
    file: File,
    reloadTick: Int,
    onOpenExternal: () -> Unit,
) {
    val openState by produceState<PdfOpenState>(
        initialValue = PdfOpenState.Loading,
        file.absolutePath,
        reloadTick,
    ) {
        var openedHolder: PdfSessionHolder? = null
        try {
            val result = withContext(Dispatchers.IO) {
                var pfd: ParcelFileDescriptor? = null
                var renderer: PdfRenderer? = null
                try {
                    if (!file.exists() || !file.isFile) {
                        throw IllegalArgumentException("无法打开 PDF：文件不存在")
                    }
                    pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                    if (!isActive) {
                        throw CancellationException("PDF open cancelled after opening descriptor")
                    }
                    renderer = PdfRenderer(pfd)
                    if (!isActive) {
                        throw CancellationException("PDF open cancelled after opening renderer")
                    }
                    val holder = PdfSessionHolder(pfd, renderer)
                    openedHolder = holder
                    PdfOpenState.Ready(holder)
                } catch (ce: CancellationException) {
                    withContext(NonCancellable) {
                        runCatching { renderer?.close() }
                        runCatching { pfd?.close() }
                    }
                    openedHolder = null
                    throw ce
                } catch (err: Throwable) {
                    withContext(NonCancellable) {
                        runCatching { renderer?.close() }
                        runCatching { pfd?.close() }
                    }
                    val msg = when (err) {
                        is SecurityException -> "此 PDF 已加密或受密码保护，请用其他应用打开"
                        else -> "无法解析 PDF 文件：${err.message ?: "格式损坏或不支持"}"
                    }
                    PdfOpenState.Error(msg)
                }
            }
            value = result
            awaitDispose {
                openedHolder?.closeInBackground()
                openedHolder = null
            }
        } catch (ce: CancellationException) {
            openedHolder?.closeInBackground()
            openedHolder = null
            throw ce
        }
    }

    when (val state = openState) {
        PdfOpenState.Loading -> LoadingPreviewIndicator("正在加载 PDF…")
        is PdfOpenState.Error -> PreviewFallbackCard(state.message, onOpenExternal)
        is PdfOpenState.Ready -> {
            val holder = state.holder
            val bitmapCache = remember(holder) {
                object : LinkedHashMap<Pair<Int, Int>, Bitmap>(16, 0.75f, true) {
                    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<Int, Int>, Bitmap>?): Boolean =
                        size > PDF_MAX_CACHED_PAGES
                }
            }
            val aspectRatios = remember(holder) { mutableStateMapOf<Int, Float>() }

            DisposableEffect(holder) {
                onDispose {
                    bitmapCache.clear()
                    holder.closeInBackground()
                }
            }

            if (holder.pageCount <= 0) {
                PreviewFallbackCard("此 PDF 没有可显示的页面。", onOpenExternal)
                return
            }

            PdfPagesViewer(
                holder = holder,
                bitmapCache = bitmapCache,
                aspectRatios = aspectRatios,
            )
        }
    }
}

@Composable
private fun PdfPagesViewer(
    holder: PdfSessionHolder,
    bitmapCache: MutableMap<Pair<Int, Int>, Bitmap>,
    aspectRatios: MutableMap<Int, Float>,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val hScrollState = rememberScrollState()
    var zoomScale by remember(holder) { mutableFloatStateOf(1f) }
    LaunchedEffect(zoomScale <= 1.01f) {
        if (zoomScale <= 1.01f && hScrollState.value > 0) {
            hScrollState.scrollTo(0)
        }
    }

    val currentPage by remember(holder.pageCount) {
        derivedStateOf { (listState.firstVisibleItemIndex + 1).coerceIn(1, holder.pageCount) }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .pointerInput(holder) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount >= 2) {
                            val zoomChange = event.calculateZoom()
                            if (zoomChange != 1f) {
                                zoomScale = (zoomScale * zoomChange).coerceIn(1f, 2.5f)
                            }
                            event.changes.forEach { change ->
                                if (change.positionChanged()) change.consume()
                            }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
    ) {
        val viewportWidthDp = maxWidth
        val viewportWidthPx = with(density) { maxWidth.roundToPx() }.coerceAtLeast(1)
        val renderBucketWidthPx = remember(viewportWidthPx, zoomScale) {
            if (zoomScale > 1.15f) PDF_MAX_WIDTH_PX else viewportWidthPx.coerceIn(1, PDF_MAX_WIDTH_PX)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(hScrollState, enabled = zoomScale > 1.02f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .width(viewportWidthDp * zoomScale)
                    .fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(holder.pageCount, key = { it }) { pageIndex ->
                    val cacheKey = pageIndex to renderBucketWidthPx
                    var pageBitmap by remember(cacheKey) {
                        mutableStateOf(
                            bitmapCache[cacheKey]
                                ?: bitmapCache.entries.firstOrNull { it.key.first == pageIndex }?.value,
                        )
                    }
                    var renderError by remember(cacheKey) { mutableStateOf(false) }

                    LaunchedEffect(holder, pageIndex, renderBucketWidthPx) {
                        renderError = false
                        val cached = bitmapCache[cacheKey]
                        if (cached != null) {
                            pageBitmap = cached
                        } else {
                            try {
                                val rendered = holder.renderPage(pageIndex, renderBucketWidthPx)
                                if (rendered != null) {
                                    bitmapCache[cacheKey] = rendered.first
                                    aspectRatios[pageIndex] = rendered.second
                                    pageBitmap = rendered.first
                                } else {
                                    renderError = true
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (_: Exception) {
                                renderError = true
                            }
                        }
                    }

                    val ratio = aspectRatios[pageIndex] ?: 0.707f
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        shadowElevation = 2.dp,
                        color = Color.White,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(ratio),
                    ) {
                        val bmp = pageBitmap
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "第 ${pageIndex + 1} 页",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else if (renderError) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "第 ${pageIndex + 1} 页渲染失败",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = Color(0xFF475569),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        } else {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(52.dp))
                }
            }
        }

        // 底部浮动页码与缩放控制条（不劫持单指上下滑动）
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
            shadowElevation = 4.dp,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            ) {
                val pdfCodeFont = LocalCodeFontFamily.current
                Text(
                    text = "$currentPage / ${holder.pageCount}",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = pdfCodeFont,
                    modifier = Modifier.padding(horizontal = 6.dp),
                )
                HorizontalDivider(
                    modifier = Modifier
                        .height(14.dp)
                        .width(1.dp),
                )
                IconButton(
                    onClick = {
                        zoomScale = (zoomScale - 0.5f).coerceIn(1f, 2.5f)
                        if (zoomScale <= 1.01f) {
                            scope.launch { hScrollState.scrollTo(0) }
                        }
                    },
                    enabled = zoomScale > 1.01f,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(Icons.Filled.ZoomOut, contentDescription = "缩小", modifier = Modifier.size(16.dp))
                }
                Text(
                    text = "${(zoomScale * 100).roundToInt()}%",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = pdfCodeFont,
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .clickable {
                            zoomScale = 1f
                            scope.launch { hScrollState.scrollTo(0) }
                        }
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                )
                IconButton(
                    onClick = { zoomScale = (zoomScale + 0.5f).coerceIn(1f, 2.5f) },
                    enabled = zoomScale < 2.49f,
                    modifier = Modifier.size(30.dp),
                ) {
                    Icon(Icons.Filled.ZoomIn, contentDescription = "放大", modifier = Modifier.size(16.dp))
                }
            }
        }
    }
}

private sealed interface ImageDecodeState {
    data object Loading : ImageDecodeState
    data class Ready(val bitmap: Bitmap) : ImageDecodeState
    data class Error(val message: String) : ImageDecodeState
}

@Composable
private fun ImagePreviewContent(
    file: File,
    reloadTick: Int,
    onOpenExternal: () -> Unit,
) {
    val decodeState by produceState<ImageDecodeState>(
        initialValue = ImageDecodeState.Loading,
        file.absolutePath,
        reloadTick,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val bmp = decodeBitmapBounded(file)
                    ?: throw IllegalArgumentException("无法解码图片文件")
                ImageDecodeState.Ready(bmp)
            }.getOrElse { err ->
                ImageDecodeState.Error(err.message ?: "图片解码失败")
            }
        }
    }

    when (val state = decodeState) {
        ImageDecodeState.Loading -> LoadingPreviewIndicator("正在加载图片…")
        is ImageDecodeState.Error -> PreviewFallbackCard(state.message, onOpenExternal)
        is ImageDecodeState.Ready -> {
            var scale by remember(state.bitmap) { mutableFloatStateOf(1f) }
            var offset by remember(state.bitmap) { mutableStateOf(Offset.Zero) }
            var containerSize by remember { mutableStateOf(IntSize.Zero) }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .onSizeChanged { containerSize = it }
                    .pointerInput(state.bitmap) {
                        detectTapGestures(
                            onDoubleTap = { tapOffset ->
                                if (scale > 1.05f) {
                                    scale = 1f
                                    offset = Offset.Zero
                                } else {
                                    val targetScale = 2.5f
                                    val centerX = containerSize.width / 2f
                                    val centerY = containerSize.height / 2f
                                    val maxX = (containerSize.width * (targetScale - 1f)) / 2f
                                    val maxY = (containerSize.height * (targetScale - 1f)) / 2f
                                    val focalX = (centerX - tapOffset.x) * (targetScale - 1f)
                                    val focalY = (centerY - tapOffset.y) * (targetScale - 1f)
                                    scale = targetScale
                                    offset = Offset(
                                        x = focalX.coerceIn(-maxX, maxX),
                                        y = focalY.coerceIn(-maxY, maxY),
                                    )
                                }
                            },
                        )
                    }
                    .pointerInput(state.bitmap) {
                        detectTransformGestures { centroid, pan, zoom, _ ->
                            val oldScale = scale
                            val newScale = (oldScale * zoom).coerceIn(1f, 5f)
                            if (newScale <= 1.01f) {
                                scale = 1f
                                offset = Offset.Zero
                            } else {
                                val scaleRatio = newScale / oldScale
                                val centerX = containerSize.width / 2f
                                val centerY = containerSize.height / 2f
                                val maxX = (containerSize.width * (newScale - 1f)) / 2f
                                val maxY = (containerSize.height * (newScale - 1f)) / 2f
                                val nextX = (offset.x - (centroid.x - centerX)) * scaleRatio + (centroid.x - centerX) + pan.x
                                val nextY = (offset.y - (centroid.y - centerY)) * scaleRatio + (centroid.y - centerY) + pan.y
                                scale = newScale
                                offset = Offset(
                                    x = nextX.coerceIn(-maxX, maxX),
                                    y = nextY.coerceIn(-maxY, maxY),
                                )
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Image(
                    bitmap = state.bitmap.asImageBitmap(),
                    contentDescription = file.name,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offset.x
                            translationY = offset.y
                        },
                )
                if (scale > 1.02f) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.9f),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 16.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable {
                                scale = 1f
                                offset = Offset.Zero
                            },
                    ) {
                        Text(
                            text = "${(scale * 100).roundToInt()}% · 点击重置",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

private sealed interface TextLoadUiState {
    data object Loading : TextLoadUiState
    data class Ready(
        val text: String,
        val lines: List<String>,
        val textTruncated: Boolean,
        val linesTruncated: Boolean,
        val totalLinesRead: Int,
        val fileSizeBytes: Long = 0L,
    ) : TextLoadUiState
    data class Error(val message: String) : TextLoadUiState
}

@Composable
private fun loadPreviewTextState(
    file: File,
    reloadTick: Int = 0,
): androidx.compose.runtime.State<TextLoadUiState> =
    produceState<TextLoadUiState>(
        initialValue = TextLoadUiState.Loading,
        file.absolutePath,
        reloadTick,
    ) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                if (!file.exists() || !file.isFile) {
                    throw IllegalArgumentException("文件不存在")
                }
                val fileSizeBytes = file.length()
                val builder = StringBuilder()
                var textTruncated = false
                file.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buf = CharArray(8192)
                    while (true) {
                        val remaining = MAX_PREVIEW_TEXT_CHARS - builder.length
                        if (remaining <= 0) {
                            if (reader.read() != -1) textTruncated = true
                            break
                        }
                        val n = reader.read(buf, 0, minOf(buf.size, remaining))
                        if (n <= 0) break
                        builder.append(buf, 0, n)
                    }
                }
                val text = builder.toString()
                val allLines = text.lines()
                val linesTruncated = allLines.size > MAX_PREVIEW_CODE_LINES
                val visibleLines = if (linesTruncated) allLines.take(MAX_PREVIEW_CODE_LINES) else allLines
                TextLoadUiState.Ready(
                    text = text,
                    lines = visibleLines,
                    textTruncated = textTruncated,
                    linesTruncated = linesTruncated,
                    totalLinesRead = allLines.size,
                    fileSizeBytes = fileSizeBytes,
                )
            }.getOrElse { err ->
                TextLoadUiState.Error("无法读取文件内容：${err.message ?: "未知错误"}")
            }
        }
    }

@Composable
private fun EmptyFilePlaceholder(
    fileName: String,
    onEdit: (() -> Unit)?,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.TextSnippet,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "此文件当前为空（0 B）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = fileName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = LocalCodeFontFamily.current,
            )
            if (onEdit != null) {
                Spacer(Modifier.height(16.dp))
                Button(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("开始编辑")
                }
            }
        }
    }
}

@Composable
private fun TextAndCodePreviewContent(
    file: File,
    reloadTick: Int,
    previewType: FilePreviewType,
    codeTheme: String,
    darkTheme: Boolean,
    highlightLine: Int? = null,
    onEdit: (() -> Unit)?,
    onOpenExternal: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val textState by loadPreviewTextState(file, reloadTick)

    when (val state = textState) {
        TextLoadUiState.Loading -> LoadingPreviewIndicator("正在读取文件内容…")
        is TextLoadUiState.Error -> PreviewFallbackCard(state.message, onOpenExternal)
        is TextLoadUiState.Ready -> {
            if (state.text.isEmpty()) {
                EmptyFilePlaceholder(fileName = file.name, onEdit = onEdit)
                return
            }
            Column(Modifier.fillMaxSize()) {
                if (state.textTruncated || state.linesTruncated) {
                    TruncationInfoBanner("文件内容较长，已截断至安全预览上限")
                }
                when (previewType) {
                    FilePreviewType.DIFF -> DiffLinesViewer(
                        lines = state.lines,
                        darkTheme = darkTheme,
                        fileKey = file.absolutePath,
                        highlightLine = highlightLine,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                    )
                    FilePreviewType.CODE -> {
                        val palette = remember(codeTheme, darkTheme) {
                            if (darkTheme) darkPaletteForTheme(codeTheme) else lightPaletteForTheme(codeTheme)
                        }
                        val langLabel = remember(file.extension) {
                            file.extension.uppercase(Locale.ROOT).ifBlank { "CODE" }
                        }
                        var softWrap by remember { mutableStateOf(false) }
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(palette.background.copy(alpha = 0.92f))
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                val headerCodeFont = LocalCodeFontFamily.current
                                Text(
                                    text = langLabel,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = palette.keyword,
                                    fontFamily = headerCodeFont,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = "${state.totalLinesRead} 行 · ${formatPreviewFileSize(state.fileSizeBytes)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = palette.muted,
                                        fontFamily = headerCodeFont,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        text = if (softWrap) "不换行" else "换行",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable { softWrap = !softWrap }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "复制",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(4.dp))
                                            .clickable {
                                                scope.launch {
                                                    clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("code", state.text)))
                                                    Toast.makeText(context, "已复制全文", Toast.LENGTH_SHORT).show()
                                                }
                                            }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            HorizontalDivider(color = palette.muted.copy(alpha = 0.2f))
                            CodeLinesViewer(
                                lines = state.lines,
                                extension = file.extension,
                                codeTheme = codeTheme,
                                darkTheme = darkTheme,
                                palette = palette,
                                softWrap = softWrap,
                                fileKey = file.absolutePath,
                                highlightLine = highlightLine,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                    else -> {
                        PlainTextViewer(
                            lines = state.lines,
                            darkTheme = darkTheme,
                            fileKey = file.absolutePath,
                            highlightLine = highlightLine,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                        )
                    }
                }
            }
        }
    }
}

private fun visualMonospaceColumns(line: String): Int {
    var cols = 0
    for (ch in line) {
        cols += when {
            ch == '\t' -> 4
            ch.code > 0x7F -> 2
            else -> 1
        }
    }
    return cols
}

@Composable
private fun rememberCodeLineMetrics(lines: List<String>): Pair<androidx.compose.ui.unit.Dp, androidx.compose.ui.unit.Dp> {
    val density = LocalDensity.current
    val fontScale = density.fontScale.coerceIn(0.8f, 2.2f)
    val charWidthPx = remember(density.density, fontScale) {
        Paint().apply {
            typeface = Typeface.MONOSPACE
            textSize = with(density) { 12.sp.toPx() }
        }.measureText("M").coerceAtLeast(1f)
    }
    val digits = remember(lines.size) { lines.size.toString().length.coerceAtLeast(2) }
    val gutterWidth = remember(digits, fontScale) {
        ((digits * 8.5f * fontScale) + 22f).coerceAtLeast(44f).dp
    }
    val maxCols = remember(lines) { lines.maxOfOrNull(::visualMonospaceColumns) ?: 0 }
    val contentWidth = remember(maxCols, charWidthPx, density.density) {
        with(density) { (maxCols * charWidthPx).toDp() } + 36.dp
    }
    return gutterWidth to contentWidth
}

@Composable
private fun DiffLinesViewer(
    lines: List<String>,
    darkTheme: Boolean,
    fileKey: String = "",
    highlightLine: Int? = null,
    modifier: Modifier = Modifier,
) {
    val addBg = if (darkTheme) Color(0xFF1B4721) else Color(0xFFDFF6DD)
    val addFg = if (darkTheme) Color(0xFF7EE787) else Color(0xFF116329)
    val delBg = if (darkTheme) Color(0xFF5D1B1B) else Color(0xFFFFEBE9)
    val delFg = if (darkTheme) Color(0xFFFF7B72) else Color(0xFF82071E)
    val hunkBg = if (darkTheme) Color(0xFF123A5D) else Color(0xFFDDF4FF)
    val hunkFg = if (darkTheme) Color(0xFF79C0FF) else Color(0xFF0969DA)
    val highlightBg = MaterialTheme.colorScheme.primary.copy(alpha = if (darkTheme) 0.26f else 0.16f)
    val highlightAccent = MaterialTheme.colorScheme.primary
    val metaFg = MaterialTheme.colorScheme.onSurfaceVariant
    val normalFg = MaterialTheme.colorScheme.onSurface
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val codeFont = LocalCodeFontFamily.current
    val (gutterWidth, maxCodeWidth) = rememberCodeLineMetrics(lines)
    var didJump by remember(fileKey, highlightLine) { mutableStateOf(false) }

    LaunchedEffect(fileKey, highlightLine, lines.size) {
        if (!didJump && highlightLine != null && lines.isNotEmpty()) {
            didJump = true
            val targetIdx = (highlightLine - 1).coerceIn(0, lines.lastIndex)
            runCatching { listState.scrollToItem(index = targetIdx, scrollOffset = -120) }
        }
    }

    // Single outer horizontalScroll container wrapping one width-stable LazyColumn so
    // short visible rows never reset hScroll.maxValue to 0 (#70 P1 #5).
    BoxWithConstraints(modifier = modifier.background(MaterialTheme.colorScheme.surface)) {
        val totalWidth = maxOf(maxWidth, gutterWidth + maxCodeWidth)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(hScroll),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .width(totalWidth)
                    .fillMaxHeight(),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                itemsIndexed(lines) { index, line ->
                    val isTargetLine = highlightLine != null && index + 1 == highlightLine
                    val (baseBg, fg) = when {
                        line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff --git") ->
                            Color.Transparent to metaFg
                        line.startsWith("+") -> addBg to addFg
                        line.startsWith("-") -> delBg to delFg
                        line.startsWith("@@") -> hunkBg to hunkFg
                        else -> Color.Transparent to normalFg
                    }
                    val bg = if (isTargetLine) highlightBg else baseBg
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(bg)
                            .padding(horizontal = 8.dp, vertical = 1.dp),
                    ) {
                        Text(
                            text = "${index + 1}",
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = codeFont,
                                fontSize = 11.sp,
                                fontWeight = if (isTargetLine) FontWeight.Bold else FontWeight.Normal,
                            ),
                            color = if (isTargetLine) highlightAccent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier
                                .width(gutterWidth)
                                .padding(end = 8.dp),
                        )
                        Box(modifier = Modifier.weight(1f)) {
                            SelectionContainer {
                                Text(
                                    text = line.ifEmpty { " " },
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = codeFont,
                                        fontSize = 12.sp,
                                    ),
                                    color = fg,
                                    softWrap = false,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CodeLinesViewer(
    lines: List<String>,
    extension: String,
    codeTheme: String,
    darkTheme: Boolean,
    palette: CodeBlockPalette,
    softWrap: Boolean,
    fileKey: String = "",
    highlightLine: Int? = null,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val hScroll = rememberScrollState()
    val listState = rememberLazyListState()
    val codeFont = LocalCodeFontFamily.current
    val (gutterWidth, maxCodeWidth) = rememberCodeLineMetrics(lines)
    val highlightBg = MaterialTheme.colorScheme.primary.copy(alpha = if (darkTheme) 0.24f else 0.16f)
    val highlightAccent = MaterialTheme.colorScheme.primary
    val gutterBg = remember(palette.background) {
        if (palette.background.luminance() < 0.5f) {
            Color(0xFF010409)
        } else {
            palette.muted.copy(alpha = 0.08f)
        }
    }
    val tmHighlighted by produceState<List<AnnotatedString>?>(
        initialValue = null,
        lines,
        extension,
        codeTheme,
        darkTheme,
    ) {
        value = if (extension.isNotBlank() && lines.size <= 1500) {
            highlightCodeLinesForLanguage(lines, extension, darkTheme, codeTheme, context.applicationContext)
        } else {
            null
        }
    }

    var didJump by remember(fileKey, highlightLine) { mutableStateOf(false) }
    LaunchedEffect(fileKey, highlightLine, lines.size) {
        if (!didJump && highlightLine != null && lines.isNotEmpty()) {
            didJump = true
            val targetIdx = (highlightLine - 1).coerceIn(0, lines.lastIndex)
            runCatching { listState.scrollToItem(index = targetIdx, scrollOffset = -120) }
        }
    }

    if (softWrap) {
        LazyColumn(
            state = listState,
            modifier = modifier.background(palette.background),
            contentPadding = PaddingValues(vertical = 6.dp),
        ) {
            itemsIndexed(lines) { index, line ->
                val isTargetLine = highlightLine != null && index + 1 == highlightLine
                val highlighted = tmHighlighted?.getOrNull(index)
                    ?: remember(line, palette) { highlightCodeLine(line, palette) }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isTargetLine) highlightBg else Color.Transparent),
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = codeFont,
                            fontSize = 11.sp,
                            fontWeight = if (isTargetLine) FontWeight.Bold else FontWeight.Normal,
                        ),
                        color = if (isTargetLine) highlightAccent else palette.muted,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .width(gutterWidth)
                            .background(if (isTargetLine) highlightBg else gutterBg)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        SelectionContainer {
                            Text(
                                text = highlighted.ifEmpty { AnnotatedString(" ") },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = codeFont,
                                    fontSize = 12.sp,
                                    color = palette.text,
                                ),
                                softWrap = true,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 8.dp, end = 10.dp, top = 1.dp, bottom = 1.dp),
                            )
                        }
                    }
                }
            }
        }
    } else {
        // Single outer horizontalScroll container wrapping one width-stable LazyColumn so
        // short visible rows never reset hScroll.maxValue to 0 (#70 P1 #5).
        BoxWithConstraints(modifier = modifier.background(palette.background)) {
            val totalWidth = maxOf(maxWidth, gutterWidth + maxCodeWidth)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll),
            ) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .width(totalWidth)
                        .fillMaxHeight(),
                    contentPadding = PaddingValues(vertical = 6.dp),
                ) {
                    itemsIndexed(lines) { index, line ->
                        val isTargetLine = highlightLine != null && index + 1 == highlightLine
                        val highlighted = tmHighlighted?.getOrNull(index)
                            ?: remember(line, palette) { highlightCodeLine(line, palette) }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(if (isTargetLine) highlightBg else Color.Transparent),
                        ) {
                            Text(
                                text = "${index + 1}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = codeFont,
                                    fontSize = 11.sp,
                                    fontWeight = if (isTargetLine) FontWeight.Bold else FontWeight.Normal,
                                ),
                                color = if (isTargetLine) highlightAccent else palette.muted,
                                textAlign = TextAlign.End,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .width(gutterWidth)
                                    .background(if (isTargetLine) highlightBg else gutterBg)
                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                            )
                            Box(modifier = Modifier.weight(1f)) {
                                SelectionContainer {
                                    Text(
                                        text = highlighted.ifEmpty { AnnotatedString(" ") },
                                        style = MaterialTheme.typography.bodySmall.copy(
                                            fontFamily = codeFont,
                                            fontSize = 12.sp,
                                            color = palette.text,
                                        ),
                                        softWrap = false,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 8.dp, end = 10.dp, top = 1.dp, bottom = 1.dp),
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

@Composable
private fun PlainTextViewer(
    lines: List<String>,
    darkTheme: Boolean = false,
    fileKey: String = "",
    highlightLine: Int? = null,
    modifier: Modifier = Modifier,
) {
    val codeFont = LocalCodeFontFamily.current
    if (highlightLine != null) {
        val listState = rememberLazyListState()
        val highlightBg = MaterialTheme.colorScheme.primary.copy(alpha = if (darkTheme) 0.24f else 0.16f)
        val highlightAccent = MaterialTheme.colorScheme.primary
        val (gutterWidth, _) = rememberCodeLineMetrics(lines)
        var didJump by remember(fileKey, highlightLine) { mutableStateOf(false) }
        LaunchedEffect(fileKey, highlightLine, lines.size) {
            if (!didJump && lines.isNotEmpty()) {
                didJump = true
                val targetIdx = (highlightLine - 1).coerceIn(0, lines.lastIndex)
                runCatching { listState.scrollToItem(index = targetIdx, scrollOffset = -120) }
            }
        }
        LazyColumn(
            state = listState,
            modifier = modifier,
            contentPadding = PaddingValues(vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(lines) { index, line ->
                val isTargetLine = index + 1 == highlightLine
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isTargetLine) highlightBg else Color.Transparent)
                        .padding(horizontal = 10.dp, vertical = 1.dp),
                ) {
                    Text(
                        text = "${index + 1}",
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = codeFont,
                            fontSize = 11.sp,
                            fontWeight = if (isTargetLine) FontWeight.Bold else FontWeight.Normal,
                        ),
                        color = if (isTargetLine) highlightAccent else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .width(gutterWidth)
                            .padding(end = 8.dp),
                    )
                    Box(modifier = Modifier.weight(1f)) {
                        SelectionContainer {
                            Text(
                                text = line.ifEmpty { " " },
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = codeFont,
                                    lineHeight = 18.sp,
                                ),
                                color = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    } else {
        val chunks = remember(lines) { lines.chunked(50).map { it.joinToString("\n") } }
        LazyColumn(
            modifier = modifier.padding(horizontal = 16.dp),
            contentPadding = PaddingValues(vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            itemsIndexed(chunks) { _, block ->
                SelectionContainer {
                    Text(
                        text = block.ifEmpty { " " },
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = codeFont,
                            lineHeight = 18.sp,
                        ),
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

private fun highlightCodeLine(line: String, palette: CodeBlockPalette): AnnotatedString {
    if (line.isEmpty()) return AnnotatedString(" ")
    return buildAnnotatedString {
        var pos = 0
        for (match in CODE_TOKEN_REGEX.findAll(line)) {
            val start = match.range.first
            val end = match.range.last + 1
            if (start > pos) {
                append(line.substring(pos, start))
            }
            val token = match.value
            val color = when {
                token.startsWith("//") || token.startsWith("#") || token.startsWith("<!--") -> palette.comment
                token.startsWith("\"") || token.startsWith("'") || token.startsWith("`") -> palette.string
                CODE_KEYWORD_REGEX.matches(token) -> palette.keyword
                CODE_BOOL_REGEX.matches(token) -> palette.type
                else -> palette.number
            }
            withStyle(SpanStyle(color = color)) {
                append(token)
            }
            pos = end
        }
        if (pos < line.length) {
            append(line.substring(pos))
        }
    }
}

@Composable
private fun LoadingPreviewIndicator(label: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Spacer(Modifier.height(12.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun TruncationInfoBanner(message: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Info,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun PreviewFallbackCard(
    message: String,
    onOpenExternal: () -> Unit,
    onRetry: (() -> Unit)? = null,
) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ClaudeCardSurface(
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 420.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(24.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(40.dp),
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(18.dp))
                if (onRetry != null) {
                    Button(onClick = onRetry) {
                        Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("重新加载")
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenExternal) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("用其他应用打开")
                    }
                } else {
                    Button(onClick = onOpenExternal) {
                        Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("用其他应用打开")
                    }
                }
            }
        }
    }
}

@Composable
private fun UnsupportedFileCard(
    badge: PreviewBadgeStyle,
    file: File,
    relativePath: String,
    title: String,
    description: String,
    onOpenExternal: () -> Unit,
    onCopyRef: (() -> Unit)?,
) {
    val sizeBytes by produceState(initialValue = 0L, file.absolutePath) {
        value = withContext(Dispatchers.IO) { runCatching { file.length() }.getOrDefault(0L) }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ClaudeCardSurface(
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.widthIn(max = 440.dp),
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(24.dp),
            ) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(64.dp)
                        .background(badge.color.copy(alpha = 0.14f), RoundedCornerShape(16.dp)),
                ) {
                    Icon(
                        imageVector = badge.icon,
                        contentDescription = null,
                        tint = badge.color,
                        modifier = Modifier.size(34.dp),
                    )
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "${file.name} · ${formatPreviewFileSize(sizeBytes)}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                )
                if (relativePath.isNotBlank() && relativePath != file.name) {
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = relativePath,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = LocalCodeFontFamily.current,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))
                Button(
                    onClick = onOpenExternal,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("用其他应用打开")
                }
                if (onCopyRef != null) {
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = onCopyRef,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("复制引用")
                    }
                }
            }
        }
    }
}

private val VIEWPORT_META_REGEX = Regex(
    """<meta\b[^>]*\bname\s*=\s*["']?viewport["']?[^>]*>""",
    setOf(RegexOption.IGNORE_CASE),
)
private val CLOSE_HEAD_REGEX = Regex("""</head\s*>""", setOf(RegexOption.IGNORE_CASE))
private val OPEN_HEAD_REGEX = Regex("""<head\b[^>]*>""", setOf(RegexOption.IGNORE_CASE))

internal fun injectDesktopViewportHtml(html: String, widthPx: Int = 1024): String {
    val tag = """<meta name="viewport" content="width=$widthPx">"""
    if (VIEWPORT_META_REGEX.containsMatchIn(html)) {
        return VIEWPORT_META_REGEX.replace(html, Regex.escapeReplacement(tag))
    }
    val closeHead = CLOSE_HEAD_REGEX.find(html)
    if (closeHead != null) {
        return html.substring(0, closeHead.range.first) + tag + html.substring(closeHead.range.first)
    }
    val openHead = OPEN_HEAD_REGEX.find(html)
    if (openHead != null) {
        val insertAt = openHead.range.last + 1
        return html.substring(0, insertAt) + tag + html.substring(insertAt)
    }
    return tag + "\n" + html
}

private fun serveWorkspaceFileResponse(
    file: File,
    mimeType: String,
    forceDesktopViewport: Boolean = false,
): WebResourceResponse = try {
    val normalizedMime = mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)
    val isHtmlDoc = normalizedMime == "text/html" || normalizedMime == "application/xhtml+xml"
    if (forceDesktopViewport && isHtmlDoc && file.length() <= 4L * 1024L * 1024L) {
        val raw = file.readText(Charsets.UTF_8)
        val patched = injectDesktopViewportHtml(raw, 1024)
        WebResourceResponse(
            mimeType,
            "UTF-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            ByteArrayInputStream(patched.toByteArray(Charsets.UTF_8)),
        )
    } else {
        val stream = FileInputStream(file)
        WebResourceResponse(
            mimeType,
            charsetForMimeType(mimeType),
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            stream,
        )
    }
} catch (_: Exception) {
    emptyStatusResponse(404, "Not Found")
}

private fun emptyStatusResponse(statusCode: Int, reason: String): WebResourceResponse =
    WebResourceResponse(
        "text/plain",
        "UTF-8",
        statusCode,
        reason,
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

private fun openExternalLinkSafely(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

private suspend fun awaitAttachedAndLaidOut(view: View) {
    if (view.isAttachedToWindow && view.width > 0 && view.height > 0) return
    suspendCancellableCoroutine { cont ->
        val completed = AtomicBoolean(false)
        lateinit var layoutListener: View.OnLayoutChangeListener
        lateinit var attachListener: View.OnAttachStateChangeListener

        fun cleanup() {
            view.removeOnLayoutChangeListener(layoutListener)
            view.removeOnAttachStateChangeListener(attachListener)
        }

        fun checkReady() {
            if (view.isAttachedToWindow && view.width > 0 && view.height > 0) {
                if (completed.compareAndSet(false, true)) {
                    cleanup()
                    if (cont.isActive) {
                        cont.resume(Unit)
                    }
                }
            }
        }

        layoutListener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            checkReady()
        }
        attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                checkReady()
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        }

        view.addOnLayoutChangeListener(layoutListener)
        view.addOnAttachStateChangeListener(attachListener)
        cont.invokeOnCancellation {
            completed.set(true)
            cleanup()
        }
        checkReady()
    }
}

private fun destroyWebViewSafely(webView: WebView) {
    runCatching {
        webView.stopLoading()
        webView.loadUrl("about:blank")
        webView.clearHistory()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.removeAllViews()
        webView.destroy()
    }
}

private fun readHeadSample(file: File): String? = runCatching {
    val buf = ByteArray(2048)
    val n = file.inputStream().use { it.read(buf) }
    if (n <= 0) "" else String(buf, 0, n, Charsets.UTF_8)
}.getOrNull()

private fun decodeBitmapBounded(file: File): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    val sampleSize = computeInSampleSize(bounds.outWidth, bounds.outHeight, IMAGE_MAX_DIMENSION)
    val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    val decoded = BitmapFactory.decodeFile(file.absolutePath, decodeOpts) ?: return null

    val orientation = runCatching {
        ExifInterface(file.absolutePath).getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL,
        )
    }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        else -> return decoded
    }
    return runCatching {
        val transformed = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (transformed !== decoded) decoded.recycle()
        transformed
    }.getOrDefault(decoded)
}
