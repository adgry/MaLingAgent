package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class ContextBudgetAnalyzerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ============ 1. CJK vs ASCII Token 估算 ============

    @Test
    fun estimateTokensDistinguishesCjkAndAsciiAccurately() {
        assertEquals(0L, ContextBudgetAnalyzer.estimateTokens(""))
        assertEquals(0L, ContextBudgetAnalyzer.estimateTokens("   \n\t  "))

        // 300 个汉字 -> 约 300 / 1.5 = 200 tokens（显著高于朴素 len/4=75）
        val pureCjk = "码".repeat(300)
        assertEquals(200L, ContextBudgetAnalyzer.estimateTokens(pureCjk))

        // 400 个 ASCII 字符 -> 约 400 / 4 = 100 tokens
        val pureAscii = "a".repeat(400)
        assertEquals(100L, ContextBudgetAnalyzer.estimateTokens(pureAscii))

        // 等长文本：中文 Token 估算应显著大于英文
        val cn120 = "中文测试内容".repeat(20) // 120 chars
        val en120 = "hello world!".repeat(10) // 120 chars
        assertTrue(
            "Expected CJK tokens (${ContextBudgetAnalyzer.estimateTokens(cn120)}) > ASCII tokens (${ContextBudgetAnalyzer.estimateTokens(en120)})",
            ContextBudgetAnalyzer.estimateTokens(cn120) > ContextBudgetAnalyzer.estimateTokens(en120) * 2,
        )

        // 中英混排 + 全角标点 + 辅助平面表情
        val mixed = "你好，Hello World！🚀" // 2 汉字 + 2 全角标点 + 1 表情(5 wide) + 11 ASCII
        // (5*8 + 11*3 + 11) / 12 = 84 / 12 = 7
        assertEquals(7L, ContextBudgetAnalyzer.estimateTokens(mixed))

        // 单字符最小为 1 token
        assertEquals(1L, ContextBudgetAnalyzer.estimateTokens("x"))
        assertEquals(1L, ContextBudgetAnalyzer.estimateTokens("中"))
    }

    // ============ 2. 1M 上下文窗口占用比与格式化 ============

    @Test
    fun analyzeComputesOneMillionWindowRatioAndFormatting() {
        val window1M = 1_048_576L
        // 构造约 ~104,857 tokens（约 10%）：60 工具 (8700) + 大段中文历史
        val largeCjkReply = "文".repeat(144_234) // 144234 / 1.5 = 96156 tokens
        val session = ChatSession(
            id = "s-1m",
            messages = listOf(
                Message(id = "u1", role = "user", content = "分析这段长文档"),
                Message(id = "a1", role = "assistant", content = largeCjkReply, inputTokens = 105_000L, cachedTokens = 42_000L),
            ),
        )
        val report = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(autoInjectMemory = true, safetyBoundary = false),
            systemPrompt = "你是一个专业的 AI 智能体。",
            memoryText = "",
            enabledToolCount = 60,
            effectiveWindow = window1M,
        )

        assertEquals(window1M, report.maxContextTokens)
        assertEquals(60, report.enabledToolCount)
        assertEquals(42_000L, report.cachedTokensLastTurn)
        assertEquals(2, report.activeMessageCount)
        assertEquals(0, report.hiddenBeforeBoundaryCount)
        assertEquals(report.slices.sumOf { it.tokens }, report.totalTokens)
        assertEquals(report.totalTokens.toFloat() / window1M.toFloat(), report.usageRatio, 0.0005f)
        assertTrue("Expected ~10% ratio on 1M window, got ${report.usageRatio}", report.usageRatio in 0.095f..0.105f)

        assertEquals("1048k", ContextBudgetAnalyzer.formatWindowCap(window1M))
        assertEquals("128k", ContextBudgetAnalyzer.formatWindowCap(128_000L))
        assertEquals("8.7k", ContextBudgetAnalyzer.formatTokenCount(8_700L))
        assertEquals("420", ContextBudgetAnalyzer.formatTokenCount(420L))
    }

    // ============ 3. contextBoundaryMsgId 分割线切分 ============

    @Test
    fun analyzeRespectsContextBoundarySplitAndPreservesSystemMessages() {
        val msgs = listOf(
            Message(id = "sys1", role = "system", content = "角色卡设定：你是资深代码审查专家。"),
            Message(id = "u1", role = "user", content = "旧问题".repeat(300)),
            Message(id = "a1", role = "assistant", content = "旧回答".repeat(300), cachedTokens = 9_999L),
            Message(id = "u2", role = "user", content = "新问题"),
            Message(id = "a2", role = "assistant", content = "新回答", inputTokens = 2_000L, cachedTokens = 1_200L),
        )
        val withBoundary = ChatSession(id = "s-b", messages = msgs, contextBoundaryMsgId = "a1")
        val withoutBoundary = withBoundary.copy(contextBoundaryMsgId = null)

        val repBoundary = ContextBudgetAnalyzer.analyze(
            session = withBoundary,
            settings = AppSettings(),
            systemPrompt = "系统提示",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 128_000L,
        )
        val repFull = ContextBudgetAnalyzer.analyze(
            session = withoutBoundary,
            settings = AppSettings(),
            systemPrompt = "系统提示",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 128_000L,
        )

        // sys1 计入 system 切片，不计入 hidden/active 对话条数
        assertEquals(2, repBoundary.hiddenBeforeBoundaryCount)
        assertEquals(2, repBoundary.activeMessageCount)
        assertEquals(0, repFull.hiddenBeforeBoundaryCount)
        assertEquals(4, repFull.activeMessageCount)
        assertEquals(1_200L, repBoundary.cachedTokensLastTurn)

        val histBoundary = repBoundary.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_HISTORY }.tokens
        val histFull = repFull.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_HISTORY }.tokens
        assertTrue("Expected boundary history ($histBoundary) << full history ($histFull)", histBoundary < histFull / 4)

        // system 切片在有无分割线时保持一致（角色卡 system 永不被分割线隐藏）
        val sysBoundary = repBoundary.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens
        val sysFull = repFull.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens
        assertEquals(sysFull, sysBoundary)

        // 分割线放在最后一条消息：所有对话均被隔离，active=0，无 history 切片，缓存命中归零
        val repAfterLast = ContextBudgetAnalyzer.analyze(
            session = withBoundary.copy(contextBoundaryMsgId = "a2"),
            settings = AppSettings(),
            systemPrompt = "系统提示",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 128_000L,
        )
        assertEquals(4, repAfterLast.hiddenBeforeBoundaryCount)
        assertEquals(0, repAfterLast.activeMessageCount)
        assertEquals(0L, repAfterLast.cachedTokensLastTurn)
        assertNull(repAfterLast.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_HISTORY })
    }

    // ============ 4. 工具 Schema Token 估算 ============

    @Test
    fun analyzeEstimatesToolSchemaOverheadRealistically() {
        val session = ChatSession(id = "s-tools")
        val rep60 = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(),
            systemPrompt = "",
            memoryText = "",
            enabledToolCount = 60,
            effectiveWindow = 128_000L,
        )
        val toolsSlice = rep60.slices.single { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS }
        assertEquals(60L * 145L, toolsSlice.tokens)
        assertEquals(8_700L, toolsSlice.tokens)
        assertEquals(8_700L, rep60.totalTokens)
        assertEquals(60, rep60.enabledToolCount)

        // 0 或负工具数不应生成 tools 切片
        val repNeg = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(),
            systemPrompt = "",
            memoryText = "",
            enabledToolCount = -5,
            effectiveWindow = 128_000L,
        )
        assertEquals(0, repNeg.enabledToolCount)
        assertTrue(repNeg.slices.isEmpty())
    }

    // ============ 5. 摘要、记忆、固定文件、工具消息与设置开关 ============

    @Test
    fun analyzeIncludesMemorySummaryPinnedFilesAndRichMessages() {
        val session = ChatSession(
            id = "s-rich",
            summary = "前文已讨论 Android 16 前台服务改造与 1M 上下文优化方案。",
            webSearch = true,
            messages = listOf(
                Message(
                    id = "u1",
                    role = "user",
                    content = "看看图和附件",
                    llmContent = "看看图和附件\n\n[附件 notes.md]\n" + "内容".repeat(150),
                    imagePaths = listOf("a.png", "b.jpg"),
                ),
                Message(
                    id = "a1",
                    role = "assistant",
                    content = "我来读取文件",
                    toolCalls = listOf(ToolCall(id = "tc1", name = "fs_read", argsJson = """{"path":"notes.md"}""")),
                    thinking = "隐藏思考内容不应在无签名时重复计费",
                    thinkingSignature = null,
                ),
                Message(
                    id = "t1",
                    role = "tool",
                    toolCallId = "tc1",
                    toolName = "fs_read",
                    toolResult = "文件正文".repeat(90),
                ),
                Message(
                    id = "a2",
                    role = "assistant",
                    content = "已读取完毕。",
                    inputTokens = 12_000L,
                    cachedTokens = 8_500L,
                ),
            ),
        )
        val memory = "### 用户偏好\n使用 Kotlin 2.4 与 Material 3，目标设备华为 Mate 80。"

        val reportOn = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(autoInjectMemory = true, safetyBoundary = true),
            systemPrompt = "基础系统提示词",
            memoryText = memory,
            enabledToolCount = 12,
            effectiveWindow = 256_000L,
            pinnedWorkspaceBytes = 4_000L,
        )
        val byKey = reportOn.slices.associateBy { it.colorKey }
        assertTrue(ContextBudgetAnalyzer.KEY_SYSTEM in byKey)
        assertTrue(ContextBudgetAnalyzer.KEY_MEMORY in byKey)
        assertTrue(ContextBudgetAnalyzer.KEY_TOOLS in byKey)
        assertTrue(ContextBudgetAnalyzer.KEY_PINNED in byKey)
        assertTrue(ContextBudgetAnalyzer.KEY_SUMMARY in byKey)
        assertTrue(ContextBudgetAnalyzer.KEY_HISTORY in byKey)

        assertEquals(ContextBudgetAnalyzer.estimateTokens(memory), byKey[ContextBudgetAnalyzer.KEY_MEMORY]!!.tokens)
        assertEquals(12L * 145L, byKey[ContextBudgetAnalyzer.KEY_TOOLS]!!.tokens)
        assertEquals(1_000L, byKey[ContextBudgetAnalyzer.KEY_PINNED]!!.tokens)
        assertEquals(ContextBudgetAnalyzer.estimateTokens(session.summary!!), byKey[ContextBudgetAnalyzer.KEY_SUMMARY]!!.tokens)
        assertEquals(4, reportOn.activeMessageCount)
        assertEquals(8_500L, reportOn.cachedTokensLastTurn)
        // 含 2 张图片（2 * 1024 = 2048）+ 文本 + 工具调用与结果
        assertTrue(byKey[ContextBudgetAnalyzer.KEY_HISTORY]!!.tokens > 2_048L)

        // 关闭 autoInjectMemory 与 safetyBoundary 后，memory 切片消失且 system 切片显著变小
        val reportOff = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(autoInjectMemory = false, safetyBoundary = false),
            systemPrompt = "基础系统提示词",
            memoryText = memory,
            enabledToolCount = 12,
            effectiveWindow = 256_000L,
            pinnedWorkspaceBytes = 0L,
        )
        assertNull(reportOff.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_MEMORY })
        assertNull(reportOff.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_PINNED })
        val sysOn = byKey[ContextBudgetAnalyzer.KEY_SYSTEM]!!.tokens
        val sysOff = reportOff.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_SYSTEM }.tokens
        assertTrue("Expected safetyBoundary to add tokens ($sysOn > $sysOff)", sysOn > sysOff)
    }

    // ============ 6. 边界场景（空会话 / 未知分割线 / 零窗口回退） ============

    @Test
    fun analyzeHandlesEmptySessionUnknownBoundaryAndZeroWindowFallback() {
        // 空会话
        val emptyReport = ContextBudgetAnalyzer.analyze(
            session = ChatSession(id = "empty"),
            settings = AppSettings(),
            systemPrompt = "",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 128_000L,
        )
        assertEquals(0L, emptyReport.totalTokens)
        assertEquals(128_000L, emptyReport.maxContextTokens)
        assertEquals(0f, emptyReport.usageRatio, 0.00001f)
        assertTrue(emptyReport.slices.isEmpty())
        assertEquals(0, emptyReport.activeMessageCount)
        assertEquals(0, emptyReport.hiddenBeforeBoundaryCount)
        assertEquals(0L, emptyReport.cachedTokensLastTurn)

        // 未知 contextBoundaryMsgId -> 回退为全量有效消息，不丢消息也不崩溃
        val unknownBoundarySession = ChatSession(
            id = "unk-b",
            contextBoundaryMsgId = "non-existent-id",
            messages = listOf(
                Message(id = "u1", role = "user", content = "你好"),
                Message(id = "a1", role = "assistant", content = "你好，有什么可以帮你？"),
            ),
        )
        val unkReport = ContextBudgetAnalyzer.analyze(
            session = unknownBoundarySession,
            settings = AppSettings(),
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 0L, // 0 窗口 -> 回退 128_000L
        )
        assertEquals(2, unkReport.activeMessageCount)
        assertEquals(0, unkReport.hiddenBeforeBoundaryCount)
        assertEquals(ContextBudgetAnalyzer.DEFAULT_CONTEXT_WINDOW, unkReport.maxContextTokens)
        assertFalse(unkReport.usageRatio.isNaN())
        assertFalse(unkReport.usageRatio.isInfinite())
        assertTrue(unkReport.usageRatio > 0f)

        // 负窗口但会话有 contextOverride -> 回退到 contextOverride
        val overrideSession = unknownBoundarySession.copy(contextOverride = 64_000)
        val overrideReport = ContextBudgetAnalyzer.analyze(
            session = overrideSession,
            settings = AppSettings(),
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = -100L,
        )
        assertEquals(64_000L, overrideReport.maxContextTokens)

        // resolveEffectiveWindow 优先级：session.contextOverride > modelContextLength > DEFAULT_CONTEXT_WINDOW
        assertEquals(64_000L, ContextBudgetAnalyzer.resolveEffectiveWindow(overrideSession, 1_048_576))
        assertEquals(1_048_576L, ContextBudgetAnalyzer.resolveEffectiveWindow(unknownBoundarySession, 1_048_576))
        assertEquals(ContextBudgetAnalyzer.DEFAULT_CONTEXT_WINDOW, ContextBudgetAnalyzer.resolveEffectiveWindow(unknownBoundarySession, null))
        assertEquals(ContextBudgetAnalyzer.DEFAULT_CONTEXT_WINDOW, ContextBudgetAnalyzer.resolveEffectiveWindow(unknownBoundarySession, 0))
    }

    // ============ 7. Wave 6B：单消息钉选/排除统计与固定工作区文件字节核算 ============

    @Test
    fun analyzeSkipsExcludedMessagesAndReportsPinnedAndExcludedCounts() {
        val hugeExcluded = "排除掉的大段文本".repeat(500)
        val session = ChatSession(
            id = "s-w64",
            messages = listOf(
                Message(id = "u1", role = "user", content = "关键约束", pinnedInContext = true),
                Message(id = "u2", role = "user", content = hugeExcluded, excludedFromContext = true),
                Message(
                    id = "a2",
                    role = "assistant",
                    content = "跳过此工具调用",
                    toolCalls = listOf(ToolCall("tc-ex", "fs_read", "{}")),
                    excludedFromContext = true,
                ),
                Message(
                    id = "t2",
                    role = "tool",
                    toolCallId = "tc-ex",
                    toolName = "fs_read",
                    toolResult = "巨大工具输出".repeat(400),
                ),
                Message(id = "u3", role = "user", content = "继续提问"),
                Message(id = "a3", role = "assistant", content = "好的收到"),
            ),
        )
        val report = ContextBudgetAnalyzer.analyze(
            session = session,
            settings = AppSettings(),
            systemPrompt = "sys",
            memoryText = "",
            enabledToolCount = 0,
            effectiveWindow = 128_000L,
        )
        assertEquals(1, report.pinnedMessageCount)
        assertEquals(2, report.excludedMessageCount)
        // 仅 u1, u3, a3 计入有效上下文（u2、a2 及配对的 t2 均跳过）
        assertEquals(3, report.activeMessageCount)
        val historyTok = report.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_HISTORY }.tokens
        assertTrue("Excluded huge message & tool output must not inflate historyTokens ($historyTok)", historyTok < 200L)
    }

    @Test
    fun computePinnedWorkspaceBytesRespectsCapsSymlinksAndBinaries() {
        val outside = tmp.newFolder("out_budget")
        val outFile = File(outside, "secret.txt").apply { writeText("outside-secret") }
        val ws = tmp.newFolder("ws_budget")

        val f1 = File(ws, "a.kt").apply { writeText("A".repeat(10_000)) }
        val f2 = File(ws, "b.md").apply { writeText("B".repeat(20_000)) }
        File(ws, "c.txt").apply { writeText("C".repeat(20_000)) }
        File(ws, "d.txt").apply { writeText("D".repeat(20_000)) }
        File(ws, "too_big.txt").apply { writeText("X".repeat(25 * 1024)) }
        File(ws, "bin.png").apply { writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01)) }
        File(ws, ".env").apply { writeText("SECRET=1") }
        val link = File(ws, "sym.txt").toPath()
        runCatching { Files.createSymbolicLink(link, outFile.toPath()) }

        // 基本合法统计 + 去重 + 越界/符号链接/二进制/超大/点文件过滤
        val bytes = ContextBudgetAnalyzer.computePinnedWorkspaceBytes(
            workspaceRoot = ws,
            relPaths = listOf(
                "a.kt",
                "a.kt",
                "b.md",
                "too_big.txt",
                "bin.png",
                ".env",
                "sym.txt",
                "../out_budget/secret.txt",
                "missing.txt",
            ),
        )
        assertEquals(f1.length() + f2.length(), bytes)

        // 64KB 总预算封顶：10k + 20k + 20k = 50k <= 64k，再加 20k (= 70k > 64k) 被跳过
        val cappedBytes = ContextBudgetAnalyzer.computePinnedWorkspaceBytes(
            workspaceRoot = ws,
            relPaths = listOf("a.kt", "b.md", "c.txt", "d.txt"),
        )
        assertEquals(50_000L, cappedBytes)
        assertEquals(0L, ContextBudgetAnalyzer.computePinnedWorkspaceBytes(null, listOf("a.kt")))
    }

    // ============ 8. Wave 8B：ToolsetProfile 有效工具数与 chat_only 零 Schema Token 预算 ============

    @Test
    fun resolveEffectiveToolCountAndAnalyzeDropToolsToZeroInChatOnlyProfile() {
        val settings = AppSettings() // 默认全量 61 工具
        val inheritSession = ChatSession(id = "s-inherit", toolProfile = "")
        val lightSession = ChatSession(id = "s-light", toolProfile = ToolsetProfileId.LIGHT_OFFICE.id)
        val chatOnlySession = ChatSession(id = "s-chat", toolProfile = ToolsetProfileId.CHAT_ONLY.id)

        assertEquals(settings.enabledTools.size + 5, ContextBudgetAnalyzer.resolveEffectiveToolCount(inheritSession, settings, externalToolCount = 5))
        assertEquals(
            ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).toolCount + 5,
            ContextBudgetAnalyzer.resolveEffectiveToolCount(lightSession, settings, externalToolCount = 5),
        )
        assertEquals(0, ContextBudgetAnalyzer.resolveEffectiveToolCount(chatOnlySession, settings, externalToolCount = 5))

        // 即使调用方误传全局 enabledToolCount=61，chat_only 会话也必须归零为 0 工具与 0 Schema Token
        val chatOnlyReport = ContextBudgetAnalyzer.analyze(
            session = chatOnlySession,
            settings = settings,
            systemPrompt = "你好",
            memoryText = "",
            enabledToolCount = 61,
            effectiveWindow = 128_000L,
        )
        assertEquals(0, chatOnlyReport.enabledToolCount)
        assertNull("chat_only must emit no tools slice", chatOnlyReport.slices.firstOrNull { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS })

        val fullReport = ContextBudgetAnalyzer.analyze(
            session = inheritSession,
            settings = settings,
            systemPrompt = "你好",
            memoryText = "",
            enabledToolCount = ContextBudgetAnalyzer.resolveEffectiveToolCount(inheritSession, settings),
            effectiveWindow = 128_000L,
        )
        assertEquals(settings.enabledTools.size, fullReport.enabledToolCount)
        assertEquals(
            settings.enabledTools.size.toLong() * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA,
            fullReport.slices.first { it.colorKey == ContextBudgetAnalyzer.KEY_TOOLS }.tokens,
        )
        assertTrue(chatOnlyReport.totalTokens < fullReport.totalTokens)
    }
}
