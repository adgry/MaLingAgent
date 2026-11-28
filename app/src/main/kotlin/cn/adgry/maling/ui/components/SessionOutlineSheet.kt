package cn.adgry.maling.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.ArtifactExtractor
import cn.adgry.maling.preview.ChatArtifact
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.ModelPricing
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val MD_PREFIX_REGEX = Regex("(?m)^\\s*(?:#{1,6}(?:\\s+|$)|>+\\s*|[-*+]\\s+(?:\\[[ xX]\\]\\s+)?|\\d+\\.\\s+)")
private val MD_IMAGE_REGEX = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
private val MD_LINK_REGEX = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
// 保留单词内部下划线（如 live_demo.html、wave3_qa_status），仅清理边界斜体/粗体下划线与其他 Markdown 标记
private val MD_INLINE_NOISE_REGEX = Regex("[`*~]+|(?<!\\w)_+|_+(?!\\w)")
private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")
private val CODE_FENCE_OPEN_REGEX = Regex("^\\s{0,3}(`{3,}|~{3,})([^`\\r\\n]*)$")

/** 去除前导及行内 Markdown 语法噪声，生成干净的单行/双行预览摘要 */
internal fun stripMarkdownSnippet(raw: String, maxLen: Int = 160): String {
    if (raw.isBlank()) return ""
    var s = raw.replace("\r\n", "\n").replace('\r', '\n')
    s = MD_IMAGE_REGEX.replace(s, "[图片]")
    s = MD_LINK_REGEX.replace(s) { it.groupValues[1] }
    s = MD_PREFIX_REGEX.replace(s, "")
    s = MD_INLINE_NOISE_REGEX.replace(s, "")
    s = WHITESPACE_COLLAPSE_REGEX.replace(s, " ").trim()
    return if (s.length > maxLen) s.take(maxLen) + "…" else s
}

private enum class OutlineTab(val label: String) {
    TURNS("对话轮次"),
    ARTIFACTS("产物与代码"),
    TOOLS("工具与变更"),
    BOOKMARKS("收藏"),
}

private data class OutlineTurn(
    val turnNumber: Int,
    val messageIndex: Int,
    val preview: String,
    val timestamp: Long,
    val toolCount: Int,
    val fileCount: Int,
    val tokens: Long,
    val costUsd: Double,
    val hasBoundary: Boolean,
)

private data class OutlineArtifactOrCode(
    val id: String,
    val title: String,
    val kindLabel: String,
    val language: String,
    val lineCount: Int,
    val messageIndex: Int,
    val artifact: ChatArtifact?,
)

private data class OutlineToolChange(
    val id: String,
    val toolName: String,
    val verb: String,
    val target: String,
    val messageIndex: Int,
    val isError: Boolean,
    val isWebSearch: Boolean,
    val addedLines: Int,
    val removedLines: Int,
    val sourceCount: Int,
)

private data class OutlineBookmarkEntry(
    val msgId: String,
    val messageIndex: Int,
    val roleLabel: String,
    val preview: String,
    val model: String,
    val timestamp: Long,
)

private data class SessionOutlineSummary(
    val turns: List<OutlineTurn>,
    val artifactsAndCode: List<OutlineArtifactOrCode>,
    val toolChanges: List<OutlineToolChange>,
    val bookmarks: List<OutlineBookmarkEntry>,
    val totalInputTokens: Long,
    val totalCachedTokens: Long,
    val totalOutputTokens: Long,
    val totalToolCalls: Int,
    val totalCostUsd: Double,
)

private val FILE_MUTATING_TOOLS = setOf(
    "fs_write", "fs_edit", "fs_patch", "fs_delete",
    "fs_copy", "fs_move", "fs_rename", "image_generate", "video_generate",
)
private val WEB_TOOL_NAMES = setOf("web_search", "browser_render", "http_request")

private fun extractStandaloneCodeBlocks(
    msgs: List<Message>,
    existingArtifacts: List<ChatArtifact>,
    msgIndexById: Map<String, Int>,
): List<OutlineArtifactOrCode> {
    val result = ArrayList<OutlineArtifactOrCode>(existingArtifacts.size + 4)
    val coveredKeys = HashSet<String>(existingArtifacts.size * 2)

    for (art in existingArtifacts) {
        val msgIdx = msgIndexById[art.messageId] ?: continue
        val lines = art.content.count { it == '\n' } + 1
        coveredKeys.add("${art.messageId}:${art.content.trim().hashCode()}")
        result.add(
            OutlineArtifactOrCode(
                id = "art:${art.id}",
                title = art.title,
                kindLabel = if (art.totalVersions > 1) "${art.kind.displayLabel} · v${art.versionNumber}" else art.kind.displayLabel,
                language = art.language.ifBlank { art.kind.displayLabel },
                lineCount = lines,
                messageIndex = msgIdx,
                artifact = art,
            ),
        )
    }

    msgs.forEachIndexed { msgIdx, msg ->
        if (!msg.role.equals("assistant", ignoreCase = true) || msg.content.isBlank()) return@forEachIndexed
        if (!msg.content.contains("```") && !msg.content.contains("~~~")) return@forEachIndexed
        var fenceChar: Char? = null
        var fenceLen = 0
        var lang = ""
        val buf = StringBuilder()
        var blockOrder = 0
        for (line in msg.content.lineSequence()) {
            if (fenceChar == null) {
                val m = CODE_FENCE_OPEN_REGEX.matchEntire(line)
                if (m != null) {
                    val fence = m.groupValues[1]
                    fenceChar = fence[0]
                    fenceLen = fence.length
                    lang = m.groupValues[2].trim().substringBefore(' ').ifBlank { "code" }
                    buf.setLength(0)
                }
            } else {
                val trimmed = line.trimStart()
                if (trimmed.isNotEmpty() && trimmed[0] == fenceChar) {
                    var cnt = 0
                    while (cnt < trimmed.length && trimmed[cnt] == fenceChar) cnt++
                    if (cnt >= fenceLen && trimmed.substring(cnt).isBlank()) {
                        val codeText = buf.toString().trim()
                        if (codeText.isNotEmpty()) {
                            val dedupKey = "${msg.id}:${codeText.hashCode()}"
                            if (dedupKey !in coveredKeys) {
                                coveredKeys.add(dedupKey)
                                val firstLine = codeText.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty().trim()
                                val lineCount = codeText.count { it == '\n' } + 1
                                result.add(
                                    OutlineArtifactOrCode(
                                        id = "code:${msg.id}:$blockOrder",
                                        title = firstLine.take(64).ifBlank { "$lang 代码片段" },
                                        kindLabel = "代码",
                                        language = lang,
                                        lineCount = lineCount,
                                        messageIndex = msgIdx,
                                        artifact = null,
                                    ),
                                )
                            }
                            blockOrder++
                        }
                        fenceChar = null
                        fenceLen = 0
                        continue
                    }
                }
                if (buf.isNotEmpty()) buf.append('\n')
                buf.append(line)
            }
        }
    }
    return result
}

private fun buildSessionOutline(
    session: ChatSession?,
    bookmarkedMsgIds: Set<String>,
): SessionOutlineSummary {
    val msgs = session?.messages.orEmpty()
    if (msgs.isEmpty()) {
        return SessionOutlineSummary(emptyList(), emptyList(), emptyList(), emptyList(), 0L, 0L, 0L, 0, 0.0)
    }
    var totalIn = 0L
    var totalCached = 0L
    var totalOut = 0L
    var totalTools = 0
    var totalCost = 0.0

    val msgIndexById = HashMap<String, Int>(msgs.size * 2)
    val toolResultByCallId = HashMap<String, Message>()
    msgs.forEachIndexed { idx, m ->
        msgIndexById[m.id] = idx
        if (m.role == "tool" && !m.toolCallId.isNullOrBlank()) {
            toolResultByCallId[m.toolCallId] = m
        }
        if (m.role == "assistant") {
            totalIn += m.inputTokens
            totalCached += m.cachedTokens
            totalOut += m.outputTokens
            totalTools += m.toolCalls.size
            totalCost += ModelPricing.estimateCostUsd(
                m.model ?: session?.modelId,
                m.inputTokens,
                m.cachedTokens,
                m.outputTokens,
            )
        }
    }

    val userIndices = msgs.mapIndexedNotNull { idx, m -> if (m.role == "user") idx else null }
    val turns = userIndices.mapIndexed { order, startIdx ->
        val endExclusive = userIndices.getOrNull(order + 1) ?: msgs.size
        val slice = msgs.subList(startIdx, endExclusive)
        val userMsg = msgs[startIdx]
        var turnTools = 0
        var turnFiles = userMsg.imagePaths.size
        var turnTokens = 0L
        var turnCost = 0.0
        var hasBoundary = false

        slice.forEach { m ->
            if (session?.contextBoundaryMsgId == m.id) hasBoundary = true
            if (m.role == "assistant") {
                turnTools += m.toolCalls.size
                turnFiles += m.imagePaths.size + m.toolCalls.count { it.name in FILE_MUTATING_TOOLS }
                turnTokens += m.inputTokens + m.outputTokens
                turnCost += ModelPricing.estimateCostUsd(
                    m.model ?: session?.modelId,
                    m.inputTokens,
                    m.cachedTokens,
                    m.outputTokens,
                )
            }
        }

        val clean = stripMarkdownSnippet(userMsg.content, maxLen = 140)
            .ifBlank { if (userMsg.imagePaths.isNotEmpty()) "[图片提问]" else "（空消息）" }

        OutlineTurn(
            turnNumber = order + 1,
            messageIndex = startIdx,
            preview = clean,
            timestamp = userMsg.timestamp,
            toolCount = turnTools,
            fileCount = turnFiles,
            tokens = turnTokens,
            costUsd = turnCost,
            hasBoundary = hasBoundary,
        )
    }

    val artifacts = ArtifactExtractor.extractFromMessages(msgs)
    val artifactsAndCode = extractStandaloneCodeBlocks(msgs, artifacts, msgIndexById)

    val toolChanges = ArrayList<OutlineToolChange>()
    msgs.forEachIndexed { msgIdx, m ->
        if (m.role != "assistant" || m.toolCalls.isEmpty()) return@forEachIndexed
        for (tc in m.toolCalls) {
            val res = toolResultByCallId[tc.id]
            val isError = res?.toolStatus == ToolStatus.ERROR || res?.toolStatus == ToolStatus.DENIED
            val norm = tc.name.trim().lowercase(Locale.ROOT)
            val isMutation = norm in FILE_MUTATING_TOOLS
            val isWeb = norm in WEB_TOOL_NAMES
            if (!isMutation && !isWeb && !isError) continue

            val (_, verbDone, target) = formatClaudeToolStep(tc)
            val resText = res?.toolResult.orEmpty()
            val diff = if (!isError && (norm == "fs_edit" || norm == "fs_write" || norm == "fs_patch")) {
                buildInlineToolDiffPreview(tc.name, tc.argsJson, resText)
            } else {
                null
            }
            val srcCount = if (!isError && norm == "web_search") countWebSourcesInResult(resText) else 0
            toolChanges.add(
                OutlineToolChange(
                    id = "tool:${m.id}:${tc.id}",
                    toolName = tc.name,
                    verb = verbDone,
                    target = target,
                    messageIndex = msgIdx,
                    isError = isError,
                    isWebSearch = norm == "web_search",
                    addedLines = diff?.addedLines ?: 0,
                    removedLines = diff?.removedLines ?: 0,
                    sourceCount = srcCount,
                ),
            )
        }
    }

    val bookmarks = if (bookmarkedMsgIds.isEmpty()) {
        emptyList()
    } else {
        msgs.mapIndexedNotNull { idx, m ->
            if (m.id !in bookmarkedMsgIds) return@mapIndexedNotNull null
            val preview = stripMarkdownSnippet(m.content, maxLen = 150)
                .ifBlank { if (m.imagePaths.isNotEmpty()) "[图片消息]" else "（空消息）" }
            OutlineBookmarkEntry(
                msgId = m.id,
                messageIndex = idx,
                roleLabel = if (m.role == "user") "我的提问" else "助手回复",
                preview = preview,
                model = m.model.orEmpty(),
                timestamp = m.timestamp,
            )
        }
    }

    return SessionOutlineSummary(
        turns = turns,
        artifactsAndCode = artifactsAndCode,
        toolChanges = toolChanges,
        bookmarks = bookmarks,
        totalInputTokens = totalIn,
        totalCachedTokens = totalCached,
        totalOutputTokens = totalOut,
        totalToolCalls = totalTools,
        totalCostUsd = totalCost,
    )
}

/**
 * Wave 22 Claude Mobile 风格 4 标签页对话大纲抽屉：
 * - 汇总会话 Token、缓存命中、工具次数与估算费用；
 * - 支持「对话轮次 / 产物与代码 / 工具与变更 / 收藏」4 视图一键筛选与定位跳转。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SessionOutlineSheet(
    session: ChatSession?,
    onJumpToMessageIndex: (Int) -> Unit,
    onDismiss: () -> Unit,
    bookmarkedMsgIds: Set<String> = emptySet(),
    onOpenArtifact: ((ChatArtifact) -> Unit)? = null,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val codeFont = LocalCodeFontFamily.current
    val editorialFont = LocalEditorialFontFamily.current
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val sheetContainerColor = if (isAmoled) Color(0xFF121210) else MaterialTheme.colorScheme.surfaceContainerLow

    val summaryState by produceState<SessionOutlineSummary?>(
        initialValue = null,
        session?.id,
        session?.messages,
        session?.contextBoundaryMsgId,
        session?.modelId,
        bookmarkedMsgIds,
    ) {
        value = try {
            withContext(Dispatchers.Default) {
                buildSessionOutline(session, bookmarkedMsgIds)
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }
    val summary = summaryState
    var selectedTab by remember(session?.id) { mutableStateOf(OutlineTab.TURNS) }
    var query by remember(session?.id) { mutableStateOf("") }
    val q = query.trim()

    val filteredTurns = remember(summary?.turns, q) {
        val list = summary?.turns.orEmpty()
        if (q.isEmpty()) list
        else list.filter { it.preview.contains(q, ignoreCase = true) || "#${it.turnNumber}".contains(q) }
    }
    val filteredArtifacts = remember(summary?.artifactsAndCode, q) {
        val list = summary?.artifactsAndCode.orEmpty()
        if (q.isEmpty()) list
        else list.filter {
            it.title.contains(q, ignoreCase = true) || it.language.contains(q, ignoreCase = true) || it.kindLabel.contains(q, ignoreCase = true)
        }
    }
    val filteredTools = remember(summary?.toolChanges, q) {
        val list = summary?.toolChanges.orEmpty()
        if (q.isEmpty()) list
        else list.filter {
            it.verb.contains(q, ignoreCase = true) || it.target.contains(q, ignoreCase = true) || it.toolName.contains(q, ignoreCase = true)
        }
    }
    val filteredBookmarks = remember(summary?.bookmarks, q) {
        val list = summary?.bookmarks.orEmpty()
        if (q.isEmpty()) list
        else list.filter {
            it.preview.contains(q, ignoreCase = true) || it.model.contains(q, ignoreCase = true)
        }
    }

    val totalTokens = (summary?.totalInputTokens ?: 0L) + (summary?.totalOutputTokens ?: 0L)
    val cachePct = if ((summary?.totalInputTokens ?: 0L) > 0L) {
        ((summary?.totalCachedTokens ?: 0L) * 100L / summary!!.totalInputTokens).coerceIn(0L, 100L)
    } else {
        0L
    }

    fun dismissThenOpenArtifact(artifact: ChatArtifact) {
        val handler = onOpenArtifact ?: return
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                onDismiss()
            }
            handler(artifact)
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetContainerColor,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "对话大纲",
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = editorialFont),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (summary != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(50),
                    ) {
                        Text(
                            text = "${summary.turns.size} 轮对话",
                            style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                }
            }

            if (summary == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp, horizontal = 8.dp),
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = "正在整理会话大纲…",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                return@Column
            }

            Spacer(Modifier.height(10.dp))

            // 会话汇总卡：暖色细边框卡片
            ClaudeCardSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    OutlineMetric("总 Token", formatOutlineTokens(totalTokens))
                    if (summary.totalCachedTokens > 0L) {
                        OutlineMetric("缓存命中", "$cachePct%")
                    }
                    if (summary.totalToolCalls > 0) {
                        OutlineMetric("工具调用", "${summary.totalToolCalls} 次")
                    }
                    if (summary.totalCostUsd > 0.0) {
                        OutlineMetric("估算费用", ModelPricing.formatCost(summary.totalCostUsd))
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // 4 个 Claude 暖色筛选标签页
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
            ) {
                val tabCounts = mapOf(
                    OutlineTab.TURNS to summary.turns.size,
                    OutlineTab.ARTIFACTS to summary.artifactsAndCode.size,
                    OutlineTab.TOOLS to summary.toolChanges.size,
                    OutlineTab.BOOKMARKS to summary.bookmarks.size,
                )
                OutlineTab.entries.forEach { tab ->
                    val cnt = tabCounts[tab] ?: 0
                    ClaudeFilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = if (cnt > 0) "${tab.label} ($cnt)" else tab.label,
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            ClaudeSearchPill(
                value = query,
                onValueChange = { query = it },
                placeholder = when (selectedTab) {
                    OutlineTab.TURNS -> "筛选对话轮次关键词…"
                    OutlineTab.ARTIFACTS -> "筛选产物或代码语言…"
                    OutlineTab.TOOLS -> "筛选文件变更或搜索记录…"
                    OutlineTab.BOOKMARKS -> "筛选本会话收藏消息…"
                },
            )

            Spacer(Modifier.height(10.dp))
            HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

            when (selectedTab) {
                OutlineTab.TURNS -> {
                    if (filteredTurns.isEmpty()) {
                        OutlineEmptyState(
                            if (summary.turns.isEmpty()) "当前会话暂无提问记录" else "未找到包含「$query」的轮次",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(filteredTurns, key = { "${it.turnNumber}_${it.messageIndex}" }) { turn ->
                                ClaudeCardSurface(
                                    shape = RoundedCornerShape(14.dp),
                                    onClick = { onJumpToMessageIndex(turn.messageIndex) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 26.dp, minHeight = 26.dp)
                                                .clip(RoundedCornerShape(50))
                                                .background(MaterialTheme.colorScheme.primaryContainer)
                                                .padding(horizontal = 6.dp),
                                        ) {
                                            Text(
                                                text = "#${turn.turnNumber}",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                fontWeight = FontWeight.SemiBold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = turn.preview,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(4.dp))
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                            ) {
                                                if (turn.timestamp > 0L) {
                                                    Text(
                                                        text = formatTurnClock(turn.timestamp),
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                if (turn.toolCount > 0) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                    ) {
                                                        Icon(
                                                            Icons.Filled.Build,
                                                            null,
                                                            Modifier.size(11.dp),
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                        Text(
                                                            text = "${turn.toolCount} 工具",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
                                                        )
                                                    }
                                                }
                                                if (turn.fileCount > 0) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                    ) {
                                                        Icon(
                                                            Icons.Filled.AttachFile,
                                                            null,
                                                            Modifier.size(11.dp),
                                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                        Text(
                                                            text = "${turn.fileCount} 文件",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        )
                                                    }
                                                }
                                                if (turn.costUsd > 0.0) {
                                                    Text(
                                                        text = ModelPricing.formatCost(turn.costUsd),
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                                if (turn.hasBoundary) {
                                                    Row(
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                                                    ) {
                                                        Icon(
                                                            Icons.Filled.History,
                                                            null,
                                                            Modifier.size(11.dp),
                                                            tint = MaterialTheme.colorScheme.primary,
                                                        )
                                                        Text(
                                                            text = "新上下文起点",
                                                            style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.primary,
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

                OutlineTab.ARTIFACTS -> {
                    if (filteredArtifacts.isEmpty()) {
                        OutlineEmptyState(
                            if (summary.artifactsAndCode.isEmpty()) "当前会话暂无产物或代码块" else "未找到匹配「$query」的产物或代码",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(filteredArtifacts, key = { it.id }) { entry ->
                                ClaudeCardSurface(
                                    shape = RoundedCornerShape(14.dp),
                                    onClick = {
                                        if (entry.artifact != null && onOpenArtifact != null) {
                                            dismissThenOpenArtifact(entry.artifact)
                                        } else {
                                            onJumpToMessageIndex(entry.messageIndex)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                    ) {
                                        Icon(
                                            imageVector = if (entry.artifact != null) Icons.Filled.AutoAwesome else Icons.Filled.Code,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = entry.title,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Text(
                                                text = "${entry.kindLabel} · ${entry.language} · ${entry.lineCount} 行",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        if (entry.artifact != null && onOpenArtifact != null) {
                                            TextButton(
                                                onClick = { onJumpToMessageIndex(entry.messageIndex) },
                                            ) {
                                                Text(
                                                    text = "定位",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                OutlineTab.TOOLS -> {
                    if (filteredTools.isEmpty()) {
                        OutlineEmptyState(
                            if (summary.toolChanges.isEmpty()) "当前会话暂无文件变更、联网搜索或报错步骤" else "未找到匹配「$query」的工具记录",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(filteredTools, key = { it.id }) { entry ->
                                ClaudeCardSurface(
                                    shape = RoundedCornerShape(14.dp),
                                    onClick = { onJumpToMessageIndex(entry.messageIndex) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Icon(
                                            imageVector = when {
                                                entry.isError -> Icons.Filled.ErrorOutline
                                                entry.isWebSearch -> Icons.Filled.Search
                                                else -> Icons.Filled.Description
                                            },
                                            contentDescription = null,
                                            tint = if (entry.isError) {
                                                MaterialTheme.colorScheme.error
                                            } else {
                                                MaterialTheme.colorScheme.primary
                                            },
                                            modifier = Modifier.size(18.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = if (entry.target.isNotBlank()) "${entry.verb} ${entry.target}" else entry.verb,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = if (entry.isError) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurface
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(2.dp))
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            ) {
                                                Text(
                                                    text = entry.toolName,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                if (entry.addedLines > 0 || entry.removedLines > 0) {
                                                    Text(
                                                        text = "+${entry.addedLines} -${entry.removedLines}",
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = codeFont,
                                                            fontSize = 11.sp,
                                                        ),
                                                        color = MaterialTheme.colorScheme.primary,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                                if (entry.sourceCount > 0) {
                                                    Text(
                                                        text = "找到 ${entry.sourceCount} 条来源",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        maxLines = 1,
                                                        softWrap = false,
                                                    )
                                                }
                                                if (entry.isError) {
                                                    Text(
                                                        text = "失败",
                                                        style = MaterialTheme.typography.labelSmall,
                                                        color = MaterialTheme.colorScheme.error,
                                                        maxLines = 1,
                                                        softWrap = false,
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

                OutlineTab.BOOKMARKS -> {
                    if (filteredBookmarks.isEmpty()) {
                        OutlineEmptyState(
                            if (summary.bookmarks.isEmpty()) "本会话暂无已收藏消息" else "未找到匹配「$query」的收藏消息",
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            item { Spacer(Modifier.height(4.dp)) }
                            items(filteredBookmarks, key = { it.msgId }) { bm ->
                                ClaudeCardSurface(
                                    shape = RoundedCornerShape(14.dp),
                                    onClick = { onJumpToMessageIndex(bm.messageIndex) },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.Top,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Star,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier
                                                .padding(top = 2.dp)
                                                .size(16.dp),
                                        )
                                        Spacer(Modifier.width(10.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(
                                                text = bm.preview,
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Spacer(Modifier.height(3.dp))
                                            Text(
                                                text = buildString {
                                                    append(bm.roleLabel)
                                                    if (bm.model.isNotBlank()) append(" · ${bm.model}")
                                                    if (bm.timestamp > 0L) append(" · ${formatTurnClock(bm.timestamp)}")
                                                },
                                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = codeFont),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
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
}

@Composable
private fun OutlineEmptyState(message: String) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 28.dp, horizontal = 12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun OutlineMetric(label: String, value: String) {
    val codeFont = LocalCodeFontFamily.current
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge.copy(fontFamily = codeFont),
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

private fun formatOutlineTokens(n: Long): String = when {
    n >= 1_000_000L -> String.format(Locale.US, "%.2fM", n / 1_000_000.0)
    n >= 1_000L -> String.format(Locale.US, "%.1fk", n / 1_000.0)
    else -> n.toString()
}

private fun formatTurnClock(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ts))
