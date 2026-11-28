package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.provider.ChatTurn
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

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

    // ============ Wave 6B: Excluded/Pinned Messages & Pinned Workspace Files ============

    @Test
    fun filterActiveContextMessagesDropsExcludedTurnsAndPairedToolGroups() {
        val msgs = listOf(
            Message("m0", "user", "before boundary"),
            Message("m1", "assistant", "boundary reply"),
            Message("m2", "user", "keep question"),
            Message("m3", "assistant", "excluded normal", excludedFromContext = true),
            Message("m4", "assistant", "", toolCalls = listOf(ToolCall("tc1", "fs_read", "{}"), ToolCall("tc2", "fs_list", "{}")), excludedFromContext = true),
            Message("m5", "tool", toolCallId = "tc1", toolName = "fs_read", toolResult = "secret"),
            Message("m6", "tool", toolCallId = "tc2", toolName = "fs_list", toolResult = "dir"),
            Message("m7", "assistant", "", toolCalls = listOf(ToolCall("tc3", "fs_read", "{}"))),
            Message("m8", "tool", toolCallId = "tc3", toolName = "fs_read", toolResult = "drop me", excludedFromContext = true),
            Message("m9", "user", "final active"),
            Message("m10", "assistant", "final reply"),
        )
        val filtered = AgentEngine.filterActiveContextMessages(msgs, boundaryMsgId = "m1")
        assertEquals(listOf("m2", "m9", "m10"), filtered.map { it.id })
    }

    @Test
    fun compactTurnsSafeAndCompactMessagesSafeExemptPinnedGroups() {
        val msgs = listOf(
            Message("s0", "system", "persona"),
            Message("u1", "user", "head-q1"),
            Message("a1", "assistant", "head-a1"),
            Message("u2", "user", "drop-q2"),
            Message("a2", "assistant", "drop-a2"),
            Message("u3", "user", "CRITICAL_SPEC_PINNED", pinnedInContext = true),
            Message("a3", "assistant", "", toolCalls = listOf(ToolCall("tcPin", "fs_read", "{}")), pinnedInContext = true),
            Message("t3", "tool", toolCallId = "tcPin", toolName = "fs_read", toolResult = "pinned-tool-output"),
            Message("u4", "user", "drop-q4"),
            Message("a4", "assistant", "drop-a4"),
            Message("u5", "user", "tail-q5"),
            Message("a5", "assistant", "tail-a5"),
        )
        val res = AgentEngine.compactMessagesSafe(msgs, keepHeadGroups = 2, keepTailGroups = 2)
        assertNotNull(res)
        val (kept, summary) = res!!
        val keptIds = kept.map { it.id }
        assertTrue("Pinned user message must survive compaction", "u3" in keptIds)
        assertTrue("Pinned tool group must survive compaction intact", "a3" in keptIds && "t3" in keptIds)
        assertFalse("Unpinned middle message u2 should be compacted", "u2" in keptIds)
        assertFalse("Unpinned middle message u4 should be compacted", "u4" in keptIds)
        assertTrue(summary.contains("drop-q2"))
        assertFalse("Pinned message should not be moved into dropped summary", summary.contains("CRITICAL_SPEC_PINNED"))

        // compactTurnsSafe with pinnedConvTurnIndices preserves pinned middle turns & strict role alternation
        val turns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "u1"),
            ChatTurn("assistant", "a1"),
            ChatTurn("user", "u2-drop"),
            ChatTurn("assistant", "a2-drop"),
            ChatTurn("user", "u3-pinned"),
            ChatTurn("assistant", "a3-pinned"),
            ChatTurn("user", "u4-drop"),
            ChatTurn("assistant", "a4-drop"),
            ChatTurn("user", "u5-tail"),
            ChatTurn("assistant", "a5-tail"),
        )
        val compacted = AgentEngine.compactTurnsSafe(
            turns = turns,
            keepHeadGroups = 2,
            keepTailGroups = 2,
            pinnedConvTurnIndices = setOf(4, 5), // u3-pinned, a3-pinned
        )
        assertValidToolPairing(compacted)
        assertTrue(compacted.any { it.content == "u3-pinned" })
        assertTrue(compacted.any { it.content == "a3-pinned" })
        assertFalse(compacted.any { it.content == "u2-drop" })
        val conv = compacted.filter { it.role != "system" }
        for (i in 1 until conv.size) {
            assertFalse("Adjacent same role ${conv[i - 1].role} -> ${conv[i].role}", conv[i - 1].role == conv[i].role && conv[i].role != "tool")
        }
    }

    @Test
    fun loadPinnedWorkspaceFilesEnforcesContainmentCapsAndSkipsSymlinksAndBinaries() {
        val outside = tmp.newFolder("outside_ws")
        val secretFile = File(outside, "secret.txt").apply { writeText("TOP_SECRET") }
        val ws = tmp.newFolder("ws_pinned")

        val note = File(ws, "notes.md").apply { writeText("v1-content") }
        val nestedDir = File(ws, "docs").apply { mkdirs() }
        File(nestedDir, "spec.kt").apply { writeText("val spec = 42") }
        File(ws, ".hidden.md").apply { writeText("hidden-secret") }
        File(ws, "oversized.txt").apply { writeText("X".repeat(25 * 1024)) }
        File(ws, "bin.dat").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x7F)) }
        val symlinkPath = File(ws, "link.txt").toPath()
        runCatching { Files.createSymbolicLink(symlinkPath, secretFile.toPath()) }

        // 总预算测试：每个 20KB，3 个 = 60KB（允许），第 4 个 = 80KB > 64KB（跳过）
        val chunk20k = "A".repeat(20 * 1024)
        File(ws, "c1.txt").writeText(chunk20k)
        File(ws, "c2.txt").writeText(chunk20k)
        File(ws, "c3.txt").writeText(chunk20k)
        File(ws, "c4.txt").writeText(chunk20k)

        val injected = AgentEngine.loadPinnedWorkspaceFiles(
            workspaceRoot = ws,
            relPaths = listOf(
                "notes.md",
                "docs/spec.kt",
                "../outside_ws/secret.txt",
                secretFile.absolutePath,
                ".hidden.md",
                "oversized.txt",
                "bin.dat",
                "link.txt",
                "notes.md", // duplicate should be skipped
            ),
        )
        assertTrue(injected.contains("固定工作区文件"))
        assertTrue(injected.contains("### notes.md"))
        assertTrue(injected.contains("v1-content"))
        assertTrue(injected.contains("### docs/spec.kt"))
        assertTrue(injected.contains("val spec = 42"))
        assertFalse(injected.contains("TOP_SECRET"))
        assertFalse(injected.contains("hidden-secret"))
        assertFalse(injected.contains("oversized.txt"))
        assertFalse(injected.contains("bin.dat"))
        assertFalse(injected.contains("link.txt"))

        // 实时读取：更新磁盘文件后再次读取应反映最新内容
        note.writeText("v2-fresh-content")
        val refreshed = AgentEngine.loadPinnedWorkspaceFiles(ws, listOf("notes.md"))
        assertTrue(refreshed.contains("v2-fresh-content"))
        assertFalse(refreshed.contains("v1-content"))

        // 64KB 总预算限制：前 3 个 20KB 入选，第 4 个被跳过
        val capped = AgentEngine.loadPinnedWorkspaceFiles(ws, listOf("c1.txt", "c2.txt", "c3.txt", "c4.txt"))
        assertTrue(capped.contains("### c1.txt"))
        assertTrue(capped.contains("### c2.txt"))
        assertTrue(capped.contains("### c3.txt"))
        assertFalse(capped.contains("### c4.txt"))

        // buildEffectiveSystemPrompt 注入固定文件段落
        val fullPrompt = AgentEngine.buildEffectiveSystemPrompt(
            basePrompt = "BASE",
            pinnedFilesSection = refreshed,
        )
        assertTrue(fullPrompt.contains("v2-fresh-content"))
    }

    // ============ Wave 7: #102 P1 #7 Alternation After Exclusion & Boundary-Safe Compaction ============

    @Test
    fun normalizeGroupsWithPinsFixesAdjacentSameRoleTurnsAfterExclusion() {
        val msgs = listOf(
            Message("u1", "user", "q1"),
            Message("a1", "assistant", "excluded reply", excludedFromContext = true),
            Message("u2", "user", "q2 pinned", pinnedInContext = true),
            Message("a2", "assistant", "reply 2"),
            Message("u3", "user", "q3"),
            Message("a3", "assistant", "", toolCalls = listOf(ToolCall("tc1", "fs_read", "{}"))),
            Message("t3", "tool", toolCallId = "tc1", toolName = "fs_read", toolResult = "ok"),
            Message("a4", "assistant", "excluded post-tool reply", excludedFromContext = true),
            Message("u4", "user", "q4"),
        )
        val active = AgentEngine.filterActiveContextMessages(msgs, boundaryMsgId = null)
        val rawConv = mutableListOf<ChatTurn>()
        val rawPins = HashSet<Int>()
        active.forEach { m ->
            when (m.role) {
                "user" -> {
                    if (m.pinnedInContext) rawPins.add(rawConv.size)
                    rawConv.add(ChatTurn("user", m.content))
                }
                "assistant" -> {
                    if (m.pinnedInContext) rawPins.add(rawConv.size)
                    rawConv.add(ChatTurn("assistant", m.content, m.toolCalls))
                }
                "tool" -> rawConv.add(ChatTurn("tool", m.toolResult ?: "", toolCallId = m.toolCallId, name = m.toolName))
            }
        }
        val groups = AgentEngine.groupTurnAtomsWithPins(rawConv, rawPins)
        val (normalized, pinnedIndices) = AgentEngine.normalizeGroupsWithPins(groups)

        assertValidToolPairing(normalized)
        for (i in 1 until normalized.size) {
            val prev = normalized[i - 1].role
            val curr = normalized[i].role
            assertFalse("Adjacent same role $prev -> $curr at $i: $normalized", prev == curr && prev != "tool")
            assertFalse("Direct tool -> user at $i: $normalized", prev == "tool" && curr == "user")
        }
        assertEquals(1, pinnedIndices.size)
        assertEquals("q2 pinned", normalized[pinnedIndices.single()].content)
    }

    @Test
    fun compactMessagesSafePreservesContextBoundaryAndSkipsExcludedFromSummary() {
        val msgs = listOf(
            Message("oldU", "user", "ancient pre-boundary question"),
            Message("oldA", "assistant", "boundary anchor message"),
            Message("u1", "user", "post head question"),
            Message("u2", "user", "normal middle to summarize"),
            Message("uEx", "user", "SENSITIVE_EXCLUDED_PROMPT", excludedFromContext = true),
            Message("aEx", "assistant", "", toolCalls = listOf(ToolCall("tcEx", "fs_read", "{}")), excludedFromContext = true),
            Message("tEx", "tool", toolCallId = "tcEx", toolName = "fs_read", toolResult = "SENSITIVE_EXCLUDED_TOOL_RESULT"),
            Message("u3", "user", "tail question"),
            Message("a3", "assistant", "tail answer"),
        )
        val res = AgentEngine.compactMessagesSafe(
            messages = msgs,
            keepHeadGroups = 1,
            keepTailGroups = 2,
            contextBoundaryMsgId = "oldA",
        )
        assertNotNull(res)
        val (kept, summary) = res!!
        val keptIds = kept.map { it.id }
        // 分割线及分割线之前的消息必须原样保留，不能丢失 boundary 导致旧上下文回流
        assertTrue("Pre-boundary message oldU must stay intact", "oldU" in keptIds)
        assertTrue("Boundary anchor oldA must stay intact", "oldA" in keptIds)
        assertTrue("Post-boundary head u1 must stay intact", "u1" in keptIds)
        assertTrue("Post-boundary tail must stay intact", "u3" in keptIds && "a3" in keptIds)
        assertFalse("Dropped middle u2 should be compacted", "u2" in keptIds)
        // 普通压缩内容写入摘要，而被排除出上下文的消息/工具输出绝不泄露进摘要
        assertTrue(summary.contains("normal middle to summarize"))
        assertFalse("Excluded user message must never leak into summary", summary.contains("SENSITIVE_EXCLUDED_PROMPT"))
        assertFalse("Excluded tool output must never leak into summary", summary.contains("SENSITIVE_EXCLUDED_TOOL_RESULT"))
    }

    // ============ Wave 8B: ToolsetProfiles & Models Legacy JSON Compat ============

    @Test
    fun wave8bToolsetProfilesAndModelsLegacyJsonCompat() {
        val allGlobal = AppSettings.defaultTools()
        // chat_only 必须解析为 0 内置工具且禁用所有外部 MCP/插件/自定义工具
        assertTrue(ToolsetProfiles.resolveEnabledTools("chat_only", allGlobal).isEmpty())
        assertFalse(ToolsetProfiles.allowsExternalTools("chat_only"))

        // light_office 返回精简工具集并允许外部工具；空串继承全局集合
        assertEquals(ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).tools, ToolsetProfiles.resolveEnabledTools("light_office", allGlobal))
        assertTrue(ToolsetProfiles.allowsExternalTools("light_office"))
        val customGlobal = setOf("fs_read", "web_search")
        assertEquals(customGlobal, ToolsetProfiles.resolveEnabledTools("", customGlobal))

        // 旧版 JSON（缺少 toolProfile / ttsSpeechRate / ttsAutoReadReplies）必须无损反序列化为默认值
        val codec = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val legacySession = codec.decodeFromString(ChatSession.serializer(), """{"id":"legacy-s","title":"旧会话"}""")
        assertEquals("", legacySession.toolProfile)
        val legacySettings = codec.decodeFromString(AppSettings.serializer(), """{"autoCompact":true}""")
        assertEquals(1.0f, legacySettings.ttsSpeechRate, 0.0001f)
        assertFalse(legacySettings.ttsAutoReadReplies)

        // 新字段往返序列化保持一致
        val modernSession = ChatSession(id = "mod-s", toolProfile = ToolsetProfileId.CHAT_ONLY.id)
        val decodedSession = codec.decodeFromString(ChatSession.serializer(), codec.encodeToString(ChatSession.serializer(), modernSession))
        assertEquals("chat_only", decodedSession.toolProfile)

        val modernSettings = AppSettings(ttsSpeechRate = 1.5f, ttsAutoReadReplies = true)
        val decodedSettings = codec.decodeFromString(AppSettings.serializer(), codec.encodeToString(AppSettings.serializer(), modernSettings))
        assertEquals(1.5f, decodedSettings.ttsSpeechRate, 0.0001f)
        assertTrue(decodedSettings.ttsAutoReadReplies)
    }
}
