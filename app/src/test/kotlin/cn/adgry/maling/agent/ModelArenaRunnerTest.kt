package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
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
        name = "Sub2API",
        type = ProviderType.OPENAI_COMPAT,
        baseUrl = "https://example.invalid/v1",
    )
    private val providerB = ProviderConfig(
        id = "prov-b",
        name = "OpenRouter",
        type = ProviderType.OPENAI_COMPAT,
        baseUrl = "https://example.invalid/v1",
    )
    private val slotA = ArenaSlotConfig(providerA, "deepseek-v4-1-flash-1017")
    private val slotB = ArenaSlotConfig(providerB, "gpt-6-luna")

    @Test
    fun compareStreamsTwoModelsConcurrentlyAndCapturesMetrics() = runBlocking {
        val clock = AtomicLong(1_000L)
        val bothStarted = CompletableDeferred<Unit>()
        var startedCount = 0
        val lock = Any()

        val runner = ModelArenaRunner(
            streamProvider = { slot, _, turns, _, _, onEvent ->
                // 确认两条槽位都收到了相同的出站上下文（包含用户提问）
                assertEquals("对比一下 Kotlin 与 Rust", turns.last().content)
                synchronized(lock) {
                    startedCount++
                    if (startedCount == 2) bothStarted.complete(Unit)
                }
                // 只有真正并发运行时，两个槽位才能彼此放行
                bothStarted.await()
                if (slot.modelId == slotA.modelId) {
                    clock.addAndGet(120L)
                    onEvent(StreamEvent.Reasoning("先对比内存安全"))
                    onEvent(StreamEvent.Delta("DeepSeek: "))
                    delay(10L)
                    clock.addAndGet(200L)
                    onEvent(StreamEvent.Delta("Kotlin 适合 Android。"))
                    onEvent(StreamEvent.Usage(inputTokens = 500L, outputTokens = 80L, cachedTokens = 400L))
                    onEvent(StreamEvent.Done("stop"))
                } else {
                    clock.addAndGet(150L)
                    onEvent(StreamEvent.Delta("GPT-6: "))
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
        assertEquals("DeepSeek: Kotlin 适合 Android。", resA.content)
        assertEquals("先对比内存安全", resA.thinking)
        assertEquals(500L, resA.inputTokens)
        assertEquals(80L, resA.outputTokens)
        assertEquals(400L, resA.cachedTokens)
        assertTrue(resA.firstTokenMs > 0L)
        assertNull(resA.error)

        assertEquals(ArenaSlotStatus.DONE, resB.status)
        assertEquals("GPT-6: Rust 零成本抽象。", resB.content)
        assertEquals(510L, resB.inputTokens)
        assertEquals(95L, resB.outputTokens)
        assertNull(resB.error)

        // 验证采纳与分支保留另一条助手消息转换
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
    fun buildArenaTurnsRespectsContextBoundaryMsgId() {
        val session = ChatSession(
            id = "s-bound",
            contextBoundaryMsgId = "a1",
            messages = listOf(
                Message(id = "u1", role = "user", content = "分割线前的旧问题"),
                Message(id = "a1", role = "assistant", content = "分割线前的旧回答"),
                Message(id = "u2", role = "user", content = "分割线后的新问题"),
                Message(id = "a2", role = "assistant", content = "分割线后的新回答"),
            ),
        )
        val turns = ModelArenaRunner.buildArenaTurns(
            session = session,
            prompt = "最新对比提问",
            systemPrompt = "sys",
            appendPromptTurn = true,
        )

        val contents = turns.map { it.content }
        assertFalse(contents.any { it.contains("分割线前") })
        assertTrue(contents.contains("分割线后的新问题"))
        assertTrue(contents.contains("分割线后的新回答"))
        assertEquals("最新对比提问", turns.last().content)
    }
}
