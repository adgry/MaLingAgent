package cn.adgry.maling.agent

import cn.adgry.maling.MAX_QUEUED_PROMPTS_PER_SESSION
import cn.adgry.maling.QueuedPrompt
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.dequeueFirstQueuedPrompt
import cn.adgry.maling.enqueueQueuedPrompt
import cn.adgry.maling.formatQueuedPromptPayload
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.removeQueuedPromptFromMap
import cn.adgry.maling.restoreUnconsumedSteering
import cn.adgry.maling.shouldAutoDequeueNextPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Wave 30 回归测试：
 * 1) 运行中实时引导（Steering）保留已完成的工具结果对并追加 [实时引导] user 消息；
 * 2) 会话级排队提示词的 FIFO 顺序、5 条上限、编辑弹出、删除与附件拼接；
 * 3) 运行结束自动出队守卫（正常完成自动出队；用户停止/失败/工作流运行/已删会话严禁自动出队）；
 * 4) PromptEnhancer 三种模式系统提示词覆盖语言/代码/@引用保留约束；
 * 5) PromptEnhancer 输出清洗剥离外层围栏与开场白，保留内部代码块与 @file 引用。
 */
class SteeringQueueAndEnhancerTest {

    @Test
    fun midRunSteering_appendsAfterToolResultsWithoutBreakingToolPairing() {
        val baseSession = ChatSession(
            id = "sess-steer-1",
            messages = listOf(
                Message(id = "u1", role = "user", content = "先检查项目构建配置"),
                Message(
                    id = "a1",
                    role = "assistant",
                    content = "正在读取构建文件",
                    toolCalls = listOf(ToolCall(id = "tc-1", name = "fs_read", argsJson = """{"path":"build.gradle.kts"}""")),
                ),
                Message(
                    id = "t1",
                    role = "tool",
                    toolCallId = "tc-1",
                    toolName = "fs_read",
                    toolResult = "compileSdk = 35",
                    toolStatus = ToolStatus.DONE,
                ),
            ),
        )

        val steered = AgentEngine.appendSteeringMessage(
            session = baseSession,
            steeringText = "  改用 Kotlin 2.0 语法检查，不用改 Groovy  ",
            nowMs = 1_700_000_123_000L,
        )
        assertNotNull("非空引导文本应成功追加消息", steered)
        val updated = steered!!
        assertEquals(4, updated.messages.size)
        // 原有工具调用与工具结果完整保留，无丢失、无拆散
        assertEquals("a1", updated.messages[1].id)
        assertEquals("t1", updated.messages[2].id)
        assertEquals("compileSdk = 35", updated.messages[2].toolResult)
        // 新增的实时引导消息紧跟在工具结果之后
        val steerMsg = updated.messages.last()
        assertEquals("user", steerMsg.role)
        assertEquals("[实时引导] 改用 Kotlin 2.0 语法检查，不用改 Groovy", steerMsg.content)

        // 构造发给 LLM 的 outbound turns 时，assistant(tc-1) -> tool(tc-1) -> user([实时引导]) 顺序与配对完全合法
        val active = AgentEngine.filterActiveContextMessages(updated.messages, updated.contextBoundaryMsgId)
        val rawTurns = active.map { m ->
            when (m.role) {
                "tool" -> ChatTurn(
                    role = "tool",
                    content = m.toolResult.orEmpty(),
                    toolCallId = m.toolCallId,
                    name = m.toolName,
                )
                "assistant" -> ChatTurn(
                    role = "assistant",
                    content = m.content,
                    toolCalls = m.toolCalls,
                )
                else -> ChatTurn(role = m.role, content = m.content)
            }
        }
        val (turns, _) = AgentEngine.buildOutboundConvTurns(rawTurns)
        // buildOutboundConvTurns 在 tool 与后续 user 之间自动补齐 assistant 桥接轮，保证严格角色交替且不拆散 tc-1 工具对
        assertEquals(listOf("user", "assistant", "tool", "assistant", "user"), turns.map { it.role })
        assertEquals("tc-1", turns[1].toolCalls.single().id)
        assertEquals("tc-1", turns[2].toolCallId)
        assertEquals("[实时引导] 改用 Kotlin 2.0 语法检查，不用改 Groovy", turns.last().content)

        // 空白引导不产生脏消息
        assertNull(AgentEngine.appendSteeringMessage(baseSession, "   \n\t "))
    }

    @Test
    fun queuedPromptMap_enforcesFifoOrderMaxFiveCapAndPopRemove() {
        var map = emptyMap<String, List<QueuedPrompt>>()
        val sid = "sess-q-1"
        for (i in 1..MAX_QUEUED_PROMPTS_PER_SESSION) {
            val (next, added) = enqueueQueuedPrompt(
                current = map,
                sessionId = sid,
                prompt = QueuedPrompt(id = "q-$i", text = "任务 $i", createdAt = i.toLong()),
            )
            assertTrue("第 $i 条应成功入队", added)
            map = next
        }
        assertEquals(MAX_QUEUED_PROMPTS_PER_SESSION, map[sid]?.size)

        // 第 6 条必须被 5 条上限拒绝
        val (rejectedMap, rejected) = enqueueQueuedPrompt(
            current = map,
            sessionId = sid,
            prompt = QueuedPrompt(id = "q-6", text = "超出上限"),
        )
        assertFalse("超过 5 条上限必须拒绝", rejected)
        assertEquals(MAX_QUEUED_PROMPTS_PER_SESSION, rejectedMap[sid]?.size)

        // 弹出中间项用于编辑（或立即引导消费），其余项保持严格 FIFO 顺序
        val (afterPop, popped) = removeQueuedPromptFromMap(map, sid, "q-3")
        assertNotNull(popped)
        assertEquals("任务 3", popped?.text)
        assertEquals(listOf("q-1", "q-2", "q-4", "q-5"), afterPop[sid]?.map { it.id })

        // FIFO 出队先消费 q-1，再消费 q-2
        val (afterFirst, first) = dequeueFirstQueuedPrompt(afterPop, sid)
        assertEquals("q-1", first?.id)
        val (afterSecond, second) = dequeueFirstQueuedPrompt(afterFirst, sid)
        assertEquals("q-2", second?.id)
        assertEquals(listOf("q-4", "q-5"), afterSecond[sid]?.map { it.id })

        // 附件自动补全 @ 前缀且不重复拼接正文已含的 @引用
        val payload = formatQueuedPromptPayload(
            QueuedPrompt(
                id = "q-att",
                text = "请对比 @src/A.kt 的变更",
                attachments = listOf("src/A.kt", "src/B.kt"),
            ),
        )
        assertEquals("@src/B.kt\n请对比 @src/A.kt 的变更", payload)
    }

    @Test
    fun autoDequeueGuard_onlyTriggersOnCleanNormalCompletion() {
        // 正常完成且有排队项 -> 自动出队
        assertTrue(
            shouldAutoDequeueNextPrompt(
                isCurrentRun = true,
                wasCancelled = false,
                runFailed = false,
                genClean = true,
                workflowRunning = false,
                sessionDeleted = false,
                hasQueuedItems = true,
            ),
        )
        // 用户主动停止 -> 绝不自动出队
        assertFalse(
            shouldAutoDequeueNextPrompt(
                isCurrentRun = true,
                wasCancelled = true,
                runFailed = false,
                genClean = true,
                workflowRunning = false,
                sessionDeleted = false,
                hasQueuedItems = true,
            ),
        )
        // Stop 提前清掉 runningJob（isCurrentRun=false）-> 绝不自动出队
        assertFalse(
            shouldAutoDequeueNextPrompt(
                isCurrentRun = false,
                wasCancelled = false,
                runFailed = false,
                genClean = true,
                workflowRunning = false,
                sessionDeleted = false,
                hasQueuedItems = true,
            ),
        )
        // 本轮失败 -> 保留排队项待用户决定，不盲目继续
        assertFalse(
            shouldAutoDequeueNextPrompt(
                isCurrentRun = true,
                wasCancelled = false,
                runFailed = true,
                genClean = true,
                workflowRunning = false,
                sessionDeleted = false,
                hasQueuedItems = true,
            ),
        )
        // 工作流宏运行中 / 会话已删除 / 队列为空 -> 均不出队
        assertFalse(shouldAutoDequeueNextPrompt(true, false, false, true, true, false, true))
        assertFalse(shouldAutoDequeueNextPrompt(true, false, false, true, false, true, true))
        assertFalse(shouldAutoDequeueNextPrompt(true, false, false, true, false, false, false))
    }

    @Test
    fun promptEnhancerSystemPrompts_coverAllModesAndPreservationRules() {
        val prompts = PromptEnhanceMode.entries.associateWith { PromptEnhancer.buildSystemPrompt(it) }
        assertEquals(3, prompts.size)
        // 三种模式的系统指令互不相同
        assertEquals(3, prompts.values.toSet().size)
        for ((mode, prompt) in prompts) {
            assertTrue("$mode 应要求保留原始语言", prompt.contains("原始语言"))
            assertTrue("$mode 应要求原样保留 @file 引用", prompt.contains("@file"))
            assertTrue("$mode 应禁止外层代码块包裹", prompt.contains("```"))
        }
        assertTrue(prompts[PromptEnhanceMode.CODING_SPEC]!!.contains("验收标准"))
        assertTrue(prompts[PromptEnhanceMode.DEEP_DIVE]!!.contains("维度"))
    }

    @Test
    fun promptEnhancerSanitize_stripsOuterFenceAndPreambleWhilePreservingInnerCodeAndMentions() {
        val wrappedWithPreamble = """
            好的，优化后的提示词如下：
            ```markdown
            请基于 @app/AppViewModel.kt 和 @memory/arch.md 实现以下改动：

            ```kotlin
            fun enqueuePrompt(sessionId: String, text: String): Boolean
            ```

            验收标准：不超过 5 条，保持 FIFO 顺序。
            ```
        """.trimIndent()

        val cleaned = PromptEnhancer.sanitizeEnhancedOutput(wrappedWithPreamble)
        assertFalse("外层开场白应被剥离", cleaned.startsWith("好的"))
        assertFalse("外层 markdown 围栏应被剥离", cleaned.startsWith("```markdown"))
        assertTrue("应保留 @file 引用", cleaned.contains("@app/AppViewModel.kt"))
        assertTrue("应保留 @memory 引用", cleaned.contains("@memory/arch.md"))
        assertTrue("内部 kotlin 代码块必须完好保留", cleaned.contains("```kotlin\nfun enqueuePrompt(sessionId: String, text: String): Boolean\n```"))
        assertTrue("末尾验收标准应完整保留", cleaned.endsWith("验收标准：不超过 5 条，保持 FIFO 顺序。"))

        // 普通无外层围栏但包含代码块的正常输出不被误剥离
        val plainWithInnerCode = """
            请分析 @kb/spec.md 中的协议格式：
            ```json
            {"ok": true}
            ```
        """.trimIndent()
        assertEquals(plainWithInnerCode, PromptEnhancer.sanitizeEnhancedOutput(plainWithInnerCode))
    }

    @Test
    fun unconsumedSteering_isRestoredToFrontOfSessionQueuePreservingOrderAndAttachments() {
        val sid = "sess-restore-1"
        val existing = QueuedPrompt(id = "q-later", text = "后续任务", attachments = listOf("doc.md"))
        val steer1 = QueuedPrompt(id = "s-1", text = "先修空指针", attachments = listOf("src/Main.kt"))
        val steer2 = QueuedPrompt(id = "s-2", text = "再补单元测试")

        val initialMap = mapOf(sid to listOf(existing))
        val restored = restoreUnconsumedSteering(
            current = initialMap,
            sessionId = sid,
            unconsumed = listOf(steer1, steer2),
        )
        assertEquals(listOf("s-1", "s-2", "q-later"), restored[sid]?.map { it.id })
        assertEquals(listOf("src/Main.kt"), restored[sid]?.first()?.attachments)

        // 重复插回同 ID 不会产生重复项
        val deduped = restoreUnconsumedSteering(
            current = restored,
            sessionId = sid,
            unconsumed = listOf(steer1),
        )
        assertEquals(listOf("s-1", "s-2", "q-later"), deduped[sid]?.map { it.id })
    }

    @Test
    fun promptEnhancerHardening_rejectsOversizeAndTruncatedFinishAndScalesMaxTokens() = runBlocking {
        // 1. 超过 MAX_INPUT_CHARS 明确拒绝，绝不静默截断
        val oversize = "测".repeat(PromptEnhancer.MAX_INPUT_CHARS + 1)
        val dummyProvider = ProviderConfig(
            id = "p-test",
            name = "Test",
            type = ProviderType.OPENAI_COMPAT,
            baseUrl = "https://example.invalid/v1",
            apiKey = "sk-test",
        )
        val oversizeRes = PromptEnhancer.enhance(
            rawPrompt = oversize,
            mode = PromptEnhanceMode.POLISH,
            provider = dummyProvider,
            model = "gpt-5",
        )
        assertTrue("超过上限应返回失败而非静默截断", oversizeRes.isFailure)
        assertTrue(
            oversizeRes.exceptionOrNull()?.message.orEmpty().contains("${PromptEnhancer.MAX_INPUT_CHARS}"),
        )

        // 2. maxTokens 按输入长度动态缩放并夹在 [768, 2048]
        assertEquals(768, PromptEnhancer.computeEnhanceMaxTokens("写个工具类"))
        assertEquals(1200, PromptEnhancer.computeEnhanceMaxTokens("a".repeat(1200)))
        assertEquals(2048, PromptEnhancer.computeEnhanceMaxTokens("a".repeat(3500)))

        // 3. Done("length") / Done("max_tokens") 判为截断失败，不覆写草稿
        val truncLen = PromptEnhancer.evaluateEnhanceStreamResult("半截输出", finishReason = "length")
        assertTrue(truncLen.isFailure)
        assertTrue(truncLen.exceptionOrNull()?.message.orEmpty().contains("截断"))
        assertTrue(PromptEnhancer.evaluateEnhanceStreamResult("半截输出", finishReason = "max_tokens").isFailure)
        val okRes = PromptEnhancer.evaluateEnhanceStreamResult("清晰完整的提示词", finishReason = "stop")
        assertTrue(okRes.isSuccess)
        assertEquals("清晰完整的提示词", okRes.getOrNull())

        // 4. GPT-5 / o 系列 HTTP 400 参数不兼容检测
        assertTrue(PromptEnhancer.isUnsupportedEnhanceParam400("HTTP 400: Unsupported parameter: 'temperature' is not supported"))
        assertTrue(PromptEnhancer.isUnsupportedEnhanceParam400("HTTP 400: Unsupported parameter: 'max_tokens' is not supported with this model"))
        assertFalse(PromptEnhancer.isUnsupportedEnhanceParam400("HTTP 500: internal server error"))
    }

    @Test
    fun steeringMessage_expandsWorkspaceTextAndImageMentionsIntoLlmContentAndImagePaths() {
        val tempRoot = Files.createTempDirectory("maling_steer_ws_").toFile()
        try {
            val subDir = File(tempRoot, "notes").apply { mkdirs() }
            File(subDir, "spec.md").writeText("API_TIMEOUT_MS = 15000\nRETRY_LIMIT = 2", Charsets.UTF_8)
            File(tempRoot, "screen.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))

            val base = ChatSession(id = "sess-steer-mention")
            val steered = AgentEngine.appendSteeringMessage(
                session = base,
                steeringText = "请按 @notes/spec.md 和 @screen.png 调整实现",
                nowMs = 1_700_000_200_000L,
                workspaceRoot = tempRoot,
            )
            assertNotNull(steered)
            val msg = steered!!.messages.single()
            assertEquals("[实时引导] 请按 @notes/spec.md 和 @screen.png 调整实现", msg.content)
            assertNotNull("应展开 @notes/spec.md 文本附件到 llmContent", msg.llmContent)
            assertTrue(msg.llmContent!!.contains("[附件 spec.md]"))
            assertTrue(msg.llmContent!!.contains("API_TIMEOUT_MS = 15000"))
            assertTrue(msg.llmContent!!.contains("[图片 screen.png]"))
            assertEquals(listOf("screen.png"), msg.imagePaths)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
