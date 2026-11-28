package cn.adgry.maling

import cn.adgry.maling.agent.AgentEngine
import cn.adgry.maling.agent.ArenaSlotConfig
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.agent.ModelArenaRunner
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.WorkspaceRagIndex
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ImagePart
import cn.adgry.maling.provider.LlmJson
import cn.adgry.maling.provider.OllamaProvider
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.StreamEvent
import kotlinx.coroutines.runBlocking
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
import java.io.IOException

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

    // ============ 4. Wave 11 (#161 P0 #4): OllamaProvider think 开关精准映射 ============

    @Test
    fun ollamaProviderSendsThinkFalseOnExplicitOffAndOmitsOnBlank() {
        val p = ProviderConfig(
            id = "oll",
            name = "Local Ollama",
            type = ProviderType.OLLAMA,
            baseUrl = "http://127.0.0.1:11434",
        )
        val offBody = readBodyJson(
            OllamaProvider.chatRequest(
                p = p,
                model = "qwen3:8b",
                turns = listOf(ChatTurn("user", "你好")),
                tools = emptyList(),
                stream = true,
                reasoningEffort = "off",
            ),
        )
        assertEquals(false, (offBody["think"] as JsonPrimitive).booleanOrNull)

        val blankBody = readBodyJson(
            OllamaProvider.chatRequest(
                p = p,
                model = "qwen3:8b",
                turns = listOf(ChatTurn("user", "你好")),
                tools = emptyList(),
                stream = true,
                reasoningEffort = "",
            ),
        )
        assertNull("Default blank effort must omit Ollama think field", blankBody["think"])

        val onBody = readBodyJson(
            OllamaProvider.chatRequest(
                p = p,
                model = "qwen3:8b",
                turns = listOf(ChatTurn("user", "推理")),
                tools = emptyList(),
                stream = true,
                reasoningEffort = "high",
            ),
        )
        assertEquals(true, (onBody["think"] as JsonPrimitive).booleanOrNull)
    }

    // ============ 5. Wave 11 (#161 P1 #5): buildWorkspaceRagSection 增量刷新 ============

    @Test
    fun buildWorkspaceRagSectionIncrementallyRefreshesAddedAndDeletedFiles() {
        val ws = tmp.newFolder("rag_inc_ws")
        val idxFile = File(tmp.newFolder("rag_inc_meta"), "rag_index.json")
        val alpha = File(ws, "alpha.md").apply {
            writeText("初代麒麟芯片架构文档：包含低功耗核心设计。", Charsets.UTF_8)
        }
        val index = WorkspaceRagIndex(workspaceRoot = ws, indexFile = idxFile)
        index.rebuildIndex(force = true)

        val firstHit = AgentEngine.buildWorkspaceRagSection(index, "初代麒麟芯片架构")
        assertTrue(firstHit.contains("[来源: alpha.md#L"))

        // 不手动调用 rebuildIndex：新增 beta.md 并删除 alpha.md
        assertTrue(alpha.delete())
        File(ws, "beta.md").writeText("量子加密网关协议白皮书：零信任端到端校验。", Charsets.UTF_8)

        val newHit = AgentEngine.buildWorkspaceRagSection(index, "量子加密网关协议")
        assertTrue("Newly written file must be searchable immediately", newHit.contains("[来源: beta.md#L"))

        val deletedHit = AgentEngine.buildWorkspaceRagSection(index, "初代麒麟芯片架构")
        assertEquals("Deleted file must not produce phantom citations", "", deletedHit)
    }

    // ============ 6. Wave 11 (#161 P1 #6 & P2 #12): 备用线路图片剥离、再压缩、提示词重算与 429 冷却 ============

    @Test
    fun adaptTurnsForFallbackRouteStripsImagesRecompactsFlattensAndUpdatesSystemPrompt() {
        val img = ImagePart("image/png", "QUJDREVGRw==")
        val pinnedMarker = "核心钉选约束：严禁更改导出格式"
        val baseTurns = buildList {
            add(ChatTurn("system", "主线路提示词（含 skill_read 与 web_search）"))
            add(ChatTurn("user", "看图并检查工作区", images = listOf(img)))
            add(ChatTurn("assistant", "先查目录", toolCalls = listOf(ToolCall("c1", "fs_list", "{}"))))
            add(ChatTurn("tool", "a.txt\nb.txt", toolCallId = "c1", name = "fs_list"))
            add(ChatTurn("assistant", "目录已查看"))
            add(ChatTurn("user", "", images = listOf(img))) // 纯图消息
            add(ChatTurn("assistant", "已识别图片内容"))
            // 构造长对话触发更小备用上下文窗口的自动压缩，同时钉选中间一条关键消息
            add(ChatTurn("user", "长历史段落一：" + "详细分析报告内容。".repeat(80)))
            add(ChatTurn("assistant", "长历史回答一：" + "阶段性推理结果。".repeat(80)))
            add(ChatTurn("user", pinnedMarker)) // convIdx = 8 -> pinned
            add(ChatTurn("assistant", "已牢记核心约束"))
            add(ChatTurn("user", "长历史段落二：" + "补充数据指标。".repeat(80)))
            add(ChatTurn("assistant", "长历史回答二：" + "完整表格对比。".repeat(80)))
            add(ChatTurn("user", "最新一轮提问"))
            add(ChatTurn("assistant", "最新一轮简答"))
            add(ChatTurn("user", "请给出最终结论"))
        }

        val fallbackSys = "备用纯文本模型提示词（无工具指引）"
        val adapted = AgentEngine.adaptTurnsForFallbackRoute(
            baseTurns = baseTurns,
            fallbackSystemPrompt = fallbackSys,
            fallbackModel = "deepseek-chat",
            fallbackSupportsTools = false,
            fallbackSupportsVision = false,
            autoCompact = true,
            pinnedConvTurnIndices = setOf(8),
            fallbackContextLimitOverride = 1_200,
        )

        // 1. system 轮次已替换为备用模型重算后的 systemPrompt
        assertEquals("system", adapted.first().role)
        assertEquals(fallbackSys, adapted.first().content)
        // 2. 所有图片已被剥离，且无空白 user 消息
        assertTrue("Non-vision fallback must strip all images", adapted.all { it.images.isEmpty() })
        assertTrue(adapted.filter { it.role == "user" }.all { it.content.isNotBlank() })
        // 3. 工具轮次已展平，无 toolCalls 与 role="tool"
        assertTrue(adapted.none { it.role == "tool" })
        assertTrue(adapted.all { it.toolCalls.isEmpty() })
        // 4. 触发再压缩且保护钉选消息不被丢弃
        assertTrue("Expected compaction for smaller fallback context window", adapted.size < baseTurns.size)
        assertTrue("Pinned turn must survive fallback re-compaction", adapted.any { it.content.contains(pinnedMarker) })

        // 支持视觉的备用模型应完整保留图片
        val visionAdapted = AgentEngine.adaptTurnsForFallbackRoute(
            baseTurns = baseTurns.take(3),
            fallbackSystemPrompt = fallbackSys,
            fallbackModel = "gpt-5",
            fallbackSupportsTools = true,
            fallbackSupportsVision = true,
            autoCompact = false,
        )
        assertEquals(1, visionAdapted[1].images.size)

        // HTTP 429 判定辅助函数校验（用于最终 429 冷却密钥）
        assertTrue(AgentEngine.isRateLimitError(IOException("HTTP 429: Too Many Requests")))
        assertTrue(AgentEngine.isRateLimitError(IOException("HTTP 503: rate limit exceeded")))
        assertFalse(AgentEngine.isRateLimitError(IOException("HTTP 400: invalid rate parameter")))
    }

    // ============ 7. Wave 11 (#161 P1 #7): ModelArenaRunner 同步支持会话推理与 @知识库 ============

    @Test
    fun modelArenaRunnerHonorsPerSessionReasoningBudgetAndWorkspaceRag() = runBlocking {
        val globalSettings = AppSettings(reasoningEffort = "ultra")
        val sessOff = ChatSession(
            id = "arena-off",
            deepThink = true,
            reasoningEffortOverride = "off",
            thinkingBudgetOverride = 16_000,
            workspaceRagEnabled = true,
        )
        assertEquals("off" to 16_000, ModelArenaRunner.resolveArenaReasoning(sessOff, globalSettings))

        val sessLow = ChatSession(
            id = "arena-low",
            deepThink = false,
            reasoningEffortOverride = "low",
            thinkingBudgetOverride = 8192,
            workspaceRagEnabled = false,
        )
        assertEquals("low" to 8192, ModelArenaRunner.resolveArenaReasoning(sessLow, globalSettings))

        val ragSnippet = "\n\n【工作区知识库自动检索（@知识库）】\n" +
            AgentEngine.WORKSPACE_RAG_CITATION_GUIDANCE + "\n\n[来源: docs/spec.md#L1-L5]\n架构规范"
        val promptWithRag = ModelArenaRunner.buildArenaSystemPrompt(
            session = sessOff,
            settings = globalSettings,
            systemPromptOverride = "基础系统提示",
            workspaceRagSection = ragSnippet,
        )
        assertTrue(promptWithRag.contains(AgentEngine.WORKSPACE_RAG_CITATION_GUIDANCE))
        assertTrue(promptWithRag.contains("[来源: docs/spec.md#L1-L5]"))

        val promptWithoutRag = ModelArenaRunner.buildArenaSystemPrompt(
            session = sessLow,
            settings = globalSettings,
            systemPromptOverride = "基础系统提示",
            workspaceRagSection = ragSnippet,
        )
        assertFalse(promptWithoutRag.contains("[来源: docs/spec.md#L1-L5]"))

        val seenSystemPrompts = mutableListOf<String>()
        val runner = ModelArenaRunner(
            streamProvider = { _, sysPrompt, _, _, _, onEvent ->
                synchronized(seenSystemPrompts) { seenSystemPrompts.add(sysPrompt) }
                onEvent(StreamEvent.Delta("对比回复"))
                onEvent(StreamEvent.Done("stop"))
            },
            throttleMs = 0L,
        )
        val p1 = ProviderConfig(id = "p1", name = "P1", type = ProviderType.OPENAI_COMPAT, enabledModels = listOf("m1"))
        val p2 = ProviderConfig(id = "p2", name = "P2", type = ProviderType.ANTHROPIC, enabledModels = listOf("m2"))
        val finalState = runner.compare(
            session = sessOff,
            prompt = "总结架构规范",
            slots = listOf(ArenaSlotConfig(p1, "m1"), ArenaSlotConfig(p2, "m2")),
            settings = globalSettings,
            systemPromptOverride = "基础系统提示",
            workspaceRagSection = ragSnippet,
        )
        assertEquals(2, finalState.slots.size)
        assertEquals(2, seenSystemPrompts.size)
        assertTrue(seenSystemPrompts.all { it.contains("[来源: docs/spec.md#L1-L5]") })
    }
}
