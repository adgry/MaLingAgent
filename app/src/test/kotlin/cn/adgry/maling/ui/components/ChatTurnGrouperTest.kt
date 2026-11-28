package cn.adgry.maling.ui.components

import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatTurnGrouperTest {

    @Test
    fun skipsSystemAndAbsorbsToolMessagesWithoutGhostItems() {
        val tc1 = ToolCall(id = "tc1", name = "fs_read", argsJson = """{"path":"README.md"}""")
        val toolMsg = Message(
            id = "m_tool1",
            role = "tool",
            toolCallId = "tc1",
            toolName = "fs_read",
            toolStatus = ToolStatus.DONE,
            toolResult = "# Hello",
            toolMs = 120L,
        )
        val messages = listOf(
            Message(id = "m_sys", role = "system", content = "You are helpful."),
            Message(id = "m_u1", role = "user", content = "Read README"),
            Message(id = "m_a1", role = "assistant", thinking = "Need to inspect README", thinkingMs = 1800L, toolCalls = listOf(tc1)),
            toolMsg,
            Message(id = "m_a2", role = "assistant", content = "README says Hello."),
        )

        val items = groupMessagesForDisplay(
            messages = messages,
            toolResults = mapOf("tc1" to toolMsg),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )

        assertEquals(2, items.size)
        val userTurn = items[0] as ChatRenderItem.UserTurn
        assertEquals("u:m_u1", userTurn.stableKey)
        assertTrue(userTurn.containsMessageId("m_u1"))
        assertFalse(userTurn.containsMessageId("m_sys"))

        val assistantTurn = items[1] as ChatRenderItem.AssistantTurn
        assertEquals("a:m_a1", assistantTurn.stableKey)
        assertEquals("m_a1", assistantTurn.leadMessageId)
        assertEquals("m_a2", assistantTurn.anchorMessage.id)
        assertEquals(1, assistantTurn.totalToolCount)
        assertEquals(1800L, assistantTurn.totalThinkingMs)
        assertTrue(assistantTurn.hasFinalProse)
        assertEquals(2, assistantTurn.processSteps.size)
        assertTrue(assistantTurn.processSteps[0] is ProcessStep.Thought)
        assertTrue(assistantTurn.processSteps[1] is ProcessStep.ToolStep)
    }

    @Test
    fun mergesMultiRoundToolCallsAndThoughtsIntoSingleAssistantTurn() {
        val tc1 = ToolCall(id = "tc1", name = "fs_list", argsJson = """{"path":"src"}""")
        val tc2 = ToolCall(id = "tc2", name = "fs_read", argsJson = """{"path":"src/Main.kt"}""")
        val tc3 = ToolCall(id = "tc3", name = "python_run", argsJson = """{"code":"print(42)"}""")
        val r1 = Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_list", toolStatus = ToolStatus.DONE, toolResult = "Main.kt")
        val r2 = Message(id = "t2", role = "tool", toolCallId = "tc2", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "fun main(){}")
        val r3 = Message(id = "t3", role = "tool", toolCallId = "tc3", toolName = "python_run", toolStatus = ToolStatus.DONE, toolResult = "42")

        val messages = listOf(
            Message(id = "u1", role = "user", content = "Analyze project"),
            Message(id = "a1", role = "assistant", thinking = "Step 1 thought", thinkingMs = 2000L, content = "先列目录", toolCalls = listOf(tc1)),
            r1,
            Message(id = "a2", role = "assistant", thinking = "Step 2 thought", thinkingMs = 3100L, toolCalls = listOf(tc2, tc3)),
            r2,
            r3,
            Message(id = "a3", role = "assistant", thinking = "Final synthesis", thinkingMs = 900L, content = "分析完成，结果是 42。"),
        )

        val items = groupMessagesForDisplay(
            messages = messages,
            toolResults = mapOf("tc1" to r1, "tc2" to r2, "tc3" to r3),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )

        assertEquals(2, items.size)
        val turn = items[1] as ChatRenderItem.AssistantTurn
        assertEquals("a1", turn.leadMessageId)
        assertEquals("a3", turn.anchorMessage.id)
        assertEquals(3, turn.totalToolCount)
        assertEquals(6000L, turn.totalThinkingMs)
        assertTrue(turn.hasFinalProse)

        // All intermediate assistant, tool, and anchor IDs resolve to this grouped turn
        for (id in listOf("a1", "a2", "a3", "t1", "t2", "t3")) {
            assertTrue("Expected turn to contain $id", turn.containsMessageId(id))
        }
        assertFalse(turn.containsMessageId("u1"))

        // Order preserved: Thought(a1), TransitionNote(a1), ToolStep(tc1), Thought(a2), ToolStep(tc2), ToolStep(tc3), Thought(a3)
        assertEquals(7, turn.processSteps.size)
        assertTrue(turn.processSteps[0] is ProcessStep.Thought)
        val note = turn.processSteps[1] as ProcessStep.TransitionNote
        assertEquals("先列目录", note.text)
        assertEquals("tc1", (turn.processSteps[2] as ProcessStep.ToolStep).call.id)
        assertTrue(turn.processSteps[3] is ProcessStep.Thought)
        assertEquals("tc2", (turn.processSteps[4] as ProcessStep.ToolStep).call.id)
        assertEquals("tc3", (turn.processSteps[5] as ProcessStep.ToolStep).call.id)
        assertEquals("Final synthesis", (turn.processSteps[6] as ProcessStep.Thought).text)
    }

    @Test
    fun neverMergesAcrossContextBoundaryAndSetsBoundaryFlags() {
        val tc1 = ToolCall(id = "tc1", name = "fs_read", argsJson = """{"path":"a.txt"}""")
        val r1 = Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "ok")

        // Boundary directly on intermediate assistant message prevents merging next assistant message
        val messages = listOf(
            Message(id = "u1", role = "user", content = "Hi"),
            Message(id = "a1", role = "assistant", toolCalls = listOf(tc1)),
            r1,
            Message(id = "a2", role = "assistant", content = "After boundary"),
            Message(id = "u2", role = "user", content = "Next"),
        )

        val items = groupMessagesForDisplay(
            messages = messages,
            toolResults = mapOf("tc1" to r1),
            contextBoundaryMsgId = "a1",
            isSessionRunning = false,
        )

        assertEquals(4, items.size)
        val firstAssistant = items[1] as ChatRenderItem.AssistantTurn
        val secondAssistant = items[2] as ChatRenderItem.AssistantTurn
        assertEquals("a1", firstAssistant.leadMessageId)
        assertTrue(firstAssistant.showBoundaryAfter)
        assertEquals("a2", secondAssistant.leadMessageId)
        assertFalse(secondAssistant.showBoundaryAfter)

        // Boundary on a user turn sets UserTurn.showBoundaryAfter
        val itemsUserBoundary = groupMessagesForDisplay(
            messages = messages,
            toolResults = mapOf("tc1" to r1),
            contextBoundaryMsgId = "u1",
            isSessionRunning = false,
        )
        assertTrue((itemsUserBoundary[0] as ChatRenderItem.UserTurn).showBoundaryAfter)
        // Without boundary on a1, a1 + r1 + a2 merge into one AssistantTurn
        assertEquals(3, itemsUserBoundary.size)
    }

    @Test
    fun formatClaudeToolStepCoversBuiltInCategoriesAndFallbacks() {
        val search = formatClaudeToolStep(ToolCall("1", "web_search", """{"query":"Huawei Mate 80"}"""))
        assertEquals("正在搜索", search.first)
        assertEquals("已搜索", search.second)
        assertEquals("「Huawei Mate 80」", search.third)

        val read = formatClaudeToolStep(ToolCall("2", "fs_read", """{"path":"/root/workspace/docs/README.md"}"""))
        assertEquals("正在阅读", read.first)
        assertEquals("已阅读", read.second)
        assertEquals("docs/README.md", read.third)

        val write = formatClaudeToolStep(ToolCall("3", "fs_write", """{"path":"app/Main.kt"}"""))
        assertEquals("正在编写", write.first)
        assertEquals("已编写", write.second)
        assertEquals("app/Main.kt", write.third)

        val rag = formatClaudeToolStep(ToolCall("4", "workspace_rag_search", """{"query":"权限审批"}"""))
        assertEquals("正在检索知识库", rag.first)
        assertEquals("已检索知识库", rag.second)
        assertEquals("「权限审批」", rag.third)

        val web = formatClaudeToolStep(ToolCall("5", "browser_render", """{"url":"https://developer.android.com/compose"}"""))
        assertEquals("正在查阅网页", web.first)
        assertEquals("已查阅网页", web.second)
        assertEquals("developer.android.com", web.third)

        val shell = formatClaudeToolStep(ToolCall("6", "linux_exec", """{"command":"ls -la"}"""))
        assertEquals("正在沙箱运行", shell.first)
        assertEquals("已沙箱运行", shell.second)
        assertEquals("ls -la", shell.third)

        val memSave = formatClaudeToolStep(ToolCall("7", "memory_save", """{"title":"用户偏好"}"""))
        assertEquals("正在更新长期记忆", memSave.first)
        assertEquals("已更新长期记忆", memSave.second)
        assertEquals("用户偏好", memSave.third)

        val mcp = formatClaudeToolStep(ToolCall("8", "mcp__github__list_issues", """{"query":"bug"}"""))
        assertEquals("正在调用扩展", mcp.first)
        assertEquals("已调用扩展", mcp.second)
        assertTrue(mcp.third.contains("github / list_issues"))

        // Partial/truncated streaming JSON fallback should still extract target cleanly
        val partial = formatClaudeToolStep(ToolCall("9", "fs_read", """{"path":"notes/plan.md", "offset": """))
        assertEquals("notes/plan.md", partial.third)
    }

    @Test
    fun buildTimelineHeaderSummaryFormatsLiveApprovalAndCompletedStates() {
        val tc1 = ToolCall("tc1", "fs_read", """{"path":"README.md"}""")
        val liveItems = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Check"),
                Message(id = "a1", role = "assistant", thinking = "Inspecting...", toolCalls = listOf(tc1)),
            ),
            toolResults = emptyMap(),
            contextBoundaryMsgId = null,
            isSessionRunning = true,
        )
        val liveTurn = liveItems[1] as ChatRenderItem.AssistantTurn
        assertFalse(liveTurn.hasFinalProse)
        assertTrue((liveTurn.processSteps[1] as ProcessStep.ToolStep).isRunning)

        // Approval priority
        assertEquals(
            "需要确认操作",
            buildTimelineHeaderSummary(liveTurn, isActiveRun = true, liveElapsedSec = 3, awaitingApproval = true),
        )
        // Active tool phase
        assertEquals(
            "正在阅读 README.md…",
            buildTimelineHeaderSummary(liveTurn, isActiveRun = true, liveElapsedSec = 3, awaitingApproval = false),
        )

        // Live thinking-only phase
        val thinkOnlyItems = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Think"),
                Message(id = "a1", role = "assistant", thinking = "Working it out..."),
            ),
            toolResults = emptyMap(),
            contextBoundaryMsgId = null,
            isSessionRunning = true,
        )
        val thinkOnlyTurn = thinkOnlyItems[1] as ChatRenderItem.AssistantTurn
        assertTrue((thinkOnlyTurn.processSteps[0] as ProcessStep.Thought).isStreaming)
        assertEquals(
            "正在思考…",
            buildTimelineHeaderSummary(thinkOnlyTurn, isActiveRun = true, liveElapsedSec = 0, awaitingApproval = false),
        )
        assertEquals(
            "正在思考 · 4s",
            buildTimelineHeaderSummary(thinkOnlyTurn, isActiveRun = true, liveElapsedSec = 4, awaitingApproval = false),
        )

        // Completed with thought + 3 steps
        val rDone = Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "ok")
        val doneTurn = ChatRenderItem.AssistantTurn(
            leadMessageId = "a1",
            anchorMessage = Message(id = "a2", role = "assistant", content = "Done!"),
            processSteps = listOf(
                ProcessStep.Thought("a1", "Deep analysis", 5800L, isStreaming = false),
                ProcessStep.ToolStep(tc1, rDone, "正在阅读", "已阅读", "README.md", isRunning = false, isError = false),
            ),
            allMessageIds = setOf("a1", "t1", "a2"),
            allToolCalls = listOf(tc1, tc1, tc1),
            totalThinkingMs = 5800L,
            totalToolCount = 3,
            hasFinalProse = true,
            showBoundaryAfter = false,
        )
        assertEquals(
            "思考了 6 秒 · 完成 3 个步骤",
            buildTimelineHeaderSummary(doneTurn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )

        // Completed thought only
        val thoughtDone = doneTurn.copy(allToolCalls = emptyList(), totalToolCount = 0, totalThinkingMs = 5100L)
        assertEquals(
            "思考了 5 秒",
            buildTimelineHeaderSummary(thoughtDone, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )

        // Completed tools only
        val toolsOnlyDone = doneTurn.copy(
            processSteps = listOf(doneTurn.processSteps[1]),
            totalThinkingMs = 0L,
        )
        assertEquals(
            "完成 3 个步骤",
            buildTimelineHeaderSummary(toolsOnlyDone, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )
    }

    @Test
    fun marksToolErrorAndDeniedCleanly() {
        val tcErr = ToolCall("e1", "shell_exec", """{"command":"bad_cmd"}""")
        val tcDen = ToolCall("d1", "fs_delete", """{"path":"important.txt"}""")
        val rErr = Message(id = "te", role = "tool", toolCallId = "e1", toolName = "shell_exec", toolStatus = ToolStatus.ERROR, toolResult = "exit 127")
        val rDen = Message(id = "td", role = "tool", toolCallId = "d1", toolName = "fs_delete", toolStatus = ToolStatus.DENIED, toolResult = "denied")

        val items = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Run"),
                Message(id = "a1", role = "assistant", toolCalls = listOf(tcErr, tcDen)),
                rErr,
                rDen,
                Message(id = "a2", role = "assistant", content = "Command failed."),
            ),
            toolResults = mapOf("e1" to rErr, "d1" to rDen),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )

        val turn = items[1] as ChatRenderItem.AssistantTurn
        val step0 = turn.processSteps[0] as ProcessStep.ToolStep
        val step1 = turn.processSteps[1] as ProcessStep.ToolStep
        assertTrue(step0.isError)
        assertFalse(step0.isRunning)
        assertTrue(step1.isError)
        assertFalse(step1.isRunning)
    }
}
