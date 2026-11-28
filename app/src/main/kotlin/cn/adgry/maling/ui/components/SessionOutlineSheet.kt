package cn.adgry.maling.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.util.ModelPricing
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val OutlineMono = FontFamily.Monospace

private val MD_PREFIX_REGEX = Regex("(?m)^\\s*(?:#{1,6}(?:\\s+|$)|>+\\s*|[-*+]\\s+(?:\\[[ xX]\\]\\s+)?|\\d+\\.\\s+)")
private val MD_IMAGE_REGEX = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
private val MD_LINK_REGEX = Regex("\\[([^\\]]+)\\]\\([^)]*\\)")
// 保留单词内部下划线（如 live_demo.html、wave3_qa_status），仅清理边界斜体/粗体下划线与其他 Markdown 标记
private val MD_INLINE_NOISE_REGEX = Regex("[`*~]+|(?<!\\w)_+|_+(?!\\w)")
private val WHITESPACE_COLLAPSE_REGEX = Regex("\\s+")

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

private data class SessionOutlineSummary(
    val turns: List<OutlineTurn>,
    val totalInputTokens: Long,
    val totalCachedTokens: Long,
    val totalOutputTokens: Long,
    val totalToolCalls: Int,
    val totalCostUsd: Double,
)

private val FILE_MUTATING_TOOLS = setOf("fs_write", "fs_copy", "fs_move", "fs_rename", "image_generate", "video_generate")

private fun buildSessionOutline(session: ChatSession?): SessionOutlineSummary {
    val msgs = session?.messages.orEmpty()
    if (msgs.isEmpty()) {
        return SessionOutlineSummary(emptyList(), 0L, 0L, 0L, 0, 0.0)
    }
    var totalIn = 0L
    var totalCached = 0L
    var totalOut = 0L
    var totalTools = 0
    var totalCost = 0.0

    msgs.forEach { m ->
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

    return SessionOutlineSummary(
        turns = turns,
        totalInputTokens = totalIn,
        totalCachedTokens = totalCached,
        totalOutputTokens = totalOut,
        totalToolCalls = totalTools,
        totalCostUsd = totalCost,
    )
}

/**
 * W4-4 长上下文对话大纲抽屉：
 * - 汇总整场会话的 Token 消耗、缓存命中率、工具调用次数与估算费用；
 * - 列出全部用户提问轮次（#1..#N），点击瞬间跳转到对应消息位置。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SessionOutlineSheet(
    session: ChatSession?,
    onJumpToMessageIndex: (Int) -> Unit,
    onDismiss: () -> Unit,
) {
    val summary = remember(session?.id, session?.messages, session?.contextBoundaryMsgId, session?.modelId) {
        buildSessionOutline(session)
    }
    var query by remember { mutableStateOf("") }
    val filteredTurns = remember(summary.turns, query) {
        val q = query.trim()
        if (q.isEmpty()) summary.turns
        else summary.turns.filter {
            it.preview.contains(q, ignoreCase = true) || "#${it.turnNumber}".contains(q)
        }
    }

    val totalTokens = summary.totalInputTokens + summary.totalOutputTokens
    val cachePct = if (summary.totalInputTokens > 0L) {
        (summary.totalCachedTokens * 100L / summary.totalInputTokens).coerceIn(0L, 100L)
    } else 0L

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "对话大纲",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(50),
                ) {
                    Text(
                        "${summary.turns.size} 轮对话",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            // 会话汇总卡：总 Token / 缓存命中 / 工具数 / 估算费用
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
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

            if (summary.turns.size >= 6) {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("筛选轮次关键词…", style = MaterialTheme.typography.bodySmall) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, "清空", Modifier.size(16.dp))
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider()

            if (filteredTurns.isEmpty()) {
                Text(
                    if (summary.turns.isEmpty()) "当前会话暂无提问记录" else "未找到包含「$query」的轮次",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item { Spacer(Modifier.height(6.dp)) }
                    items(filteredTurns, key = { "${it.turnNumber}_${it.messageIndex}" }) { turn ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onJumpToMessageIndex(turn.messageIndex) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.Top,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .size(26.dp)
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                ) {
                                    Text(
                                        "#${turn.turnNumber}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        turn.preview,
                                        style = MaterialTheme.typography.bodyMedium,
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
                                                formatTurnClock(turn.timestamp),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = OutlineMono,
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
                                                    "${turn.toolCount} 工具",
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
                                                    tint = MaterialTheme.colorScheme.tertiary,
                                                )
                                                Text(
                                                    "${turn.fileCount} 文件",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.tertiary,
                                                )
                                            }
                                        }
                                        if (turn.costUsd > 0.0) {
                                            Text(
                                                ModelPricing.formatCost(turn.costUsd),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = OutlineMono,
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
                                                    tint = MaterialTheme.colorScheme.tertiary,
                                                )
                                                Text(
                                                    "新上下文起点",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.tertiary,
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
}

@Composable
private fun OutlineMetric(label: String, value: String) {
    Column {
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.labelLarge,
            fontFamily = OutlineMono,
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
