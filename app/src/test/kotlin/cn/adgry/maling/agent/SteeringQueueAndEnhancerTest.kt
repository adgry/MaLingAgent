package cn.adgry.maling.agent

import cn.adgry.maling.MAX_QUEUED_PROMPTS_PER_SESSION
import cn.adgry.maling.QueuedPrompt
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.dequeueFirstQueuedPrompt
import cn.adgry.maling.enqueueQueuedPrompt
import cn.adgry.maling.formatQueuedPromptPayload
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.removeQueuedPromptFromMap
import cn.adgry.maling.shouldAutoDequeueNextPrompt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
}
