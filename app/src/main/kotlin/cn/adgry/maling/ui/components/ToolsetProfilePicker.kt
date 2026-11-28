package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.agent.ToolsetProfile
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles

private val ProfileMono = FontFamily.Monospace

/**
 * W8-1 可复用工具配置方案选择器（高对比 Light / Dark / AMOLED / 墨岩主题安全）：
 * - `compact = true`：`FlowRow` 紧凑芯片组，适合嵌入 `ContextInspectorSheet` 与会话参数抽屉，实时提示省下多少 Schema Token；
 * - `compact = false`：详细说明卡片列表，适合 `SettingsScreen` `ToolsPermPage` 顶部一键切换。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ToolsetProfilePicker(
    selectedProfileId: String,
    currentToolCount: Int,
    onSelectProfile: (ToolsetProfileId) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = true,
    allowInheritOption: Boolean = false,
    onSelectInherit: (() -> Unit)? = null,
) {
    val activeId = ToolsetProfileId.fromId(selectedProfileId)

    if (compact) {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (allowInheritOption && onSelectInherit != null) {
                    FilterChip(
                        selected = activeId == null,
                        onClick = onSelectInherit,
                        label = {
                            Text(
                                text = "跟随全局",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        },
                    )
                }
                ToolsetProfiles.all.forEach { profile ->
                    val isSelected = activeId == profile.id
                    val savedTok = if (!isSelected) {
                        ToolsetProfiles.estimateSavedTokens(currentToolCount, profile.id)
                    } else {
                        0L
                    }
                    val savedTag = ToolsetProfiles.formatSavedBadge(savedTok)
                    val chipText = buildString {
                        append(profile.id.label)
                        append(" · ")
                        append(profile.toolCount)
                        if (savedTag.isNotEmpty() && profile.id == ToolsetProfileId.CHAT_ONLY) {
                            append(" (").append(savedTag).append(')')
                        }
                    }
                    FilterChip(
                        selected = isSelected,
                        onClick = { onSelectProfile(profile.id) },
                        leadingIcon = if (isSelected) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                            }
                        } else {
                            null
                        },
                        label = {
                            Text(
                                text = chipText,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                    )
                }
            }

            // 当前所选方案的一行简明说明与估算占用
            val activeProfile = activeId?.let { ToolsetProfiles.of(it) }
            val hintText = when {
                activeProfile != null -> {
                    val schemaStr = ContextBudgetAnalyzer.formatTokenCount(activeProfile.estimatedSchemaTokens)
                    val extCount = (currentToolCount - activeProfile.toolCount).coerceAtLeast(0)
                    if (activeProfile.allowExternalTools && extCount > 0) {
                        "${activeProfile.id.subtitle}（${activeProfile.toolCount} 内置 + $extCount 外部工具 · 约 $schemaStr+ tok）"
                    } else {
                        "${activeProfile.id.subtitle}（${activeProfile.toolCount} 内置工具 · 约 $schemaStr tok）"
                    }
                }
                else -> "当前使用全局自定义工具集（共 $currentToolCount 个工具）"
            }
            Text(
                text = hintText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    } else {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ToolsetProfiles.all.forEach { profile ->
                DetailedToolsetProfileCard(
                    profile = profile,
                    selected = activeId == profile.id,
                    currentToolCount = currentToolCount,
                    onClick = { onSelectProfile(profile.id) },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DetailedToolsetProfileCard(
    profile: ToolsetProfile,
    selected: Boolean,
    currentToolCount: Int,
    onClick: () -> Unit,
) {
    val containerColor = if (selected) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val titleColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        MaterialTheme.colorScheme.onSurface
    }
    val subColor = if (selected) {
        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.80f)
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = if (selected) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)
    }
    val badgeBg = if (selected) {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }

    val savedTok = if (!selected) ToolsetProfiles.estimateSavedTokens(currentToolCount, profile.id) else 0L
    val savedBadge = ToolsetProfiles.formatSavedBadge(savedTok)
    val schemaStr = ContextBudgetAnalyzer.formatTokenCount(profile.estimatedSchemaTokens)

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, borderColor),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = profile.id.label,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = titleColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Surface(
                        color = badgeBg,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "${profile.toolCount} 工具 · ~$schemaStr tok",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = ProfileMono,
                            color = titleColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                Text(
                    text = profile.id.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = subColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (selected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "已启用",
                    tint = titleColor,
                    modifier = Modifier.size(20.dp),
                )
            } else if (savedBadge.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = RoundedCornerShape(8.dp),
                ) {
                    Text(
                        text = savedBadge,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = ProfileMono,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                    )
                }
            }
        }
    }
}
