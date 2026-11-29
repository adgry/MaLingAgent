package cn.adgry.maling.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.MemoryCandidate
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics

private data class EditableMemoryDraft(
    val selected: Boolean,
    val originalKey: String,
    val key: String,
    val value: String,
    val category: String,
    val isUpdate: Boolean,
    val existingValue: String?,
    val editing: Boolean = false,
)

/**
 * Wave 32 一键 AI 长期记忆提炼与审阅底部抽屉：
 * - 加载态展示动画 `ClaudeStarburstMark` 与取消按钮；
 * - 审阅态以温暖 `ClaudeCardSurface` 展示每条候选记忆（可勾选、行内编辑键/值、`更新已有` 徽章与原值对照）；
 * - 底部 Terracotta 主按钮批量写入所选记忆。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryExtractSheet(
    isExtracting: Boolean,
    candidates: List<MemoryCandidate>,
    errorMessage: String?,
    isSaving: Boolean = false,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onSaveSelected: (List<MemoryCandidate>) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val editorialFont = LocalEditorialFontFamily.current
    val codeFont = LocalCodeFontFamily.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    val drafts = remember(candidates) {
        candidates.mapTo(mutableStateListOf()) { c ->
            EditableMemoryDraft(
                selected = true,
                originalKey = c.key,
                key = c.key,
                value = c.value,
                category = c.category.ifBlank { "通用" },
                isUpdate = c.isUpdate,
                existingValue = c.existingValue,
            )
        }
    }

    val selectedCount = drafts.count { it.selected && it.key.isNotBlank() && it.value.isNotBlank() }

    ModalBottomSheet(
        onDismissRequest = {
            if (isSaving) return@ModalBottomSheet
            if (isExtracting) onCancel()
            onDismiss()
        },
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "提取长期记忆",
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontFamily = editorialFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "审阅并勾选需要跨会话记住的事实、偏好与项目约定",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            when {
                isExtracting -> {
                    ClaudeCardSurface(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 28.dp),
                        ) {
                            ClaudeStarburstMark(size = 24.dp, animate = true)
                            Text(
                                text = "正在提炼值得记住的事实与偏好…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            OutlinedButton(
                                onClick = {
                                    Haptics.tick(view)
                                    onCancel()
                                },
                            ) {
                                Text("取消提取")
                            }
                        }
                    }
                }

                !errorMessage.isNullOrBlank() -> {
                    ClaudeCardSurface(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                        ) {
                            Text(
                                text = errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                            Row(
                                horizontalArrangement = Arrangement.End,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                OutlinedButton(
                                    onClick = {
                                        Haptics.tick(view)
                                        onRetry()
                                    },
                                ) {
                                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("重新提取")
                                }
                            }
                        }
                    }
                }

                drafts.isEmpty() -> {
                    ClaudeCardSurface(
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 20.dp, vertical = 24.dp),
                        ) {
                            Text(
                                text = "未发现新的长期记忆要点",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "可尝试在包含个人偏好、技术栈或长期约定的对话后再提取。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = {
                                    Haptics.tick(view)
                                    onRetry()
                                },
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("重试")
                            }
                        }
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 420.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(vertical = 2.dp),
                    ) {
                        itemsIndexed(drafts, key = { idx, item -> "mem-$idx-${item.originalKey}" }) { idx, item ->
                            val matchesExistingKey = item.isUpdate &&
                                item.key.trim().equals(item.originalKey.trim(), ignoreCase = true)
                            ClaudeCardSurface(
                                selected = item.selected,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .animateContentSize(),
                            ) {
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    Haptics.tick(view)
                                                    drafts[idx] = item.copy(selected = !item.selected)
                                                },
                                        ) {
                                            Icon(
                                                imageVector = if (item.selected) {
                                                    Icons.Filled.CheckCircle
                                                } else {
                                                    Icons.Outlined.RadioButtonUnchecked
                                                },
                                                contentDescription = if (item.selected) "已勾选" else "未勾选",
                                                tint = if (item.selected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                                },
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        Text(
                                            text = item.key.ifBlank { "未命名键名" },
                                            style = MaterialTheme.typography.labelLarge.copy(
                                                fontFamily = codeFont,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        ) {
                                            Text(
                                                text = item.category,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        if (matchesExistingKey) {
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                            ) {
                                                Text(
                                                    text = "更新已有",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        Box(
                                            contentAlignment = Alignment.Center,
                                            modifier = Modifier
                                                .size(28.dp)
                                                .clip(CircleShape)
                                                .clickable {
                                                    Haptics.tick(view)
                                                    drafts[idx] = item.copy(editing = !item.editing)
                                                },
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Edit,
                                                contentDescription = if (item.editing) "完成编辑" else "编辑记忆",
                                                tint = if (item.editing) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }

                                    if (item.editing) {
                                        OutlinedTextField(
                                            value = item.key,
                                            onValueChange = { drafts[idx] = item.copy(key = it) },
                                            label = { Text("记忆键名") },
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                        OutlinedTextField(
                                            value = item.value,
                                            onValueChange = { drafts[idx] = item.copy(value = it) },
                                            label = { Text("记忆内容") },
                                            minLines = 2,
                                            maxLines = 4,
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    } else {
                                        Text(
                                            text = item.value,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                                            modifier = Modifier.padding(start = 36.dp),
                                        )
                                    }

                                    if (matchesExistingKey && !item.existingValue.isNullOrBlank()) {
                                        Surface(
                                            shape = RoundedCornerShape(8.dp),
                                            color = MaterialTheme.colorScheme.surfaceContainerLowest,
                                            border = BorderStroke(
                                                0.5.dp,
                                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                            ),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(start = if (item.editing) 0.dp else 36.dp),
                                        ) {
                                            Text(
                                                text = "原记忆：${item.existingValue}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        val allSelected = drafts.isNotEmpty() && drafts.all { it.selected }
                        TextButton(
                            onClick = {
                                Haptics.tick(view)
                                val next = !allSelected
                                for (i in drafts.indices) {
                                    drafts[i] = drafts[i].copy(selected = next)
                                }
                            },
                        ) {
                            Text(if (allSelected) "清空选择" else "全选")
                        }
                        Spacer(Modifier.weight(1f))
                        Button(
                            enabled = selectedCount > 0 && !isSaving,
                            shape = RoundedCornerShape(50),
                            onClick = {
                                val chosen = drafts
                                    .filter { it.selected && it.key.isNotBlank() && it.value.isNotBlank() }
                                    .map { d ->
                                        val stillUpdates = d.isUpdate &&
                                            d.key.trim().equals(d.originalKey.trim(), ignoreCase = true)
                                        MemoryCandidate(
                                            key = d.key.trim(),
                                            value = d.value.trim(),
                                            category = d.category.trim().ifBlank { "通用" },
                                            isUpdate = stillUpdates,
                                            existingValue = if (stillUpdates) d.existingValue else null,
                                        )
                                    }
                                if (chosen.isNotEmpty()) {
                                    Haptics.confirm(view)
                                    onSaveSelected(chosen)
                                }
                            },
                        ) {
                            Text(if (isSaving) "保存中…" else "保存所选 ($selectedCount)")
                        }
                    }
                }
            }
        }
    }
}
