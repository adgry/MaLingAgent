package cn.adgry.maling

import cn.adgry.maling.agent.AgentEngine
import cn.adgry.maling.agent.ContextBudgetAnalyzer
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.AssistantPreset
import cn.adgry.maling.data.AssistantPresetRepo
import cn.adgry.maling.data.BackupManager
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.CustomToolDef
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.provider.AnthropicProvider
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ImagePart
import cn.adgry.maling.util.LeaderboardSort
import cn.adgry.maling.util.ModelLeaderboardAnalyzer
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Calendar
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Wave 9 Track 1 回归测试：
 * 1. #131 P1 #4 — AgentEngine 切换至 chat_only / 无工具模型时展平历史工具轮次 + 门控 skill_read/web_search 提示词
 * 2. #131 P2 #9 — ContextBudgetAnalyzer.analyze 统一遵循所有 ToolsetProfileId 方案
 * 3. #131 P1 #8 — BackupManager 恢复时在 readText() 前强校验 manifest/settings/assistant_presets 大小上限
 * 4. #131 P2 #12 — AppViewModel.buildSessionFromAssistantPreset 消费 pendingContext 与预设规范化
 * 5. #132 P1 #7 — ModelLeaderboardAnalyzer.localMidnightCutoffMs 与 analyze(..., sinceMs = ...) 本地零点对齐
 */
class AgentEngineAndBudgetWave9Test {

    @get:Rule
    val tmp = TemporaryFolder()

    // ============ 1. #131 P1 #4: AgentEngine chat_only 工具展平与提示词门控 ============

    @Test
    fun flattenToolHistoryInChatOnlyProducesZeroToolBlocksForAnthropic() {
        val rawTurns = listOf(
            ChatTurn("user", "帮我列出工作区文件并查看报告", images = listOf(ImagePart("image/png", "QUJD"))),
            ChatTurn(
                role = "assistant",
                content = "我先查看工作区目录。",
                toolCalls = listOf(ToolCall("tc_1", "fs_list", """{"path":"."}""")),
                thinking = "先列目录再读文件",
                thinkingSignature = "sig_abc_123",
            ),
            ChatTurn(
                role = "tool",
                content = "README.md\nreport.md",
                toolCallId = "tc_1",
                name = "fs_list",
            ),
            ChatTurn(
                role = "assistant",
                content = "",
                toolCalls = listOf(ToolCall("tc_2", "fs_read", """{"path":"report.md"}""")),
                thinkingSignature = "sig_def_456",
            ),
            ChatTurn(
                role = "tool",
                content = "季度营收增长 28%，利润率提升。",
                toolCallId = "tc_2",
                name = "fs_read",
            ),
            ChatTurn("assistant", "报告显示本季度营收增长 28%。"),
            ChatTurn("user", "现在切到纯对话模式，用一句话总结刚才的结论。"),
        )

        val (flattened, pinned) = AgentEngine.buildOutboundConvTurns(
            rawConvTurns = rawTurns,
            rawPinnedConvIndices = setOf(2),
            allowTools = false,
        )

        // 严格交替 user -> assistant -> user，多步工具链合并为单条 assistant 纯文本轮次
        assertEquals(3, flattened.size)
        assertEquals(listOf("user", "assistant", "user"), flattened.map { it.role })
        assertTrue("Pinned index on tool turn must carry onto merged assistant turn", 1 in pinned)
        assertEquals(1, flattened[0].images.size)

        // 绝不包含任何 toolCalls / role="tool" / thinkingSignature
        assertTrue(flattened.none { it.role == "tool" })
        assertTrue(flattened.all { it.toolCalls.isEmpty() })
        assertTrue(flattened.all { it.thinkingSignature == null })

        val mergedAssistant = flattened[1].content
        assertTrue(mergedAssistant.contains("[历史工具调用: fs_list"))
        assertTrue(mergedAssistant.contains("[历史工具结果 fs_list: README.md"))
        assertTrue(mergedAssistant.contains("[历史工具调用: fs_read"))
        assertTrue(mergedAssistant.contains("季度营收增长 28%"))
        assertTrue(mergedAssistant.contains("报告显示本季度营收增长 28%。"))

        // 端到端喂给 AnthropicProvider.turnsToBlocks：确认零 tool_use / tool_result / thinking 块，杜绝 HTTP 400
        val anthropicMessages = AnthropicProvider.turnsToBlocks(flattened)
        assertEquals(3, anthropicMessages.size)
        for (msgElem in anthropicMessages) {
            val msgObj = msgElem as JsonObject
            val contentBlocks = msgObj["content"] as JsonArray
            for (blkElem in contentBlocks) {
                val blkType = (blkElem as JsonObject)["type"]?.jsonPrimitive?.contentOrNull
                assertFalse("Anthropic payload must not contain tool_use in chat_only", blkType == "tool_use")
                assertFalse("Anthropic payload must not contain tool_result in chat_only", blkType == "tool_result")
                assertFalse("Anthropic payload must not contain thinking block after flattening", blkType == "thinking")
            }
        }
    }

    @Test
    fun flattenHandlesOrphanToolsConsecutiveUsersAnd400Fallback() {
        val rawTurns = listOf(
            ChatTurn("tool", "orphan output", toolCallId = "tc_orphan", name = "fs_read"),
            ChatTurn("user", "第一句提问"),
            ChatTurn("user", "中间回答已被排除后的第二句提问"),
            ChatTurn("assistant", "收到", toolCalls = listOf(ToolCall("tc_a", "web_search", """{"q":"mate80"}"""))),
            ChatTurn("tool", "华为 Mate 80 规格信息", toolCallId = "tc_a", name = "web_search"),
        )
        val (flattened, pinned) = AgentEngine.buildOutboundConvTurns(
            rawConvTurns = rawTurns,
            rawPinnedConvIndices = setOf(2),
            allowTools = false,
        )

        // 孤立 tool 被跳过；user/user 中间补 assistant 桥接，最终交替 user -> assistant -> user -> assistant
        assertEquals(listOf("user", "assistant", "user", "assistant"), flattened.map { it.role })
        assertTrue("Pinned user turn index must shift after bridge insertion", 2 in pinned)
        assertTrue(flattened.all { it.toolCalls.isEmpty() && it.role != "tool" })

        // 400 去工具降级路径：保留 system 轮次并展平对话中的工具轮次
        val withSys = listOf(
            ChatTurn("system", "基础系统提示词"),
            ChatTurn("user", "查文件"),
            ChatTurn("assistant", "", toolCalls = listOf(ToolCall("c1", "fs_list", "{}"))),
            ChatTurn("tool", "a.txt", toolCallId = "c1", name = "fs_list"),
        )
        val fallbackTurns = AgentEngine.flattenSystemAndConvTurns(withSys)
        assertEquals("system", fallbackTurns.first().role)
        assertEquals("基础系统提示词", fallbackTurns.first().content)
        val convOnly = fallbackTurns.drop(1)
        assertEquals(listOf("user", "assistant"), convOnly.map { it.role })
        assertTrue(convOnly.all { it.toolCalls.isEmpty() && it.role != "tool" })
        assertTrue(convOnly[1].content.contains("a.txt"))
    }

    @Test
    fun skillSectionAndWebSearchPromptAreGatedByEffectiveTools() {
        val chatOnlyTools = ToolsetProfiles.resolveEnabledTools(ToolsetProfileId.CHAT_ONLY.id, AppSettings.defaultTools())
        val lightOfficeTools = ToolsetProfiles.resolveEnabledTools(ToolsetProfileId.LIGHT_OFFICE.id, AppSettings.defaultTools())
        val customWithoutWebOrSkill = setOf("fs_read", "fs_list")

        assertFalse(AgentEngine.shouldInjectSkillSection(chatOnlyTools, supportsTools = true))
        assertFalse(AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = true, effectiveTools = chatOnlyTools, supportsTools = true))

        assertFalse(AgentEngine.shouldInjectSkillSection(customWithoutWebOrSkill, supportsTools = true))
        assertFalse(AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = true, effectiveTools = customWithoutWebOrSkill, supportsTools = true))

        // 模型不支持工具时，即便工具集包含 skill_read / web_search 也不注入工具指引
        assertFalse(AgentEngine.shouldInjectSkillSection(lightOfficeTools, supportsTools = false))
        assertFalse(AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = true, effectiveTools = lightOfficeTools, supportsTools = false))

        // 正常工具方案 + 支持工具模型：按需启用
        assertTrue(AgentEngine.shouldInjectSkillSection(lightOfficeTools, supportsTools = true))
        assertTrue(AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = true, effectiveTools = lightOfficeTools, supportsTools = true))
        assertFalse(AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = false, effectiveTools = lightOfficeTools, supportsTools = true))

        val chatOnlySysPrompt = AgentEngine.buildEffectiveSystemPrompt(
            basePrompt = "你是对话助手",
            skillSection = if (AgentEngine.shouldInjectSkillSection(chatOnlyTools)) "\n\n已安装技能" else "",
            webSearch = AgentEngine.shouldInjectWebSearchGuidance(webSearchEnabled = true, effectiveTools = chatOnlyTools),
        )
        assertFalse(chatOnlySysPrompt.contains("skill_read"))
        assertFalse(chatOnlySysPrompt.contains("web_search"))
    }

    // ============ 2. #131 P2 #9: ContextBudgetAnalyzer 遵循全部 ToolsetProfileId ============

    @Test
    fun contextBudgetAnalyzerHonorsAllToolsetProfilesEvenWhenCallerPassesGlobalCount() {
        val customTools = listOf(
            CustomToolDef(name = "c_on", command = "echo ok", enabled = true),
            CustomToolDef(name = "c_off", command = "echo no", enabled = false),
        )
        val fullGlobalSettings = AppSettings(customTools = customTools) // 默认 61 内置 + 1 启用自定义工具
        val tinyGlobalSettings = AppSettings(enabledTools = setOf("fs_read"), customTools = emptyList())

        val lightReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-light", toolProfile = ToolsetProfileId.LIGHT_OFFICE.id),
            settings = fullGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 61, // 调用方误传全局数量
            effectiveWindow = 128_000L,
        )
        val expectedLight = ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).toolCount + 1
        assertEquals(expectedLight, lightReport.enabledToolCount)
        assertEquals(
            expectedLight.toLong() * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA,
            lightReport.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS }.tokens,
        )

        val devReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-dev", toolProfile = ToolsetProfileId.DEV_CODING.id),
            settings = fullGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 61,
            effectiveWindow = 128_000L,
        )
        val expectedDev = ToolsetProfiles.of(ToolsetProfileId.DEV_CODING).toolCount + 1
        assertEquals(expectedDev, devReport.enabledToolCount)

        // FULL_AGENT 即便全局仅启用 1 个工具，也必须解析为全量 61 工具
        val fullAgentReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-full", toolProfile = ToolsetProfileId.FULL_AGENT.id),
            settings = tinyGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 1,
            effectiveWindow = 128_000L,
        )
        assertEquals(ToolsetProfiles.of(ToolsetProfileId.FULL_AGENT).toolCount, fullAgentReport.enabledToolCount)

        // CHAT_ONLY：工具归零，同时屏蔽 webSearch 提示词 Token（对齐 AgentEngine）
        val chatOnlyWithWeb = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-chat", toolProfile = ToolsetProfileId.CHAT_ONLY.id, webSearch = true),
            settings = fullGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 61,
            effectiveWindow = 128_000L,
            externalToolCount = 5,
        )
        val chatOnlyNoWeb = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-chat2", toolProfile = ToolsetProfileId.CHAT_ONLY.id, webSearch = false),
            settings = fullGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 61,
            effectiveWindow = 128_000L,
        )
        assertEquals(0, chatOnlyWithWeb.enabledToolCount)
        assertNull(chatOnlyWithWeb.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS })
        assertEquals(
            chatOnlyNoWeb.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens,
            chatOnlyWithWeb.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens,
        )

        // 留空 toolProfile（跟随全局）：保留调用方显式传入的 enabledToolCount
        val inheritReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "s-inherit", toolProfile = ""),
            settings = fullGlobalSettings,
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 7,
            effectiveWindow = 128_000L,
        )
        assertEquals(7, inheritReport.enabledToolCount)
    }

    // ============ 3. #131 P1 #8: BackupManager JSON 文件大小上限防护 ============

    @Test
    fun backupManagerReadBoundedJsonTextRejectsOversizedFileBeforeRead() {
        val dir = tmp.newFolder("bounded_json")
        val okFile = File(dir, "ok.json").apply { writeText("""{"a":1}""") }
        assertEquals("""{"a":1}""", BackupManager.readBoundedJsonText(okFile, 64L, "ok.json"))

        val bigFile = File(dir, "big.json").apply { writeBytes(ByteArray(128) { ' '.code.toByte() }) }
        try {
            BackupManager.readBoundedJsonText(bigFile, 64L, "big.json")
            fail("Expected SecurityException for oversized JSON file")
        } catch (e: SecurityException) {
            assertTrue(e.message.orEmpty().contains("big.json"))
        }
    }

    @Test
    fun restoreBackupRejectsOversizedManifestSettingsAndPresetsWithoutTouchingLiveData() = runBlocking {
        val filesDir = tmp.newFolder("live_files")
        val liveSessionsDir = File(filesDir, "sessions").apply { mkdirs() }
        val liveSessionFile = File(liveSessionsDir, "keep.json").apply { writeText("""{"id":"keep"}""") }
        val livePresetsFile = File(filesDir, AssistantPresetRepo.FILE_NAME).apply { writeText("[]") }

        val cases = listOf(
            "manifest.json" to (BackupManager.MAX_MANIFEST_JSON_BYTES.toInt() + 1024),
            "settings.json" to (BackupManager.MAX_CONFIG_JSON_BYTES.toInt() + 1024),
            AssistantPresetRepo.FILE_NAME to (BackupManager.MAX_CONFIG_JSON_BYTES.toInt() + 1024),
        )

        for ((entryName, oversizeBytes) in cases) {
            val zipBytes = buildPlainZip(
                mapOf(
                    entryName to ByteArray(oversizeBytes) { ' '.code.toByte() },
                    "sessions/evil.json" to """{"id":"evil"}""".toByteArray(Charsets.UTF_8),
                ),
            )
            val result = BackupManager.restoreBackup(filesDir = filesDir, archiveBytes = zipBytes)
            assertTrue("Expected failure for oversized $entryName", result.isFailure)
            val err = result.exceptionOrNull()
            assertTrue(
                "Expected SecurityException for oversized $entryName, got $err",
                err is SecurityException,
            )
            // 正式目录与现有数据零改动
            assertTrue(liveSessionFile.isFile)
            assertEquals("""{"id":"keep"}""", liveSessionFile.readText())
            assertEquals("[]", livePresetsFile.readText())
            assertFalse(File(liveSessionsDir, "evil.json").exists())
        }
    }

    // ============ 4. #131 P2 #12: AppViewModel 预设创建消费 pendingContext ============

    @Test
    fun buildSessionFromAssistantPresetConsumesPendingContextAndSanitizesFields() {
        val providers = listOf(
            ProviderConfig(
                id = "p-disabled",
                name = "Disabled",
                type = ProviderType.OPENAI_COMPAT,
                enabled = false,
                enabledModels = listOf("claude-sonnet-4"),
            ),
            ProviderConfig(
                id = "p-active",
                name = "Active",
                type = ProviderType.ANTHROPIC,
                enabled = true,
                enabledModels = listOf("claude-sonnet-4"),
            ),
        )
        val preset = AssistantPreset(
            id = "preset-code",
            name = "  代码架构师  ",
            systemPrompt = "  你是资深架构师  ",
            temperature = 2.8f, // 超出上限应钳位到 2.0f
            toolProfile = "DEV_CODING",
            preferredModelId = "claude-sonnet-4",
            webSearch = true,
            deepThink = true,
        )

        val session = AppViewModel.buildSessionFromAssistantPreset(
            preset = preset,
            providers = providers,
            pendingContext = 256_000,
            nowMs = 1_750_000_000_000L,
            sessionId = "sess-fixed",
        )
        assertEquals("sess-fixed", session.id)
        assertEquals("代码架构师", session.title)
        assertEquals("你是资深架构师", session.systemPrompt)
        assertEquals(256_000, session.contextOverride)
        assertEquals(2.0f, session.temperature ?: -1f, 0.0001f)
        assertEquals(ToolsetProfileId.DEV_CODING.id, session.toolProfile)
        assertEquals("p-active", session.providerId)
        assertEquals("claude-sonnet-4", session.modelId)
        assertTrue(session.webSearch)
        assertTrue(session.deepThink)

        // 负值或 0 的 pendingContext 归一化为 0，无效 toolProfile 归空串，NaN 温度归 null
        val fallbackSession = AppViewModel.buildSessionFromAssistantPreset(
            preset = AssistantPreset(
                id = "preset-bad",
                name = "   ",
                temperature = Float.NaN,
                toolProfile = "non_existent",
                preferredModelId = "missing-model",
            ),
            providers = providers,
            pendingContext = -100,
        )
        assertEquals("新会话", fallbackSession.title)
        assertEquals(0, fallbackSession.contextOverride)
        assertNull(fallbackSession.temperature)
        assertEquals("", fallbackSession.toolProfile)
        assertNull(fallbackSession.providerId)
        assertNull(fallbackSession.modelId)
    }

    // ============ 5. #132 P1 #7: ModelLeaderboardAnalyzer 本地零点与 sinceMs 过滤 ============

    @Test
    fun localMidnightCutoffAndSinceMsAlignWithCalendarDayKpiCards() {
        val nowCal = Calendar.getInstance().apply {
            set(2026, Calendar.JUNE, 15, 10, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val nowMs = nowCal.timeInMillis

        val todayMidnight = ModelLeaderboardAnalyzer.localMidnightCutoffMs(periodDays = 1, nowMs = nowMs)
        val expectedTodayMidnight = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(expectedTodayMidnight, todayMidnight)

        val weekMidnight = ModelLeaderboardAnalyzer.localMidnightCutoffMs(periodDays = 7, nowMs = nowMs)
        val expectedWeekMidnight = Calendar.getInstance().apply {
            timeInMillis = expectedTodayMidnight
            add(Calendar.DAY_OF_YEAR, -6)
        }.timeInMillis
        assertEquals(expectedWeekMidnight, weekMidnight)

        assertEquals(0L, ModelLeaderboardAnalyzer.localMidnightCutoffMs(periodDays = 0, nowMs = nowMs))
        assertEquals(0L, ModelLeaderboardAnalyzer.localMidnightCutoffMs(periodDays = -1, nowMs = nowMs))

        // 昨天 22:00（距今仅 12.5 小时，在滚动 24h 内但在今天零点之前）+ 今天 09:00
        val yesterdayEveningMs = todayMidnight - 2L * 3_600_000L
        val todayMorningMs = todayMidnight + 9L * 3_600_000L
        val sessions = listOf(
            ChatSession(
                id = "s-stat",
                messages = listOf(
                    Message(
                        id = "m-yest",
                        role = "assistant",
                        model = "model-yesterday",
                        inputTokens = 1_000L,
                        outputTokens = 500L,
                        firstTokenMs = 300L,
                        totalMs = 2_000L,
                        timestamp = yesterdayEveningMs,
                    ),
                    Message(
                        id = "m-today",
                        role = "assistant",
                        model = "model-today",
                        inputTokens = 2_000L,
                        outputTokens = 800L,
                        firstTokenMs = 250L,
                        totalMs = 1_500L,
                        timestamp = todayMorningMs,
                    ),
                ),
            ),
        )

        // 1) 传入 localMidnightCutoffMs(1, nowMs)：仅统计今天 00:00 之后的记录，排除昨晚记录
        val alignedDaily = ModelLeaderboardAnalyzer.analyze(
            sessions = sessions,
            periodDays = 1,
            nowMs = nowMs,
            sortBy = LeaderboardSort.USAGE,
            sinceMs = todayMidnight,
        )
        assertEquals(1, alignedDaily.totalRequests)
        assertEquals(listOf("model-today"), alignedDaily.models.map { it.model })
        assertEquals(2_800L, alignedDaily.totalTokens)

        // 2) 传入 sinceMs = 0L（累计）：统计全部记录
        val allTime = ModelLeaderboardAnalyzer.analyze(
            sessions = sessions,
            periodDays = -1,
            nowMs = nowMs,
            sinceMs = 0L,
        )
        assertEquals(2, allTime.totalRequests)
        assertEquals(4_300L, allTime.totalTokens)

        // 3) 向后兼容：不传 sinceMs（默认 null）保持原有滚动 24h 窗口行为
        val legacyRolling = ModelLeaderboardAnalyzer.analyze(
            sessions = sessions,
            periodDays = 1,
            nowMs = nowMs,
        )
        assertNotNull(legacyRolling)
        assertEquals(2, legacyRolling.totalRequests)
    }

    private fun buildPlainZip(entries: Map<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
