package cn.adgry.maling.util

import cn.adgry.maling.data.ChatSession
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Sort criteria supported by the Wave 8 Model Performance Leaderboard. */
enum class LeaderboardSort(val label: String) {
    USAGE("综合"),
    SPEED("速度"),
    TTFT("首包"),
    CACHE("缓存"),
    COST("费用"),
}

/** Aggregated performance, cache, and cost metrics for a single model within a time period. */
data class ModelPerfStats(
    val model: String,
    val requests: Int,
    val inputTokens: Long,
    val outputTokens: Long,
    val cachedTokens: Long,
    val cacheHitPct: Int,
    val avgTtftMs: Long,
    val p50TtftMs: Long,
    val avgTokPerSec: Double,
    val estimatedCostUsd: Double,
    val ttftSampleCount: Int = 0,
    val speedSampleCount: Int = 0,
) {
    val totalTokens: Long get() = inputTokens + outputTokens
}

/** Complete leaderboard report with sorted model rows and cross-model winner tags. */
data class LeaderboardReport(
    val models: List<ModelPerfStats>,
    val periodDays: Int,
    val sortBy: LeaderboardSort,
    val totalRequests: Int,
    val totalTokens: Long,
    val totalEstimatedCostUsd: Double,
    val fastestTtftModel: String? = null,
    val highestSpeedModel: String? = null,
    val bestCacheModel: String? = null,
)

/**
 * Wave 8A pure-JVM aggregator computing real TTFT (avg & p50), token-weighted throughput (`tok/s`),
 * prompt cache hit rate, and estimated USD cost across persisted [ChatSession] histories.
 */
object ModelLeaderboardAnalyzer {

    private const val DAY_MS = 86_400_000L

    /** Maps StatsScreen period tab index (`0=日, 1=周, 2=月, 3=年, 4=累计`) to `periodDays`. */
    fun periodDaysForIndex(periodIndex: Int): Int = when (periodIndex) {
        0 -> 1
        1 -> 7
        2 -> 30
        3 -> 365
        else -> -1
    }

    /**
     * Wave 9 (#132 P1 #7)：计算与 StatsScreen 顶部 KPI 卡片一致的本地日历零点起算时间戳：
     * - `periodDays <= 0`（累计）返回 `0L`；
     * - `periodDays == 1`（每日）返回本地今天 00:00:00.000；
     * - `periodDays > 1`（如 7/30/365）返回 `(periodDays - 1)` 天前的本地 00:00:00.000。
     */
    fun localMidnightCutoffMs(periodDays: Int, nowMs: Long = System.currentTimeMillis()): Long {
        if (periodDays <= 0) return 0L
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (periodDays > 1) {
                add(Calendar.DAY_OF_YEAR, -(periodDays - 1))
            }
        }
        return cal.timeInMillis
    }

    /**
     * Aggregates assistant messages across [sessions] within [periodDays] (`1/7/30/365`, or `<=0` for all time),
     * or strictly at `timestamp >= sinceMs` when [sinceMs] is provided (passing `0L` or `<= 0L` includes all time),
     * computes per-model latency/speed/cache/cost metrics, resolves multi-model winner badges (only when
     * `>= 2` models have valid metrics), and sorts by [sortBy].
     */
    fun analyze(
        sessions: List<ChatSession>,
        periodDays: Int = -1,
        nowMs: Long = System.currentTimeMillis(),
        sortBy: LeaderboardSort = LeaderboardSort.USAGE,
        sinceMs: Long? = null,
    ): LeaderboardReport {
        val cutoffMs = when {
            sinceMs != null -> if (sinceMs > 0L) sinceMs else Long.MIN_VALUE
            periodDays > 0 -> (nowMs - periodDays.toLong() * DAY_MS).coerceAtLeast(0L)
            else -> Long.MIN_VALUE
        }
        val buckets = LinkedHashMap<String, ModelAccumulator>()

        for (session in sessions) {
            val fallbackModel = session.modelId?.trim()?.takeIf { it.isNotEmpty() }
            for (msg in session.messages) {
                if (msg.role != "assistant") continue
                val safeIn = msg.inputTokens.coerceAtLeast(0L)
                val safeOut = msg.outputTokens.coerceAtLeast(0L)
                val safeCached = msg.cachedTokens.coerceIn(0L, safeIn)
                val hasUsage = safeIn > 0L || safeOut > 0L || msg.firstTokenMs > 0L || msg.totalMs > 0L
                if (!hasUsage) continue

                val msgTs = if (msg.timestamp > 0L) msg.timestamp else session.updatedAt
                if (cutoffMs != Long.MIN_VALUE && msgTs < cutoffMs) continue

                val modelName = msg.model?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackModel ?: "未知"
                val acc = buckets.getOrPut(modelName) { ModelAccumulator(modelName) }
                acc.requests += 1
                acc.inputTokens += safeIn
                acc.outputTokens += safeOut
                acc.cachedTokens += safeCached
                acc.estimatedCostUsd += ModelPricing.estimateCostUsd(modelName, safeIn, safeCached, safeOut)

                if (msg.firstTokenMs > 0L) {
                    acc.ttftSamples.add(msg.firstTokenMs)
                }
                if (msg.totalMs > 0L && safeOut > 0L) {
                    acc.timedOutputTokens += safeOut
                    acc.timedTotalMs += msg.totalMs
                    acc.speedSampleCount += 1
                }
            }
        }

        val unsorted = buckets.values.map { acc -> acc.toStats() }
        val sorted = sortModels(unsorted, sortBy)

        val ttftCandidates = unsorted.filter { it.p50TtftMs > 0L }
        val fastestTtftModel = if (ttftCandidates.size >= 2) {
            ttftCandidates.minWithOrNull(
                compareBy<ModelPerfStats> { it.p50TtftMs }
                    .thenBy { it.avgTtftMs }
                    .thenByDescending { it.requests }
                    .thenBy { it.model },
            )?.model
        } else {
            null
        }

        val speedCandidates = unsorted.filter { it.avgTokPerSec > 0.0 }
        val highestSpeedModel = if (speedCandidates.size >= 2) {
            speedCandidates.maxWithOrNull(
                compareBy<ModelPerfStats> { it.avgTokPerSec }
                    .thenByDescending { it.outputTokens }
                    .thenBy { it.model },
            )?.model
        } else {
            null
        }

        val cacheDenominatorModels = unsorted.filter { it.inputTokens > 0L }
        val bestCacheModel = if (cacheDenominatorModels.size >= 2) {
            cacheDenominatorModels
                .filter { it.cachedTokens > 0L && it.cacheHitPct > 0 }
                .maxWithOrNull(
                    compareBy<ModelPerfStats> { it.cacheHitPct }
                        .thenByDescending { it.cachedTokens }
                        .thenBy { it.model },
                )?.model
        } else {
            null
        }

        return LeaderboardReport(
            models = sorted,
            periodDays = periodDays,
            sortBy = sortBy,
            totalRequests = unsorted.sumOf { it.requests },
            totalTokens = unsorted.sumOf { it.totalTokens },
            totalEstimatedCostUsd = unsorted.sumOf { it.estimatedCostUsd },
            fastestTtftModel = fastestTtftModel,
            highestSpeedModel = highestSpeedModel,
            bestCacheModel = bestCacheModel,
        )
    }

    /** Returns a copy of [models] sorted by [sortBy], placing missing latency/speed values last. */
    fun sortModels(models: List<ModelPerfStats>, sortBy: LeaderboardSort): List<ModelPerfStats> = when (sortBy) {
        LeaderboardSort.USAGE -> models.sortedWith(
            compareByDescending<ModelPerfStats> { it.totalTokens }
                .thenByDescending { it.requests }
                .thenBy { it.model },
        )
        LeaderboardSort.SPEED -> models.sortedWith(
            compareByDescending<ModelPerfStats> { it.avgTokPerSec > 0.0 }
                .thenByDescending { it.avgTokPerSec }
                .thenByDescending { it.totalTokens }
                .thenBy { it.model },
        )
        LeaderboardSort.TTFT -> models.sortedWith(
            compareByDescending<ModelPerfStats> { it.p50TtftMs > 0L }
                .thenBy { if (it.p50TtftMs > 0L) it.p50TtftMs else Long.MAX_VALUE }
                .thenBy { if (it.avgTtftMs > 0L) it.avgTtftMs else Long.MAX_VALUE }
                .thenByDescending { it.totalTokens }
                .thenBy { it.model },
        )
        LeaderboardSort.CACHE -> models.sortedWith(
            compareByDescending<ModelPerfStats> { it.cacheHitPct }
                .thenByDescending { it.cachedTokens }
                .thenByDescending { it.totalTokens }
                .thenBy { it.model },
        )
        LeaderboardSort.COST -> models.sortedWith(
            compareByDescending<ModelPerfStats> { it.estimatedCostUsd }
                .thenByDescending { it.totalTokens }
                .thenBy { it.model },
        )
    }

    /** Formats TTFT milliseconds compactly (`600ms -> "0.6s"`, `85ms -> "85ms"`, `0 -> "--"`). */
    fun formatTtft(ms: Long): String = when {
        ms <= 0L -> "--"
        ms < 100L -> "${ms}ms"
        else -> String.format(Locale.US, "%.1fs", ms / 1000.0)
    }

    /** Formats throughput compactly (`52.4 -> "52 tok/s"`, `8.4 -> "8.4 tok/s"`, `0.0 -> "--"`). */
    fun formatSpeed(tokPerSec: Double): String = when {
        !tokPerSec.isFinite() || tokPerSec <= 0.0 -> "--"
        tokPerSec >= 10.0 -> "${tokPerSec.roundToInt()} tok/s"
        else -> String.format(Locale.US, "%.1f tok/s", tokPerSec)
    }

    /** Formats token totals cleanly (`12450 -> "12.5k"`, `1250000 -> "1.25M"`). */
    fun formatCompactTokens(tokens: Long): String = when {
        tokens >= 1_000_000L -> String.format(Locale.US, "%.2fM", tokens / 1_000_000.0)
        tokens >= 1_000L -> String.format(Locale.US, "%.1fk", tokens / 1_000.0)
        else -> tokens.coerceAtLeast(0L).toString()
    }

    private class ModelAccumulator(val model: String) {
        var requests: Int = 0
        var inputTokens: Long = 0L
        var outputTokens: Long = 0L
        var cachedTokens: Long = 0L
        var estimatedCostUsd: Double = 0.0
        val ttftSamples: MutableList<Long> = mutableListOf()
        var timedOutputTokens: Long = 0L
        var timedTotalMs: Long = 0L
        var speedSampleCount: Int = 0

        fun toStats(): ModelPerfStats {
            val cacheHitPct = if (inputTokens > 0L) {
                ((cachedTokens * 100.0) / inputTokens).roundToInt().coerceIn(0, 100)
            } else {
                0
            }
            val avgTtftMs = if (ttftSamples.isEmpty()) {
                0L
            } else {
                (ttftSamples.sum().toDouble() / ttftSamples.size).roundToLong()
            }
            val p50TtftMs = computeMedianMs(ttftSamples)
            val rawSpeed = if (timedTotalMs > 0L && timedOutputTokens > 0L) {
                (timedOutputTokens * 1000.0) / timedTotalMs.toDouble()
            } else {
                0.0
            }
            val avgTokPerSec = if (rawSpeed.isFinite() && rawSpeed > 0.0) rawSpeed else 0.0

            return ModelPerfStats(
                model = model,
                requests = requests,
                inputTokens = inputTokens,
                outputTokens = outputTokens,
                cachedTokens = cachedTokens,
                cacheHitPct = cacheHitPct,
                avgTtftMs = avgTtftMs,
                p50TtftMs = p50TtftMs,
                avgTokPerSec = avgTokPerSec,
                estimatedCostUsd = if (estimatedCostUsd.isFinite() && estimatedCostUsd > 0.0) estimatedCostUsd else 0.0,
                ttftSampleCount = ttftSamples.size,
                speedSampleCount = speedSampleCount,
            )
        }
    }

    private fun computeMedianMs(samples: List<Long>): Long {
        if (samples.isEmpty()) return 0L
        val sorted = samples.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            ((sorted[mid - 1] + sorted[mid]) / 2.0).roundToLong()
        }
    }
}
