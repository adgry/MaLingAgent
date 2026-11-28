package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.ui.components.ChatRenderItem
import cn.adgry.maling.ui.components.ProcessStep
import cn.adgry.maling.ui.components.buildTimelineHeaderSummary
import cn.adgry.maling.ui.components.groupMessagesForDisplay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wave 19 Track 5：验证多步工具调用轮次的思考文本与 `thinkingMs` 持久化，
 * 以及与 `ChatTurnGrouper` / `buildTimelineHeaderSummary` 的端到端衔接。
 */
class AgentEngineThinkingTest {

    private fun newEngine(): AgentEngine = AgentEngine(
        settings = { AppSettings() },
        plugins = { emptyList() },
        requestApproval = { false },
    )

    private val openAiProvider = ProviderConfig(
        id = "p1",
        type = ProviderType.OPENAI_COMPAT,
        baseUrl = "https://example.com/v1",
    )

    @Test
    fun thinkingAndThinkingMsPersistAcrossIntermediateToolCallRound() {
        val engine = newEngine()
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_round1"
        var session = ChatSession(
            id = "s1",
            messages = listOf(
                Message(id = "u1", role = "user", content = "写个配置并核对"),
                Message(id = assistantId, role = "assistant"),
            ),
        )
        var fakeNow = 10_000L

        // Round 1：先流出 reasoning_content，再切入 tool_calls（首帧仅含 id 无 name，次帧补 name 与 args）
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"reasoning_content":"先规划 JSON 字段结构"}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )
        fakeNow = 14_200L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"arguments":""}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )
        // 即使首帧 ToolCallDelta 尚未携带 function.name，也应已结算 4200ms 思考时长
        assertEquals(4_200L, session.messages.last().thinkingMs)

        fakeNow = 15_500L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"name":"fs_write","arguments":"{\"path\":\"demo.json\",\"content\":\"{}\"}"}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )

        val settledToolCalls = listOf(
            ToolCall(id = "call_1", name = "fs_write", argsJson = """{"path":"demo.json","content":"{}"}"""),
        )
        val settledRound1 = engine.finalizeTurnMessage(
            msg = session.messages.last(),
            state = state,
            activeModel = "deepseek-v4",
            toolCalls = settledToolCalls,
            inTok = 120L,
            outTok = 80L,
            cacheTok = 0L,
            firstTokMs = 300L,
            totalMs = 5_500L,
            nowMs = 15_500L,
        )
        assertEquals("先规划 JSON 字段结构", settledRound1.thinking)
        assertEquals(4_200L, settledRound1.thinkingMs)
        assertEquals(10_000L, settledRound1.thinkStartAt)
        assertEquals(1, settledRound1.toolCalls.size)

        // 组合成完整多轮会话（Round 1 思考+工具 -> tool 结果 -> Round 2 最终回答），验证时间线头同时含“思考了 4 秒”与“完成 1 个步骤”
        val fullMessages = listOf(
            Message(id = "u1", role = "user", content = "写个配置并核对"),
            settledRound1,
            Message(
                id = "t1",
                role = "tool",
                toolCallId = "call_1",
                toolName = "fs_write",
                toolResult = "ok",
                toolStatus = ToolStatus.DONE,
            ),
            Message(id = "a_round2", role = "assistant", content = "已完成 demo.json 写入。"),
        )
        val renderItems = groupMessagesForDisplay(
            messages = fullMessages,
            toolResults = emptyMap(),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )
        val turn = renderItems.filterIsInstance<ChatRenderItem.AssistantTurn>().single()
        assertTrue(turn.processSteps.any { it is ProcessStep.Thought && it.text == "先规划 JSON 字段结构" })
        assertEquals(4_200L, turn.totalThinkingMs)
        val summary = buildTimelineHeaderSummary(
            turn = turn,
            isActiveRun = false,
            liveElapsedSec = 0,
            awaitingApproval = false,
        )
        assertEquals("思考了 4 秒 · 完成 1 个步骤", summary)
    }

    @Test
    fun finalizeTurnMessageSettlesUnsettledThinkingWhenStreamEndsWithoutDelta() {
        val engine = newEngine()
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_think_only"
        var session = ChatSession(
            id = "s2",
            messages = listOf(Message(id = assistantId, role = "assistant")),
        )
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"reasoning_content":"单帧思考片段"}}]}""",
            state, assistantId, session, {}, nowProvider = { 20_000L },
        )
        // 流在 3 秒后直接结束（未收到正文 Delta 或 ToolCallDelta），finalizeTurnMessage 仍应结算 thinkingMs=3000ms
        val settled = engine.finalizeTurnMessage(
            msg = session.messages.single(),
            state = state,
            activeModel = "deepseek-r1",
            toolCalls = emptyList(),
            inTok = 50L,
            outTok = 30L,
            cacheTok = 0L,
            firstTokMs = 0L,
            totalMs = 3_000L,
            nowMs = 23_000L,
            fallbackBlankContent = "(空回复)",
        )
        assertEquals("单帧思考片段", settled.thinking)
        assertEquals(3_000L, settled.thinkingMs)
        assertEquals("(空回复)", settled.content)
    }

    @Test
    fun zeroReasoningToolRoundLeavesThinkingNullAndRendersStepCountOnly() {
        val engine = newEngine()
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_no_think"
        var session = ChatSession(
            id = "s3",
            messages = listOf(Message(id = assistantId, role = "assistant")),
        )
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"c1","type":"function","function":{"name":"fs_list","arguments":"{}"}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { 30_000L },
        )
        val settled = engine.finalizeTurnMessage(
            msg = session.messages.single(),
            state = state,
            activeModel = "deepseek-v4-1-flash-1017",
            toolCalls = listOf(ToolCall(id = "c1", name = "fs_list", argsJson = "{}")),
            inTok = 100L,
            outTok = 20L,
            cacheTok = 0L,
            firstTokMs = 200L,
            totalMs = 1_000L,
            nowMs = 31_000L,
        )
        assertNull(settled.thinking)
        assertEquals(0L, settled.thinkingMs)

        val renderItems = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "列出文件"),
                settled,
                Message(id = "t1", role = "tool", toolCallId = "c1", toolName = "fs_list", toolResult = "a.txt", toolStatus = ToolStatus.DONE),
                Message(id = "a2", role = "assistant", content = "目录下有 a.txt"),
            ),
            toolResults = emptyMap(),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )
        val turn = renderItems.filterIsInstance<ChatRenderItem.AssistantTurn>().single()
        assertEquals(
            "完成 1 个步骤",
            buildTimelineHeaderSummary(turn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )
    }

    @Test
    fun chunkedLargeToolCallDeltaAggregatesInPlaceLosslessly() {
        val engine = newEngine()
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_large_tool"
        var session = ChatSession(
            id = "s4",
            messages = listOf(Message(id = assistantId, role = "assistant")),
        )
        var updateCount = 0
        var fakeNow = 50_000L

        // 首帧仅建立工具 ID 与名称（立即刷写）
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_big","type":"function","function":{"name":"fs_write","arguments":"{\"path\":\"big.txt\",\"content\":\""}}]}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        val entryRef = state.toolAgg[0]!!
        assertEquals("call_big", entryRef.id)
        assertEquals("fs_write", entryRef.name)
        assertEquals(1, updateCount)

        // 连续流式注入 500 个 80 字符片段（40 KB），仅间隔 1ms，验证原地追加且 UI 刷写被节流
        val chunk = "A".repeat(80)
        for (i in 0 until 500) {
            fakeNow += 1L
            session = engine.onLine(
                openAiProvider,
                """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"$chunk"}}]}}]}""",
                state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
            )
        }
        fakeNow += 1L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"}"}}]}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )

        // 原地聚合未替换 ToolAggEntry 实例，且 501 次 1ms 增量下刷写次数远小于总帧数
        assertTrue(state.toolAgg[0] === entryRef)
        assertTrue("Expected throttled updates < 20, got $updateCount", updateCount in 2..19)

        val expectedArgs = """{"path":"big.txt","content":"${"A".repeat(40_000)}"}"""
        assertEquals(expectedArgs, entryRef.args.toString())

        val settled = engine.finalizeTurnMessage(
            msg = session.messages.single(),
            state = state,
            activeModel = "gpt-6",
            toolCalls = listOf(ToolCall(id = entryRef.id, name = entryRef.name, argsJson = entryRef.args.toString())),
            inTok = 200L,
            outTok = 10_000L,
            cacheTok = 0L,
            firstTokMs = 150L,
            totalMs = 600L,
            nowMs = fakeNow,
        )
        assertEquals(expectedArgs, settled.toolCalls.single().argsJson)
    }

    @Test
    fun throttledTextAndThinkingDeltasSettleLosslesslyOnTurnEnd() {
        val engine = newEngine()
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_throttle"
        var session = ChatSession(
            id = "s5",
            messages = listOf(Message(id = assistantId, role = "assistant")),
        )
        var updateCount = 0
        var fakeNow = 100_000L

        // 首帧思考立刻刷写（updateCount = 1），后续 10ms 内的思考增量被节流暂存
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"reasoning_content":"想1"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(1, updateCount)
        assertEquals("想1", session.messages.single().thinking)

        fakeNow += 10L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"reasoning_content":"想2"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(1, updateCount) // 节流中未触发额外 patch
        assertTrue(state.pendingFlush)

        // 首帧正文切入：同时结算思考时长并把暂存的“想2”一并刷出（updateCount = 2）
        fakeNow += 15L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"content":"你"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(2, updateCount)
        assertEquals("想1想2", session.messages.single().thinking)
        assertEquals(25L, session.messages.single().thinkingMs)
        assertEquals("你", session.messages.single().content)

        // 紧随其后的高频正文 token（间隔 10ms）被节流不触发 UI patch
        fakeNow += 10L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"content":"好"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        fakeNow += 10L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"content":"，世界"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(2, updateCount)
        assertEquals("你", session.messages.single().content) // 尚未到 60ms 窗口

        // 到达 60ms 后刷写一次（updateCount = 3）
        fakeNow += 50L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"content":"！"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(3, updateCount)
        assertEquals("你好，世界！", session.messages.single().content)

        // 尾帧高频增量留在缓冲中，最终由 finalizeTurnMessage 100% 无损结算
        fakeNow += 5L
        session = engine.onLine(
            openAiProvider,
            """data: {"choices":[{"delta":{"content":"完结。"}}]}""",
            state, assistantId, session, { updateCount++ }, nowProvider = { fakeNow },
        )
        assertEquals(3, updateCount)
        val settled = engine.finalizeTurnMessage(
            msg = session.messages.single(),
            state = state,
            activeModel = "gpt-6-luna",
            toolCalls = emptyList(),
            inTok = 30L,
            outTok = 12L,
            cacheTok = 0L,
            firstTokMs = 25L,
            totalMs = 100L,
            nowMs = fakeNow,
        )
        assertEquals("想1想2", settled.thinking)
        assertEquals(25L, settled.thinkingMs)
        assertEquals("你好，世界！完结。", settled.content)
    }

    @Test
    fun projectSpaceResolutionPinnedMergeAndInstructionsInjectionWorkCleanly() {
        val androidProj = ProjectSpace(
            id = "proj-1",
            name = "Android Core",
            description = "移动端核心架构",
            instructions = "遵循 Kotlin 惯用法与零主线程 IO。",
            pinnedWorkspaceFiles = listOf("README.md", " docs/arch.md ", ""),
        )
        val blankInstrProj = ProjectSpace(
            id = "proj-2",
            name = "Scratch",
            instructions = "   ",
        )
        val settings = AppSettings(projects = listOf(androidProj, blankInstrProj))

        // 1. 大小写不敏感匹配与空白 folder 安全返回 null
        assertNull(AgentEngine.resolveProjectSpace(settings, ""))
        assertNull(AgentEngine.resolveProjectSpace(settings, "   "))
        assertNull(AgentEngine.resolveProjectSpace(settings, "Unknown"))
        assertEquals(
            "proj-1",
            AgentEngine.resolveProjectSpace(settings, "  android core ")?.id,
        )

        // 2. 固定知识文件合并：保持“先项目后会话”顺序、去重、跳过空白
        val merged = AgentEngine.mergeProjectPinnedFiles(
            project = androidProj,
            sessionPinned = listOf("docs/arch.md", "src/Main.kt", "  ", "README.md"),
        )
        assertEquals(listOf("README.md", "docs/arch.md", "src/Main.kt"), merged)
        assertEquals(listOf("only.md"), AgentEngine.mergeProjectPinnedFiles(null, listOf(" only.md ", "only.md")))

        // 3. 项目指令格式化与全局/会话提示词组合（Wave 22 #327 P1 #2：会话 systemPrompt 替换全局提示词，并保留项目空间指令）
        assertEquals("", AgentEngine.buildProjectInstructionsSection(null))
        assertEquals("", AgentEngine.buildProjectInstructionsSection(blankInstrProj))
        val formatted = AgentEngine.buildProjectInstructionsSection(androidProj)
        assertTrue(formatted.contains("[项目空间指令 · Android Core]"))
        assertTrue(formatted.contains("遵循 Kotlin 惯用法与零主线程 IO。"))

        // 会话级 systemPrompt 覆盖 globalPrompt（不再重复注入 globalPrompt），同时保留追加的 [项目空间指令]
        val overridden = AgentEngine.composeBasePromptWithProject(
            globalPrompt = "GLOBAL_BASE",
            project = androidProj,
            sessionSystemPrompt = "SESSION_OVERRIDE",
        )
        assertTrue(overridden.startsWith("SESSION_OVERRIDE"))
        assertTrue(!overridden.contains("GLOBAL_BASE"))
        assertTrue(overridden.contains("[项目空间指令 · Android Core]"))

        // 无会话覆盖时保留 globalPrompt 并追加 [项目空间指令]
        val inheritedGlobal = AgentEngine.composeBasePromptWithProject(
            globalPrompt = "GLOBAL_BASE",
            project = androidProj,
            sessionSystemPrompt = "",
        )
        assertTrue(inheritedGlobal.startsWith("GLOBAL_BASE"))
        assertTrue(inheritedGlobal.contains("[项目空间指令 · Android Core]"))

        // 无项目指令时保持既有优先级（会话覆盖 > 全局）
        assertEquals(
            "SESSION_OVERRIDE",
            AgentEngine.composeBasePromptWithProject("GLOBAL_BASE", blankInstrProj, "SESSION_OVERRIDE"),
        )
        assertEquals(
            "GLOBAL_BASE",
            AgentEngine.composeBasePromptWithProject("GLOBAL_BASE", null, ""),
        )

        // 4. fs_edit 纳入检查点自动捕获（Wave 22 #329 #2）
        assertTrue("fs_edit" in AgentEngine.CHECKPOINT_MUTATING_TOOLS)
        assertEquals(
            listOf("src/App.kt"),
            AgentEngine.extractCheckpointTargetPaths(
                "fs_edit",
                """{"path":"src/App.kt","old_text":"foo","new_text":"bar"}""",
            ),
        )

        // 5. ContextBudgetAnalyzer 准确反映项目空间的指令、默认工具方案与 @知识库 RAG 继承（Wave 22 #327 P1 #3）
        val ragChatProject = androidProj.copy(
            defaultToolProfile = "chat_only",
            workspaceRagEnabled = true,
        )
        val projectSettings = AppSettings(projects = listOf(ragChatProject))
        val projectSession = ChatSession(id = "s_proj", folder = "Android Core")
        val report = ContextBudgetAnalyzer.analyze(
            session = projectSession,
            settings = projectSettings,
            systemPrompt = "GLOBAL_BASE",
            memoryText = "",
            enabledToolCount = 20,
            effectiveWindow = 128_000L,
        )
        assertEquals(0, report.enabledToolCount) // 继承项目 defaultToolProfile = chat_only
        assertTrue(report.workspaceRagEnabled)  // 继承项目 workspaceRagEnabled = true
        assertTrue(report.slices.any { it.colorKey == ContextBudgetAnalyzer.KEY_RAG && it.tokens > 0L })
        val noProjectReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s_plain", folder = ""),
            settings = projectSettings,
            systemPrompt = "GLOBAL_BASE",
            memoryText = "",
            enabledToolCount = 20,
            effectiveWindow = 128_000L,
        )
        val projSysTok = report.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens
        val plainSysTok = noProjectReport.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens
        assertTrue("Expected project instructions to increase system tokens ($projSysTok > $plainSysTok)", projSysTok > plainSysTok)
    }
}
