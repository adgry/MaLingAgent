package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.agent.ArenaComparisonState
import cn.adgry.maling.agent.ArenaSlotResult
import cn.adgry.maling.agent.ArenaSlotStatus
import cn.adgry.maling.m3l.LocalCodeBlockDark
import cn.adgry.maling.m3l.LocalMarkdownRendererTheme
import cn.adgry.maling.m3l.MarkdownRendererTheme
import cn.adgry.maling.m3l.MixedMarkdownLatex
import cn.adgry.maling.util.ModelPricing
import java.util.Locale

private val ArenaMono = FontFamily.Monospace
private val ARENA_WIDE_BREAKPOINT = 840.dp
private val ARENA_HEADER_WS_RX = Regex("\\s+")
private const val ARENA_AUTO_FOLLOW_THRESHOLD_PX = 96

/**
 * W6-1 双模型同屏对比卡片（响应式 Material 3，高对比 Light / Dark / AMOLED）：
 * - 竖屏（`< 840dp`）：顶部双 Tab 快速切换（显示模型名 + 实时状态点 + 耗时），单手高效阅读；
 * - 宽屏 / 横屏 / 平板（`>= 840dp`）：真双栏并排同屏对比，内嵌滚动区流式输出时自动跟随底部；
 * - 支持可折叠思考过程、`MixedMarkdownLatex` 富文本渲染、TTFT / tok/s / 估算费用指标、
 *   「采纳此回复」「采纳并分支保留另一条」（对端生成中安全禁用防截断）、「停止对比」「关闭」。
 */
@Composable
fun ModelArenaCard(
    state: ArenaComparisonState,
    onAdopt: (Int) -> Unit,
    onAdoptAndFork: (Int) -> Unit,
    onStop: () -> Unit,
    onDismiss: () -> Unit,
    onCompareDiff: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    var selectedTab by rememberSaveable(state.sessionId, state.prompt) { mutableIntStateOf(0) }
    val safeSelected = selectedTab.coerceIn(0, (state.slots.size - 1).coerceAtLeast(0))
    val headerPrompt = remember(state.prompt) {
        state.prompt.trim().replace(ARENA_HEADER_WS_RX, " ")
    }

    val mdTheme = MarkdownRendererTheme(
        primary = MaterialTheme.colorScheme.primary,
        surface = MaterialTheme.colorScheme.surfaceContainerLow,
        outlineVariant = MaterialTheme.colorScheme.outlineVariant,
    )

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.55f else 0.7f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        CompositionLocalProvider(
            LocalMarkdownRendererTheme provides mdTheme,
            LocalCodeBlockDark provides isDark,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 顶栏：双模型对比标识 + 对比差异 / 停止 / 关闭，下方整行展示完整省略提示词（360dp × 1.25x 下绝不挤压）
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(50),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.AutoAwesome,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = "双模型对比",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }

                        Spacer(Modifier.weight(1f))

                        val canCompareDiff = onCompareDiff != null &&
                            !state.isRunning &&
                            state.slots.size >= 2 &&
                            state.slots[0].content.isNotBlank() &&
                            state.slots[1].content.isNotBlank()

                        if (state.isRunning) {
                            FilledTonalButton(
                                onClick = onStop,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                modifier = Modifier.height(30.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Stop,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("停止对比", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
                            }
                        } else {
                            if (canCompareDiff) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    shape = RoundedCornerShape(50),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(50))
                                        .clickable { onCompareDiff?.invoke() },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                                            contentDescription = "对比差异",
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(13.dp),
                                        )
                                        Text(
                                            text = "对比差异",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                            IconButton(
                                onClick = onDismiss,
                                modifier = Modifier.size(28.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "关闭",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }

                    if (headerPrompt.isNotEmpty()) {
                        Text(
                            text = headerPrompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }

                if (state.slots.isEmpty()) {
                    Text(
                        text = "暂无对比模型",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        val isWide = maxWidth >= ARENA_WIDE_BREAKPOINT && state.slots.size >= 2
                        if (isWide) {
                            // 宽屏 >= 840dp：真双栏并排对比
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                state.slots.forEachIndexed { idx, slot ->
                                    val otherRunning = state.slots.withIndex().any { (i, s) ->
                                        i != idx && s.status == ArenaSlotStatus.RUNNING
                                    }
                                    val otherFinishedContent = state.slots.withIndex().any { (i, s) ->
                                        i != idx && s.status != ArenaSlotStatus.RUNNING && s.content.isNotBlank()
                                    }
                                    ArenaSlotPane(
                                        slot = slot,
                                        slotLabel = slotBadgeLetter(idx),
                                        isDark = isDark,
                                        isOtherSlotRunning = otherRunning,
                                        canForkOther = otherFinishedContent && !state.isRunning,
                                        scrollableBody = true,
                                        onAdopt = { onAdopt(idx) },
                                        onAdoptAndFork = { onAdoptAndFork(idx) },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        } else {
                            // 竖屏 < 840dp：双 Tab 紧凑切换
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    state.slots.forEachIndexed { idx, slot ->
                                        ArenaTabChip(
                                            slot = slot,
                                            slotLabel = slotBadgeLetter(idx),
                                            selected = idx == safeSelected,
                                            isDark = isDark,
                                            onClick = { selectedTab = idx },
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                }
                                val activeSlot = state.slots[safeSelected]
                                val otherRunning = state.slots.withIndex().any { (i, s) ->
                                    i != safeSelected && s.status == ArenaSlotStatus.RUNNING
                                }
                                val otherFinishedContent = state.slots.withIndex().any { (i, s) ->
                                    i != safeSelected && s.status != ArenaSlotStatus.RUNNING && s.content.isNotBlank()
                                }
                                ArenaSlotPane(
                                    slot = activeSlot,
                                    slotLabel = slotBadgeLetter(safeSelected),
                                    isDark = isDark,
                                    isOtherSlotRunning = otherRunning,
                                    canForkOther = otherFinishedContent && !state.isRunning,
                                    scrollableBody = false,
                                    onAdopt = { onAdopt(safeSelected) },
                                    onAdoptAndFork = { onAdoptAndFork(safeSelected) },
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
private fun ArenaTabChip(
    slot: ArenaSlotResult,
    slotLabel: String,
    selected: Boolean,
    isDark: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val bg = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val fg = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
    }
    val timingStr = formatArenaDurationShort(slot)

    Surface(
        color = bg,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            StatusDot(status = slot.status, isDark = isDark)
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "$slotLabel · ${shortModelName(slot.modelId)}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = buildString {
                        append(statusLabel(slot.status))
                        if (timingStr.isNotEmpty()) append(" · ").append(timingStr)
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = ArenaMono,
                    color = fg.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ArenaSlotPane(
    slot: ArenaSlotResult,
    slotLabel: String,
    isDark: Boolean,
    isOtherSlotRunning: Boolean,
    canForkOther: Boolean,
    scrollableBody: Boolean,
    onAdopt: () -> Unit,
    onAdoptAndFork: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var thinkingExpanded by remember(slot.providerId, slot.modelId) { mutableStateOf(false) }

    val costUsd = remember(slot.modelId, slot.inputTokens, slot.cachedTokens, slot.outputTokens) {
        ModelPricing.estimateCostUsd(slot.modelId, slot.inputTokens, slot.cachedTokens, slot.outputTokens)
    }

    // 宽屏双栏独立滚动时：若用户在底部附近，流式输出自动追踪最新正文尾部
    val innerScrollState = rememberScrollState()
    val isSlotStreaming = slot.status == ArenaSlotStatus.RUNNING
    var autoFollow by remember(slot.providerId, slot.modelId) { mutableStateOf(true) }

    LaunchedEffect(scrollableBody, innerScrollState.isScrollInProgress, innerScrollState.value, innerScrollState.maxValue) {
        if (scrollableBody && innerScrollState.isScrollInProgress) {
            autoFollow = (innerScrollState.maxValue - innerScrollState.value) <= ARENA_AUTO_FOLLOW_THRESHOLD_PX
        }
    }
    LaunchedEffect(scrollableBody, isSlotStreaming, autoFollow, slot.content.length, slot.thinking.length, innerScrollState.maxValue) {
        if (scrollableBody && isSlotStreaming && autoFollow && innerScrollState.maxValue > 0) {
            innerScrollState.scrollTo(innerScrollState.maxValue)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 模型标题栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModelLogo(model = slot.modelId, size = 24.dp)
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = "$slotLabel · ${shortModelName(slot.modelId)}",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        StatusDot(status = slot.status, isDark = isDark)
                    }
                    if (slot.providerName.isNotBlank()) {
                        Text(
                            text = slot.providerName,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 指标徽章行（TTFT / tok/s / Tokens / 费用）
            val statsBadges = remember(slot, costUsd) { buildSlotStatBadges(slot, costUsd) }
            if (statsBadges.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    statsBadges.forEach { badge ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = ArenaMono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

            // 正文与可折叠思考区（双栏并排时独立滚动并自动跟随流式尾部，竖屏自然展开）
            val bodyModifier = if (scrollableBody) {
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 120.dp, max = 460.dp)
                    .verticalScroll(innerScrollState)
            } else {
                Modifier.fillMaxWidth()
            }

            Column(
                modifier = bodyModifier,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // 可折叠思考块
                if (slot.thinking.isNotBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { thinkingExpanded = !thinkingExpanded }
                                    .padding(horizontal = 10.dp, vertical = 7.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (isSlotStreaming && slot.content.isBlank()) {
                                        "思考中…（${slot.thinking.length} 字）"
                                    } else {
                                        "思考过程（${slot.thinking.length} 字）"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f),
                                )
                                Icon(
                                    imageVector = if (thinkingExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                                    contentDescription = if (thinkingExpanded) "收起思考" else "展开思考",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            if (thinkingExpanded) {
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                                Text(
                                    text = slot.thinking,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                )
                            }
                        }
                    }
                }

                // 回复正文 / 等待占位 / 错误条
                when {
                    slot.content.isNotBlank() -> {
                        MixedMarkdownLatex(
                            text = slot.content,
                            textColor = MaterialTheme.colorScheme.onSurface,
                            isStreaming = isSlotStreaming,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    isSlotStreaming -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 12.dp),
                        ) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = if (slot.thinking.isNotBlank()) "推理中，等待正文输出…" else "正在等待首字响应…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    slot.status == ArenaSlotStatus.STOPPED -> {
                        Text(
                            text = "已停止生成（未产生正文输出）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                    slot.status == ArenaSlotStatus.DONE -> {
                        Text(
                            text = "（模型返回空回复）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                    }
                }

                if (slot.status == ArenaSlotStatus.ERROR && !slot.error.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.ErrorOutline,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(top = 1.dp).size(16.dp),
                            )
                            Text(
                                text = slot.error,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            // 采纳操作按钮栏（对端仍在生成时禁用「采纳并分支保留另一条」，避免静默截断对端内容）
            val canAdopt = !isSlotStreaming && slot.content.isNotBlank()
            if (canAdopt) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Button(
                        onClick = onAdopt,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Check,
                            contentDescription = null,
                            modifier = Modifier.size(15.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("采纳此回复", style = MaterialTheme.typography.labelMedium)
                    }
                    if (isOtherSlotRunning) {
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("另一模型生成中…", style = MaterialTheme.typography.labelMedium)
                        }
                    } else if (canForkOther) {
                        OutlinedButton(
                            onClick = onAdoptAndFork,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("采纳并分支保留另一条", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusDot(status: ArenaSlotStatus, isDark: Boolean) {
    val color = when (status) {
        ArenaSlotStatus.RUNNING -> MaterialTheme.colorScheme.primary
        ArenaSlotStatus.DONE -> if (isDark) Color(0xFF34D399) else Color(0xFF059669)
        ArenaSlotStatus.ERROR -> MaterialTheme.colorScheme.error
        ArenaSlotStatus.STOPPED -> if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
        ArenaSlotStatus.IDLE -> MaterialTheme.colorScheme.outline
    }
    Box(
        modifier = Modifier
            .size(8.dp)
            .clip(CircleShape)
            .background(color),
    )
}

private fun slotBadgeLetter(index: Int): String = when (index) {
    0 -> "A"
    1 -> "B"
    else -> "#${index + 1}"
}

private fun shortModelName(modelId: String): String =
    modelId.substringAfterLast('/').ifBlank { modelId }

private fun statusLabel(status: ArenaSlotStatus): String = when (status) {
    ArenaSlotStatus.IDLE -> "就绪"
    ArenaSlotStatus.RUNNING -> "生成中"
    ArenaSlotStatus.DONE -> "完成"
    ArenaSlotStatus.ERROR -> "失败"
    ArenaSlotStatus.STOPPED -> "已停止"
}

private fun formatArenaDurationShort(slot: ArenaSlotResult): String {
    val ms = when {
        slot.totalMs > 0L -> slot.totalMs
        slot.firstTokenMs > 0L -> slot.firstTokenMs
        else -> 0L
    }
    if (ms <= 0L) return ""
    return String.format(Locale.US, "%.1fs", ms / 1000.0)
}

private fun buildSlotStatBadges(slot: ArenaSlotResult, costUsd: Double): List<String> = buildList {
    if (slot.firstTokenMs > 0L) {
        add("首包 ${String.format(Locale.US, "%.1fs", slot.firstTokenMs / 1000.0)}")
    }
    val genMs = (slot.totalMs - slot.firstTokenMs).coerceAtLeast(100L)
    if (slot.outputTokens > 0L && slot.totalMs > 0L) {
        val tokPerSec = (slot.outputTokens * 1000.0) / genMs.toDouble()
        if (tokPerSec.isFinite() && tokPerSec >= 0.5) {
            add("⚡ ${tokPerSec.toInt().coerceAtLeast(1)} tok/s")
        }
    }
    if (slot.inputTokens > 0L || slot.outputTokens > 0L) {
        val inStr = formatCompactTokens(slot.inputTokens)
        val outStr = formatCompactTokens(slot.outputTokens)
        add("↑$inStr ↓$outStr")
    }
    if (costUsd > 0.0) {
        add(ModelPricing.formatCost(costUsd))
    }
}

private fun formatCompactTokens(n: Long): String = when {
    n >= 1_000_000L -> String.format(Locale.US, "%.2fM", n / 1_000_000.0)
    n >= 1_000L -> String.format(Locale.US, "%.1fk", n / 1_000.0)
    else -> n.coerceAtLeast(0L).toString()
}
