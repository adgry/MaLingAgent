package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.provider.AnthropicProvider
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ImagePart
import cn.adgry.maling.provider.OllamaProvider
import cn.adgry.maling.provider.StreamEvent
import cn.adgry.maling.provider.readBodyPrefix
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import okio.source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Wave 29 Track 1 单元测试（覆盖 `#441 P0 #2/#3, P1 #4/#5/#7`）：
 * 1. 多工具 `index: 0` + 不同 `id` 流式冲突不合并、保留完整工具调用；
 * 2. Ollama 连续多轮相同工具调用生成唯一 `toolCallId` 且发 `index = -1`；
 * 3. Anthropic `redacted_thinking` 捕获与多轮回传顺序 + `content_block_start.input` 内联参数保留；
 * 4. HTTP 400 上下文超限触发紧急压缩而非误删 tools、`<= 7` 组超大工具输出压缩与 `summary <= 6000` 上限；
 * 5. 视觉图片 16 MB 字节预算优先丢弃最旧图片；
 * 6. `readBodyPrefix` 有界 UTF-8 读取不耗尽超大响应流。
 */
class EngineAndProviderHardeningTest {

    private fun newEngine(): AgentEngine = AgentEngine(
        settings = { AppSettings() },
        plugins = { emptyList() },
        requestApproval = { false },
    )

    @Test
    fun multiToolIndexZeroDistinctIdCollisionPreservesBothCalls() {
        val engine = newEngine()
        val provider = ProviderConfig(id = "p1", type = ProviderType.OPENAI_COMPAT, baseUrl = "https://example.com/v1")
        val state = AgentEngine.StreamTurnState()
        val assistantId = "a_multi0"
        var session = ChatSession(id = "s1", messages = listOf(Message(id = assistantId, role = "assistant")))
        var now = 1_000L

        // 网关在同一响应中连续下发两个 index=0 但 id 不同的 tool_calls，且第二个参数分片以 index=0, id=null 续传
        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_1","type":"function","function":{"name":"fs_read","arguments":"{\"path\":\"a.kt\"}"}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { now },
        )
        now += 100L
        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"id":"call_2","type":"function","function":{"name":"fs_list","arguments":"{\"path\":"}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { now },
        )
        now += 100L
        session = engine.onLine(
            provider,
            """data: {"choices":[{"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"src\"}"}}]}}]}""",
            state, assistantId, session, {}, nowProvider = { now },
        )

        val calls = AgentEngine.sanitizeStreamedToolCalls(
            state.toolAgg.values.filter { it.name.isNotBlank() }.map {
                ToolCall(id = it.id, name = it.name, argsJson = it.args.toString())
            }
        )
        assertEquals(2, calls.size)
        assertEquals("call_1", calls[0].id)
        assertEquals("fs_read", calls[0].name)
        assertEquals("""{"path":"a.kt"}""", calls[0].argsJson)
        assertEquals("call_2", calls[1].id)
        assertEquals("fs_list", calls[1].name)
        assertEquals("""{"path":"src"}""", calls[1].argsJson)
    }

    @Test
    fun ollamaParseLineGeneratesUniqueToolCallIdsAndIndexMinusOne() {
        val line1 = """{"message":{"role":"assistant","tool_calls":[{"function":{"name":"fs_read","arguments":{"path":"a.md"}}}]},"done":false}"""
        val line2 = """{"message":{"role":"assistant","tool_calls":[{"function":{"name":"fs_read","arguments":{"path":"b.md"}}}]},"done":true}"""

        val ev1 = OllamaProvider.parseLine(line1).filterIsInstance<StreamEvent.ToolCallDelta>().single()
        val ev2 = OllamaProvider.parseLine(line2).filterIsInstance<StreamEvent.ToolCallDelta>().single()

        assertEquals(-1, ev1.index)
        assertEquals(-1, ev2.index)
        assertTrue(ev1.id!!.startsWith("ollama_") && ev1.id!!.endsWith("_0_fs_read"))
        assertTrue(ev2.id!!.startsWith("ollama_") && ev2.id!!.endsWith("_0_fs_read"))
        assertNotEquals(ev1.id, ev2.id)

        // 连续喂给 AgentEngine.onLine 不发生碰撞
        val engine = newEngine()
        val ollama = ProviderConfig(id = "ol", type = ProviderType.OLLAMA, baseUrl = "http://127.0.0.1:11434")
        val state = AgentEngine.StreamTurnState()
        val aid = "a_ol"
        var session = ChatSession(id = "s_ol", messages = listOf(Message(id = aid, role = "assistant")))
        session = engine.onLine(ollama, line1, state, aid, session, {}, nowProvider = { 1000L })
        session = engine.onLine(ollama, line2, state, aid, session, {}, nowProvider = { 1100L })
        assertEquals(2, state.toolAgg.size)
    }

    @Test
    fun anthropicRedactedThinkingRoundTripsAndInlineToolInputPreserved() {
        val redactedLine = """data: {"type":"content_block_start","index":0,"content_block":{"type":"redacted_thinking","data":"enc_secret_payload_123"}}"""
        val inlineToolLine = """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"toolu_01","name":"fs_read","input":{"path":"README.md"}}}"""

        val evRedacted = AnthropicProvider.parseSseLine(redactedLine).single() as StreamEvent.ThinkingSignature
        assertTrue(evRedacted.isRedacted)
        assertEquals("enc_secret_payload_123", evRedacted.signature)

        val evTool = AnthropicProvider.parseSseLine(inlineToolLine).single() as StreamEvent.ToolCallDelta
        assertEquals("toolu_01", evTool.id)
        assertEquals("fs_read", evTool.name)
        assertEquals("""{"path":"README.md"}""", evTool.argsFragment)

        // 经 AgentEngine.onLine + finalizeTurnMessage 持久化后，经 AnthropicProvider.turnsToBlocks 回传且位于 tool_use 之前
        val engine = newEngine()
        val anth = ProviderConfig(id = "anth", type = ProviderType.ANTHROPIC, baseUrl = "https://api.anthropic.com")
        val state = AgentEngine.StreamTurnState()
        val aid = "a_anth"
        var session = ChatSession(id = "s_anth", messages = listOf(Message(id = aid, role = "assistant")))
        session = engine.onLine(anth, redactedLine, state, aid, session, {}, nowProvider = { 2000L })
        session = engine.onLine(anth, inlineToolLine, state, aid, session, {}, nowProvider = { 2100L })

        val settled = engine.finalizeTurnMessage(
            msg = session.messages.single(),
            state = state,
            activeModel = "claude-sonnet-4",
            toolCalls = listOf(ToolCall("toolu_01", "fs_read", state.toolAgg[1]!!.args.toString())),
            inTok = 100L, outTok = 50L, cacheTok = 0L, firstTokMs = 100L, totalMs = 200L, nowMs = 2200L,
        )
        assertEquals(listOf("enc_secret_payload_123"), settled.redactedThinking)
        assertEquals("""{"path":"README.md"}""", settled.toolCalls.single().argsJson)

        val blocksArr = AnthropicProvider.turnsToBlocks(
            listOf(
                ChatTurn("user", "read readme"),
                ChatTurn(
                    role = "assistant",
                    content = "",
                    toolCalls = settled.toolCalls,
                    redactedThinking = settled.redactedThinking,
                ),
                ChatTurn("tool", "readme content", toolCallId = "toolu_01", name = "fs_read"),
            )
        )
        val assistantMsg = blocksArr[1] as JsonObject
        val contentBlocks = assistantMsg["content"] as JsonArray
        assertEquals(2, contentBlocks.size)
        val firstBlock = contentBlocks[0] as JsonObject
        val secondBlock = contentBlocks[1] as JsonObject
        assertEquals("redacted_thinking", (firstBlock["type"] as JsonPrimitive).contentOrNull)
        assertEquals("enc_secret_payload_123", (firstBlock["data"] as JsonPrimitive).contentOrNull)
        assertEquals("tool_use", (secondBlock["type"] as JsonPrimitive).contentOrNull)
    }

    @Test
    fun http400ContextOverflowCompactsInsteadOfDroppingToolsAndCapsSummary() {
        val overflowMsg = "HTTP 400: {\"error\":{\"message\":\"This model's maximum context length is 128000 tokens\"}}"
        val imageErrMsg = "HTTP 400: {\"error\":{\"message\":\"invalid_image_url: could not decode image\"}}"
        val toolUnsupportedMsg = "HTTP 400: {\"error\":{\"message\":\"model does not support tools parameter\"}}"

        assertTrue(AgentEngine.isContextOverflowError(overflowMsg))
        assertFalse(AgentEngine.shouldDropToolsOn400(overflowMsg, toolsDropped = false))
        assertFalse(AgentEngine.shouldDropToolsOn400(imageErrMsg, toolsDropped = false))
        assertTrue(AgentEngine.shouldDropToolsOn400(toolUnsupportedMsg, toolsDropped = false))
        assertFalse(AgentEngine.shouldDropToolsOn400(toolUnsupportedMsg, toolsDropped = true))

        // <= 7 组但含超大旧 toolResult 时，compactTurnsSafe 依然缩减旧工具结果并保持配对
        val hugeToolOut = "X".repeat(25_000)
        val shortGroupTurns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "inspect"),
            ChatTurn("assistant", "", listOf(ToolCall("c1", "fs_read", """{"path":"big1.txt"}"""))),
            ChatTurn("tool", hugeToolOut, toolCallId = "c1", name = "fs_read"),
            ChatTurn("assistant", "", listOf(ToolCall("c2", "fs_read", """{"path":"big2.txt"}"""))),
            ChatTurn("tool", "small_recent_output", toolCallId = "c2", name = "fs_read"),
        )
        val compactedShort = AgentEngine.compactTurnsSafe(shortGroupTurns, keepHeadGroups = 2, keepTailGroups = 4)
        val firstToolAfter = compactedShort.first { it.role == "tool" && it.toolCallId == "c1" }
        val lastToolAfter = compactedShort.first { it.role == "tool" && it.toolCallId == "c2" }
        assertTrue("Old bulky tool result should be truncated", firstToolAfter.content.length < 2_000)
        assertEquals("small_recent_output", lastToolAfter.content)

        // 超多轮摘要受 MAX_COMPACT_SUMMARY_CHARS = 6000 严格封顶
        val manyTurns = mutableListOf(ChatTurn("system", "sys"))
        repeat(120) { i ->
            manyTurns.add(ChatTurn("user", "question $i " + "q".repeat(120)))
            manyTurns.add(ChatTurn("assistant", "answer $i " + "a".repeat(150)))
        }
        val compactedMany = AgentEngine.compactTurnsSafe(manyTurns, keepHeadGroups = 1, keepTailGroups = 2)
        val summaryTurn = compactedMany.first { it.content.contains("前文摘要") }
        assertTrue(
            "Summary length ${summaryTurn.content.length} must be <= ${AgentEngine.MAX_COMPACT_SUMMARY_CHARS}",
            summaryTurn.content.length <= AgentEngine.MAX_COMPACT_SUMMARY_CHARS,
        )

        // estimateTurnsTokens 计入视觉图片与工具 Schema 开销
        val baseTok = AgentEngine.estimateTurnsTokens(listOf(ChatTurn("user", "hi")), toolSchemaCount = 0)
        val withImgAndTools = AgentEngine.estimateTurnsTokens(
            listOf(ChatTurn("user", "hi", images = listOf(ImagePart("image/png", "abc")))),
            toolSchemaCount = 10,
        )
        assertTrue(withImgAndTools >= baseTok + 1_024L + 10L * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA)
    }

    @Test
    fun visionImageBudgetDropsOldestImagesFirstWithinCap() {
        val imgOld = ImagePart("image/jpeg", "1".repeat(600))
        val imgMid = ImagePart("image/jpeg", "2".repeat(600))
        val imgNew = ImagePart("image/jpeg", "3".repeat(600))

        val turns = listOf(
            ChatTurn("user", "old photo", images = listOf(imgOld)),
            ChatTurn("assistant", "ok"),
            ChatTurn("user", "mid photo", images = listOf(imgMid)),
            ChatTurn("assistant", "ok"),
            ChatTurn("user", "new photo", images = listOf(imgNew)),
        )
        val budgeted = AgentEngine.enforceVisionImageBudget(turns, maxTotalBytes = 1_250L)
        assertTrue("Oldest image should be dropped", budgeted[0].images.isEmpty())
        assertEquals(listOf(imgMid), budgeted[2].images)
        assertEquals(listOf(imgNew), budgeted[4].images)
    }

    @Test
    fun readBodyPrefixReadsBoundedUtf8WithoutDrainingEntireStream() {
        val totalPayload = ("ERROR_HEAD:" + "Z".repeat(256 * 1024)).toByteArray(Charsets.UTF_8)
        val bytesConsumed = AtomicLong(0L)
        val countingBody = object : ResponseBody() {
            override fun contentType() = "text/plain; charset=utf-8".toMediaType()
            override fun contentLength() = totalPayload.size.toLong()
            override fun source(): BufferedSource {
                val base = ByteArrayInputStream(totalPayload).source()
                return object : ForwardingSource(base) {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        val n = super.read(sink, byteCount)
                        if (n > 0) bytesConsumed.addAndGet(n)
                        return n
                    }
                }.buffer()
            }
        }

        val prefix = readBodyPrefix(countingBody, maxBytes = 128)
        assertEquals(128, prefix.toByteArray(Charsets.UTF_8).size)
        assertTrue(prefix.startsWith("ERROR_HEAD:ZZZ"))
        // okio 缓冲最多预读一小段（如 8KB），绝不读取完整 256KB
        assertTrue("Expected bounded stream read << 256KB, got ${bytesConsumed.get()}", bytesConsumed.get() < 32 * 1024L)
    }

    @Test
    fun lazyVisionBudget_skipsReadingDroppedOldImagesAndEvictsStaleCacheEntries() {
        // 每张图 raw=450B -> Base64 恰好 600B；预算 1250B 只能容纳最新的 2 张图
        val readCountByPath = mutableMapOf<String, AtomicInteger>()
        val cache = HashMap<Triple<String, Long, Long>, ImagePart>()
        // 预先塞入一张已过时的缓存图，验证本步预算结束后会被彻底驱逐
        val staleKey = Triple("/ws/stale_old.jpg", 1L, 450L)
        cache[staleKey] = ImagePart("image/jpeg", "S".repeat(600))

        val messages = listOf(
            Message(id = "m1", role = "user", content = "old", imagePaths = listOf("old.jpg")),
            Message(id = "m2", role = "assistant", content = "ok"),
            Message(id = "m3", role = "user", content = "mid", imagePaths = listOf("mid.jpg")),
            Message(id = "m4", role = "user", content = "new", imagePaths = listOf("new.jpg")),
        )
        val loaded = AgentEngine.loadVisionImagesWithinBudget(
            visibleMessages = messages,
            cache = cache,
            maxTotalBytes = 1_250L,
            resolveMeta = { rel -> Triple("/ws/$rel", 10L, 450L) },
            loadImage = { canonical, _ ->
                readCountByPath.getOrPut(canonical) { AtomicInteger(0) }.incrementAndGet()
                ImagePart("image/jpeg", "B".repeat(600))
            },
        )

        // 被预算丢弃的 old.jpg 必须 0 次读盘！
        assertEquals(0, readCountByPath["/ws/old.jpg"]?.get() ?: 0)
        assertEquals(1, readCountByPath["/ws/mid.jpg"]?.get() ?: 0)
        assertEquals(1, readCountByPath["/ws/new.jpg"]?.get() ?: 0)
        assertFalse("旧图不应出现在返回结果中", loaded.containsKey(0))
        assertEquals(1, loaded[2]?.size)
        assertEquals(1, loaded[3]?.size)
        // 缓存仅保留当前选中的 2 张图，过时条目与被丢弃条目均被清除
        assertEquals(2, cache.size)
        assertFalse(cache.containsKey(staleKey))
        assertFalse(cache.containsKey(Triple("/ws/old.jpg", 10L, 450L)))
    }

    @Test
    fun wholeGroupCompactionAndEmergency400CapNewestHugeToolAndMatchProviderOverflowErrors() {
        // 1. 同一轮并行 3 个大工具读取全部属于最新工具组，常规自动压缩应整组完整保护，不拆散重读
        val parallelTurns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "同时读取三个文件"),
            ChatTurn(
                role = "assistant",
                content = "",
                toolCalls = listOf(
                    ToolCall("p1", "fs_read", """{"path":"a.kt"}"""),
                    ToolCall("p2", "fs_read", """{"path":"b.kt"}"""),
                    ToolCall("p3", "fs_read", """{"path":"c.kt"}"""),
                ),
            ),
            ChatTurn("tool", "A".repeat(4_000), toolCallId = "p1", name = "fs_read"),
            ChatTurn("tool", "B".repeat(4_000), toolCallId = "p2", name = "fs_read"),
            ChatTurn("tool", "C".repeat(4_000), toolCallId = "p3", name = "fs_read"),
        )
        val compactedParallel = AgentEngine.compactTurnsSafe(parallelTurns, keepHeadGroups = 2, keepTailGroups = 4)
        assertEquals(4_000, compactedParallel.first { it.toolCallId == "p1" }.content.length)
        assertEquals(4_000, compactedParallel.first { it.toolCallId == "p2" }.content.length)
        assertEquals(4_000, compactedParallel.first { it.toolCallId == "p3" }.content.length)

        // 2. HTTP 400 紧急压缩：旧非钉选大输出缩至 ~1K，旧钉选输出（<=20K）完整保留，最新巨型输出（80K）强制封顶至 20K
        val emergencyTurns = listOf(
            ChatTurn("system", "sys"),
            ChatTurn("user", "分析全部日志"),
            ChatTurn("assistant", "", listOf(ToolCall("old_unpinned", "fs_read", """{"path":"old.log"}"""))),
            ChatTurn("tool", "O".repeat(12_000), toolCallId = "old_unpinned", name = "fs_read"),
            ChatTurn("assistant", "", listOf(ToolCall("old_pinned", "fs_read", """{"path":"pin.log"}"""))),
            ChatTurn("tool", "P".repeat(5_000), toolCallId = "old_pinned", name = "fs_read"),
            ChatTurn("assistant", "", listOf(ToolCall("newest_huge", "fs_read", """{"path":"huge.log"}"""))),
            ChatTurn("tool", "N".repeat(80_000), toolCallId = "newest_huge", name = "fs_read"),
        )
        // convTurns 中 old_pinned 位于索引 3(assistant), 4(tool)
        val (emergCompacted, _) = AgentEngine.emergencyCompactForOverflowWithPins(
            turns = emergencyTurns,
            pinnedConvTurnIndices = setOf(3, 4),
        )
        val oldUnpinnedOut = emergCompacted.first { it.toolCallId == "old_unpinned" }.content
        val oldPinnedOut = emergCompacted.first { it.toolCallId == "old_pinned" }.content
        val newestHugeOut = emergCompacted.first { it.toolCallId == "newest_huge" }.content
        assertTrue("旧非钉选工具输出应压至 ~1K，实际 ${oldUnpinnedOut.length}", oldUnpinnedOut.length < 1_200)
        assertEquals("旧钉选工具输出（5K <= 20K）应免于 1K 误截", 5_000, oldPinnedOut.length)
        assertTrue(
            "最新 80K 巨型工具输出在紧急 400 路径下必须被封顶至 ~20K，实际 ${newestHugeOut.length}",
            newestHugeOut.length in 20_000..20_200 && newestHugeOut.contains("上下文超限"),
        )

        // 3. Gemini / DashScope / 智谱 上下文超限错误短语全部命中
        assertTrue(AgentEngine.isContextOverflowError("HTTP 400: The input token count (1500000) exceeds the maximum number of tokens allowed (1048576)"))
        assertTrue(AgentEngine.isContextOverflowError("HTTP 400: Range of input length should be [1, 129024]"))
        assertTrue(AgentEngine.isContextOverflowError("HTTP 400: 输入文本超长，请缩短后重试"))
        assertTrue(AgentEngine.isContextOverflowError("HTTP 400: token 数量超过限制"))
    }
}
