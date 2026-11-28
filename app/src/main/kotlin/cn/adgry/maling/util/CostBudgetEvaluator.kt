package cn.adgry.maling.util

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/** API 参考费用预算预警等级 */
enum class CostBudgetLevel { OFF, OK, WARNING_80, EXCEEDED }

/**
 * W15 实时费用预算评估结果（供 `CostBudgetCard` 与 `CostBudgetAlertBanner` 共享）。
 */
data class CostBudgetStatus(
    val dailySpentUsd: Double,
    val dailyLimitUsd: Double,
    val monthlySpentUsd: Double,
    val monthlyLimitUsd: Double,
    val dailyRatio: Float,
    val monthlyRatio: Float,
    val level: CostBudgetLevel,
    val summaryText: String,
)

/**
 * 纯 JVM API 费用预算评估器：
 * - 按本地时区今日零点与本月 1 日零点统计消耗，统一委托 `ModelPricing.estimateCostUsd`；
 * - 软守护不阻断发消息：`OFF`（均未设上限）、`OK`（< 80%）、`WARNING_80`（>= 80%）、`EXCEEDED`（>= 100%）。
 */
object CostBudgetEvaluator {

    const val WARNING_THRESHOLD_RATIO = 0.80f
    const val MAX_BUDGET_USD = 100_000.0
    private const val MAX_BRANCH_RECURSION_DEPTH = 16

    fun evaluate(
        sessions: List<ChatSession>,
        dailyLimitUsd: Double,
        monthlyLimitUsd: Double,
        nowMs: Long = System.currentTimeMillis(),
    ): CostBudgetStatus = evaluateWithTimeZone(
        sessions = sessions,
        dailyLimitUsd = dailyLimitUsd,
        monthlyLimitUsd = monthlyLimitUsd,
        nowMs = nowMs,
        timeZone = TimeZone.getDefault(),
    )

    internal fun evaluateWithTimeZone(
        sessions: List<ChatSession>,
        dailyLimitUsd: Double,
        monthlyLimitUsd: Double,
        nowMs: Long,
        timeZone: TimeZone,
    ): CostBudgetStatus {
        val safeDaily = normalizeLimit(dailyLimitUsd)
        val safeMonthly = normalizeLimit(monthlyLimitUsd)
        val todayStartMs = localMidnightMs(nowMs, timeZone, firstDayOfMonth = false)
        val monthStartMs = localMidnightMs(nowMs, timeZone, firstDayOfMonth = true)

        var dailySpent = 0.0
        var monthlySpent = 0.0

        // Wave 24 (#364 P1 #1)：递归统计全部非激活分支 tailMessages 中已计费的 API 消耗（当前激活分支 tailMessages 为空，零重复计费）
        fun visitMessages(
            list: List<Message>,
            depth: Int,
            fallbackModel: String?,
            sessionCreatedAt: Long,
        ) {
            if (depth > MAX_BRANCH_RECURSION_DEPTH) return
            for (msg in list) {
                if (msg.versions.isNotEmpty()) {
                    for (ver in msg.versions) {
                        val vIn = ver.inputTokens.toLong().coerceAtLeast(0L)
                        val vOut = ver.outputTokens.toLong().coerceAtLeast(0L)
                        val vCached = ver.cachedTokens.toLong().coerceAtLeast(0L)
                        if (vIn <= 0L && vOut <= 0L) continue
                        val ts = when {
                            ver.timestamp > 0L -> ver.timestamp
                            msg.timestamp > 0L -> msg.timestamp
                            else -> sessionCreatedAt
                        }
                        if (ts < monthStartMs) continue
                        val model = ver.model.takeIf { it.isNotBlank() }
                            ?: msg.model?.takeIf { it.isNotBlank() }
                            ?: fallbackModel
                        val cost = ModelPricing.estimateCostUsd(
                            model = model,
                            inputTokens = vIn,
                            cachedTokens = vCached,
                            outputTokens = vOut,
                        )
                        if (!cost.isFinite() || cost <= 0.0) continue
                        monthlySpent += cost
                        if (ts >= todayStartMs) {
                            dailySpent += cost
                        }
                    }
                } else if (msg.inputTokens > 0L || msg.outputTokens > 0L) {
                    val ts = if (msg.timestamp > 0L) msg.timestamp else sessionCreatedAt
                    if (ts >= monthStartMs) {
                        val model = msg.model?.takeIf { it.isNotBlank() } ?: fallbackModel
                        val cost = ModelPricing.estimateCostUsd(
                            model = model,
                            inputTokens = msg.inputTokens,
                            cachedTokens = msg.cachedTokens,
                            outputTokens = msg.outputTokens,
                        )
                        if (cost.isFinite() && cost > 0.0) {
                            monthlySpent += cost
                            if (ts >= todayStartMs) {
                                dailySpent += cost
                            }
                        }
                    }
                }
                if (msg.branches.isNotEmpty() && depth < MAX_BRANCH_RECURSION_DEPTH) {
                    for (branch in msg.branches) {
                        if (branch.tailMessages.isNotEmpty()) {
                            visitMessages(branch.tailMessages, depth + 1, fallbackModel, sessionCreatedAt)
                        }
                    }
                }
            }
        }

        for (session in sessions) {
            val fallbackModel = session.modelId?.takeIf { it.isNotBlank() }
            visitMessages(session.messages, depth = 0, fallbackModel = fallbackModel, sessionCreatedAt = session.createdAt)
        }

        val dailyRatio = computeRatio(dailySpent, safeDaily)
        val monthlyRatio = computeRatio(monthlySpent, safeMonthly)

        val dailyExceeded = safeDaily > 0.0 && dailySpent >= safeDaily
        val monthlyExceeded = safeMonthly > 0.0 && monthlySpent >= safeMonthly
        val dailyWarn = safeDaily > 0.0 && dailyRatio >= WARNING_THRESHOLD_RATIO
        val monthlyWarn = safeMonthly > 0.0 && monthlyRatio >= WARNING_THRESHOLD_RATIO

        val level = when {
            safeDaily <= 0.0 && safeMonthly <= 0.0 -> CostBudgetLevel.OFF
            dailyExceeded || monthlyExceeded -> CostBudgetLevel.EXCEEDED
            dailyWarn || monthlyWarn -> CostBudgetLevel.WARNING_80
            else -> CostBudgetLevel.OK
        }

        val summary = buildSummaryText(
            level = level,
            dailySpent = dailySpent,
            dailyLimit = safeDaily,
            dailyRatio = dailyRatio,
            dailyExceeded = dailyExceeded,
            dailyWarn = dailyWarn,
            monthlySpent = monthlySpent,
            monthlyLimit = safeMonthly,
            monthlyRatio = monthlyRatio,
            monthlyExceeded = monthlyExceeded,
            monthlyWarn = monthlyWarn,
        )

        return CostBudgetStatus(
            dailySpentUsd = dailySpent,
            dailyLimitUsd = safeDaily,
            monthlySpentUsd = monthlySpent,
            monthlyLimitUsd = safeMonthly,
            dailyRatio = dailyRatio,
            monthlyRatio = monthlyRatio,
            level = level,
            summaryText = summary,
        )
    }

    /** 校验并解析预算输入文本（空串/0 -> 0.0 表示关闭；负数/NaN/Infinity/超限 -> null） */
    fun sanitizeBudgetUsd(raw: String): Double? {
        val trimmed = raw.trim().removePrefix("$").trim()
        if (trimmed.isEmpty()) return 0.0
        val parsed = trimmed.toDoubleOrNull() ?: return null
        if (!parsed.isFinite() || parsed < 0.0 || parsed > MAX_BUDGET_USD) return null
        return parsed
    }

    /** 生成本地日历键（如 `2026-11-29`），供聊天页「今日忽略预警」按天重置 */
    fun localDateKey(nowMs: Long = System.currentTimeMillis(), timeZone: TimeZone = TimeZone.getDefault()): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
    }

    private fun normalizeLimit(raw: Double): Double =
        if (raw.isFinite() && raw > 0.0) raw.coerceAtMost(MAX_BUDGET_USD) else 0.0

    private fun computeRatio(spent: Double, limit: Double): Float {
        if (limit <= 0.0 || !spent.isFinite() || spent <= 0.0) return 0f
        val r = (spent / limit).toFloat()
        return if (r.isFinite() && r > 0f) r else 0f
    }

    internal fun localMidnightMs(
        nowMs: Long,
        timeZone: TimeZone,
        firstDayOfMonth: Boolean,
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            if (firstDayOfMonth) {
                set(Calendar.DAY_OF_MONTH, 1)
            }
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    private fun buildSummaryText(
        level: CostBudgetLevel,
        dailySpent: Double,
        dailyLimit: Double,
        dailyRatio: Float,
        dailyExceeded: Boolean,
        dailyWarn: Boolean,
        monthlySpent: Double,
        monthlyLimit: Double,
        monthlyRatio: Float,
        monthlyExceeded: Boolean,
        monthlyWarn: Boolean,
    ): String {
        val fDaily = ModelPricing.formatCost(dailySpent)
        val fMonth = ModelPricing.formatCost(monthlySpent)
        val fDailyLim = ModelPricing.formatCost(dailyLimit)
        val fMonthLim = ModelPricing.formatCost(monthlyLimit)
        return when (level) {
            CostBudgetLevel.OFF ->
                "未设置预算上限 · 今日 $fDaily · 本月 $fMonth"
            CostBudgetLevel.EXCEEDED -> when {
                dailyExceeded && monthlyExceeded ->
                    "今日与本月预算均已超额（日 $fDaily/$fDailyLim · 月 $fMonth/$fMonthLim）"
                dailyExceeded ->
                    "今日预算已超额（$fDaily / $fDailyLim）"
                else ->
                    "本月预算已超额（$fMonth / $fMonthLim）"
            }
            CostBudgetLevel.WARNING_80 -> {
                val dailyPct = (dailyRatio * 100f).toInt().coerceIn(80, 99)
                val monthlyPct = (monthlyRatio * 100f).toInt().coerceIn(80, 99)
                when {
                    dailyWarn && monthlyWarn ->
                        "日/月预算均接近上限（日 $dailyPct% · 月 $monthlyPct%）"
                    dailyWarn ->
                        "今日预算已用 $dailyPct%（$fDaily / $fDailyLim）"
                    else ->
                        "本月预算已用 $monthlyPct%（$fMonth / $fMonthLim）"
                }
            }
            CostBudgetLevel.OK -> {
                val parts = buildList {
                    if (dailyLimit > 0.0) add("今日 $fDaily / $fDailyLim")
                    if (monthlyLimit > 0.0) add("本月 $fMonth / $fMonthLim")
                }
                parts.joinToString(" · ")
            }
        }
    }
}
