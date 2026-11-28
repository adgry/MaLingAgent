package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.util.Haptics

/**
 * Wave 10 消息多版本切换紧凑胶囊（`< 2 / 3 · model >`）。
 *
 * - 当 `totalCount <= 1` 时自动隐藏；
 * - 触控目标 `>= 36dp`，切换附带轻量 `Haptics.tick` 触觉反馈，并支持可选的“删除当前版本”二次确认弹窗。
 */
@Composable
fun MessageVersionBar(
    currentIndex: Int,
    totalCount: Int,
    modelLabel: String,
    enabled: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onDeleteVersion: (() -> Unit)? = null,
    onCompareVersions: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    if (totalCount <= 1) return

    val view = LocalView.current
    val safeIndex = currentIndex.coerceIn(0, totalCount - 1)
    val canPrev = enabled && safeIndex > 0
    val canNext = enabled && safeIndex < totalCount - 1
    var showDeleteConfirm by remember { mutableStateOf(false) }

    Surface(
        shape = RoundedCornerShape(999.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 2.dp, vertical = 1.dp),
        ) {
            IconButton(
                onClick = {
                    Haptics.tick(view)
                    onPrev()
                },
                enabled = canPrev,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ChevronLeft,
                    contentDescription = "上一版本",
                    modifier = Modifier.size(18.dp),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .padding(horizontal = 2.dp),
            ) {
                Text(
                    text = "${safeIndex + 1} / $totalCount",
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = LocalCodeFontFamily.current,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                )
                if (modelLabel.isNotBlank()) {
                    Text(
                        text = "· ${modelLabel.trim()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .widthIn(max = 128.dp),
                    )
                }
            }

            IconButton(
                onClick = {
                    Haptics.tick(view)
                    onNext()
                },
                enabled = canNext,
                modifier = Modifier.size(32.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "下一版本",
                    modifier = Modifier.size(18.dp),
                )
            }

            if (onCompareVersions != null && totalCount >= 2) {
                IconButton(
                    onClick = {
                        Haptics.tick(view)
                        onCompareVersions()
                    },
                    enabled = enabled,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                        contentDescription = "对比版本差异",
                        tint = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            if (onDeleteVersion != null && totalCount > 1) {
                IconButton(
                    onClick = {
                        Haptics.tick(view)
                        showDeleteConfirm = true
                    },
                    enabled = enabled,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.DeleteOutline,
                        contentDescription = "删除当前版本",
                        tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }

    if (showDeleteConfirm && onDeleteVersion != null) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text("删除当前版本？") },
            text = {
                Text(
                    text = "将移除第 ${safeIndex + 1} / $totalCount 版回复，保留其余 ${totalCount - 1} 个历史版本。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        Haptics.confirm(view)
                        onDeleteVersion()
                    },
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) {
                    Text("取消")
                }
            },
        )
    }
}
