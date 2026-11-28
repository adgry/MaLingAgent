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
        assertEquals(1, assistantTurn.completedToolCount)
        assertEquals(0, assistantTurn.abortedToolCount)
        assertEquals(0, assistantTurn.errorToolCount)
        assertEquals(1800L, assistantTurn.totalThinkingMs)
        assertTrue(assistantTurn.hasFinalProse)
        assertEquals(2, assistantTurn.processSteps.size)
        assertTrue(assistantTurn.processSteps[0] is ProcessStep.Thought)
        assertTrue(assistantTurn.processSteps[1] is ProcessStep.ToolStep)
    }

    @Test
    fun mergesMultiRoundToolCallsAndAggregatesTokensAndDuration() {
        val tc1 = ToolCall(id = "tc1", name = "fs_list", argsJson = """{"path":"src"}""")
        val tc2 = ToolCall(id = "tc2", name = "fs_read", argsJson = """{"path":"src/Main.kt"}""")
        val tc3 = ToolCall(id = "tc3", name = "python_run", argsJson = """{"code":"print(42)"}""")
        val r1 = Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_list", toolStatus = ToolStatus.DONE, toolResult = "Main.kt")
        val r2 = Message(id = "t2", role = "tool", toolCallId = "tc2", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "fun main(){}")
        val r3 = Message(id = "t3", role = "tool", toolCallId = "tc3", toolName = "python_run", toolStatus = ToolStatus.DONE, toolResult = "42")

        val messages = listOf(
            Message(id = "u1", role = "user", content = "Analyze project"),
            Message(
                id = "a1",
                role = "assistant",
                thinking = "Step 1 thought",
                thinkingMs = 2000L,
                totalMs = 2400L,
                inputTokens = 1000L,
                outputTokens = 120L,
                cachedTokens = 200L,
                content = "先列目录",
                toolCalls = listOf(tc1),
            ),
            r1,
            Message(
                id = "a2",
                role = "assistant",
                thinking = "Step 2 thought",
                thinkingMs = 3100L,
                totalMs = 3500L,
                inputTokens = 1400L,
                outputTokens = 180L,
                cachedTokens = 500L,
                toolCalls = listOf(tc2, tc3),
            ),
            r2,
            r3,
            Message(
                id = "a3",
                role = "assistant",
                thinking = "Final synthesis",
                thinkingMs = 900L,
                totalMs = 1100L,
                inputTokens = 1800L,
                outputTokens = 250L,
                cachedTokens = 900L,
                content = "分析完成，结果是 42。",
            ),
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
        assertEquals(3, turn.completedToolCount)
        assertEquals(6000L, turn.totalThinkingMs)
        assertEquals(7000L, turn.totalDurationMs)
        assertEquals(4200, turn.totalInputTokens)
        assertEquals(550, turn.totalOutputTokens)
        assertEquals(1600, turn.totalCachedTokens)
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
        assertEquals(
            "思考了 6 秒 · 完成 3 个步骤",
            buildTimelineHeaderSummary(turn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )
    }

    @Test
    fun neverMergesAcrossContextBoundaryAndHandlesOrphanToolBoundary() {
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
        assertEquals(3, itemsUserBoundary.size)

        // Orphan tool message right after a user message with boundary id attaches boundary to preceding item
        val orphanOnUser = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Hello"),
                Message(id = "t_orphan", role = "tool", toolCallId = "missing", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "orphan"),
                Message(id = "u2", role = "user", content = "After orphan"),
            ),
            toolResults = emptyMap(),
            contextBoundaryMsgId = "t_orphan",
            isSessionRunning = false,
        )
        assertEquals(2, orphanOnUser.size)
        assertTrue((orphanOnUser[0] as ChatRenderItem.UserTurn).showBoundaryAfter)
        assertFalse((orphanOnUser[1] as ChatRenderItem.UserTurn).showBoundaryAfter)
    }

    @Test
    fun formatClaudeToolStepCoversBuiltInCategoriesAndStreamingFallbacks() {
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

        // Partial/truncated streaming JSON with unclosed trailing string & escaped quotes
        val partial = formatClaudeToolStep(
            ToolCall("9", "fs_write", """{"path":"notes/\"quoted\"_plan.md","content":"line1\nline2"""),
        )
        assertEquals("notes/\"quoted\"_plan.md", partial.third)

        val unclosedPath = parseClaudeToolArgs("""{"path":"docs/streaming_half""")
        assertEquals("docs/streaming_half", unclosedPath["path"])

        // Huge (> 4096 bytes) args skip full JSON parse but still extract leading fields within 2048 chars
        val hugePayload = """{"path":"config/app.json","content":"${"x".repeat(6000)}"}"""
        val hugeParsed = parseClaudeToolArgs(hugePayload)
        assertEquals("config/app.json", hugeParsed["path"])

        // Wave 20 #297 P1 #1: oversized 10KB "content" BEFORE "path" skips value in-place so tail "path" is still extracted
        val hugeContentFirst = """{"content":"${"line with \"quotes\"\n".repeat(600)}","path":"src/App.kt"}"""
        assertTrue(hugeContentFirst.length > 10_000)
        val tailPathParsed = parseClaudeToolArgs(hugeContentFirst)
        assertEquals("src/App.kt", tailPathParsed["path"])
        val stepFromHuge = formatClaudeToolStep(ToolCall("huge_tail", "fs_write", hugeContentFirst))
        assertEquals("正在编写", stepFromHuge.first)
        assertEquals("已编写", stepFromHuge.second)
        assertTrue(stepFromHuge.third.endsWith("App.kt"))

        // Wave 21 #314 P1 #3: top-level key takes precedence over nested key & malformed \u escape does not eat closing quote
        val nestedFirst = """{"edits":[{"path":"inner.kt","body":"${"a".repeat(5000)}"}],"path":"real.kt"}"""
        assertEquals("real.kt", scanJsonFieldsLenient(nestedFirst)["path"])
        val badUnicode = """{"note":"bad \u1","path":"safe.kt"}"""
        assertEquals("safe.kt", scanJsonFieldsLenient(badUnicode)["path"])

        // Bounded cache cap check (never exceeds 512 entries)
        repeat(600) { i ->
            formatClaudeToolStep(ToolCall("cache_$i", "fs_read", """{"path":"f_$i.kt"}"""))
        }
        assertTrue(toolStepFormatCacheSize() <= 512)
    }

    @Test
    fun formatToolArgsForDisplayUnescapesMultilineContent() {
        val raw = """{"path":"config_sample.json","content":"{\n  \"schema_version\": 2,\n  \"name\": \"maling\"\n}"}"""
        val sections = formatToolArgsForDisplay(raw)
        assertEquals(2, sections.size)
        assertEquals("path", sections[0].key)
        assertEquals("config_sample.json", sections[0].value)
        assertEquals("content", sections[1].key)
        assertTrue(sections[1].value.contains("\n"))
        assertTrue(sections[1].value.contains("\"schema_version\": 2"))
        assertFalse(sections[1].value.contains("\\\"schema_version\\\""))
    }

    @Test
    fun buildTimelineHeaderSummaryFormatsLiveApprovalCompletedAndAbortedStates() {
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
        val liveToolStep = liveTurn.processSteps[1] as ProcessStep.ToolStep
        assertTrue(liveToolStep.isRunning)
        assertFalse(liveToolStep.isAborted)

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
            completedToolCount = 3,
        )
        assertEquals(
            "思考了 6 秒 · 完成 3 个步骤",
            buildTimelineHeaderSummary(doneTurn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )

        // Completed thought only
        val thoughtDone = doneTurn.copy(allToolCalls = emptyList(), totalToolCount = 0, completedToolCount = 0, totalThinkingMs = 5100L)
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

        // Thinking duration recorded (>0ms) with tools shows both even if thought text wasn't populated
        val timedWithTools = doneTurn.copy(
            processSteps = listOf(doneTurn.processSteps[1]),
            totalThinkingMs = 4200L,
        )
        assertEquals(
            "思考了 4 秒 · 完成 3 个步骤",
            buildTimelineHeaderSummary(timedWithTools, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )
    }

    @Test
    fun marksAbortedAndFailedToolStepsWithoutReportingCompleted() {
        val tcOk = ToolCall("ok1", "fs_read", """{"path":"a.kt"}""")
        val tcAborted = ToolCall("ab1", "fs_write", """{"path":"b.kt"}""")
        val rOk = Message(id = "t_ok", role = "tool", toolCallId = "ok1", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "ok")
        val rPending = Message(id = "t_ab", role = "tool", toolCallId = "ab1", toolName = "fs_write", toolStatus = ToolStatus.AWAITING_APPROVAL)

        // Session stopped while second tool was still awaiting approval
        val abortedItems = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Edit"),
                Message(id = "a1", role = "assistant", toolCalls = listOf(tcOk, tcAborted)),
                rOk,
                rPending,
            ),
            toolResults = mapOf("ok1" to rOk, "ab1" to rPending),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )
        val abortedTurn = abortedItems[1] as ChatRenderItem.AssistantTurn
        val okStep = abortedTurn.processSteps[0] as ProcessStep.ToolStep
        val abStep = abortedTurn.processSteps[1] as ProcessStep.ToolStep
        assertFalse(okStep.isAborted)
        assertFalse(okStep.isRunning)
        assertTrue(abStep.isAborted)
        assertFalse(abStep.isRunning)
        assertFalse(abStep.isError)
        assertEquals(1, abortedTurn.completedToolCount)
        assertEquals(1, abortedTurn.abortedToolCount)
        assertEquals(0, abortedTurn.errorToolCount)
        val header = buildTimelineHeaderSummary(abortedTurn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false)
        assertEquals("执行 2 个步骤 · 1 个已中断", header)
        assertFalse(header.contains("完成"))

        // Error + Denied tool steps
        val tcErr = ToolCall("e1", "shell_exec", """{"command":"bad_cmd"}""")
        val tcDen = ToolCall("d1", "fs_delete", """{"path":"important.txt"}""")
        val rErr = Message(id = "te", role = "tool", toolCallId = "e1", toolName = "shell_exec", toolStatus = ToolStatus.ERROR, toolResult = "exit 127")
        val rDen = Message(id = "td", role = "tool", toolCallId = "d1", toolName = "fs_delete", toolStatus = ToolStatus.DENIED, toolResult = "denied")
        val errItems = groupMessagesForDisplay(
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
        val errTurn = errItems[1] as ChatRenderItem.AssistantTurn
        assertEquals(0, errTurn.completedToolCount)
        assertEquals(2, errTurn.errorToolCount)
        assertEquals(0, errTurn.abortedToolCount)
        assertEquals(
            "执行 2 个步骤 · 2 个失败",
            buildTimelineHeaderSummary(errTurn, isActiveRun = false, liveElapsedSec = 0, awaitingApproval = false),
        )
    }

    @Test
    fun emptyAbortedTrailingShellDoesNotDisplaceEarlierProse() {
        val tc1 = ToolCall("tc1", "fs_read", """{"path":"README.md"}""")
        val r1 = Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_read", toolStatus = ToolStatus.DONE, toolResult = "content")

        val items = groupMessagesForDisplay(
            messages = listOf(
                Message(id = "u1", role = "user", content = "Help"),
                Message(id = "a1", role = "assistant", content = "我已读完 README，以下是第一部分结论。", toolCalls = listOf(tc1)),
                r1,
                // Trailing round cancelled after thinking with empty content and no tool calls
                Message(id = "a2", role = "assistant", thinking = "准备继续补充…", thinkingMs = 1500L, content = ""),
            ),
            toolResults = mapOf("tc1" to r1),
            contextBoundaryMsgId = null,
            isSessionRunning = false,
        )

        assertEquals(2, items.size)
        val turn = items[1] as ChatRenderItem.AssistantTurn
        assertEquals("a1", turn.anchorMessage.id)
        assertEquals("我已读完 README，以下是第一部分结论。", turn.anchorMessage.content)
        assertTrue(turn.hasFinalProse)
        // Earlier prose is kept as anchorMessage rather than duplicated into a TransitionNote
        assertFalse(turn.processSteps.any { it is ProcessStep.TransitionNote })
        // Trailing round's thought and message ID are still preserved
        assertTrue(turn.containsMessageId("a2"))
        assertTrue(turn.processSteps.any { it is ProcessStep.Thought && it.msgId == "a2" })
        assertEquals(1500L, turn.totalThinkingMs)
    }

    @Test
    fun fsEditVerbAndInlineToolDiffPreviewComputeExactLineDeltas() {
        val editArgs = """{"path":"/root/workspace/app/Main.kt","old_text":"val a = 1\nval b = 2","new_text":"val a = 1\nval b = 20\nval c = 30"}"""
        val editVerb = formatClaudeToolStep(ToolCall("ed1", "fs_edit", editArgs))
        assertEquals("正在修改", editVerb.first)
        assertEquals("已修改", editVerb.second)
        assertEquals("app/Main.kt", editVerb.third)

        val diff = buildInlineToolDiffPreview("fs_edit", editArgs, "OK (+2 / -1)")
        assertTrue(diff != null)
        assertEquals("app/Main.kt", diff!!.relativePath)
        assertEquals(2, diff.addedLines)
        assertEquals(1, diff.removedLines)
        assertTrue(diff.previewLines.any { it == "-val b = 2" })
        assertTrue(diff.previewLines.any { it == "+val b = 20" })
        assertTrue(diff.previewLines.any { it == "+val c = 30" })

        val writeArgs = """{"path":"notes/hello.txt","content":"line1\nline2\nline3"}"""
        val writeDiff = buildInlineToolDiffPreview("fs_write", writeArgs, "OK")
        assertTrue(writeDiff != null)
        assertEquals("notes/hello.txt", writeDiff!!.relativePath)
        assertEquals(3, writeDiff.addedLines)
        assertEquals(0, writeDiff.removedLines)
        assertEquals(listOf("+line1", "+line2", "+line3"), writeDiff.previewLines)

        // Wave 23 #351 P2 #5: replace_all=true prefers total +N / -M reported by fs_edit result
        val replaceAllArgs = """{"path":"app/Config.kt","old_text":"FOO","new_text":"BAR","replace_all":true}"""
        val replaceAllDiff = buildInlineToolDiffPreview("fs_edit", replaceAllArgs, "已替换 5 处 (+5 / -5)")
        assertTrue(replaceAllDiff != null)
        assertEquals(5, replaceAllDiff!!.addedLines)
        assertEquals(5, replaceAllDiff.removedLines)
        assertTrue(replaceAllDiff.previewLines.any { it == "-FOO" })
        assertTrue(replaceAllDiff.previewLines.any { it == "+BAR" })
    }
}
