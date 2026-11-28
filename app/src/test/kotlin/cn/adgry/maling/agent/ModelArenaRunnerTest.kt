package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.provider.StreamEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

class ModelArenaRunnerTest {

    private val providerA = ProviderConfig(
        id = "prov-a",
        name = "ProviderA",
        type = ProviderType.OPENAI_COMPAT,
        baseUrl = "https://example.invalid/v1",
    )
    private val providerB = ProviderConfig(
        id = "prov-b",
        name = "ProviderB",
        type = ProviderType.OPENAI_COMPAT,
        baseUrl = "https://example.invalid/v1",
    )
    private val slotA = ArenaSlotConfig(providerA, "model-a")
    private val slotB = ArenaSlotConfig(providerB, "model-b")

    @Test
    fun compareStreamsTwoModelsConcurrentlyAndCapturesMetrics() = runBlocking {
        val clock = AtomicLong(1_000L)
        val bothStarted = CompletableDeferred<Unit>()
        var startedCount = 0
        val lock = Any()

        val runner = ModelArenaRunner(
            streamProvider = { slot, _, turns, _, _, onEvent ->
                assertEquals("对比一下 Kotlin 与 Rust", turns.last().content)
                synchronized(lock) {
                    startedCount++
                    if (startedCount == 2) bothStarted.complete(Unit)
                }
                bothStarted.await()
                if (slot.modelId == slotA.modelId) {
                    clock.addAndGet(120L)
                    onEvent(StreamEvent.Reasoning("先对比内存安全"))
                    onEvent(StreamEvent.Delta("ModelA: "))
                    delay(10L)
                    clock.addAndGet(200L)
                    onEvent(StreamEvent.Delta("Kotlin 适合 Android。"))
                    onEvent(StreamEvent.Usage(inputTokens = 500L, outputTokens = 80L, cachedTokens = 400L))
                    onEvent(StreamEvent.Done("stop"))
                } else {
                    clock.addAndGet(150L)
                    onEvent(StreamEvent.Delta("ModelB: "))
                    delay(10L)
                    clock.addAndGet(250L)
                    onEvent(StreamEvent.Delta("Rust 零成本抽象。"))
                    onEvent(StreamEvent.Usage(inputTokens = 510L, outputTokens = 95L, cachedTokens = 200L))
                    onEvent(StreamEvent.Done("stop"))
                }
            },
            nowMs = { clock.get() },
            throttleMs = 0L,
        )

        val session = ChatSession(id = "s-arena-1", title = "技术选型")
        val finalState = runner.compare(
            session = session,
            prompt = "对比一下 Kotlin 与 Rust",
            slots = listOf(slotA, slotB),
            settings = AppSettings(),
        )

        assertFalse(finalState.isRunning)
        assertEquals(2, finalState.slots.size)
        val resA = finalState.slots[0]
        val resB = finalState.slots[1]

        assertEquals(ArenaSlotStatus.DONE, resA.status)
        assertEquals("ModelA: Kotlin 适合 Android。", resA.content)
        assertEquals("先对比内存安全", resA.thinking)
        assertEquals(500L, resA.inputTokens)
        assertEquals(80L, resA.outputTokens)
        assertEquals(400L, resA.cachedTokens)
        assertTrue(resA.firstTokenMs > 0L)
        assertNull(resA.error)

        assertEquals(ArenaSlotStatus.DONE, resB.status)
        assertEquals("ModelB: Rust 零成本抽象。", resB.content)
        assertEquals(510L, resB.inputTokens)
        assertEquals(95L, resB.outputTokens)
        assertNull(resB.error)

        val adopted = ModelArenaRunner.toAdoptedMessage(resA, messageId = "m-win", timestamp = 9_999L)
        assertEquals("assistant", adopted.role)
        assertEquals(resA.content, adopted.content)
        assertEquals(resA.thinking, adopted.thinking)
        assertEquals(slotA.modelId, adopted.model)
        assertEquals(400L, adopted.cachedTokens)

        val forked = ModelArenaRunner.buildForkedSessionWithSlot(
            baseSession = session,
            prompt = "对比一下 Kotlin 与 Rust",
            otherSlot = resB,
            newSessionId = "s-fork",
            nowMs = 12_345L,
        )
        assertEquals("s-fork", forked.id)
        assertEquals(providerB.id, forked.providerId)
        assertEquals(slotB.modelId, forked.modelId)
        assertEquals(2, forked.messages.size)
        assertEquals("user", forked.messages[0].role)
        assertEquals("assistant", forked.messages[1].role)
        assertEquals(resB.content, forked.messages[1].content)
        assertFalse(forked.pinned)
    }

    @Test
    fun partialFailureInSlotAIsIsolatedAndSlotBCompletesCleanly() = runBlocking {
        val runner = ModelArenaRunner(
            streamProvider = { slot, _, _, _, _, onEvent ->
                if (slot.modelId == slotA.modelId) {
                    onEvent(StreamEvent.Delta("部分前文"))
                    throw IOException("HTTP 502: Bad Gateway")
                } else {
                    delay(20L)
                    onEvent(StreamEvent.Delta("B 槽完整回答"))
                    onEvent(StreamEvent.Usage(120L, 45L, 0L))
                    onEvent(StreamEvent.Done("stop"))
                }
            },
            throttleMs = 0L,
        )

        val state = runner.compare(
            session = ChatSession(id = "s-iso"),
            prompt = "测试单槽故障隔离",
            slots = listOf(slotA, slotB),
            settings = AppSettings(),
        )

        assertFalse(state.isRunning)
        assertEquals(ArenaSlotStatus.ERROR, state.slots[0].status)
        assertEquals("部分前文", state.slots[0].content)
        assertNotNull(state.slots[0].error)
        assertTrue(state.slots[0].error!!.contains("502"))

        assertEquals(ArenaSlotStatus.DONE, state.slots[1].status)
        assertEquals("B 槽完整回答", state.slots[1].content)
        assertNull(state.slots[1].error)
    }

    @Test
    fun cancellationPreservesPartialOutputAndRethrowsCancellationException() = runBlocking {
        val partialReady = CompletableDeferred<Unit>()
        val runner = ModelArenaRunner(
            streamProvider = { slot, _, _, _, _, onEvent ->
                if (slot.modelId == slotA.modelId) {
                    onEvent(StreamEvent.Reasoning("A 思考片段"))
                    onEvent(StreamEvent.Delta("A 已流出部分正文"))
                    partialReady.complete(Unit)
                    delay(10_000L)
                } else {
                    onEvent(StreamEvent.Delta("B 已流出部分"))
                    delay(10_000L)
                }
            },
            throttleMs = 0L,
        )

        var caughtCancellation = false
        val job = launch {
            try {
                runner.compare(
                    session = ChatSession(id = "s-cancel"),
                    prompt = "长回答测试取消",
                    slots = listOf(slotA, slotB),
                    settings = AppSettings(),
                )
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }

        partialReady.await()
        delay(25L)
        job.cancel()
        job.join()

        assertTrue("CancellationException must be rethrown", caughtCancellation)
        val snap = runner.state.value
        assertNotNull(snap)
        assertFalse(snap!!.isRunning)
        assertEquals(ArenaSlotStatus.STOPPED, snap.slots[0].status)
        assertEquals("A 已流出部分正文", snap.slots[0].content)
        assertEquals("A 思考片段", snap.slots[0].thinking)
        assertEquals(ArenaSlotStatus.STOPPED, snap.slots[1].status)
    }

    @Test
    fun activeRunIdFencePreventsCancelledRunFromResurrectingClearedOrRestartedState() = runBlocking {
        val run1Ready = CompletableDeferred<Unit>()
        val runner = ModelArenaRunner(
            streamProvider = { _, _, turns, _, _, onEvent ->
                if (turns.last().content == "第一轮") {
                    onEvent(StreamEvent.Delta("第一轮残余"))
                    run1Ready.complete(Unit)
                    delay(10_000L)
                } else {
                    delay(15L)
                    onEvent(StreamEvent.Delta("第二轮新回复"))
                    onEvent(StreamEvent.Done("stop"))
                }
            },
            throttleMs = 0L,
        )

        // 1. 取消并 clear()：被取消的旧任务绝不能在 catch(CancellationException) 中复活 _state
        val job1 = launch {
            runner.compare(
                session = ChatSession(id = "s-fence"),
                prompt = "第一轮",
                slots = listOf(slotA, slotB),
                settings = AppSettings(),
            )
        }
        run1Ready.await()
        job1.cancel()
        runner.clear()
        job1.join()
        assertNull("Cleared arena state must stay null after cancelled run unwinds", runner.state.value)

        // 2. 启动旧任务后立即取消并启动新任务：新任务状态绝不被旧任务覆盖
        val run1AgainReady = CompletableDeferred<Unit>()
        val runner2 = ModelArenaRunner(
            streamProvider = { _, _, turns, _, _, onEvent ->
                if (turns.last().content == "旧任务") {
                    onEvent(StreamEvent.Delta("旧输出"))
                    run1AgainReady.complete(Unit)
                    delay(10_000L)
                } else {
                    delay(10L)
                    onEvent(StreamEvent.Delta("新输出"))
                    onEvent(StreamEvent.Done("stop"))
                }
            },
            throttleMs = 0L,
        )
        val oldJob = launch {
            runner2.compare(ChatSession(id = "s-r"), "旧任务", listOf(slotA, slotB), AppSettings())
        }
        run1AgainReady.await()
        oldJob.cancel()
        val newFinal = runner2.compare(ChatSession(id = "s-r"), "新任务", listOf(slotA, slotB), AppSettings())
        oldJob.join()

        assertEquals("新任务", runner2.state.value?.prompt)
        assertEquals("新输出", runner2.state.value?.slots?.first()?.content)
        assertEquals(ArenaSlotStatus.DONE, newFinal.slots.first().status)
    }

    @Test
    fun pinnedFilesSectionInjectedEvenWhenAutoInjectMemoryIsFalse() = runBlocking {
        var capturedSystemPrompt = ""
        val runner = ModelArenaRunner(
            streamProvider = { _, sysPrompt, _, _, _, onEvent ->
                capturedSystemPrompt = sysPrompt
                onEvent(StreamEvent.Delta("ok"))
                onEvent(StreamEvent.Done("stop"))
            },
            throttleMs = 0L,
        )

        runner.compare(
            session = ChatSession(id = "s-pin"),
            prompt = "检查架构文档",
            slots = listOf(slotA),
            settings = AppSettings(autoInjectMemory = false),
            memoryText = "\n\n【长期记忆】不应被注入的记忆",
            pinnedFilesSection = "\n\n【固定工作区文件】\n### SPEC.md\n核心协议定义",
        )

        assertTrue("Pinned files must be injected even when autoInjectMemory=false", capturedSystemPrompt.contains("核心协议定义"))
        assertFalse("Memory must stay excluded when autoInjectMemory=false", capturedSystemPrompt.contains("不应被注入的记忆"))
    }

    @Test
    fun buildArenaTurnsSkipsExcludedMessagesFlattensToolsAndMaintainsAlternation() {
        val session = ChatSession(
            id = "s-proto",
            contextBoundaryMsgId = "a0",
            messages = listOf(
                Message(id = "u0", role = "user", content = "分割线前旧问题"),
                Message(id = "a0", role = "assistant", content = "分割线前旧回答"),
                Message(id = "u1", role = "user", content = "读取配置文件"),
                Message(
                    id = "a1",
                    role = "assistant",
                    content = "我来读取",
                    toolCalls = listOf(ToolCall(id = "tc1", name = "fs_read", argsJson = """{"path":"app.toml"}""")),
                ),
                Message(id = "t1", role = "tool", toolCallId = "tc1", toolName = "fs_read", toolResult = "port = 8080"),
                Message(id = "a2", role = "assistant", content = "端口是 8080。"),
                Message(id = "u_excl", role = "user", content = "被排除的噪声提问", excludedFromContext = true),
                Message(id = "a_excl", role = "assistant", content = "被排除的噪声回答", excludedFromContext = true),
                Message(id = "u2", role = "user", content = "只保留这句提问"),
                Message(id = "a_excl2", role = "assistant", content = "被排除的中间回答", excludedFromContext = true),
            ),
        )

        val turns = ModelArenaRunner.buildArenaTurns(
            session = session,
            prompt = "最新对比提问",
            systemPrompt = "sys",
            appendPromptTurn = true,
        )

        assertEquals("system", turns.first().role)
        assertTrue("Arena turns must contain zero raw tool roles", turns.none { it.role == "tool" })
        assertTrue("Arena turns must contain zero raw toolCalls", turns.all { it.toolCalls.isEmpty() })

        val convTurns = turns.drop(1)
        // 验证严格 role 交替（无相邻同角色轮次）
        for (i in 1 until convTurns.size) {
            assertTrue(
                "Adjacent turns must alternate role, got ${convTurns[i - 1].role} -> ${convTurns[i].role}",
                convTurns[i - 1].role != convTurns[i].role,
            )
        }

        val allContent = convTurns.joinToString("\n") { it.content }
        assertFalse(allContent.contains("分割线前"))
        assertFalse(allContent.contains("被排除的噪声"))
        assertFalse(allContent.contains("被排除的中间回答"))
        assertTrue(allContent.contains("[历史工具调用: fs_read"))
        assertTrue(allContent.contains("[历史工具结果 fs_read]: port = 8080"))
        assertTrue(allContent.contains("端口是 8080。"))
        assertTrue(convTurns.last().content.contains("最新对比提问"))
    }

    @Test
    fun runSingleSlotUsesMergeUsageInsteadOfDoubleCountingCumulativeChunks() = runBlocking {
        val runner = ModelArenaRunner(
            streamProvider = { _, _, _, _, _, onEvent ->
                onEvent(StreamEvent.Delta("hello "))
                onEvent(StreamEvent.Usage(inputTokens = 1_000L, outputTokens = 10L, cachedTokens = 800L))
                onEvent(StreamEvent.Delta("world"))
                onEvent(StreamEvent.Usage(inputTokens = 1_000L, outputTokens = 35L, cachedTokens = 800L))
                onEvent(StreamEvent.Done("stop"))
            },
            throttleMs = 0L,
        )

        val state = runner.compare(
            session = ChatSession(id = "s-usage"),
            prompt = "test",
            slots = listOf(slotA),
            settings = AppSettings(),
        )

        val slot = state.slots.single()
        assertEquals(1_000L, slot.inputTokens)
        assertEquals(35L, slot.outputTokens)
        assertEquals(800L, slot.cachedTokens)
    }
}
