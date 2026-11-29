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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.agent.ContextBudgetReport
import cn.adgry.maling.agent.ContextSlice
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import java.util.Locale
import kotlin.math.roundToInt

private const val RATIO_WARN_THRESHOLD = 0.70f
private const val RATIO_CRITICAL_THRESHOLD = 0.88f

/**
 * W4-3 交互式上下文占用分析抽屉（Material 3 高对比 Light / Dark / AMOLED 适配）：
 * - 头部展示总占用 `XX.Xk / 1048k (X%)` 与健康状态徽章（正常 / >70% 警告 / >88% 临近上限）；
 * - 展示整体窗口水位条 + 多段堆叠构成条（系统提示、长期记忆、工具定义、固定文件、历史摘要、对话历史）；
 * - 逐项列出各切片 Token 数与占比，并在命中前缀缓存时说明缓存节省；
 * - 提供一键压缩、开启/恢复上下文分割线、管理记忆库与精简工具集快捷入口。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ContextInspectorSheet(
    report: ContextBudgetReport,
    session: ChatSession,
    onCompactNow: () -> Unit,
    onInsertBoundary: () -> Unit,
    onClearBoundary: () -> Unit,
    onOpenMemoryVault: () -> Unit,
    onOpenToolsSettings: () -> Unit,
    onDismiss: () -> Unit,
    pinnedWorkspaceFiles: List<String> = emptyList(),
    onAddPinnedFile: (() -> Unit)? = null,
    onRemovePinnedFile: ((String) -> Unit)? = null,
    onSelectToolProfile: ((String) -> Unit)? = null,
) {
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val statusPalette = resolveUsageStatusPalette(report.usageRatio, isDark)
    val usedStr = ContextBudgetAnalyzer.formatTokenCount(report.totalTokens)
    val capStr = ContextBudgetAnalyzer.formatWindowCap(report.maxContextTokens)
    val pctStr = formatUsagePercent(report.usageRatio)

    val hasActiveBoundary = !session.contextBoundaryMsgId.isNullOrBlank() &&
        session.messages.any { it.id == session.contextBoundaryMsgId }
    val hasConversationMessages = session.messages.any { it.role != "system" }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // 1. 标题与占用状态徽章
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "上下文占用",
                    style = MaterialTheme.typography.titleLarge,
                    fontFamily = LocalEditorialFontFamily.current,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    color = statusPalette.container,
                    shape = RoundedCornerShape(50),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        if (report.usageRatio > RATIO_WARN_THRESHOLD) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = statusPalette.onContainer,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                        Text(
                            text = statusPalette.label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusPalette.onContainer,
                        )
                    }
                }
            }

            // 2. 总量指标与整体水位 + 多段堆叠构成条
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "$usedStr / $capStr ($pctStr)",
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = LocalCodeFontFamily.current,
                            fontWeight = FontWeight.Bold,
                            color = statusPalette.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = "有效消息 ${report.activeMessageCount} 条",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    // 窗口总水位条（按 maxContextTokens 比例）
                    val clampedRatio = report.usageRatio.coerceIn(0f, 1f)
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    ) {
                        if (clampedRatio > 0f) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(clampedRatio.coerceAtLeast(0.015f))
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(3.dp))
                                    .background(statusPalette.accent),
                            )
                        }
                    }

                    // 多段构成堆叠条（按各切片在当前已用 Token 中的占比）
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "构成分布",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = "已启用 ${report.enabledToolCount} 个工具",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        StackedContextBar(
                            slices = report.slices,
                            totalTokens = report.totalTokens,
                            isDark = isDark,
                        )
                    }

                    // W6-4 单条消息钉选/排除统计徽章
                    if (report.pinnedMessageCount > 0 || report.excludedMessageCount > 0) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (report.pinnedMessageCount > 0) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.6f else 0.8f),
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.PushPin,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "已钉选 ${report.pinnedMessageCount} 条（压缩保留）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                }
                            }
                            if (report.excludedMessageCount > 0) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Block,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(12.dp),
                                        )
                                        Text(
                                            text = "已排除 ${report.excludedMessageCount} 条（不发给模型）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2.5 W6-4 固定工作区文件芯片区（+ 添加文件 / × 移除）
            if (pinnedWorkspaceFiles.isNotEmpty() || onAddPinnedFile != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PushPin,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "固定工作区文件",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            if (pinnedWorkspaceFiles.isNotEmpty()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = RoundedCornerShape(50),
                                ) {
                                    Text(
                                        text = "${pinnedWorkspaceFiles.size} 个",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                    )
                                }
                            }
                            if (onAddPinnedFile != null) {
                                TextButton(onClick = onAddPinnedFile) {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    Spacer(Modifier.width(3.dp))
                                    Text("添加文件", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                        if (pinnedWorkspaceFiles.isEmpty()) {
                            Text(
                                text = "暂未固定文件。固定工作区代码或文档后，每轮对话自动注入最新内容（上限 64 KB）。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                pinnedWorkspaceFiles.forEach { rel ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.62f else 0.85f),
                                        shape = RoundedCornerShape(10.dp),
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Description,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = rel,
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = LocalCodeFontFamily.current,
                                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier
                                                    .weight(1f, fill = false)
                                                    .widthIn(max = 220.dp),
                                            )
                                            if (onRemovePinnedFile != null) {
                                                Box(
                                                    contentAlignment = Alignment.Center,
                                                    modifier = Modifier
                                                        .size(36.dp)
                                                        .clip(CircleShape)
                                                        .clickable { onRemovePinnedFile(rel) },
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Filled.Close,
                                                        contentDescription = "移除固定 $rel",
                                                        tint = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.85f),
                                                        modifier = Modifier.size(14.dp),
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

            // 2.6 W8-1 会话工具配置方案快捷切换（一键瘦身工具 Schema Token）
            if (onSelectToolProfile != null) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Build,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = "会话工具方案",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = "${report.enabledToolCount} 个工具",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = LocalCodeFontFamily.current,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        ToolsetProfilePicker(
                            selectedProfileId = session.toolProfile,
                            currentToolCount = report.enabledToolCount,
                            onSelectProfile = { onSelectToolProfile(it.id) },
                            compact = true,
                            allowInheritOption = true,
                            onSelectInherit = { onSelectToolProfile("") },
                        )
                    }
                }
            }

            // 3. 分项图例明细表
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (report.slices.isEmpty()) {
                    Text(
                        text = "当前上下文暂无内容占用",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 16.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        report.slices.forEachIndexed { index, slice ->
                            SliceLegendRow(
                                slice = slice,
                                totalTokens = report.totalTokens,
                                subtitle = sliceSubtitle(slice.colorKey, report),
                                dotColor = sliceColor(slice.colorKey, isDark),
                            )
                            if (index < report.slices.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                )
                            }
                        }
                    }
                }
            }

            // 4. 分割线已隔离提示（若有旧消息被隐藏）
            if (report.hiddenBeforeBoundaryCount > 0) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = if (isDark) 0.55f else 0.75f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "上下文分割线之前已有 ${report.hiddenBeforeBoundaryCount} 条旧消息不计入请求，点击下方「恢复完整上下文」可随时撤销。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            // 5. 上轮提示词缓存命中节省说明
            if (report.cachedTokensLastTurn > 0L) {
                val cachedStr = ContextBudgetAnalyzer.formatTokenCount(report.cachedTokensLastTurn)
                val cacheShare = if (report.totalTokens > 0L) {
                    ((report.cachedTokensLastTurn * 100.0) / report.totalTokens.toDouble())
                        .roundToInt()
                        .coerceIn(1, 99)
                } else {
                    0
                }
                val cacheHeadline = if (cacheShare > 0) {
                    "上轮命中服务端缓存 $cachedStr tokens（约覆盖当前上下文 $cacheShare%）"
                } else {
                    "上轮命中服务端缓存 $cachedStr tokens"
                }
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = if (isDark) 0.55f else 0.72f),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(top = 1.dp).size(16.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = cacheHeadline,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Text(
                                text = "前缀缓存命中可显著降低首字延迟与输入计费；保持系统提示词和已启用工具稳定有助于持续命中。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.9f),
                            )
                        }
                    }
                }
            }

            // 6. 工具定义较多时的瘦身提示
            val toolSliceTokens = report.slices
                .firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS }
                ?.tokens ?: 0L
            if (report.enabledToolCount >= 30 && toolSliceTokens > 0L) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "当前 ${report.enabledToolCount} 个工具定义约占 ${ContextBudgetAnalyzer.formatTokenCount(toolSliceTokens)} tokens，关闭不常用工具可立即腾出预算。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            HorizontalDivider()

            // 7. 快捷优化操作 Chips
            Text(
                text = "快捷优化",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                ClaudeFilterChip(
                    selected = false,
                    onClick = onCompactNow,
                    enabled = hasConversationMessages,
                    label = "立即压缩摘要",
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                if (hasActiveBoundary) {
                    ClaudeFilterChip(
                        selected = false,
                        onClick = onClearBoundary,
                        label = "恢复完整上下文",
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                } else {
                    ClaudeFilterChip(
                        selected = false,
                        onClick = onInsertBoundary,
                        enabled = hasConversationMessages,
                        label = "开启新上下文",
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.History,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        },
                    )
                }
                ClaudeFilterChip(
                    selected = false,
                    onClick = onOpenMemoryVault,
                    label = "管理记忆库",
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Psychology,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
                ClaudeFilterChip(
                    selected = false,
                    onClick = onOpenToolsSettings,
                    label = "精简工具集",
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Build,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun StackedContextBar(
    slices: List<ContextSlice>,
    totalTokens: Long,
    isDark: Boolean,
) {
    val nonZero = slices.filter { it.tokens > 0L }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(14.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
    ) {
        if (nonZero.isNotEmpty() && totalTokens > 0L) {
            Row(
                modifier = Modifier.fillMaxWidth().fillMaxHeight(),
                horizontalArrangement = Arrangement.spacedBy(1.5.dp),
            ) {
                nonZero.forEach { slice ->
                    val share = (slice.tokens.toFloat() / totalTokens.toFloat()).coerceAtLeast(0.025f)
                    Box(
                        modifier = Modifier
                            .weight(share)
                            .fillMaxHeight()
                            .background(sliceColor(slice.colorKey, isDark)),
                    )
                }
            }
        }
    }
}

@Composable
private fun SliceLegendRow(
    slice: ContextSlice,
    totalTokens: Long,
    subtitle: String?,
    dotColor: Color,
) {
    val sharePct = if (totalTokens > 0L) {
        ((slice.tokens * 100.0) / totalTokens.toDouble()).roundToInt().coerceIn(0, 100)
    } else {
        0
    }
    val pctLabel = if (slice.tokens > 0L && sharePct == 0) "<1%" else "$sharePct%"

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(dotColor),
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = slice.label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = ContextBudgetAnalyzer.formatTokenCount(slice.tokens),
            style = MaterialTheme.typography.labelLarge,
            fontFamily = LocalCodeFontFamily.current,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.width(8.dp))
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerHighest,
            shape = RoundedCornerShape(6.dp),
        ) {
            Text(
                text = pctLabel,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = LocalCodeFontFamily.current,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
}

private data class UsageStatusPalette(
    val label: String,
    val accent: Color,
    val container: Color,
    val onContainer: Color,
)

@Composable
private fun resolveUsageStatusPalette(usageRatio: Float, isDark: Boolean): UsageStatusPalette = when {
    usageRatio > RATIO_CRITICAL_THRESHOLD -> UsageStatusPalette(
        label = "接近上限",
        accent = MaterialTheme.colorScheme.error,
        container = MaterialTheme.colorScheme.errorContainer,
        onContainer = MaterialTheme.colorScheme.onErrorContainer,
    )
    usageRatio > RATIO_WARN_THRESHOLD -> UsageStatusPalette(
        label = "占用偏高",
        accent = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309),
        container = if (isDark) Color(0xFF3B2706) else Color(0xFFFEF3C7),
        onContainer = if (isDark) Color(0xFFFDE68A) else Color(0xFF78350F),
    )
    else -> UsageStatusPalette(
        label = "状态充裕",
        accent = MaterialTheme.colorScheme.primary,
        container = MaterialTheme.colorScheme.primaryContainer,
        onContainer = MaterialTheme.colorScheme.onPrimaryContainer,
    )
}

@Composable
private fun sliceColor(colorKey: String, isDark: Boolean): Color = when (colorKey) {
    ContextBudgetAnalyzer.KEY_SYSTEM -> if (isDark) Color(0xFF818CF8) else Color(0xFF4F46E5)
    ContextBudgetAnalyzer.KEY_MEMORY -> if (isDark) Color(0xFF2DD4BF) else Color(0xFF0D9488)
    ContextBudgetAnalyzer.KEY_TOOLS -> if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)
    ContextBudgetAnalyzer.KEY_PINNED -> if (isDark) Color(0xFFF472B6) else Color(0xFFDB2777)
    ContextBudgetAnalyzer.KEY_SUMMARY -> if (isDark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
    ContextBudgetAnalyzer.KEY_HISTORY -> if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
    else -> MaterialTheme.colorScheme.outline
}

private fun sliceSubtitle(colorKey: String, report: ContextBudgetReport): String? = when (colorKey) {
    ContextBudgetAnalyzer.KEY_SYSTEM -> "角色设定、基础规则与技能索引"
    ContextBudgetAnalyzer.KEY_MEMORY -> "自动注入的长期记忆"
    ContextBudgetAnalyzer.KEY_TOOLS -> "${report.enabledToolCount} 个已启用工具 Schema"
    ContextBudgetAnalyzer.KEY_PINNED -> "已固定的工作区上下文文件"
    ContextBudgetAnalyzer.KEY_SUMMARY -> "历史压缩摘要（自动注入）"
    ContextBudgetAnalyzer.KEY_HISTORY -> "${report.activeMessageCount} 条有效对话与工具消息"
    else -> null
}

private fun formatUsagePercent(ratio: Float): String = when {
    ratio <= 0f -> "0%"
    ratio < 0.001f -> "<0.1%"
    ratio < 0.10f -> String.format(Locale.US, "%.1f%%", ratio * 100f)
    else -> "${(ratio * 100f).roundToInt()}%"
}
