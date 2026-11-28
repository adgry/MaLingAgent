package cn.adgry.maling.provider

import cn.adgry.maling.util.ModelPricing
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 15 Stage A Track A2 单元测试：
 * 1. `ModelRegistry.ModelCapsOverride` 序列化向后兼容、`reasoning` 覆盖与大小写不敏感查找
 * 2. `ModelPricing.setPriceOverrides` / `lookupDefaultRate` / `resolveEffectiveRate` / `estimateCostUsd` 动态单价与非法值校验
 */
class ModelCapsAndPricingTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @After
    fun tearDown() {
        ModelRegistry.setOverrides(emptyMap())
        ModelPricing.setPriceOverrides(emptyMap())
    }

    @Test
    fun modelCapsOverrideBackwardCompatAndCaseInsensitiveReasoningOverride() {
        // 旧 JSON 缺少 reasoning / *PricePerM 字段时反序列化为 null
        val legacyJson = """{"tools":true,"vision":false,"contextLength":256000,"maxOutput":16384}"""
        val decoded = json.decodeFromString(ModelRegistry.ModelCapsOverride.serializer(), legacyJson)
        assertEquals(true, decoded.tools)
        assertEquals(false, decoded.vision)
        assertEquals(256_000, decoded.contextLength)
        assertEquals(16_384, decoded.maxOutput)
        assertNull(decoded.reasoning)
        assertNull(decoded.inputPricePerM)
        assertNull(decoded.cachedInputPricePerM)
        assertNull(decoded.outputPricePerM)
        assertFalse(decoded.isEmpty())
        assertTrue(ModelRegistry.ModelCapsOverride().isEmpty())

        // 默认私有模型 reasoning == false；通过大写 key 覆盖开启 reasoning + 自定义上下文
        assertFalse(ModelRegistry.lookupDefault("My-Private-Relay-Model").reasoning)
        ModelRegistry.setOverrides(
            mapOf(
                "MY-PRIVATE-RELAY-MODEL" to ModelRegistry.ModelCapsOverride(
                    tools = true,
                    vision = true,
                    reasoning = true,
                    contextLength = 1_048_576,
                    maxOutput = 32_768,
                ),
                // 同时覆盖内置推理模型 gpt-5 将 reasoning 关闭
                "GPT-5" to ModelRegistry.ModelCapsOverride(reasoning = false),
            ),
        )

        val privateMeta = ModelRegistry.lookup("my-private-relay-model")
        assertEquals(true, privateMeta.tools)
        assertTrue(privateMeta.vision)
        assertTrue(privateMeta.reasoning)
        assertEquals(1_048_576, privateMeta.contextLength)
        assertEquals(32_768, privateMeta.maxOutput)

        // lookupDefault 不受用户覆盖污染
        assertFalse(ModelRegistry.lookupDefault("my-private-relay-model").reasoning)
        assertTrue(ModelRegistry.lookupDefault("gpt-5").reasoning)
        assertFalse(ModelRegistry.lookup("gpt-5").reasoning)

        // findOverride 大小写不敏感查找持久化 map
        val persisted = mapOf("Claude-Sonnet-4" to ModelRegistry.ModelCapsOverride(reasoning = false))
        assertNotNull(ModelRegistry.findOverride(persisted, "claude-sonnet-4"))
        assertEquals(false, ModelRegistry.findOverride(persisted, "CLAUDE-SONNET-4")?.reasoning)
    }

    @Test
    fun modelPricingAppliesCustomRatesCaseInsensitivelyAndSanitizesInvalidValues() {
        // 内置模型默认参考单价可查，私有未知模型返回 null 且默认费用为 0.0
        val sonnetDefault = ModelPricing.lookupDefaultRate("claude-sonnet-4")
        assertNotNull(sonnetDefault)
        assertEquals(3.00, sonnetDefault!!.inputPerM, 1e-6)
        assertEquals(0.30, sonnetDefault.cachedInputPerM, 1e-6)
        assertEquals(15.00, sonnetDefault.outputPerM, 1e-6)
        assertNull(ModelPricing.lookupDefaultRate("acme-private-llm-v2"))
        assertEquals(0.0, ModelPricing.estimateCostUsd("acme-private-llm-v2", 500_000L, 100_000L, 200_000L), 1e-9)

        // 通过 ModelRegistry.setOverrides 同步灌入 ModelPricing 自定义单价（支持混合大小写）
        ModelRegistry.setOverrides(
            mapOf(
                "ACME-Private-LLM-v2" to ModelRegistry.ModelCapsOverride(
                    inputPricePerM = 2.0,
                    cachedInputPricePerM = 0.5,
                    outputPricePerM = 8.0,
                ),
                // 仅覆盖内置模型的输出单价，其余沿用默认
                "Claude-Sonnet-4" to ModelRegistry.ModelCapsOverride(
                    outputPricePerM = 20.0,
                ),
                // 免费中转：输入与输出设为 0.0，缓存单价不得高于输入单价（自动钳位 0.0）
                "gpt-5" to ModelRegistry.ModelCapsOverride(
                    inputPricePerM = 0.0,
                    outputPricePerM = 0.0,
                ),
            ),
        )

        // 私有模型：500k 总输入（含 100k 缓存 -> 400k 新鲜输入）+ 200k 输出 = 0.4*2 + 0.1*0.5 + 0.2*8 = 0.8 + 0.05 + 1.6 = 2.45
        val privateCost = ModelPricing.estimateCostUsd("acme-private-llm-v2", 500_000L, 100_000L, 200_000L)
        assertEquals(2.45, privateCost, 1e-6)

        // 内置模型部分覆盖：1M 输入（0 缓存）* 3.0 + 1M 输出 * 20.0 = 23.0
        val sonnetCustomCost = ModelPricing.estimateCostUsd("claude-sonnet-4", 1_000_000L, 0L, 1_000_000L)
        assertEquals(23.0, sonnetCustomCost, 1e-6)

        // 免费中转覆盖（含缓存 token）成本为 $0.00
        assertEquals(0.0, ModelPricing.estimateCostUsd("gpt-5", 1_000_000L, 500_000L, 500_000L), 1e-9)

        // 负值 / NaN / Infinity 被安全丢弃，不污染费用计算
        ModelPricing.setPriceOverrides(
            mapOf(
                "bad-model" to ModelRegistry.ModelCapsOverride(
                    inputPricePerM = -5.0,
                    cachedInputPricePerM = Double.NaN,
                    outputPricePerM = Double.POSITIVE_INFINITY,
                ),
            ),
        )
        assertNull(ModelPricing.resolveEffectiveRate("bad-model"))
        assertEquals(0.0, ModelPricing.estimateCostUsd("bad-model", 1_000_000L, 0L, 1_000_000L), 1e-9)
    }

    @Test
    fun formatRateHintProducesCleanCompactStrings() {
        assertEquals("3", ModelPricing.formatRateHint(3.0))
        assertEquals("1.25", ModelPricing.formatRateHint(1.25))
        assertEquals("0.028", ModelPricing.formatRateHint(0.028))
        assertEquals("0", ModelPricing.formatRateHint(0.0))
        assertEquals("0", ModelPricing.formatRateHint(Double.NaN))
    }
}
