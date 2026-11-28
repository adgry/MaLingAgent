package cn.adgry.maling.agent

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.provider.ChatTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class AgentEngineContextAndSafetyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun assertValidToolPairing(turns: List<ChatTurn>) {
        var i = 0
        while (i < turns.size) {
            val t = turns[i]
            assertFalse("Orphan tool turn at index $i: $t", t.role == "tool")
            if (t.role == "assistant" && t.toolCalls.isNotEmpty()) {
                val expected = t.toolCalls.map { it.id }
                val actual = mutableListOf<String>()
                var j = i + 1
                while (j < turns.size && turns[j].role == "tool") {
                    actual.add(turns[j].toolCallId ?: "")
                    j++
                }
                assertEquals("Tool calls must remain paired with tool results", expected, actual)
                i = j
            } else {
                i++
            }
        }
    }

    @Test
    fun compactTurnsSafePreservesToolCallPairsAndFailureMemory() {
        val turns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "u1"),
            ChatTurn("assistant", "", listOf(ToolCall("c1", "fs_read", "{}"), ToolCall("c2", "fs_list", "{}"))),
            ChatTurn("tool", "file content", toolCallId = "c1", name = "fs_read"),
            ChatTurn("tool", "dir list", toolCallId = "c2", name = "fs_list"),
            ChatTurn("assistant", "a1"),
            ChatTurn("user", "u2"),
            ChatTurn("assistant", "", listOf(ToolCall("c3", "shell_exec", "{}"))),
            ChatTurn("tool", "ERROR: permission denied", toolCallId = "c3", name = "shell_exec"),
            ChatTurn("assistant", "a2"),
            ChatTurn("user", "u3"),
            ChatTurn("assistant", "", listOf(ToolCall("c4", "fs_write", "{}"))),
            ChatTurn("tool", "OK", toolCallId = "c4", name = "fs_write"),
            ChatTurn("assistant", "a3"),
            ChatTurn("user", "u4"),
            ChatTurn("assistant", "a4"),
        )

        val compacted = AgentEngine.compactTurnsSafe(turns, keepHeadGroups = 2, keepTailGroups = 3)
        assertValidToolPairing(compacted)
        assertTrue(compacted.size < turns.size)
        assertEquals("system", compacted.first().role)
        assertTrue(
            "Head tool call pair c1/c2 should remain intact",
            compacted.any { it.role == "tool" && it.toolCallId == "c1" } &&
                compacted.any { it.role == "tool" && it.toolCallId == "c2" },
        )
        assertTrue(
            "Failure memory from dropped ERROR tool should be retained in summary",
            compacted.any { it.role == "user" && it.content.contains("ERROR: permission denied") },
        )
    }

    @Test
    fun sanitizeTurnsDropsOrphanToolsAndFillsMissingResults() {
        val turns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("tool", "stray", toolCallId = "orphan_1", name = "fs_read"),
            ChatTurn("user", "hi"),
            ChatTurn("assistant", "", listOf(ToolCall("c1", "fs_read", "{}"), ToolCall("c2", "fs_list", "{}"))),
            ChatTurn("tool", "ok1", toolCallId = "c1", name = "fs_read"),
        )
        val clean = AgentEngine.sanitizeTurns(turns)
        assertValidToolPairing(clean)
        assertFalse(clean.any { it.toolCallId == "orphan_1" })
        assertTrue(clean.any { it.role == "tool" && it.toolCallId == "c2" })
    }

    @Test
    fun compactMessagesSafePreservesToolGroupsAndProducesSummary() {
        val msgs = listOf(
            Message("s0", "system", "persona"),
            Message("m1", "user", "q1"),
            Message("m2", "assistant", "", toolCalls = listOf(ToolCall("tc1", "fs_read", "{}"))),
            Message("m3", "tool", toolCallId = "tc1", toolName = "fs_read", toolResult = "data1", toolStatus = ToolStatus.DONE),
            Message("m4", "assistant", "ans1"),
            Message("m5", "user", "q2"),
            Message("m6", "assistant", "ans2"),
            Message("m7", "user", "q3"),
            Message("m8", "assistant", "", toolCalls = listOf(ToolCall("tc2", "fs_list", "{}"))),
            Message("m9", "tool", toolCallId = "tc2", toolName = "fs_list", toolResult = "data2", toolStatus = ToolStatus.DONE),
            Message("m10", "assistant", "ans3"),
        )
        val result = AgentEngine.compactMessagesSafe(msgs, keepHeadGroups = 2, keepTailGroups = 2)
        assertNotNull(result)
        val (kept, summary) = result!!
        assertTrue(kept.any { it.id == "s0" })
        // Head has q1 + (m2, m3) intact
        assertTrue(kept.any { it.id == "m2" } && kept.any { it.id == "m3" })
        // Tail has (m8, m9) + m10 intact
        assertTrue(kept.any { it.id == "m8" } && kept.any { it.id == "m9" } && kept.any { it.id == "m10" })
        assertTrue(summary.contains("q2"))
    }

    @Test
    fun filterMessagesByContextBoundaryReturnsStrictlyAfterBoundary() {
        val msgs = listOf(
            Message("m1", "user", "old1"),
            Message("m2", "assistant", "old2"),
            Message("m3", "user", "new1"),
            Message("m4", "assistant", "new2"),
        )
        assertEquals(msgs, AgentEngine.filterMessagesByContextBoundary(msgs, null))
        assertEquals(msgs, AgentEngine.filterMessagesByContextBoundary(msgs, "nonexistent"))
        assertEquals(listOf("m3", "m4"), AgentEngine.filterMessagesByContextBoundary(msgs, "m2").map { it.id })
        assertTrue(AgentEngine.filterMessagesByContextBoundary(msgs, "m4").isEmpty())
    }

    @Test
    fun buildEffectiveSystemPromptInjectsSummaryMemoryAndWebSearch() {
        val prompt = AgentEngine.buildEffectiveSystemPrompt(
            basePrompt = "BASE",
            memorySection = "\n\n【长期记忆】\nuser likes kotlin",
            sessionSummary = "previous topic: build android app",
            webSearch = true,
            safetyBoundary = true,
        )
        assertTrue(prompt.startsWith("BASE"))
        assertTrue(prompt.contains("user likes kotlin"))
        assertTrue(prompt.contains("previous topic: build android app"))
        assertTrue(prompt.contains("web_search"))
        assertTrue(prompt.endsWith(SAFETY_BOUNDARY))
    }

    @Test
    fun loadMemoryContextRespects4KbCapAndSkipsHiddenFiles() {
        val memDir = tmp.newFolder("memory")
        File(memDir, ".hidden.md").writeText("secret")
        File(memDir, "short.md").writeText("prefer concise answers")
        File(memDir, "large.md").writeText("A".repeat(6000))

        val loaded = AgentEngine.loadMemoryContext(memDir, maxBytes = 4096)
        assertFalse(loaded.contains("secret"))
        assertTrue(loaded.contains("长期记忆"))
        // 去掉标题开销，主体受 4KB 约束，不应读入整份 6000 字节
        assertTrue(loaded.toByteArray(Charsets.UTF_8).size < 4500)
    }

    @Test
    fun isPathOutsideWorkspaceBlocksFilesDirTraversalAndSiblingPrefix() {
        val filesDir = tmp.newFolder("files")
        val ws = File(filesDir, "workspace").apply { mkdirs() }
        val sibling = File(filesDir, "workspace_evil").apply { mkdirs() }
        val plugins = File(filesDir, "plugins").apply { mkdirs() }

        assertFalse(AgentEngine.isPathOutsideWorkspace("notes.md", ws))
        assertFalse(AgentEngine.isPathOutsideWorkspace("./sub/a.txt", ws))
        assertFalse(AgentEngine.isPathOutsideWorkspace(File(ws, "ok.txt").absolutePath, ws))

        assertTrue(AgentEngine.isPathOutsideWorkspace("../plugins/evil.json", ws))
        assertTrue(AgentEngine.isPathOutsideWorkspace(File(plugins, "evil.json").absolutePath, ws))
        assertTrue(AgentEngine.isPathOutsideWorkspace(File(sibling, "escape.txt").absolutePath, ws))
        assertTrue(AgentEngine.isPathOutsideWorkspace(File(filesDir, "datastore/prefs.pb").absolutePath, ws))
    }

    @Test
    fun thinkingMsSettlesOnceOnFirstDeltaAndDoesNotInflate() {
        val engine = AgentEngine(
            settings = { cn.adgry.maling.data.AppSettings() },
            plugins = { emptyList() },
            requestApproval = { false },
        )
        val provider = ProviderConfig(id = "p1", type = ProviderType.OPENAI_COMPAT, baseUrl = "https://example.com/v1")
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a1"
        var session = ChatSession(id = "s1", messages = listOf(Message(id = assistantId, role = "assistant")))
        var fakeNow = 10_000L

        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"reasoning_content":"step 1"}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )
        fakeNow = 12_000L
        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"content":"hello "}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )
        assertEquals(2000L, session.messages.first().thinkingMs)

        // 后续正文输出 30 秒后，thinkingMs 必须保持已结算的 2000ms，不能继续膨胀
        fakeNow = 42_000L
        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"content":"world"}}]}""",
            state, assistantId, session, {}, nowProvider = { fakeNow },
        )
        assertEquals(2000L, session.messages.first().thinkingMs)
        assertEquals("hello world", session.messages.first().content)
    }
}
