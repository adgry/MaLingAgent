package cn.adgry.maling.util

import java.util.Locale

/**
 * 常见大模型 Token 公开参考定价与费用格式化（美元 / 百万 token）。
 * 支持未缓存输入、缓存命中输入与输出三段估算；未知模型安全返回 0.0。
 */
object ModelPricing {

    private data class RatePerMillion(
        val input: Double,
        val cachedInput: Double,
        val output: Double,
    )

    private val O_SERIES_REGEX = Regex("(?i)(?:^|[/_-])o[134](?:$|[/_.-])")

    private fun lookupRate(model: String?): RatePerMillion? {
        val m = model?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return when {
            // OpenAI GPT-6 / GPT-5 / GPT-4.x / o-series
            m.contains("gpt-6") -> RatePerMillion(input = 1.50, cachedInput = 0.15, output = 10.00)
            m.contains("gpt-5-mini") || m.contains("gpt-5-nano") -> RatePerMillion(input = 0.25, cachedInput = 0.025, output = 2.00)
            m.contains("gpt-5") -> RatePerMillion(input = 1.25, cachedInput = 0.125, output = 10.00)
            m.contains("gpt-4.1-mini") -> RatePerMillion(input = 0.40, cachedInput = 0.10, output = 1.60)
            m.contains("gpt-4.1-nano") -> RatePerMillion(input = 0.10, cachedInput = 0.025, output = 0.40)
            m.contains("gpt-4.1") -> RatePerMillion(input = 2.00, cachedInput = 0.50, output = 8.00)
            m.contains("gpt-4o-mini") -> RatePerMillion(input = 0.15, cachedInput = 0.075, output = 0.60)
            m.contains("gpt-4o") -> RatePerMillion(input = 2.50, cachedInput = 1.25, output = 10.00)
            O_SERIES_REGEX.containsMatchIn(m) -> RatePerMillion(input = 1.25, cachedInput = 0.30, output = 10.00)

            // Anthropic Claude
            m.contains("claude") && m.contains("opus") -> RatePerMillion(input = 15.00, cachedInput = 1.50, output = 75.00)
            m.contains("claude") && m.contains("sonnet") -> RatePerMillion(input = 3.00, cachedInput = 0.30, output = 15.00)
            m.contains("claude") && m.contains("haiku") -> RatePerMillion(input = 0.80, cachedInput = 0.08, output = 4.00)

            // DeepSeek (V4 / V3 / R1 / Reasoner)
            m.contains("deepseek-v4") -> RatePerMillion(input = 0.28, cachedInput = 0.028, output = 0.42)
            m.contains("deepseek-r1") || m.contains("deepseek-reasoner") -> RatePerMillion(input = 0.55, cachedInput = 0.14, output = 2.19)
            m.contains("deepseek-v3") || m.contains("deepseek-chat") -> RatePerMillion(input = 0.27, cachedInput = 0.07, output = 1.10)
            m.contains("deepseek") -> RatePerMillion(input = 0.35, cachedInput = 0.07, output = 1.40)

            // Google Gemini
            m.contains("gemini-2.5-pro") || m.contains("gemini-3-pro") -> RatePerMillion(input = 1.25, cachedInput = 0.31, output = 10.00)
            m.contains("gemini-2.5-flash") || m.contains("gemini-2.0-flash") -> RatePerMillion(input = 0.15, cachedInput = 0.0375, output = 0.60)
            m.contains("gemini") -> RatePerMillion(input = 0.10, cachedInput = 0.025, output = 0.40)

            // Domestic & open-weight frontier families
            m.contains("glm-5") || m.contains("glm-4") -> RatePerMillion(input = 0.60, cachedInput = 0.12, output = 2.20)
            m.contains("qwen") -> RatePerMillion(input = 0.40, cachedInput = 0.08, output = 1.20)
            m.contains("kimi") || m.contains("moonshot") -> RatePerMillion(input = 0.60, cachedInput = 0.15, output = 2.50)
            m.contains("grok") -> RatePerMillion(input = 3.00, cachedInput = 0.75, output = 15.00)
            m.contains("minimax") || m.contains("abab") -> RatePerMillion(input = 0.30, cachedInput = 0.06, output = 1.20)
            m.contains("doubao") -> RatePerMillion(input = 0.25, cachedInput = 0.05, output = 0.90)
            m.contains("mimo") -> RatePerMillion(input = 0.20, cachedInput = 0.04, output = 0.80)
            else -> null
        }
    }

    /**
     * 估算本次/累计调用成本（美元）。
     * `inputTokens` 为总输入 token（含 `cachedTokens`），未缓存输入按 `(inputTokens - cachedTokens).coerceAtLeast(0)` 计算。
     */
    fun estimateCostUsd(
        model: String?,
        inputTokens: Long,
        cachedTokens: Long,
        outputTokens: Long,
    ): Double {
        val rate = lookupRate(model) ?: return 0.0
        val safeIn = inputTokens.coerceAtLeast(0L)
        val safeCached = cachedTokens.coerceIn(0L, safeIn)
        val freshIn = (safeIn - safeCached).coerceAtLeast(0L)
        val safeOut = outputTokens.coerceAtLeast(0L)
        if (safeIn == 0L && safeOut == 0L) return 0.0
        val usd = (freshIn / 1_000_000.0) * rate.input +
            (safeCached / 1_000_000.0) * rate.cachedInput +
            (safeOut / 1_000_000.0) * rate.output
        return if (usd.isFinite() && usd > 0.0) usd else 0.0
    }

    /** 将美元费用格式化为紧凑可读字符串（如 `<$0.0001`、`$0.0042`、`$0.125`、`$1.48`）。 */
    fun formatCost(usd: Double): String {
        if (!usd.isFinite() || usd <= 0.0) return "$0.00"
        return when {
            usd < 0.0001 -> "<$0.0001"
            usd < 0.01 -> String.format(Locale.US, "$%.4f", usd)
            usd < 1.0 -> String.format(Locale.US, "$%.3f", usd)
            else -> String.format(Locale.US, "$%.2f", usd)
        }
    }
}
