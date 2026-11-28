package cn.adgry.maling

import cn.adgry.maling.agent.AgentEngine
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.WorkspaceRagIndex
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.LlmJson
import cn.adgry.maling.provider.ProviderGateway
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import okhttp3.Request
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Wave 10 Stage B Track B1 单元测试：
 * 1. ProviderGateway 转发 thinkingBudgetOverride + AgentEngine HTTP 400 思考参数降级判断
 * 2. AgentEngine 自动工作区 @知识库 BM25 引用注入 + ContextBudgetAnalyzer workspaceRagEnabled 预算核算
 * 3. AgentEngine 严格零输出自动备用线路链（resolveFallbackCandidates + canAttemptFallback）
 */
class Wave10EngineWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun readBodyJson(req: Request): JsonObject {
        val buf = Buffer()
        req.body!!.writeTo(buf)
        return LlmJson.parseToJsonElement(buf.readUtf8()) as JsonObject
    }

    // ============ 1. ProviderGateway 转发与 HTTP 400 思考参数剥离 ============

    @Test
    fun providerGatewayForwardsThinkingBudgetOverrideAcrossProtocols() {
        val antProvider = ProviderConfig(
            id = "p-ant",
            name = "Anthropic",
            type = ProviderType.ANTHROPIC,
            baseUrl = "https://api.anthropic.com/v1",
            apiKey = "sk-ant-test",
        )
        val antReq = ProviderGateway.chatRequest(
            p = antProvider,
            model = "claude-sonnet-4",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "设计架构")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "medium",
            maxTokens = 8192,
            thinkingBudgetOverride = 12_000,
        )
        val antBody = readBodyJson(antReq)
        val antThinking = antBody["thinking"]!!.jsonObject
        assertEquals("enabled", (antThinking["type"] as JsonPrimitive).contentOrNull)
        assertEquals(12_000, (antThinking["budget_tokens"] as JsonPrimitive).intOrNull)
        assertTrue((antBody["max_tokens"] as JsonPrimitive).intOrNull!! > 12_000)

        val oaiProvider = ProviderConfig(
            id = "p-oai",
            name = "OpenAI-Compat",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://api.example.com/v1",
            apiKey = "sk-oai-test",
        )
        val qwenReq = ProviderGateway.chatRequest(
            p = oaiProvider,
            model = "qwen3-235b-a22b",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "分析代码")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "high",
            thinkingBudgetOverride = 16_000,
        )
        val qwenBody = readBodyJson(qwenReq)
        assertEquals(true, (qwenBody["enable_thinking"] as JsonPrimitive).booleanOrNull)
        assertEquals(16_000, (qwenBody["thinking_budget"] as JsonPrimitive).intOrNull)

        val dsReq = ProviderGateway.chatRequest(
            p = oaiProvider,
            model = "deepseek-v4",
            systemPrompt = "sys",
            turns = listOf(ChatTurn("user", "快速回答")),
            tools = emptyList(),
            stream = true,
            reasoningEffort = "off",
        )
        val dsBody = readBodyJson(dsReq)
        assertEquals("disabled", (dsBody["thinking"]!!.jsonObject["type"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun shouldDropThinkingParamsOn400CoversAllThinkingProtocolErrorKeywords() {
        assertTrue(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: unknown parameter 'enable_thinking'",
                currentEffort = "high",
                currentBudgetOverride = null,
                alreadyDropped = false,
            ),
        )
        assertTrue(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: unsupported field thinking_budget",
                currentEffort = "",
                currentBudgetOverride = 16_000,
                alreadyDropped = false,
            ),
        )
        assertTrue(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: invalid parameter reasoning_effort",
                currentEffort = "medium",
                currentBudgetOverride = null,
                alreadyDropped = false,
            ),
        )
        assertTrue(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: budget_tokens exceeds limit",
                currentEffort = "",
                currentBudgetOverride = 32_000,
                alreadyDropped = false,
            ),
        )
        assertTrue(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: thinking field not supported",
                currentEffort = "off",
                currentBudgetOverride = null,
                alreadyDropped = false,
            ),
        )
        // 已降级过、无活跃思考参数、或非 400 错误时不应重复触发
        assertFalse(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: unknown parameter 'enable_thinking'",
                currentEffort = "high",
                currentBudgetOverride = null,
                alreadyDropped = true,
            ),
        )
        assertFalse(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 400: unknown parameter 'thinking'",
                currentEffort = "",
                currentBudgetOverride = null,
                alreadyDropped = false,
            ),
        )
        assertFalse(
            AgentEngine.shouldDropThinkingParamsOn400(
                errorMessage = "HTTP 502: bad gateway thinking timeout",
                currentEffort = "high",
                currentBudgetOverride = 8192,
                alreadyDropped = false,
            ),
        )
    }

    // ============ 2. 自动工作区 @知识库 引用注入与预算分析 ============

    @Test
    fun workspaceRagAutoInjectionProducesCitationPromptAndRespectsContextBoundary() {
        val ws = tmp.newFolder("rag_ws")
        val idxFile = File(tmp.newFolder("rag_meta"), "rag_index.json")
        File(ws, "docs").mkdirs()
        File(ws, "docs/architecture.md").writeText(
            """
            # MaLingAgent 架构说明
            离线知识库引擎使用纯 Kotlin BM25+ 算法，对中文采用双字切分（CJK bigrams），
            支持在华为 Mate 80 鸿蒙 7.0 环境下零网络检索工作区文档并输出精确行号引用。
            """.trimIndent(),
            Charsets.UTF_8,
        )

        val index = WorkspaceRagIndex(workspaceRoot = ws, indexFile = idxFile)
        index.rebuildIndex(force = true)

        val messages = listOf(
            Message(id = "u-old", role = "user", content = "旧话题：如何做红烧肉"),
            Message(id = "a-old", role = "assistant", content = "先焯水再炒糖色"),
            Message(id = "u-new", role = "user", content = "MaLingAgent 离线知识库引擎如何做中文分词检索？"),
            Message(id = "u-excl", role = "user", content = "被排除的消息", excludedFromContext = true),
        )
        val latestQuery = AgentEngine.extractLatestUserQuery(messages, contextBoundaryMsgId = "a-old")
        assertEquals("MaLingAgent 离线知识库引擎如何做中文分词检索？", latestQuery)

        val ragSection = AgentEngine.buildWorkspaceRagSection(index, latestQuery, topK = 6, maxChars = 12_000)
        assertTrue("RAG section must include citation instruction", ragSection.contains(AgentEngine.WORKSPACE_RAG_CITATION_GUIDANCE))
        assertTrue("RAG section must include [来源: docs/architecture.md#L...]", ragSection.contains("[来源: docs/architecture.md#L"))
        assertTrue("RAG section must include matched content", ragSection.contains("BM25+"))

        val sysPrompt = AgentEngine.buildEffectiveSystemPrompt(
            basePrompt = "你是智能助手",
            workspaceRagSection = ragSection,
        )
        assertTrue(sysPrompt.contains("【工作区知识库自动检索（@知识库）】"))
        assertTrue(sysPrompt.contains(AgentEngine.WORKSPACE_RAG_CITATION_GUIDANCE))

        // 空查询或无命中不注入噪声段落
        assertEquals("", AgentEngine.buildWorkspaceRagSection(index, "   "))
        assertEquals("", AgentEngine.buildWorkspaceRagSection(index, "xyzzy_unmatched_token_9999"))
    }

    @Test
    fun contextBudgetAnalyzerAccountsForWorkspaceRagEnabledWithoutBreakingLegacy() {
        val baseSession = ChatSession(id = "s-rag-off", workspaceRagEnabled = false)
        val ragSession = baseSession.copy(id = "s-rag-on", workspaceRagEnabled = true)
        val settings = AppSettings()

        val repOff = ContextBudgetAnalyzer.analyze(
            session = baseSession,
            settings = settings,
            systemPrompt = "基础提示",
            memoryText = "",
            enabledToolCount = 10,
            effectiveWindow = 128_000L,
        )
        assertFalse(repOff.workspaceRagEnabled)
        assertNull(repOff.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_RAG })

        // 开启 @知识库 且未提供实时检索正文：使用保守默认估算切片
        val repOnDefault = ContextBudgetAnalyzer.analyze(
            session = ragSession,
            settings = settings,
            systemPrompt = "基础提示",
            memoryText = "",
            enabledToolCount = 10,
            effectiveWindow = 128_000L,
        )
        assertTrue(repOnDefault.workspaceRagEnabled)
        val ragSliceDefault = repOnDefault.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_RAG }
        assertNotNull(ragSliceDefault)
        assertEquals(ContextBudgetAnalyzer.WORKSPACE_RAG_ESTIMATED_TOKENS, ragSliceDefault!!.tokens)
        assertEquals(repOff.totalTokens + ContextBudgetAnalyzer.WORKSPACE_RAG_ESTIMATED_TOKENS, repOnDefault.totalTokens)

        // 开启 @知识库 且传入实际检索正文：按精确 CJK Token + 引用指引计入
        val ragText = "[来源: docs/spec.md#L1-L20]\n" + "工作区离线知识库检索正文内容。".repeat(30)
        val repOnExact = ContextBudgetAnalyzer.analyze(
            session = ragSession,
            settings = settings,
            systemPrompt = "基础提示",
            memoryText = "",
            enabledToolCount = 10,
            effectiveWindow = 128_000L,
            workspaceRagText = ragText,
        )
        val ragSliceExact = repOnExact.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_RAG }
        assertEquals(
            ContextBudgetAnalyzer.estimateTokens(ragText) + ContextBudgetAnalyzer.WORKSPACE_RAG_GUIDANCE_TOKENS,
            ragSliceExact.tokens,
        )
    }

    // ============ 3. 严格零输出自动备用线路链 ============

    @Test
    fun zeroTokenFailoverGateAndFallbackCandidateResolutionWorkDeterministically() {
        // 严格零输出门控：任何正文、思考或工具调用非零均禁止自动切换线路
        assertTrue(AgentEngine.canAttemptFallback(emittedTextLen = 0, emittedThinkingLen = 0, emittedToolCallCount = 0))
        assertFalse(AgentEngine.canAttemptFallback(emittedTextLen = 1, emittedThinkingLen = 0, emittedToolCallCount = 0))
        assertFalse(AgentEngine.canAttemptFallback(emittedTextLen = 0, emittedThinkingLen = 5, emittedToolCallCount = 0))
        assertFalse(AgentEngine.canAttemptFallback(emittedTextLen = 0, emittedThinkingLen = 0, emittedToolCallCount = 1))

        val providers = listOf(
            ProviderConfig(
                id = "p-primary",
                name = "主渠道",
                type = ProviderType.OPENAI_COMPAT,
                enabled = true,
                enabledModels = listOf("deepseek-v4", "gpt-5"),
            ),
            ProviderConfig(
                id = "p-disabled",
                name = "已停用渠道",
                type = ProviderType.OPENAI_COMPAT,
                enabled = false,
                enabledModels = listOf("gpt-5"),
            ),
            ProviderConfig(
                id = "p-backup-ant",
                name = "备用 Anthropic",
                type = ProviderType.ANTHROPIC,
                enabled = true,
                enabledModels = listOf("claude-sonnet-4", "dall-e-3"),
            ),
            ProviderConfig(
                id = "p-backup-oai",
                name = "备用 OpenAI",
                type = ProviderType.OPENAI_COMPAT,
                enabled = true,
                enabledModels = listOf("gpt-6-luna", "text-embedding-3-small"),
            ),
        )

        val fallbackRoutes = listOf(
            FallbackRoute("p-primary", "deepseek-v4"),      // 与主线路重复 -> 跳过
            FallbackRoute("p-disabled", "gpt-5"),           // 提供商停用 -> 跳过
            FallbackRoute("p-missing", "gpt-5"),            // 提供商不存在 -> 跳过
            FallbackRoute("p-backup-ant", "not-enabled"),   // 模型未启用 -> 跳过
            FallbackRoute("p-backup-ant", "dall-e-3"),      // 非聊天生图模型 -> 跳过
            FallbackRoute("p-backup-oai", "text-embedding-3-small"), // 向量模型 -> 跳过
            FallbackRoute("p-backup-ant", "claude-sonnet-4"), // 合法备选 #1
            FallbackRoute("p-backup-ant", "claude-sonnet-4"), // 重复配置 -> 去重
            FallbackRoute("p-backup-oai", "gpt-6-luna"),    // 合法备选 #2
            FallbackRoute("p-primary", "gpt-5"),            // 同提供商不同聊天模型 -> 合法备选 #3
        )

        val tried = linkedSetOf("p-primary" to "deepseek-v4")
        val candidates = AgentEngine.resolveFallbackCandidates(fallbackRoutes, providers, tried)
        assertEquals(
            listOf(
                "p-backup-ant" to "claude-sonnet-4",
                "p-backup-oai" to "gpt-6-luna",
                "p-primary" to "gpt-5",
            ),
            candidates.map { it.provider.id to it.modelId },
        )

        // 模拟备选 #1 也失败并加入 tried 后，下一候选精准推进到备选 #2
        tried.add("p-backup-ant" to "claude-sonnet-4")
        val remaining = AgentEngine.resolveFallbackCandidates(fallbackRoutes, providers, tried)
        assertEquals(
            listOf(
                "p-backup-oai" to "gpt-6-luna",
                "p-primary" to "gpt-5",
            ),
            remaining.map { it.provider.id to it.modelId },
        )
    }
}
