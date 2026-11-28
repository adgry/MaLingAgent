package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.m3l.LocalCodeTheme
import cn.adgry.maling.m3l.codeBlockPalette
import cn.adgry.maling.m3l.highlightCodeLinesForLanguage
import cn.adgry.maling.m3l.normalizeCodeLanguage
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

private const val MIN_CODE_FONT_SP = 10f
private const val MAX_CODE_FONT_SP = 18f
private const val DEFAULT_CODE_FONT_SP = 13f
private const val MAX_CODE_SEARCH_MATCHES = 2000
private const val MAX_HIGHLIGHT_LINES = 3000
private const val MAX_HIGHLIGHT_CHARS = 200_000
private const val MAX_DIRECT_PREFIX_MEASURE_CHARS = 4096

internal data class CodeSearchMatch(
    val lineIndex: Int,
    val start: Int,
    val endExclusive: Int,
)

private data class CodeSearchState(
    val query: String = "",
    val matches: List<CodeSearchMatch> = emptyList(),
    val searching: Boolean = false,
)

/**
 * Wave 15 全屏代码阅读器弹窗：
 *
 * - 沉浸式全屏 M3 Dialog（`decorFitsSystemWindows = false`、系统栏明暗图标同步、`BackHandler`、本地 `SnackbarHost`）；
 * - 复用 TextMate 离线语法高亮引擎（超长代码自动保护跳过分词以防主锁阻塞），支持 `A-`/`A+` 字号缩放（`10sp..18sp`）、
 *   自动换行/单层整体横向滚动切换、行内关键词搜索高亮与纵向/横向联动跳转、可选「成品画布」一键直达、
 *   自定义命名异步保存到工作区 `snippets/` 及一键复制；
 * - 单层外置 `SelectionContainer` 支持跨行框选复制，动态宽度行号栏使用 `DisableSelection` 防止误选，
 *   横向测量按 8 格展开 `\t` 避免长缩进代码右侧截断。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeFullscreenDialog(
    code: String,
    language: String,
    suggestedName: String = "",
    onSaveToWorkspace: suspend (fileName: String, content: String) -> Result<String>,
    onOpenArtifactStudio: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val clipboard = LocalClipboard.current
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val codeTheme = LocalCodeTheme.current
    val palette = codeBlockPalette(dark = darkTheme, primaryTint = MaterialTheme.colorScheme.primary)

    val rawLang = remember(language) { language.trim() }
    val normalizedLang = remember(rawLang) { normalizeCodeLanguage(rawLang) }
    val displayLang = remember(rawLang, normalizedLang) {
        rawLang.ifBlank { normalizedLang.ifBlank { "code" } }
    }
    val lines = remember(code) {
        code.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    }
    val isDiff = remember(rawLang, normalizedLang) {
        rawLang.equals("diff", ignoreCase = true) || normalizedLang.equals("diff", ignoreCase = true)
    }

    var fontSizeSp by remember { mutableFloatStateOf(DEFAULT_CODE_FONT_SP) }
    var softWrap by remember { mutableStateOf(false) }
    var showSearchBar by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var activeMatchIndex by remember { mutableIntStateOf(0) }
    var showSaveDialog by remember { mutableStateOf(false) }
    var savingFile by remember { mutableStateOf(false) }

    val listState = rememberLazyListState()
    val hScroll = rememberScrollState()
    LaunchedEffect(code) {
        hScroll.scrollTo(0)
    }

    val codeLineHeightSp = (fontSizeSp * 1.55f).sp
    val gutterStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = (fontSizeSp - 1.5f).coerceAtLeast(9f).sp,
        lineHeight = codeLineHeightSp,
        color = palette.muted,
    )
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = fontSizeSp.sp,
        lineHeight = codeLineHeightSp,
        color = palette.text,
    )

    val lineDigits = remember(lines.size) {
        maxOf(3, lines.size.toString().length)
    }
    val gutterWidth: Dp = remember(lineDigits, gutterStyle, density) {
        val px = textMeasurer.measure(
            text = AnnotatedString("8".repeat(lineDigits)),
            style = gutterStyle,
            maxLines = 1,
        ).size.width
        with(density) { px.toDp() } + 16.dp
    }
    val widestSamples = remember(lines) {
        selectWidestCodeSamples(lines, limit = 8)
    }
    val maxCodeLineWidth: Dp = remember(widestSamples, codeStyle, density) {
        val maxPx = widestSamples.maxOfOrNull { sample ->
            val expanded = if ('\t' in sample) sample.replace("\t", "        ") else sample
            textMeasurer.measure(
                text = AnnotatedString(expanded.ifEmpty { " " }),
                style = codeStyle,
                softWrap = false,
                maxLines = 1,
            ).size.width
        } ?: 0
        with(density) { maxPx.toDp() } + 28.dp
    }

    val diffLines: List<AnnotatedString>? = remember(isDiff, lines, darkTheme) {
        if (!isDiff) {
            null
        } else {
            val metaColor = if (darkTheme) Color(0xFF8B949E) else Color(0xFF57606A)
            val addColor = if (darkTheme) Color(0xFF7EE787) else Color(0xFF116329)
            val delColor = if (darkTheme) Color(0xFFFF7B72) else Color(0xFFCF222E)
            val hunkColor = if (darkTheme) Color(0xFF79C0FF) else Color(0xFF0969DA)
            lines.map { ln ->
                buildAnnotatedString {
                    when {
                        ln.startsWith("+++") || ln.startsWith("---") ->
                            withStyle(SpanStyle(color = metaColor)) { append(ln) }
                        ln.startsWith("+") ->
                            withStyle(SpanStyle(color = addColor)) { append(ln) }
                        ln.startsWith("-") ->
                            withStyle(SpanStyle(color = delColor)) { append(ln) }
                        ln.startsWith("@@") ->
                            withStyle(SpanStyle(color = hunkColor)) { append(ln) }
                        else -> append(ln)
                    }
                }
            }
        }
    }

    val highlightedLines by produceState(
        initialValue = diffLines ?: lines.map { AnnotatedString(it) },
        lines,
        code.length,
        normalizedLang,
        darkTheme,
        codeTheme,
    ) {
        if (diffLines != null) {
            value = diffLines
            return@produceState
        }
        if (lines.size > MAX_HIGHLIGHT_LINES || code.length > MAX_HIGHLIGHT_CHARS) {
            value = lines.map { AnnotatedString(it) }
            return@produceState
        }
        value = try {
            highlightCodeLinesForLanguage(lines, normalizedLang, darkTheme, codeTheme, appContext)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            lines.map { AnnotatedString(it) }
        }
    }

    val searchState by produceState(
        initialValue = CodeSearchState(),
        lines,
        searchQuery,
    ) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            value = CodeSearchState()
            return@produceState
        }
        // 防抖期间立即清空旧查询结果并标记 searching，避免 ▲/▼ 跳转到旧关键词位置
        value = CodeSearchState(query = q, matches = emptyList(), searching = true)
        if (lines.size > 300) delay(100L)
        val found = try {
            withContext(Dispatchers.Default) {
                findCodeMatches(lines, q, MAX_CODE_SEARCH_MATCHES)
            }
        } catch (ce: CancellationException) {
            throw ce
        }
        value = CodeSearchState(query = q, matches = found, searching = false)
    }

    val trimmedQuery = searchQuery.trim()
    val isSearchFresh = !searchState.searching && searchState.query == trimmedQuery
    val searchMatches = if (isSearchFresh) searchState.matches else emptyList()

    val matchesByLine = remember(searchMatches) {
        if (searchMatches.isEmpty()) emptyMap() else searchMatches.groupBy { it.lineIndex }
    }

    suspend fun scrollToMatch(match: CodeSearchMatch) {
        listState.animateScrollToItem((match.lineIndex - 2).coerceAtLeast(0))
        if (!softWrap) {
            val rawLine = lines.getOrNull(match.lineIndex).orEmpty()
            val safeStart = match.start.coerceIn(0, rawLine.length)
            val prefix = rawLine.substring(0, safeStart)
            val expandedPrefix = if ('\t' in prefix) prefix.replace("\t", "        ") else prefix
            val prefixPx = when {
                expandedPrefix.isEmpty() -> 0
                expandedPrefix.length <= MAX_DIRECT_PREFIX_MEASURE_CHARS -> textMeasurer.measure(
                    text = AnnotatedString(expandedPrefix),
                    style = codeStyle,
                    softWrap = false,
                    maxLines = 1,
                ).size.width
                else -> {
                    val unitPx = textMeasurer.measure(
                        text = AnnotatedString("M"),
                        style = codeStyle,
                        softWrap = false,
                        maxLines = 1,
                    ).size.width.coerceAtLeast(1)
                    (expandedPrefix.length.toLong() * unitPx).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                }
            }
            val marginPx = with(density) { 48.dp.roundToPx() }
            val targetX = (prefixPx - marginPx).coerceIn(0, hScroll.maxValue)
            hScroll.animateScrollTo(targetX)
        }
    }

    LaunchedEffect(searchState) {
        activeMatchIndex = 0
        if (!searchState.searching && searchState.query == searchQuery.trim()) {
            val first = searchState.matches.firstOrNull()
            if (first != null) {
                scrollToMatch(first)
            }
        }
    }

    val clampedActiveIdx = if (searchMatches.isEmpty()) 0 else activeMatchIndex.coerceIn(0, searchMatches.lastIndex)
    val activeMatch = searchMatches.getOrNull(clampedActiveIdx)

    fun jumpToMatch(delta: Int) {
        if (searchMatches.isEmpty()) return
        val next = (clampedActiveIdx + delta + searchMatches.size) % searchMatches.size
        activeMatchIndex = next
        val target = searchMatches[next]
        scope.launch {
            scrollToMatch(target)
        }
    }

    fun showNotice(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message, duration = SnackbarDuration.Short)
        }
    }

    val matchHighlightBg = if (darkTheme) Color(0xFF4D3E12) else Color(0xFFFFF2A8)
    val matchHighlightFg = if (darkTheme) Color(0xFFFFE58F) else Color(0xFF1F2328)
    val activeHighlightBg = if (darkTheme) Color(0xFFD97706) else Color(0xFFF59E0B)
    val activeHighlightFg = Color(0xFF111827)
    val activeRowTint = if (darkTheme) Color(0x28F59E0B) else Color(0x1FF59E0B)

    Dialog(
        onDismissRequest = { if (!savingFile) onDismiss() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(enabled = !showSaveDialog && !savingFile) {
            if (showSearchBar) {
                showSearchBar = false
                searchQuery = ""
            } else {
                onDismiss()
            }
        }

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
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDismiss, enabled = !savingFile) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        },
                        title = {
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(6.dp),
                                    ) {
                                        Text(
                                            text = displayLang,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                    Text(
                                        text = "${lines.size} 行",
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${code.length} 字符 · ${if (softWrap) "已自动换行" else "横向滚动"}",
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
                                    showSearchBar = !showSearchBar
                                    if (!showSearchBar) searchQuery = ""
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = if (showSearchBar) "关闭搜索" else "搜索代码",
                                    tint = if (showSearchBar) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            IconButton(onClick = { softWrap = !softWrap }) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.WrapText,
                                    contentDescription = if (softWrap) "关闭自动换行" else "开启自动换行",
                                    tint = if (softWrap) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        },
                    )
                },
                bottomBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 2.dp,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .navigationBarsPadding(),
                        ) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = { showSaveDialog = true },
                                    enabled = !savingFile,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    if (savingFile) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "保存中…",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    } else {
                                        Icon(
                                            imageVector = Icons.Filled.Save,
                                            contentDescription = null,
                                            modifier = Modifier.size(17.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "存到工作区",
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Button(
                                    onClick = {
                                        scope.launch {
                                            clipboard.setClipEntry(
                                                ClipEntry(ClipData.newPlainText("code", code)),
                                            )
                                            Haptics.tick(dialogView)
                                            showNotice("已复制代码 · ${lines.size} 行")
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.ContentCopy,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "复制",
                                        style = MaterialTheme.typography.labelLarge,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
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
                        .consumeWindowInsets(innerPadding)
                        .imePadding(),
                ) {
                    // 紧凑工具条：字号 A- / A+ 与可选「成品画布」直达按钮（顶栏已有自动换行按钮，横向可滚杜绝 360dp×1.25x 截断）
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            // A- / 13sp / A+ 缩放控件
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 2.dp),
                                ) {
                                    ZoomStepButton(
                                        label = "A-",
                                        enabled = fontSizeSp > MIN_CODE_FONT_SP,
                                        onClick = {
                                            fontSizeSp = (fontSizeSp - 1f).coerceIn(MIN_CODE_FONT_SP, MAX_CODE_FONT_SP)
                                        },
                                    )
                                    Text(
                                        text = "${fontSizeSp.toInt()}sp",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                    ZoomStepButton(
                                        label = "A+",
                                        enabled = fontSizeSp < MAX_CODE_FONT_SP,
                                        onClick = {
                                            fontSizeSp = (fontSizeSp + 1f).coerceIn(MIN_CODE_FONT_SP, MAX_CODE_FONT_SP)
                                        },
                                    )
                                }
                            }

                            if (onOpenArtifactStudio != null) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable { onOpenArtifactStudio() },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.AutoAwesome,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "成品画布",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 可折叠代码内搜索栏（匹配计数 + 上/下跳转）
                    if (showSearchBar) {
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    placeholder = {
                                        Text(
                                            text = "搜索代码关键词…",
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                    singleLine = true,
                                    textStyle = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                    ),
                                    trailingIcon = {
                                        if (searchQuery.isNotEmpty()) {
                                            IconButton(
                                                onClick = { searchQuery = "" },
                                                modifier = Modifier.size(32.dp),
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.Close,
                                                    contentDescription = "清除搜索",
                                                    modifier = Modifier.size(16.dp),
                                                )
                                            }
                                        }
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                if (trimmedQuery.isNotEmpty()) {
                                    val countLabel = when {
                                        !isSearchFresh -> "…"
                                        searchMatches.isEmpty() -> "0"
                                        else -> "${clampedActiveIdx + 1}/${searchMatches.size}"
                                    }
                                    Text(
                                        text = countLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = when {
                                            !isSearchFresh -> MaterialTheme.colorScheme.onSurfaceVariant
                                            searchMatches.isEmpty() -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.primary
                                        },
                                        maxLines = 1,
                                        softWrap = false,
                                        modifier = Modifier.padding(horizontal = 4.dp),
                                    )
                                    IconButton(
                                        onClick = { jumpToMatch(-1) },
                                        enabled = isSearchFresh && searchMatches.isNotEmpty(),
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.KeyboardArrowUp,
                                            contentDescription = "上一匹配",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    IconButton(
                                        onClick = { jumpToMatch(+1) },
                                        enabled = isSearchFresh && searchMatches.isNotEmpty(),
                                        modifier = Modifier.size(34.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.KeyboardArrowDown,
                                            contentDescription = "下一匹配",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // 主代码区：单层 SelectionContainer + DisableSelection 动态行号栏 + 单层外置 horizontalScroll
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .background(palette.background),
                    ) {
                        val minContentWidth = gutterWidth + maxCodeLineWidth + 20.dp
                        val unifiedRowWidth = maxOf(maxWidth, minContentWidth)

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(if (softWrap) Modifier else Modifier.horizontalScroll(hScroll)),
                        ) {
                            SelectionContainer {
                                LazyColumn(
                                    state = listState,
                                    modifier = if (softWrap) {
                                        Modifier.fillMaxSize()
                                    } else {
                                        Modifier
                                            .width(unifiedRowWidth)
                                            .fillMaxHeight()
                                    },
                                    contentPadding = PaddingValues(vertical = 10.dp),
                                ) {
                                    itemsIndexed(
                                        items = highlightedLines,
                                        key = { idx, _ -> idx },
                                    ) { idx, baseLine ->
                                        val lineMatches = matchesByLine[idx]
                                        val isActiveLine = activeMatch?.lineIndex == idx
                                        val renderedLine = if (lineMatches.isNullOrEmpty()) {
                                            if (baseLine.isEmpty()) AnnotatedString(" ") else baseLine
                                        } else {
                                            overlaySearchHighlights(
                                                base = baseLine,
                                                lineMatches = lineMatches,
                                                activeMatch = if (isActiveLine) activeMatch else null,
                                                matchBg = matchHighlightBg,
                                                matchFg = matchHighlightFg,
                                                activeBg = activeHighlightBg,
                                                activeFg = activeHighlightFg,
                                            )
                                        }

                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (isActiveLine) Modifier.background(activeRowTint) else Modifier,
                                                )
                                                .padding(horizontal = 8.dp, vertical = 1.dp),
                                            verticalAlignment = Alignment.Top,
                                        ) {
                                            DisableSelection {
                                                Text(
                                                    text = (idx + 1).toString(),
                                                    style = gutterStyle,
                                                    textAlign = TextAlign.End,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier
                                                        .width(gutterWidth)
                                                        .padding(end = 10.dp),
                                                )
                                            }
                                            Text(
                                                text = renderedLine,
                                                style = codeStyle,
                                                softWrap = softWrap,
                                                modifier = Modifier.weight(1f),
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

        if (showSaveDialog) {
            SaveCodeToWorkspaceDialog(
                defaultFileName = remember(language, code, suggestedName) {
                    suggestCodeFileName(language = language, code = code, suggestedName = suggestedName)
                },
                fallbackExt = remember(normalizedLang) { codeFileExtensionFor(normalizedLang) },
                onConfirm = { cleanName ->
                    if (!savingFile) {
                        showSaveDialog = false
                        savingFile = true
                        scope.launch {
                            val saveResult = try {
                                onSaveToWorkspace(cleanName, code)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Throwable) {
                                Result.failure(err)
                            } finally {
                                savingFile = false
                            }
                            saveResult.onSuccess { relPath ->
                                Haptics.confirm(dialogView)
                                showNotice("已保存到工作区：$relPath")
                            }.onFailure { err ->
                                Haptics.reject(dialogView)
                                showNotice("保存失败：${err.message ?: "未知错误"}")
                            }
                        }
                    }
                },
                onDismiss = { showSaveDialog = false },
            )
        }
    }
}

@Composable
private fun ZoomStepButton(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = if (enabled) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f)
            },
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SaveCodeToWorkspaceDialog(
    defaultFileName: String,
    fallbackExt: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var inputName by remember(defaultFileName) { mutableStateOf(defaultFileName) }
    val sanitized = remember(inputName, fallbackExt) {
        sanitizeCodeSaveFileName(inputName, fallbackExt)
    }
    val isValid = sanitized != null

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("保存到工作区") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "请输入要保存的文件名（保存至当前工作区 snippets/ 目录，自动过滤非法路径字符）：",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = inputName,
                    onValueChange = { inputName = it },
                    singleLine = true,
                    label = { Text("文件名") },
                    isError = inputName.isNotBlank() && !isValid,
                    supportingText = {
                        when {
                            inputName.isBlank() -> Text("文件名不能为空")
                            !isValid -> Text("禁止包含路径分隔符、.. 或控制字符")
                            sanitized != inputName.trim() -> Text("将保存为：$sanitized")
                        }
                    },
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { sanitized?.let(onConfirm) },
                enabled = isValid,
            ) {
                Text("保存", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", maxLines = 1, softWrap = false)
            }
        },
    )
}

internal fun selectWidestCodeSamples(lines: List<String>, limit: Int = 8): List<String> {
    if (lines.isEmpty() || limit <= 0) return emptyList()
    val top = ArrayList<Pair<Int, String>>(limit + 1)
    var minWeight = Int.MIN_VALUE
    for (line in lines) {
        var weight = 0
        for (ch in line) {
            weight += when {
                ch == '\t' -> 8
                ch.code > 0x2E7F -> 2
                else -> 1
            }
        }
        if (top.size < limit) {
            top.add(weight to line)
            if (top.size == limit) {
                top.sortByDescending { it.first }
                minWeight = top.last().first
            }
        } else if (weight > minWeight) {
            top[limit - 1] = weight to line
            var idx = limit - 1
            while (idx > 0 && top[idx].first > top[idx - 1].first) {
                val tmp = top[idx - 1]
                top[idx - 1] = top[idx]
                top[idx] = tmp
                idx--
            }
            minWeight = top.last().first
        }
    }
    return top.map { it.second }
}

internal fun findCodeMatches(
    lines: List<String>,
    query: String,
    maxMatches: Int = MAX_CODE_SEARCH_MATCHES,
): List<CodeSearchMatch> {
    val needle = query.trim()
    if (needle.isEmpty() || lines.isEmpty() || maxMatches <= 0) return emptyList()
    val results = ArrayList<CodeSearchMatch>()
    for (lineIdx in lines.indices) {
        val line = lines[lineIdx]
        if (line.isEmpty()) continue
        var from = 0
        while (from < line.length && results.size < maxMatches) {
            val idx = line.indexOf(needle, startIndex = from, ignoreCase = true)
            if (idx < 0) break
            val endExclusive = (idx + needle.length).coerceAtMost(line.length)
            if (idx < endExclusive) {
                results.add(CodeSearchMatch(lineIdx, idx, endExclusive))
            }
            from = maxOf(endExclusive, idx + 1)
        }
        if (results.size >= maxMatches) break
    }
    return results
}

internal fun overlaySearchHighlights(
    base: AnnotatedString,
    lineMatches: List<CodeSearchMatch>,
    activeMatch: CodeSearchMatch?,
    matchBg: Color,
    matchFg: Color,
    activeBg: Color,
    activeFg: Color,
): AnnotatedString = buildAnnotatedString {
    append(base)
    for (m in lineMatches) {
        val start = m.start.coerceIn(0, base.length)
        val end = m.endExclusive.coerceIn(start, base.length)
        if (start >= end) continue
        val isActive = activeMatch != null &&
            activeMatch.start == m.start &&
            activeMatch.endExclusive == m.endExclusive
        addStyle(
            style = SpanStyle(
                background = if (isActive) activeBg else matchBg,
                color = if (isActive) activeFg else matchFg,
                fontWeight = FontWeight.Bold,
            ),
            start = start,
            end = end,
        )
    }
}

internal fun codeFileExtensionFor(language: String): String = when (normalizeCodeLanguage(language)) {
    "kotlin" -> "kt"
    "python" -> "py"
    "javascript" -> "js"
    "typescript" -> "ts"
    "java" -> "java"
    "go" -> "go"
    "rust" -> "rs"
    "c" -> "c"
    "cpp" -> "cpp"
    "csharp" -> "cs"
    "shell" -> "sh"
    "powershell" -> "ps1"
    "html", "html-derivative" -> "html"
    "css", "scss", "less" -> "css"
    "json" -> "json"
    "yaml" -> "yaml"
    "toml" -> "toml"
    "xml" -> if (language.trim().equals("svg", ignoreCase = true)) "svg" else "xml"
    "markdown" -> "md"
    "sql" -> "sql"
    "mermaid" -> "mmd"
    "diff" -> "diff"
    "ini", "dotenv" -> "ini"
    "latex" -> "tex"
    "swift" -> "swift"
    "dart" -> "dart"
    "ruby" -> "rb"
    "php" -> "php"
    "lua" -> "lua"
    else -> "txt"
}

private val CLASS_OR_OBJ_REGEX = Regex("""(?:class|interface|object|struct|enum)\s+([A-Za-z_][A-Za-z0-9_]{1,48})""")
private val FUNC_NAME_REGEX = Regex("""(?:fun|def|function|fn)\s+([A-Za-z_][A-Za-z0-9_]{1,48})""")
private val HTML_TITLE_REGEX = Regex("""<title>([^<\r\n]{1,40})</title>""", RegexOption.IGNORE_CASE)

internal fun suggestCodeFileName(
    language: String,
    code: String,
    suggestedName: String = "",
): String {
    val ext = codeFileExtensionFor(language)
    if (suggestedName.isNotBlank()) {
        val cleaned = sanitizeCodeSaveFileName(suggestedName, ext)
        if (cleaned != null) return cleaned
    }
    val normLang = normalizeCodeLanguage(language)
    if (normLang == "docker") return "Dockerfile"
    if (normLang == "make") return "Makefile"

    val head = code.lineSequence().take(24).joinToString("\n")
    if (normLang == "html" || normLang == "html-derivative") {
        val title = HTML_TITLE_REGEX.find(head)?.groupValues?.getOrNull(1)?.trim()
        if (!title.isNullOrBlank()) {
            val cleaned = sanitizeCodeSaveFileName(title, "html")
            if (cleaned != null) return cleaned
        }
    }
    val symbol = CLASS_OR_OBJ_REGEX.find(head)?.groupValues?.getOrNull(1)
        ?: FUNC_NAME_REGEX.find(head)?.groupValues?.getOrNull(1)
    if (!symbol.isNullOrBlank()) {
        val cleaned = sanitizeCodeSaveFileName("$symbol.$ext", ext)
        if (cleaned != null) return cleaned
    }
    return "snippet.$ext"
}

private val EXTENSIONLESS_NAMES = setOf("dockerfile", "makefile", "procfile", "gemfile", "license", "readme")

internal fun sanitizeCodeSaveFileName(raw: String, fallbackExt: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null
    if (trimmed == "." || trimmed == "..") return null
    if ('/' in trimmed || '\\' in trimmed || ".." in trimmed) return null
    if (trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null

    val cleaned = trimmed
        .replace(Regex("""[:*?"<>|]"""), "_")
        .trim('.', ' ')
        .take(96)
    if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null

    val hasDot = '.' in cleaned
    val lower = cleaned.lowercase(Locale.ROOT)
    return if (hasDot || lower in EXTENSIONLESS_NAMES || fallbackExt.isBlank()) {
        cleaned
    } else {
        "$cleaned.$fallbackExt"
    }
}
