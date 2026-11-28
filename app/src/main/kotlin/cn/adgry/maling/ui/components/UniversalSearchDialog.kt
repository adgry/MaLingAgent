package cn.adgry.maling.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.MemorySearchHit
import cn.adgry.maling.data.MessageSearchHit
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.data.SearchScope
import cn.adgry.maling.data.UniversalSearchEngine
import cn.adgry.maling.data.UniversalSearchResult
import cn.adgry.maling.data.WorkspaceSearchHit
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * W6-2 全屏 Material 3 Spotlight 全局搜索模态框（高对比 Light / Dark / AMOLED + 系统栏图标自适应）：
 * - 支持 180ms 防抖异步跨源检索（全部 I/O 在 `Dispatchers.IO`）；
 * - 提供 `全部 / 对话 / 记忆 / 工作区` 范围胶囊、项目空间与「仅收藏」过滤，以及 `remember` 缓存的粗体关键词高亮片段；
 * - 单击任意命中项直接瞬跳至对应消息、记忆条目或工作区文件/目录。
 */
@Composable
fun UniversalSearchDialog(
    sessions: List<ChatSession>,
    memories: List<MemoryEntry>,
    workspaceRoot: File?,
    onJumpMessage: (sessionId: String, messageId: String?) -> Unit,
    onJumpMemory: (key: String) -> Unit,
    onOpenFile: (relPath: String, isDir: Boolean) -> Unit,
    onDismiss: () -> Unit,
    initialQuery: String = "",
    initialScope: SearchScope = SearchScope.ALL,
    projects: List<ProjectSpace> = emptyList(),
    bookmarkedMsgIds: Set<String> = emptySet(),
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val editorialFont = LocalEditorialFontFamily.current
    // 打开弹窗时快照会话列表，避免后台流式生成逐 token 取消并重启工作区全盘检索
    val snapshotSessions = remember { sessions }
    var query by remember { mutableStateOf(initialQuery) }
    var scope by remember { mutableStateOf(initialScope) }
    var selectedProjectFolder by remember { mutableStateOf<String?>(null) }
    var onlyBookmarked by remember { mutableStateOf(false) }
    var isSearching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf(UniversalSearchResult(query = "")) }
    var lastSearchedQuery by remember { mutableStateOf(initialQuery.trim()) }
    val keyboardController = LocalSoftwareKeyboardController.current

    val hasWorkspace by produceState(initialValue = false, workspaceRoot) {
        value = withContext(Dispatchers.IO) {
            runCatching { workspaceRoot?.isDirectory == true }.getOrDefault(false)
        }
    }

    // 防抖异步全局检索：全部跨源扫描（含工作区磁盘遍历）在 Dispatchers.IO 执行，输入变化时自动取消上一轮
    LaunchedEffect(
        query,
        scope,
        selectedProjectFolder,
        onlyBookmarked,
        bookmarkedMsgIds,
        snapshotSessions,
        memories,
        workspaceRoot,
    ) {
        val q = query.trim()
        val isImmediate = q == lastSearchedQuery
        lastSearchedQuery = q
        if (q.isEmpty()) {
            isSearching = false
            result = UniversalSearchResult(query = "")
            return@LaunchedEffect
        }
        isSearching = true
        if (!isImmediate) {
            delay(180L)
        }
        try {
            val searched = withContext(Dispatchers.IO) {
                UniversalSearchEngine.search(
                    query = q,
                    sessions = snapshotSessions,
                    memories = memories,
                    workspaceRoot = workspaceRoot,
                    scope = scope,
                    includeFileContent = true,
                    projectFolder = selectedProjectFolder,
                    bookmarkedMsgIds = if (onlyBookmarked) bookmarkedMsgIds else null,
                )
            }
            result = searched
        } catch (e: CancellationException) {
            throw e
        } finally {
            isSearching = false
        }
    }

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

        val highlightBg = MaterialTheme.colorScheme.primaryContainer
        val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer

        Surface(
            color = MaterialTheme.colorScheme.background,
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding(),
            ) {
                // 顶部编辑体标题栏
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 6.dp, top = 8.dp, bottom = 4.dp),
                ) {
                    Text(
                        text = "全局搜索",
                        fontFamily = editorialFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                        letterSpacing = (-0.2).sp,
                        color = MaterialTheme.colorScheme.onBackground,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "关闭全局搜索",
                        )
                    }
                }

                // Claude 温润无边框搜索胶囊
                ClaudeSearchPill(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = "搜索对话消息、长期记忆、工作区文件…",
                    onClear = { query = "" },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )

                // 范围胶囊行
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp)
                        .padding(bottom = if (projects.isNotEmpty() || bookmarkedMsgIds.isNotEmpty()) 4.dp else 8.dp),
                ) {
                    val hasQuery = query.isNotBlank() && result.query.isNotBlank()
                    SearchScopeChip(
                        label = if (hasQuery && scope == SearchScope.ALL) "全部 (${result.totalCount})" else "全部",
                        selected = scope == SearchScope.ALL,
                        onClick = { scope = SearchScope.ALL },
                    )
                    SearchScopeChip(
                        label = if (hasQuery && (scope == SearchScope.ALL || scope == SearchScope.MESSAGES)) {
                            "对话 (${result.messageHits.size})"
                        } else {
                            "对话"
                        },
                        selected = scope == SearchScope.MESSAGES,
                        onClick = { scope = SearchScope.MESSAGES },
                    )
                    SearchScopeChip(
                        label = if (hasQuery && (scope == SearchScope.ALL || scope == SearchScope.MEMORIES)) {
                            "记忆 (${result.memoryHits.size})"
                        } else {
                            "记忆"
                        },
                        selected = scope == SearchScope.MEMORIES,
                        onClick = { scope = SearchScope.MEMORIES },
                    )
                    SearchScopeChip(
                        label = if (hasQuery && (scope == SearchScope.ALL || scope == SearchScope.WORKSPACE)) {
                            "工作区 (${result.fileHits.size})"
                        } else {
                            "工作区"
                        },
                        selected = scope == SearchScope.WORKSPACE,
                        onClick = { scope = SearchScope.WORKSPACE },
                    )
                }

                // 项目空间 + 仅收藏 过滤胶囊行
                if (projects.isNotEmpty() || bookmarkedMsgIds.isNotEmpty()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 12.dp)
                            .padding(bottom = 8.dp),
                    ) {
                        if (bookmarkedMsgIds.isNotEmpty()) {
                            ClaudeFilterChip(
                                selected = onlyBookmarked,
                                onClick = { onlyBookmarked = !onlyBookmarked },
                                label = "仅收藏 (${bookmarkedMsgIds.size})",
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (onlyBookmarked) Icons.Filled.Bookmark else Icons.Filled.BookmarkBorder,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                },
                            )
                        }
                        if (projects.isNotEmpty()) {
                            ClaudeFilterChip(
                                selected = selectedProjectFolder == null,
                                onClick = { selectedProjectFolder = null },
                                label = "全部项目",
                            )
                            projects.forEach { proj ->
                                val isProjSelected = selectedProjectFolder.equals(proj.name, ignoreCase = true)
                                ClaudeFilterChip(
                                    selected = isProjSelected,
                                    onClick = {
                                        selectedProjectFolder = if (isProjSelected) null else proj.name
                                    },
                                    label = proj.name,
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.Folder,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp),
                                        )
                                    },
                                )
                            }
                        }
                    }
                }

                if (isSearching) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(2.dp))
                } else {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }

                // 结果区域
                when {
                    query.isBlank() -> {
                        SearchGuideEmptyState(
                            sessionCount = snapshotSessions.size,
                            memoryCount = memories.size,
                            hasWorkspace = hasWorkspace,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        )
                    }
                    !isSearching && result.isEmpty -> {
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .padding(32.dp),
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Search,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(
                                    text = "未找到与「${query.trim()}」匹配的内容",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = "可尝试更换关键词、切换上方范围或使用空格分隔多词",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                                )
                            }
                        }
                    }
                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        ) {
                            if (result.messageHits.isNotEmpty()) {
                                item(key = "hdr_messages") {
                                    SearchSectionHeader("对话消息", result.messageHits.size)
                                }
                                itemsIndexed(
                                    items = result.messageHits,
                                    key = { idx, hit -> "msg_${idx}_${hit.sessionId}_${hit.messageId ?: "title"}" },
                                ) { _, hit ->
                                    MessageHitCard(
                                        hit = hit,
                                        query = result.query,
                                        highlightBg = highlightBg,
                                        highlightFg = highlightFg,
                                        onClick = {
                                            keyboardController?.hide()
                                            onJumpMessage(hit.sessionId, hit.messageId)
                                        },
                                    )
                                }
                            }

                            if (result.memoryHits.isNotEmpty()) {
                                item(key = "hdr_memories") {
                                    SearchSectionHeader("长期记忆", result.memoryHits.size)
                                }
                                items(
                                    items = result.memoryHits,
                                    key = { "mem_${it.key}" },
                                ) { hit ->
                                    MemoryHitCard(
                                        hit = hit,
                                        query = result.query,
                                        highlightBg = highlightBg,
                                        highlightFg = highlightFg,
                                        onClick = {
                                            keyboardController?.hide()
                                            onJumpMemory(hit.key)
                                        },
                                    )
                                }
                            }

                            if (result.fileHits.isNotEmpty()) {
                                item(key = "hdr_files") {
                                    SearchSectionHeader("工作区文件", result.fileHits.size)
                                }
                                items(
                                    items = result.fileHits,
                                    key = { "file_${it.relativePath}" },
                                ) { hit ->
                                    WorkspaceHitCard(
                                        hit = hit,
                                        query = result.query,
                                        highlightBg = highlightBg,
                                        highlightFg = highlightFg,
                                        onClick = {
                                            keyboardController?.hide()
                                            onOpenFile(hit.relativePath, hit.isDir)
                                        },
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
private fun SearchScopeChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    ClaudeFilterChip(
        selected = selected,
        onClick = onClick,
        label = label,
    )
}

@Composable
private fun SearchSectionHeader(title: String, count: Int) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp, start = 4.dp, end = 4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = "$count 条命中",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = LocalCodeFontFamily.current,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun MessageHitCard(
    hit: MessageSearchHit,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
    onClick: () -> Unit,
) {
    val roleLabel = when (hit.role) {
        "user" -> "我"
        "assistant" -> "AI"
        "tool" -> "工具"
        "system" -> "系统"
        else -> "会话"
    }
    val roleIcon = when (hit.role) {
        "tool" -> Icons.Filled.Build
        else -> Icons.Filled.History
    }
    val highlightedTitle = remember(hit.sessionTitle, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.sessionTitle, query, highlightBg, highlightFg)
    }
    val highlightedSnippet = remember(hit.snippet, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.snippet, query, highlightBg, highlightFg)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = roleIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = highlightedTitle,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = roleLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (hit.timestamp > 0L) {
                    Text(
                        text = formatSearchTime(hit.timestamp),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = LocalCodeFontFamily.current,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = highlightedSnippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun MemoryHitCard(
    hit: MemorySearchHit,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
    onClick: () -> Unit,
) {
    val highlightedKey = remember(hit.key, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.key, query, highlightBg, highlightFg)
    }
    val highlightedSnippet = remember(hit.snippet, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.snippet, query, highlightBg, highlightFg)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = highlightedKey,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatSearchBytes(hit.sizeBytes),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = LocalCodeFontFamily.current,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = highlightedSnippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun WorkspaceHitCard(
    hit: WorkspaceSearchHit,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
    onClick: () -> Unit,
) {
    val highlightedName = remember(hit.name, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.name, query, highlightBg, highlightFg)
    }
    val highlightedSnippet = remember(hit.snippet, query, highlightBg, highlightFg) {
        buildHighlightedText(hit.snippet, query, highlightBg, highlightFg)
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = if (hit.isDir) Icons.Filled.Folder else Icons.Filled.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = highlightedName,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                    shape = RoundedCornerShape(6.dp),
                ) {
                    Text(
                        text = if (hit.matchedByContent) "内容命中" else if (hit.isDir) "目录" else "文件名",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                if (!hit.isDir) {
                    Text(
                        text = formatSearchBytes(hit.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = LocalCodeFontFamily.current,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Text(
                text = highlightedSnippet,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (hit.matchedByContent) {
                Text(
                    text = hit.relativePath,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = LocalCodeFontFamily.current,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SearchGuideEmptyState(
    sessionCount: Int,
    memoryCount: Int,
    hasWorkspace: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = "一站式全局检索",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = "输入任意中英文关键词，一次检索全部历史对话消息、长期记忆与工作区文件内容，点击结果直接跳转定位。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                SearchSourceHintRow(
                    icon = Icons.Filled.History,
                    title = "对话历史（$sessionCount 个会话）",
                    desc = "检索会话标题、正文、思考过程与工具名称，直达目标消息",
                )
                SearchSourceHintRow(
                    icon = Icons.Filled.Psychology,
                    title = "长期记忆库（$memoryCount 条记忆）",
                    desc = "检索记忆键名与正文内容，一键打开记忆详情",
                )
                SearchSourceHintRow(
                    icon = Icons.Filled.Description,
                    title = if (hasWorkspace) "工作区文件（已就绪）" else "工作区文件",
                    desc = "检索文件名与 ≤256KB UTF-8 文本内容，自动跳过二进制与大文件",
                )
            }
        }
    }
}

@Composable
private fun SearchSourceHintRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    desc: String,
) {
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 2.dp).size(18.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** 构造带粗体关键词高亮的 AnnotatedString（直接在原文上忽略大小写匹配，杜绝 UTF-16 变长小写字符如 `'İ'` 导致索引越界） */
internal fun buildHighlightedText(
    text: String,
    query: String,
    highlightBg: Color,
    highlightFg: Color,
): AnnotatedString {
    val terms = UniversalSearchEngine.tokenizeQuery(query)
    if (text.isEmpty() || terms.isEmpty()) return AnnotatedString(text)

    val ranges = ArrayList<IntRange>()
    for (term in terms) {
        if (term.isEmpty()) continue
        var from = 0
        while (from < text.length) {
            val idx = text.indexOf(term, startIndex = from, ignoreCase = true)
            if (idx < 0) break
            val endExclusive = (idx + term.length).coerceAtMost(text.length)
            if (idx < endExclusive) {
                ranges.add(idx until endExclusive)
            }
            from = maxOf(endExclusive, idx + 1)
        }
    }
    if (ranges.isEmpty()) return AnnotatedString(text)

    ranges.sortBy { it.first }
    val merged = ArrayList<IntRange>()
    for (r in ranges) {
        val last = merged.lastOrNull()
        if (last != null && r.first <= last.last + 1) {
            merged[merged.lastIndex] = last.first..maxOf(last.last, r.last)
        } else {
            merged.add(r)
        }
    }

    return buildAnnotatedString {
        append(text)
        val style = SpanStyle(
            fontWeight = FontWeight.Bold,
            background = highlightBg,
            color = highlightFg,
        )
        for (r in merged) {
            val start = r.first.coerceIn(0, text.length)
            val end = (r.last + 1).coerceIn(start, text.length)
            if (start < end) {
                addStyle(style, start, end)
            }
        }
    }
}

private fun formatSearchTime(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))

private fun formatSearchBytes(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
}
