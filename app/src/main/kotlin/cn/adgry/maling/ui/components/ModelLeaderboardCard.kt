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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.util.LeaderboardReport
import cn.adgry.maling.util.LeaderboardSort
import cn.adgry.maling.util.ModelLeaderboardAnalyzer
import cn.adgry.maling.util.ModelPerfStats
import cn.adgry.maling.util.ModelPricing

/**
 * Wave 8A 模型性能排行榜卡片：
 * - 支持按 综合 / 速度 / 首包 / 缓存 / 费用 5 维排序；
 * - 展示品牌 Logo、多模型优胜徽章（⚡ 最快首包 / 🚀 最高吞吐 / 💎 最高缓存）、核心指标行与比例柱；
 * - 全程使用 Material 3 语义容器色，确保浅色 / 深色 / AMOLED 模式下对比度清晰可读。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelLeaderboardCard(
    report: LeaderboardReport,
    sortBy: LeaderboardSort,
    onSortChange: (LeaderboardSort) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayModels = remember(report.models, sortBy) {
        if (report.sortBy == sortBy) report.models else ModelLeaderboardAnalyzer.sortModels(report.models, sortBy)
    }

    Card(modifier = modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // Title + aggregate summary
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = "模型性能榜",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
                if (displayModels.isNotEmpty()) {
                    Text(
                        text = "${displayModels.size} 模型 · ${report.totalRequests} 次",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = LocalCodeFontFamily.current,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Horizontal sort chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                LeaderboardSort.entries.forEach { mode ->
                    FilterChip(
                        selected = sortBy == mode,
                        onClick = { onSortChange(mode) },
                        label = {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                            )
                        },
                    )
                }
            }

            if (displayModels.isEmpty()) {
                LeaderboardEmptyState()
            } else {
                val maxTokens = displayModels.maxOfOrNull { it.totalTokens }?.coerceAtLeast(1L) ?: 1L
                val maxSpeed = displayModels.maxOfOrNull { it.avgTokPerSec }?.takeIf { it > 0.0 } ?: 1.0
                val minTtft = displayModels.filter { it.p50TtftMs > 0L }.minOfOrNull { it.p50TtftMs } ?: 0L
                val maxCost = displayModels.maxOfOrNull { it.estimatedCostUsd }?.takeIf { it > 0.0 } ?: 1.0

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    displayModels.forEachIndexed { index, stat ->
                        if (index > 0) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
                        }
                        val barFraction = computeBarFraction(
                            stat = stat,
                            sortBy = sortBy,
                            maxTokens = maxTokens,
                            maxSpeed = maxSpeed,
                            minTtft = minTtft,
                            maxCost = maxCost,
                        )
                        ModelLeaderboardRow(
                            rank = index + 1,
                            stat = stat,
                            sortBy = sortBy,
                            barFraction = barFraction,
                            isFastestTtft = report.fastestTtftModel == stat.model,
                            isHighestSpeed = report.highestSpeedModel == stat.model,
                            isBestCache = report.bestCacheModel == stat.model,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LeaderboardEmptyState() {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 20.dp, horizontal = 12.dp),
    ) {
        Icon(
            imageVector = Icons.Filled.Speed,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(32.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "当前时间段暂无模型性能记录",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(4.dp))
        Text(
            text = "发起对话后将自动汇总首包延迟、吞吐速度、缓存命中率与估算费用",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelLeaderboardRow(
    rank: Int,
    stat: ModelPerfStats,
    sortBy: LeaderboardSort,
    barFraction: Float,
    isFastestTtft: Boolean,
    isHighestSpeed: Boolean,
    isBestCache: Boolean,
) {
    val primaryMetric = remember(stat, sortBy) {
        when (sortBy) {
            LeaderboardSort.USAGE -> "${ModelLeaderboardAnalyzer.formatCompactTokens(stat.totalTokens)} · ${stat.requests}次"
            LeaderboardSort.SPEED -> ModelLeaderboardAnalyzer.formatSpeed(stat.avgTokPerSec)
            LeaderboardSort.TTFT -> "首包 ${ModelLeaderboardAnalyzer.formatTtft(stat.p50TtftMs)}"
            LeaderboardSort.CACHE -> "缓存 ${stat.cacheHitPct}%"
            LeaderboardSort.COST -> ModelPricing.formatCost(stat.estimatedCostUsd)
        }
    }
    val metricLine = remember(stat) { buildMetricDetailLine(stat) }

    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth(),
    ) {
        // Rank badge + brand logo
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(34.dp),
        ) {
            ModelLogo(model = stat.model, size = 28.dp)
            Spacer(Modifier.height(3.dp))
            Text(
                text = "#$rank",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = LocalCodeFontFamily.current,
                fontWeight = if (rank == 1) FontWeight.Bold else FontWeight.Medium,
                color = if (rank == 1) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        Spacer(Modifier.width(10.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            // Model name + active sort KPI
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stat.model.substringAfterLast('/'),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = LocalCodeFontFamily.current,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = primaryMetric,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = LocalCodeFontFamily.current,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                )
            }

            // Winner badges (when >= 2 models have valid comparison metrics)
            if (isFastestTtft || isHighestSpeed || isBestCache) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (isFastestTtft) {
                        WinnerPill(
                            text = "⚡ 最快首包",
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                    }
                    if (isHighestSpeed) {
                        WinnerPill(
                            text = "🚀 最高吞吐",
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                    }
                    if (isBestCache) {
                        WinnerPill(
                            text = "💎 最高缓存",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            // Metric breakdown line
            Text(
                text = metricLine,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = LocalCodeFontFamily.current,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            // Proportional comparison bar
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(999.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            ) {
                if (barFraction > 0f) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(barFraction.coerceIn(0.05f, 1f))
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.primary),
                    )
                }
            }
        }
    }
}

@Composable
private fun WinnerPill(
    text: String,
    containerColor: Color,
    contentColor: Color,
) {
    Surface(
        color = containerColor,
        shape = RoundedCornerShape(999.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = contentColor,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

private fun buildMetricDetailLine(stat: ModelPerfStats): String {
    val parts = buildList {
        if (stat.p50TtftMs > 0L) {
            add("首包 ${ModelLeaderboardAnalyzer.formatTtft(stat.p50TtftMs)}")
        }
        if (stat.avgTokPerSec > 0.0) {
            add(ModelLeaderboardAnalyzer.formatSpeed(stat.avgTokPerSec))
        }
        if (stat.inputTokens > 0L) {
            add("缓存 ${stat.cacheHitPct}%")
        }
        if (stat.estimatedCostUsd > 0.0) {
            add(ModelPricing.formatCost(stat.estimatedCostUsd))
        }
    }
    return if (parts.isNotEmpty()) {
        parts.joinToString(" · ")
    } else {
        "${ModelLeaderboardAnalyzer.formatCompactTokens(stat.totalTokens)} tok · ${stat.requests} 次"
    }
}

private fun computeBarFraction(
    stat: ModelPerfStats,
    sortBy: LeaderboardSort,
    maxTokens: Long,
    maxSpeed: Double,
    minTtft: Long,
    maxCost: Double,
): Float = when (sortBy) {
    LeaderboardSort.USAGE -> (stat.totalTokens.toFloat() / maxTokens.toFloat()).coerceIn(0f, 1f)
    LeaderboardSort.SPEED -> if (stat.avgTokPerSec > 0.0) (stat.avgTokPerSec / maxSpeed).toFloat().coerceIn(0f, 1f) else 0f
    LeaderboardSort.TTFT -> if (stat.p50TtftMs > 0L && minTtft > 0L) {
        (minTtft.toDouble() / stat.p50TtftMs.toDouble()).toFloat().coerceIn(0f, 1f)
    } else {
        0f
    }
    LeaderboardSort.CACHE -> (stat.cacheHitPct / 100f).coerceIn(0f, 1f)
    LeaderboardSort.COST -> if (stat.estimatedCostUsd > 0.0) (stat.estimatedCostUsd / maxCost).toFloat().coerceIn(0f, 1f) else 0f
}
