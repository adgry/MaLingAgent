package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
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
}
