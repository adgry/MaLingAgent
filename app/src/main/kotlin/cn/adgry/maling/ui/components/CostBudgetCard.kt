package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.util.CostBudgetEvaluator
import cn.adgry.maling.util.CostBudgetLevel
import cn.adgry.maling.util.CostBudgetStatus
import cn.adgry.maling.util.Haptics
import cn.adgry.maling.util.ModelPricing
import java.util.Locale

private val BudgetMono = FontFamily.Monospace

private val BUDGET_QUICK_PRESETS: List<Pair<Double, String>> = listOf(
    0.0 to "关闭",
    1.0 to "$1",
    5.0 to "$5",
    10.0 to "$10",
    50.0 to "$50",
)

/**
 * W15 统计页「API 费用预算守护」卡片（高对比 Light / Dark / AMOLED）：
 * - 实时展示今日 / 本月参考消耗与预算进度条；
 * - 内置「设置预算」弹窗，提供 `$1 / $5 / $10 / $50 / 关闭` 快捷选项与严格数值校验。
 */
@Composable
fun CostBudgetCard(
    status: CostBudgetStatus,
    onUpdateBudgets: (dailyUsd: Double, monthlyUsd: Double) -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    var showEditDialog by remember { mutableStateOf(false) }

    val (badgeText, badgeBg, badgeFg) = when (status.level) {
        CostBudgetLevel.OFF -> Triple(
            "未开启",
            MaterialTheme.colorScheme.surfaceContainerHighest,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )
        CostBudgetLevel.OK -> Triple(
            "正常",
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )
        CostBudgetLevel.WARNING_80 -> Triple(
            "即将超额",
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )
        CostBudgetLevel.EXCEEDED -> Triple(
            "已超额",
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.AccountBalanceWallet,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "费用预算守护",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = badgeBg,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = badgeFg,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
                FilledTonalButton(
                    onClick = {
                        Haptics.tick(view)
                        showEditDialog = true
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("设置预算", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }

            BudgetMeterRow(
                label = "今日消耗",
                spentUsd = status.dailySpentUsd,
                limitUsd = status.dailyLimitUsd,
                ratio = status.dailyRatio,
            )

            BudgetMeterRow(
                label = "本月消耗",
                spentUsd = status.monthlySpentUsd,
                limitUsd = status.monthlyLimitUsd,
                ratio = status.monthlyRatio,
            )

            Text(
                text = "软提醒机制：达到 80% / 100% 时仅温和提示，不会阻断正常对话。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showEditDialog) {
        CostBudgetEditDialog(
            initialDailyUsd = status.dailyLimitUsd,
            initialMonthlyUsd = status.monthlyLimitUsd,
            onSave = { daily, monthly ->
                Haptics.confirm(view)
                onUpdateBudgets(daily, monthly)
                showEditDialog = false
            },
            onDismiss = { showEditDialog = false },
        )
    }
}

/**
 * W15 聊天页紧凑可关闭预算软预警横幅（80% / 100% 触发，点击可查看统计明细或今日忽略）。
 */
@Composable
fun CostBudgetAlertBanner(
    status: CostBudgetStatus,
    onOpenStats: () -> Unit,
    onDismissToday: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isExceeded = status.level == CostBudgetLevel.EXCEEDED
    val containerColor = if (isExceeded) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.tertiaryContainer
    }
    val contentColor = if (isExceeded) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onTertiaryContainer
    }
    val borderColor = if (isExceeded) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.tertiary.copy(alpha = 0.42f)
    }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        border = BorderStroke(0.8.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = status.summaryText,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = contentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onOpenStats,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "明细",
                    style = MaterialTheme.typography.labelMedium,
                    color = contentColor,
                    maxLines = 1,
                    softWrap = false,
                )
            }
            IconButton(
                onClick = onDismissToday,
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "今日忽略",
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
}

@Composable
private fun BudgetMeterRow(
    label: String,
    spentUsd: Double,
    limitUsd: Double,
    ratio: Float,
) {
    val isExceeded = limitUsd > 0.0 && spentUsd >= limitUsd
    val barColor = when {
        limitUsd <= 0.0 -> MaterialTheme.colorScheme.outline
        isExceeded -> MaterialTheme.colorScheme.error
        ratio >= CostBudgetEvaluator.WARNING_THRESHOLD_RATIO -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }
    val valueText = if (limitUsd > 0.0) {
        val pct = if (isExceeded) {
            (ratio * 100f).toInt().coerceAtLeast(100)
        } else {
            (ratio * 100f).toInt().coerceIn(0, 99)
        }
        "${ModelPricing.formatCost(spentUsd)} / ${ModelPricing.formatCost(limitUsd)} ($pct%)"
    } else {
        "${ModelPricing.formatCost(spentUsd)} · 未设上限"
    }

    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = valueText,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = BudgetMono,
                fontWeight = FontWeight.SemiBold,
                color = if (isExceeded) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                },
                maxLines = 1,
                softWrap = false,
            )
        }
        LinearProgressIndicator(
            progress = { if (limitUsd > 0.0) ratio.coerceIn(0f, 1f) else 0f },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = barColor,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CostBudgetEditDialog(
    initialDailyUsd: Double,
    initialMonthlyUsd: Double,
    onSave: (dailyUsd: Double, monthlyUsd: Double) -> Unit,
    onDismiss: () -> Unit,
) {
    var dailyText by remember { mutableStateOf(formatBudgetInput(initialDailyUsd)) }
    var monthlyText by remember { mutableStateOf(formatBudgetInput(initialMonthlyUsd)) }
    var dailyError by remember { mutableStateOf<String?>(null) }
    var monthlyError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("设置 API 参考费用预算") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "输入美元金额（0 或留空表示关闭预警）。达到 80% 与 100% 时将在聊天页展示可忽略的温和提醒。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = "每日预算上限 (USD)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = dailyText,
                    onValueChange = {
                        dailyText = it.take(16)
                        dailyError = null
                    },
                    prefix = { Text("$") },
                    placeholder = { Text("0 = 关闭") },
                    singleLine = true,
                    isError = dailyError != null,
                    supportingText = dailyError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val currentDaily = CostBudgetEvaluator.sanitizeBudgetUsd(dailyText)
                    BUDGET_QUICK_PRESETS.forEach { (usd, label) ->
                        FilterChip(
                            selected = currentDaily != null && kotlin.math.abs(currentDaily - usd) < 1e-6,
                            onClick = {
                                dailyText = formatBudgetInput(usd)
                                dailyError = null
                            },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                        )
                    }
                }

                Text(
                    text = "每月预算上限 (USD)",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
                OutlinedTextField(
                    value = monthlyText,
                    onValueChange = {
                        monthlyText = it.take(16)
                        monthlyError = null
                    },
                    prefix = { Text("$") },
                    placeholder = { Text("0 = 关闭") },
                    singleLine = true,
                    isError = monthlyError != null,
                    supportingText = monthlyError?.let { err -> { Text(err) } },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val currentMonthly = CostBudgetEvaluator.sanitizeBudgetUsd(monthlyText)
                    BUDGET_QUICK_PRESETS.forEach { (usd, label) ->
                        FilterChip(
                            selected = currentMonthly != null && kotlin.math.abs(currentMonthly - usd) < 1e-6,
                            onClick = {
                                monthlyText = formatBudgetInput(usd)
                                monthlyError = null
                            },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val parsedDaily = CostBudgetEvaluator.sanitizeBudgetUsd(dailyText)
                    val parsedMonthly = CostBudgetEvaluator.sanitizeBudgetUsd(monthlyText)
                    dailyError = if (parsedDaily == null) {
                        "请输入 0 至 ${CostBudgetEvaluator.MAX_BUDGET_USD.toInt()} 之间的合法数字"
                    } else null
                    monthlyError = if (parsedMonthly == null) {
                        "请输入 0 至 ${CostBudgetEvaluator.MAX_BUDGET_USD.toInt()} 之间的合法数字"
                    } else null
                    if (parsedDaily != null && parsedMonthly != null) {
                        onSave(parsedDaily, parsedMonthly)
                    }
                },
            ) {
                Text("保存预算")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

internal fun formatBudgetInput(usd: Double): String {
    if (!usd.isFinite() || usd <= 0.0) return ""
    return if (usd == usd.toLong().toDouble()) {
        usd.toLong().toString()
    } else {
        String.format(Locale.US, "%.4f", usd).trimEnd('0').trimEnd('.')
    }
}
