package cn.adgry.maling

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.MessageVersion
import cn.adgry.maling.data.MessageVersionHelper
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.provider.AnthropicProvider
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.LlmJson
import cn.adgry.maling.provider.LlmReasoningConfig
import cn.adgry.maling.provider.OpenAiCompatProvider
import cn.adgry.maling.provider.normalizeReasoningEffortLevel
import cn.adgry.maling.provider.resolveEffectiveReasoningEffort
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 10 Stage A Track 1 单元测试：
 * 1. Models.kt 新增向后兼容序列化字段（MessageVersion / FallbackRoute / workspaceRagEnabled / reasoning override）
 * 2. MessageVersionHelper 完整版本快照、追加（<=8 上限）、切换、编辑回写与删除收起
 * 3. Llm.kt 推理强度解析 + AnthropicProvider thinkingBudgetOverride 钳位 + OpenAiCompatProvider 多协议思考参数
 */
class MessageVersionAndReasoningTest {

    private fun readBodyJson(req: Request): JsonObject {
        val buf = Buffer()
        req.body!!.writeTo(buf)
        return LlmJson.parseToJsonElement(buf.readUtf8()) as JsonObject
    }

    // ============ 1. Models.kt Wave 10 Schema 向后兼容与序列化 ============

    @Test
    fun wave10ModelsDeserializeLegacyJsonAndRoundTripNewFields() {
        val legacySessionJson = """{"id":"s-old","title":"老会话","messages":[{"id":"m1","role":"assistant","content":"旧回答"}]}"""
        val decodedLegacy = LlmJson.decodeFromString(ChatSession.serializer(), legacySessionJson)
        assertFalse(decodedLegacy.workspaceRagEnabled)
        assertNull(decodedLegacy.reasoningEffortOverride)
        assertNull(decodedLegacy.thinkingBudgetOverride)
        assertEquals(emptyList<MessageVersion>(), decodedLegacy.messages[0].versions)
        assertEquals(0, decodedLegacy.messages[0].activeVersionIndex)

        val legacySettings = LlmJson.decodeFromString(AppSettings.serializer(), "{}")
        assertEquals(emptyList<FallbackRoute>(), legacySettings.fallbackRoutes)
        assertTrue(AppSettings.defaultTools().contains("workspace_rag_search"))

        val modernSession = ChatSession(
            id = "s-w10",
            title = "Wave 10",
            workspaceRagEnabled = true,
            reasoningEffortOverride = "xhigh",
            thinkingBudgetOverride = 16_384,
            messages = listOf(
                Message(
                    id = "m-v",
                    role = "assistant",
                    content = "第二版",
                    versions = listOf(
                        MessageVersion(content = "第一版", model = "gpt-5", inputTokens = 100, outputTokens = 50, timestamp = 1000L),
                        MessageVersion(content = "第二版", model = "claude-4", inputTokens = 120, outputTokens = 80, timestamp = 2000L),
                    ),
                    activeVersionIndex = 1,
                ),
            ),
        )
        val roundTripSession = LlmJson.decodeFromString(
            ChatSession.serializer(),
            LlmJson.encodeToString(ChatSession.serializer(), modernSession),
        )
        assertEquals(modernSession, roundTripSession)

        val settingsWithRoutes = AppSettings(
            fallbackRoutes = listOf(
                FallbackRoute(providerId = "p1", modelId = "deepseek-v4"),
                FallbackRoute(providerId = "p2", modelId = "claude-sonnet-4"),
            ),
        )
        val roundTripSettings = LlmJson.decodeFromString(
            AppSettings.serializer(),
            LlmJson.encodeToString(AppSettings.serializer(), settingsWithRoutes),
        )
        assertEquals(settingsWithRoutes.fallbackRoutes, roundTripSettings.fallbackRoutes)
    }

    // ============ 2. MessageVersionHelper 版本历史管理 ============

    @Test
    fun messageVersionHelperTracksRegenerationsSwitchesPreservesEditsAndCapsAtMax() {
        // 空壳不生成历史版本
        val emptyShell = Message(id = "a0", role = "assistant", content = "   ")
        assertEquals(emptyList<MessageVersion>(), MessageVersionHelper.prepareRegenerateBase(emptyShell))
        assertEquals(1, MessageVersionHelper.versionCount(emptyShell))

        // 首版 -> 再生成第 2 版 -> 换模型生成第 3 版
        val v1Msg = Message(
            id = "a1",
            role = "assistant",
            content = "回答 v1",
            thinking = "思路 v1",
            thinkingSignature = "sig-v1",
            model = "gpt-5",
            inputTokens = 1000L,
            outputTokens = 200L,
            cachedTokens = 500L,
            firstTokenMs = 300L,
            totalMs = 1500L,
            timestamp = 10_000L,
        )
        val base1 = MessageVersionHelper.prepareRegenerateBase(v1Msg)
        assertEquals(1, base1.size)
        assertEquals("回答 v1", base1[0].content)
        assertEquals(1000, base1[0].inputTokens)

        val v2Raw = Message(
            id = "a2",
            role = "assistant",
            content = "回答 v2",
            thinking = "思路 v2",
            model = "claude-4-sonnet",
            inputTokens = 1100L,
            outputTokens = 350L,
            cachedTokens = 700L,
            firstTokenMs = 250L,
            totalMs = 1800L,
            timestamp = 20_000L,
        )
        val withTwo = MessageVersionHelper.attachNewVersion(v2Raw, base1)
        assertEquals(2, MessageVersionHelper.versionCount(withTwo))
        assertEquals(1, withTwo.activeVersionIndex)
        assertEquals("回答 v2", withTwo.content)
        assertEquals("claude-4-sonnet", withTwo.model)
        assertEquals(350L, withTwo.outputTokens)

        // 用户先手动编辑当前第 2 版内容，再切回第 1 版：第 2 版编辑必须保留，顶层镜像回第 1 版且清除签名
        val editedV2 = withTwo.copy(content = "回答 v2（已手工微调）")
        val backToV1 = MessageVersionHelper.switchVersion(editedV2, -1)
        assertEquals(0, backToV1.activeVersionIndex)
        assertEquals("回答 v1", backToV1.content)
        assertEquals("思路 v1", backToV1.thinking)
        assertNull(backToV1.thinkingSignature)
        assertEquals("gpt-5", backToV1.model)
        assertEquals(1000L, backToV1.inputTokens)
        assertEquals(500L, backToV1.cachedTokens)

        // 切回第 2 版：确认手工编辑未丢失，越界 +1 保持在末项
        val forwardToV2 = MessageVersionHelper.switchVersion(backToV1, +1)
        assertEquals(1, forwardToV2.activeVersionIndex)
        assertEquals("回答 v2（已手工微调）", forwardToV2.content)
        assertEquals(forwardToV2, MessageVersionHelper.switchVersion(forwardToV2, +5))

        // 连续再生成超过 MAX_VERSIONS（8）次，自动淘汰最旧版本
        var rolling = forwardToV2
        for (k in 3..10) {
            val prior = MessageVersionHelper.prepareRegenerateBase(rolling)
            assertTrue("prepareRegenerateBase must stay <= MAX_VERSIONS - 1", prior.size <= MessageVersionHelper.MAX_VERSIONS - 1)
            rolling = MessageVersionHelper.attachNewVersion(
                Message(id = "a$k", role = "assistant", content = "回答 v$k", model = "m$k", timestamp = k * 1000L),
                prior,
            )
        }
        assertEquals(MessageVersionHelper.MAX_VERSIONS, MessageVersionHelper.versionCount(rolling))
        assertEquals(MessageVersionHelper.MAX_VERSIONS - 1, rolling.activeVersionIndex)
        assertEquals("回答 v3", rolling.versions.first().content)
        assertEquals("回答 v10", rolling.content)
    }

    @Test
    fun deleteActiveVersionCollapsesToSinglePlainMessageAndProtectsLastVersion() {
        val single = Message(id = "s1", role = "assistant", content = "唯一版本")
        assertEquals(single, MessageVersionHelper.deleteActiveVersion(single))

        val base = MessageVersionHelper.prepareRegenerateBase(
            Message(id = "m1", role = "assistant", content = "版1", model = "m-a", outputTokens = 10L, timestamp = 1L),
        )
        val two = MessageVersionHelper.attachNewVersion(
            Message(id = "m2", role = "assistant", content = "版2", model = "m-b", outputTokens = 20L, timestamp = 2L),
            base,
        )
        val three = MessageVersionHelper.attachNewVersion(
            Message(id = "m3", role = "assistant", content = "版3", model = "m-c", outputTokens = 30L, timestamp = 3L),
            MessageVersionHelper.prepareRegenerateBase(two),
        )
        assertEquals(3, MessageVersionHelper.versionCount(three))

        // 删除末项（版3）-> 回到版2（index 1）
        val afterDeleteLast = MessageVersionHelper.deleteActiveVersion(three)
        assertEquals(2, MessageVersionHelper.versionCount(afterDeleteLast))
        assertEquals(1, afterDeleteLast.activeVersionIndex)
        assertEquals("版2", afterDeleteLast.content)
        assertEquals("m-b", afterDeleteLast.model)

        // 再删版2 -> 仅剩版1，自动收起 versions = emptyList(), activeVersionIndex = 0
        val afterCollapse = MessageVersionHelper.deleteActiveVersion(afterDeleteLast)
        assertEquals(1, MessageVersionHelper.versionCount(afterCollapse))
        assertTrue(afterCollapse.versions.isEmpty())
        assertEquals(0, afterCollapse.activeVersionIndex)
        assertEquals("版1", afterCollapse.content)
        assertEquals("m-a", afterCollapse.model)
        assertEquals(10L, afterCollapse.outputTokens)
    }

    // ============ 3. Llm.kt 推理等级解析 & AnthropicProvider 预算覆盖 ============

    @Test
    fun effectiveReasoningEffortHonorsSessionOverrideAndOff() {
        assertEquals(LlmReasoningConfig(), LlmReasoningConfig(effort = "", thinkingBudgetOverride = null))
        assertEquals("off", normalizeReasoningEffortLevel("OFF"))
        assertEquals("minimal", normalizeReasoningEffortLevel("min"))

        // 会话级 "off" 优先级高于 deepThink=true 与 global="high"
        assertEquals("off", resolveEffectiveReasoningEffort("off", sessionDeepThink = true, globalEffort = "high"))
        // 会话级 "low" 覆盖全局 "ultra"
        assertEquals("low", resolveEffectiveReasoningEffort("low", sessionDeepThink = false, globalEffort = "ultra"))
        // 会话级留空时，沿用旧 deepThink=true -> "high"，否则回落全局
        assertEquals("high", resolveEffectiveReasoningEffort(null, sessionDeepThink = true, globalEffort = "low"))
        assertEquals("medium", resolveEffectiveReasoningEffort("", sessionDeepThink = false, globalEffort = "medium"))
        assertEquals("", resolveEffectiveReasoningEffort(null, sessionDeepThink = false, globalEffort = ""))
    }

    @Test
    fun anthropicResolveTokensAndBudgetHonorsOverrideClampingAndExplicitOff() {
        // 1) 自定义预算低于 1024 -> 钳位到 1024 且 max_tokens > budget
        val (maxLow, budgetLow) = AnthropicProvider.resolveTokensAndBudget(
            model = "claude-sonnet-4",
            reasoningEffort = "",
            requestedMaxTokens = null,
            thinkingBudgetOverride = 256,
        )
        assertEquals(1024, budgetLow)
        assertTrue("max_tokens ($maxLow) must exceed budget ($budgetLow)", maxLow > budgetLow!!)

        // 2) 自定义预算 12000 且用户 max_tokens 仅 8192 -> 自动抬高 max_tokens 至 > 12000
        val (maxLift, budgetLift) = AnthropicProvider.resolveTokensAndBudget(
            model = "claude-sonnet-4",
            reasoningEffort = "low",
            requestedMaxTokens = 8192,
            thinkingBudgetOverride = 12_000,
        )
        assertEquals(12_000, budgetLift)
        assertTrue("max_tokens ($maxLift) must exceed 12000", maxLift > 12_000 && maxLift <= 64_000)

        // 3) 自定义预算 >= 64000 -> 钳位保证 budget < max_tokens <= 64000
        val (maxCap, budgetCap) = AnthropicProvider.resolveTokensAndBudget(
            model = "claude-opus-4",
            reasoningEffort = "ultra",
            requestedMaxTokens = 100_000,
            thinkingBudgetOverride = 80_000,
        )
        assertEquals(64_000, maxCap)
        assertNotNull(budgetCap)
        assertTrue("budget ($budgetCap) must be in 1024 until 64000", budgetCap!! in 1024 until maxCap)

        // 4) 显式 "off" 即使携带 budgetOverride 也禁用 thinking
        val (maxOff, budgetOff) = AnthropicProvider.resolveTokensAndBudget(
            model = "claude-sonnet-4",
            reasoningEffort = "off",
            requestedMaxTokens = 4096,
            thinkingBudgetOverride = 16_000,
        )
        assertEquals(4096, maxOff)
        assertNull(budgetOff)

        // 5) 端到端 chatRequest 校验 JSON 载荷
        val p = ProviderConfig(
            id = "ant",
            type = ProviderType.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            apiKey = "sk-ant-demo",
        )
        val reqCustom = AnthropicProvider.chatRequest(
            p = p,
            model = "claude-sonnet-4",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "分析架构")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "",
            temperature = 0.7f,
            maxTokens = 8192,
            thinkingBudgetOverride = 12_000,
        )
        val bodyCustom = readBodyJson(reqCustom)
        val thinkingObj = bodyCustom["thinking"]!!.jsonObject
        assertEquals("enabled", (thinkingObj["type"] as JsonPrimitive).contentOrNull)
        assertEquals(12_000, (thinkingObj["budget_tokens"] as JsonPrimitive).intOrNull)
        assertTrue((bodyCustom["max_tokens"] as JsonPrimitive).intOrNull!! > 12_000)
        assertNull("temperature must be omitted when thinking is active", bodyCustom["temperature"])

        val reqOff = AnthropicProvider.chatRequest(
            p = p,
            model = "claude-sonnet-4",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "简单回答")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "off",
            temperature = 0.6f,
            maxTokens = 4096,
            thinkingBudgetOverride = 12_000,
        )
        val bodyOff = readBodyJson(reqOff)
        assertNull(bodyOff["thinking"])
        assertEquals(0.6f, (bodyOff["temperature"] as JsonPrimitive).floatOrNull!!, 0.001f)
    }

    // ============ 4. OpenAiCompatProvider 多协议思考参数 ============

    @Test
    fun openAiCompatResolvesMultiProtocolThinkingParamsAcrossModelFamilies() {
        // 默认未设置：所有模型均返回空 Map，零多余字段
        for (m in listOf("deepseek-v4", "glm-5", "doubao-seed-1-6", "qwen3-235b-a22b", "gpt-5", "o3-mini")) {
            assertTrue("Default effort must emit no thinking params for $m", OpenAiCompatProvider.resolveThinkingPayloadParams(m, "", null).isEmpty())
        }

        // DeepSeek / GLM-4.5+ / GLM-5 / Doubao -> thinking: {"type": "enabled"|"disabled"}
        for (m in listOf("deepseek-v3.2", "deepseek-v4", "deepseek-chat", "deepseek-reasoner", "glm-4.5-air", "glm-5", "doubao-seed-1-6")) {
            val on = OpenAiCompatProvider.resolveThinkingPayloadParams(m, "high", null)
            assertEquals("enabled", (on["thinking"]!!.jsonObject["type"] as JsonPrimitive).contentOrNull)
            assertNull(on["reasoning_effort"])

            val off = OpenAiCompatProvider.resolveThinkingPayloadParams(m, "off", null)
            assertEquals("disabled", (off["thinking"]!!.jsonObject["type"] as JsonPrimitive).contentOrNull)
            assertNull(off["reasoning_effort"])
        }

        // Qwen3 / QwQ -> enable_thinking + 可选 thinking_budget
        val qwenOn = OpenAiCompatProvider.resolveThinkingPayloadParams("qwen3-235b-a22b", "high", 16_000)
        assertEquals(true, (qwenOn["enable_thinking"] as JsonPrimitive).booleanOrNull)
        assertEquals(16_000, (qwenOn["thinking_budget"] as JsonPrimitive).intOrNull)

        val qwenOff = OpenAiCompatProvider.resolveThinkingPayloadParams("qwq-32b", "off", 16_000)
        assertEquals(false, (qwenOff["enable_thinking"] as JsonPrimitive).booleanOrNull)
        assertNull(qwenOff["thinking_budget"])

        // OpenAI / GPT-5 / GPT-6 / o-series -> reasoning_effort（"off" 不发非法枚举）
        assertEquals("minimal", (OpenAiCompatProvider.resolveThinkingPayloadParams("gpt-5", "minimal", null)["reasoning_effort"] as JsonPrimitive).contentOrNull)
        assertEquals("high", (OpenAiCompatProvider.resolveThinkingPayloadParams("gpt-6-luna", "ultra", null)["reasoning_effort"] as JsonPrimitive).contentOrNull)
        assertEquals("medium", (OpenAiCompatProvider.resolveThinkingPayloadParams("o3-mini", "", 8192)["reasoning_effort"] as JsonPrimitive).contentOrNull)
        assertTrue(OpenAiCompatProvider.resolveThinkingPayloadParams("gpt-5", "off", null).isEmpty())

        // 端到端 chatRequest 请求体验证
        val p = ProviderConfig(
            id = "oai",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-demo",
        )
        val dsReq = OpenAiCompatProvider.chatRequest(
            p = p,
            model = "deepseek-v4-1-flash-1017",
            turns = listOf(ChatTurn("user", "推导公式")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "high",
        )
        val dsBody = readBodyJson(dsReq)
        assertEquals("enabled", (dsBody["thinking"]!!.jsonObject["type"] as JsonPrimitive).contentOrNull)
        assertNull(dsBody["reasoning_effort"])

        val qwenReq = OpenAiCompatProvider.chatRequest(
            p = p,
            model = "qwen3-32b",
            turns = listOf(ChatTurn("user", "写代码")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "medium",
            thinkingBudgetOverride = 8192,
        )
        val qwenBody = readBodyJson(qwenReq)
        assertEquals(true, (qwenBody["enable_thinking"] as JsonPrimitive).booleanOrNull)
        assertEquals(8192, (qwenBody["thinking_budget"] as JsonPrimitive).intOrNull)
    }
}
