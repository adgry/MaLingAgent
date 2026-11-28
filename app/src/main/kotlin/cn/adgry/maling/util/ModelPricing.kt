package cn.adgry.maling.util

import cn.adgry.maling.provider.ModelRegistry
import java.util.Collections
import java.util.Locale

/**
 * 常见大模型 Token 公开参考定价与用户自定义单价覆盖（美元 / 百万 token）。
 * 支持未缓存输入、缓存命中输入与输出三段估算；未知模型未配置覆盖时安全返回 0.0。
 */
object ModelPricing {

    /** 单模型参考单价（美元 / 1M tokens） */
    data class PriceRate(
        val inputPerM: Double,
        val cachedInputPerM: Double,
        val outputPerM: Double,
    )

    private val O_SERIES_REGEX = Regex("(?i)(?:^|[/_-])o[134](?:$|[/_.-])")

    @Volatile
    private var priceOverrides: Map<String, ModelRegistry.ModelCapsOverride> = emptyMap()

    /**
     * Wave 15：设置用户自定义模型参考单价覆盖（原子快照、键大小写不敏感）。
     * 仅保留有限且 `>= 0.0` 的合法单价，负值/NaN/Infinity 自动丢弃。
     */
    fun setPriceOverrides(overrides: Map<String, ModelRegistry.ModelCapsOverride>) {
        if (overrides.isEmpty()) {
            priceOverrides = emptyMap()
            return
        }
        val sanitized = LinkedHashMap<String, ModelRegistry.ModelCapsOverride>(overrides.size)
        overrides.forEach { (rawKey, rawVal) ->
            val normKey = rawKey.trim().lowercase(Locale.ROOT)
            if (normKey.isEmpty()) return@forEach
            val inP = rawVal.inputPricePerM?.takeIf { it.isFinite() && it >= 0.0 }
            val cachedP = rawVal.cachedInputPricePerM?.takeIf { it.isFinite() && it >= 0.0 }
            val outP = rawVal.outputPricePerM?.takeIf { it.isFinite() && it >= 0.0 }
            if (inP != null || cachedP != null || outP != null) {
                sanitized[normKey] = rawVal.copy(
                    inputPricePerM = inP,
                    cachedInputPricePerM = cachedP,
                    outputPricePerM = outP,
                )
            }
        }
        priceOverrides = if (sanitized.isEmpty()) emptyMap() else Collections.unmodifiableMap(sanitized)
    }

    /** 查询内置公开参考单价（忽略用户覆盖，供 UI 显示默认参考单价提示） */
    fun lookupDefaultRate(modelId: String): PriceRate? {
        val m = modelId.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() } ?: return null
        return when {
            // OpenAI GPT-6 / GPT-5 / GPT-4.x / o-series
            m.contains("gpt-6") -> PriceRate(inputPerM = 1.50, cachedInputPerM = 0.15, outputPerM = 10.00)
            m.contains("gpt-5-mini") || m.contains("gpt-5-nano") -> PriceRate(inputPerM = 0.25, cachedInputPerM = 0.025, outputPerM = 2.00)
            m.contains("gpt-5") -> PriceRate(inputPerM = 1.25, cachedInputPerM = 0.125, outputPerM = 10.00)
            m.contains("gpt-4.1-mini") -> PriceRate(inputPerM = 0.40, cachedInputPerM = 0.10, outputPerM = 1.60)
            m.contains("gpt-4.1-nano") -> PriceRate(inputPerM = 0.10, cachedInputPerM = 0.025, outputPerM = 0.40)
            m.contains("gpt-4.1") -> PriceRate(inputPerM = 2.00, cachedInputPerM = 0.50, outputPerM = 8.00)
            m.contains("gpt-4o-mini") -> PriceRate(inputPerM = 0.15, cachedInputPerM = 0.075, outputPerM = 0.60)
            m.contains("gpt-4o") -> PriceRate(inputPerM = 2.50, cachedInputPerM = 1.25, outputPerM = 10.00)
            O_SERIES_REGEX.containsMatchIn(m) -> PriceRate(inputPerM = 1.25, cachedInputPerM = 0.30, outputPerM = 10.00)

            // Anthropic Claude
            m.contains("claude") && m.contains("opus") -> PriceRate(inputPerM = 15.00, cachedInputPerM = 1.50, outputPerM = 75.00)
            m.contains("claude") && m.contains("sonnet") -> PriceRate(inputPerM = 3.00, cachedInputPerM = 0.30, outputPerM = 15.00)
            m.contains("claude") && m.contains("haiku") -> PriceRate(inputPerM = 0.80, cachedInputPerM = 0.08, outputPerM = 4.00)

            // DeepSeek (V4 / V3 / R1 / Reasoner)
            m.contains("deepseek-v4") -> PriceRate(inputPerM = 0.28, cachedInputPerM = 0.028, outputPerM = 0.42)
            m.contains("deepseek-r1") || m.contains("deepseek-reasoner") -> PriceRate(inputPerM = 0.55, cachedInputPerM = 0.14, outputPerM = 2.19)
            m.contains("deepseek-v3") || m.contains("deepseek-chat") -> PriceRate(inputPerM = 0.27, cachedInputPerM = 0.07, outputPerM = 1.10)
            m.contains("deepseek") -> PriceRate(inputPerM = 0.35, cachedInputPerM = 0.07, outputPerM = 1.40)

            // Google Gemini
            m.contains("gemini-2.5-pro") || m.contains("gemini-3-pro") -> PriceRate(inputPerM = 1.25, cachedInputPerM = 0.31, outputPerM = 10.00)
            m.contains("gemini-2.5-flash") || m.contains("gemini-2.0-flash") -> PriceRate(inputPerM = 0.15, cachedInputPerM = 0.0375, outputPerM = 0.60)
            m.contains("gemini") -> PriceRate(inputPerM = 0.10, cachedInputPerM = 0.025, outputPerM = 0.40)

            // Domestic & open-weight frontier families
            m.contains("glm-5") || m.contains("glm-4") -> PriceRate(inputPerM = 0.60, cachedInputPerM = 0.12, outputPerM = 2.20)
            m.contains("qwen") -> PriceRate(inputPerM = 0.40, cachedInputPerM = 0.08, outputPerM = 1.20)
            m.contains("kimi") || m.contains("moonshot") -> PriceRate(inputPerM = 0.60, cachedInputPerM = 0.15, outputPerM = 2.50)
            m.contains("grok") -> PriceRate(inputPerM = 3.00, cachedInputPerM = 0.75, outputPerM = 15.00)
            m.contains("minimax") || m.contains("abab") -> PriceRate(inputPerM = 0.30, cachedInputPerM = 0.06, outputPerM = 1.20)
            m.contains("doubao") -> PriceRate(inputPerM = 0.25, cachedInputPerM = 0.05, outputPerM = 0.90)
            m.contains("mimo") -> PriceRate(inputPerM = 0.20, cachedInputPerM = 0.04, outputPerM = 0.80)
            else -> null
        }
    }

    /** 解析生效单价（优先合并大小写不敏感的用户自定义覆盖，缺省字段回退内置参考单价） */
    fun resolveEffectiveRate(model: String?): PriceRate? {
        val norm = model?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() } ?: return null
        val defaultRate = lookupDefaultRate(norm)
        val override = priceOverrides[norm] ?: return defaultRate
        val inPrice = override.inputPricePerM ?: defaultRate?.inputPerM ?: 0.0
        val outPrice = override.outputPricePerM ?: defaultRate?.outputPerM ?: 0.0
        val cachedPrice = override.cachedInputPricePerM
            ?: defaultRate?.cachedInputPerM?.coerceAtMost(inPrice)
            ?: inPrice
        return PriceRate(
            inputPerM = inPrice,
            cachedInputPerM = cachedPrice,
            outputPerM = outPrice,
        )
    }

    /** 将单价数值格式化为紧凑输入提示（如 `3`、`1.25`、`0.028`） */
    fun formatRateHint(rate: Double): String {
        if (!rate.isFinite() || rate < 0.0) return "0"
        val s = String.format(Locale.US, "%.4f", rate)
            .trimEnd('0')
            .trimEnd('.')
        return s.ifEmpty { "0" }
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
        val rate = resolveEffectiveRate(model) ?: return 0.0
        val safeIn = inputTokens.coerceAtLeast(0L)
        val safeCached = cachedTokens.coerceIn(0L, safeIn)
        val freshIn = (safeIn - safeCached).coerceAtLeast(0L)
        val safeOut = outputTokens.coerceAtLeast(0L)
        if (safeIn == 0L && safeOut == 0L) return 0.0
        val usd = (freshIn / 1_000_000.0) * rate.inputPerM +
            (safeCached / 1_000_000.0) * rate.cachedInputPerM +
            (safeOut / 1_000_000.0) * rate.outputPerM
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
