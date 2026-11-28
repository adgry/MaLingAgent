package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.StreamEvent
import cn.adgry.maling.provider.resolveEffectiveReasoningEffort
import cn.adgry.maling.provider.streamPost
import cn.adgry.maling.tools.RagTools
import cn.adgry.maling.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong

/** 单个对比槽位的模型配置 */
data class ArenaSlotConfig(
    val provider: ProviderConfig,
    val modelId: String,
)

/** 单个对比槽位的运行状态 */
enum class ArenaSlotStatus { IDLE, RUNNING, DONE, ERROR, STOPPED }

/** 单个模型对比槽位的实时输出与指标快照 */
data class ArenaSlotResult(
    val providerId: String,
    val providerName: String,
    val modelId: String,
    val content: String = "",
    val thinking: String = "",
    val inputTokens: Long = 0,
    val outputTokens: Long = 0,
    val cachedTokens: Long = 0,
    val firstTokenMs: Long = 0,
    val totalMs: Long = 0,
    val status: ArenaSlotStatus = ArenaSlotStatus.IDLE,
    val error: String? = null,
)

/** 双模型同屏对比整体状态 */
data class ArenaComparisonState(
    val sessionId: String,
    val prompt: String,
    val slots: List<ArenaSlotResult>,
    val isRunning: Boolean,
)

/**
 * 单槽流式提供器抽象：
 * - 生产默认走 `ProviderGateway.httpClient`（含 `ProxySupport`）+ `ProviderGateway.chatRequest`（含 `customHeaders`，禁用工具防并发写盘冲突）+ `streamPost`；
 * - JVM 单测可注入自定义事件流实现完全确定性的并发/错误隔离/取消测试。
 */
typealias ArenaStreamProvider = suspend (
    slot: ArenaSlotConfig,
    systemPrompt: String,
    turns: List<ChatTurn>,
    settings: AppSettings,
    session: ChatSession,
    onEvent: (StreamEvent) -> Unit,
) -> Unit

/**
 * W6-1 双模型同屏对比执行引擎：
 * - 通过 `supervisorScope` + `async` 并发流式请求多个 `(provider, modelId)` 槽位；
 * - 强制禁用工具调用（`tools = emptyList()`），并将历史工具轮次扁平化为纯文本摘要，杜绝 HTTP 400 与并发写盘竞态；
 * - 单槽报错完全隔离，另一槽继续正常流式完成；
 * - 通过单调递增 `activeRunId` 护栏彻底隔离取消/清空/重开竞态，防止旧任务复活已关闭或已采纳的对比面板；
 * - 节流合并状态推送（默认 80ms），取消时保留所有已流出正文/思考并明确重新抛出 `CancellationException`。
 */
class ModelArenaRunner(
    private val streamProvider: ArenaStreamProvider = defaultStreamProvider,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val throttleMs: Long = 80L,
) {
    private val activeRunId = AtomicLong(0L)
    private val publishLock = Any()

    private val _state = MutableStateFlow<ArenaComparisonState?>(null)
    val state: StateFlow<ArenaComparisonState?> = _state.asStateFlow()

    /** 清空当前对比面板状态，并递增运行代数防止在途取消回调回写复活旧状态 */
    fun clear() {
        synchronized(publishLock) {
            activeRunId.incrementAndGet()
            _state.value = null
        }
    }

    /**
     * 对同一条提示词并发执行多个模型槽位并实时更新 [state]。
     *
     * @param session 当前会话（用于继承历史消息、contextBoundaryMsgId、摘要与采样参数）
     * @param prompt 本轮要对比的用户提问
     * @param slots 待对比的模型配置列表（通常为 2 个）
     * @param settings 应用设置（全局代理、默认系统提示词、安全边界、记忆开关）
     * @param systemPromptOverride 可选显式系统提示词覆盖（null 时按会话 > 全局 > 内置默认解析）
     * @param memoryText 可选自动注入记忆文本（受 settings.autoInjectMemory 控制）
     * @param pinnedFilesSection 可选固定工作区文件注入文本（独立于 autoInjectMemory 开关）
     * @param appendPromptTurn 是否将 [prompt] 追加为末尾 user 轮次（若调用方尚未写入 `session.messages` 则传 true）
     * @param onState 每次节流/里程碑状态刷新回调
     */
    suspend fun compare(
        session: ChatSession,
        prompt: String,
        slots: List<ArenaSlotConfig>,
        settings: AppSettings,
        systemPromptOverride: String? = null,
        memoryText: String = "",
        pinnedFilesSection: String = "",
        appendPromptTurn: Boolean = true,
        onState: (ArenaComparisonState) -> Unit = {},
        workspaceRagSection: String = "",
    ): ArenaComparisonState {
        val myRunId = synchronized(publishLock) { activeRunId.incrementAndGet() }

        if (slots.isEmpty()) {
            val empty = ArenaComparisonState(
                sessionId = session.id,
                prompt = prompt,
                slots = emptyList(),
                isRunning = false,
            )
            val published = synchronized(publishLock) {
                if (activeRunId.get() == myRunId) {
                    _state.value = empty
                    true
                } else {
                    false
                }
            }
            if (published) onState(empty)
            return empty
        }

        // Wave 11 (#161 P1 #7)：双模型对比同步支持会话 @知识库 检索注入
        val effectiveRagSection = when {
            !session.workspaceRagEnabled -> ""
            workspaceRagSection.isNotBlank() -> workspaceRagSection
            else -> {
                val ragQuery = prompt.trim().ifEmpty {
                    AgentEngine.extractLatestUserQuery(session.messages, session.contextBoundaryMsgId)
                }
                if (ragQuery.isNotBlank()) {
                    withContext(Dispatchers.IO) {
                        try {
                            AgentEngine.buildWorkspaceRagSection(
                                index = RagTools.getIndex(),
                                query = ragQuery,
                                topK = 6,
                                maxChars = AgentEngine.MAX_WORKSPACE_RAG_INJECT_CHARS,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            ""
                        }
                    }
                } else ""
            }
        }

        val effectiveSystemPrompt = buildArenaSystemPrompt(
            session = session,
            settings = settings,
            systemPromptOverride = systemPromptOverride,
            memoryText = memoryText,
            pinnedFilesSection = pinnedFilesSection,
            workspaceRagSection = effectiveRagSection,
        )
        val turns = buildArenaTurns(
            session = session,
            prompt = prompt,
            systemPrompt = effectiveSystemPrompt,
            appendPromptTurn = appendPromptTurn,
        )

        val stateLock = Any()
        val slotResults = slots.map { cfg ->
            ArenaSlotResult(
                providerId = cfg.provider.id,
                providerName = cfg.provider.name.ifBlank { cfg.provider.id },
                modelId = cfg.modelId,
                status = ArenaSlotStatus.RUNNING,
            )
        }.toMutableList()
        var lastEmitMs = Long.MIN_VALUE

        fun emitSnapshot(force: Boolean, forceRunning: Boolean? = null): ArenaComparisonState? {
            if (activeRunId.get() != myRunId) return null
            val snap = synchronized(publishLock) {
                if (activeRunId.get() != myRunId) return@synchronized null
                val candidate = synchronized(stateLock) {
                    val now = nowMs()
                    if (!force && throttleMs > 0L && lastEmitMs != Long.MIN_VALUE && (now - lastEmitMs) < throttleMs) {
                        return@synchronized null
                    }
                    lastEmitMs = now
                    val running = forceRunning ?: slotResults.any { it.status == ArenaSlotStatus.RUNNING }
                    ArenaComparisonState(
                        sessionId = session.id,
                        prompt = prompt,
                        slots = slotResults.toList(),
                        isRunning = running,
                    )
                }
                if (candidate != null) {
                    _state.value = candidate
                }
                candidate
            }
            if (snap != null) {
                onState(snap)
            }
            return snap
        }

        emitSnapshot(force = true, forceRunning = true)

        try {
            supervisorScope {
                val jobs = slots.mapIndexed { index, slot ->
                    async {
                        runSingleSlot(
                            index = index,
                            slot = slot,
                            systemPrompt = effectiveSystemPrompt,
                            turns = turns,
                            settings = settings,
                            session = session,
                            stateLock = stateLock,
                            slotResults = slotResults,
                            emitSnapshot = { force -> emitSnapshot(force) },
                        )
                    }
                }
                jobs.forEach { it.await() }
            }
        } catch (e: CancellationException) {
            synchronized(stateLock) {
                for (i in slotResults.indices) {
                    if (slotResults[i].status == ArenaSlotStatus.RUNNING) {
                        slotResults[i] = slotResults[i].copy(status = ArenaSlotStatus.STOPPED)
                    }
                }
            }
            emitSnapshot(force = true, forceRunning = false)
            throw e
        }

        return emitSnapshot(force = true, forceRunning = false)
            ?: ArenaComparisonState(
                sessionId = session.id,
                prompt = prompt,
                slots = synchronized(stateLock) { slotResults.toList() },
                isRunning = false,
            )
    }

    private suspend fun runSingleSlot(
        index: Int,
        slot: ArenaSlotConfig,
        systemPrompt: String,
        turns: List<ChatTurn>,
        settings: AppSettings,
        session: ChatSession,
        stateLock: Any,
        slotResults: MutableList<ArenaSlotResult>,
        emitSnapshot: (force: Boolean) -> Unit,
    ) {
        val t0 = nowMs()
        val textBuf = StringBuilder()
        val thinkBuf = StringBuilder()
        var inTok = 0L
        var outTok = 0L
        var cacheTok = 0L
        var firstTokMs = 0L

        try {
            streamProvider(slot, systemPrompt, turns, settings, session) { ev ->
                when (ev) {
                    is StreamEvent.Usage -> {
                        val merged = AgentEngine.mergeUsage(
                            curIn = inTok,
                            curOut = outTok,
                            curCached = cacheTok,
                            evIn = ev.inputTokens,
                            evOut = ev.outputTokens,
                            evCached = ev.cachedTokens,
                        )
                        inTok = merged.first
                        outTok = merged.second
                        cacheTok = merged.third
                    }
                    is StreamEvent.Delta -> {
                        if (ev.text.isNotEmpty()) {
                            val elapsed = (nowMs() - t0).coerceAtLeast(0L)
                            if (firstTokMs == 0L) firstTokMs = elapsed.coerceAtLeast(1L)
                            textBuf.append(ev.text)
                            synchronized(stateLock) {
                                slotResults[index] = slotResults[index].copy(
                                    content = textBuf.toString(),
                                    firstTokenMs = firstTokMs,
                                    totalMs = elapsed,
                                )
                            }
                            emitSnapshot(false)
                        }
                    }
                    is StreamEvent.Reasoning -> {
                        if (ev.text.isNotEmpty()) {
                            val elapsed = (nowMs() - t0).coerceAtLeast(0L)
                            thinkBuf.append(ev.text)
                            synchronized(stateLock) {
                                slotResults[index] = slotResults[index].copy(
                                    thinking = thinkBuf.toString(),
                                    totalMs = elapsed,
                                )
                            }
                            emitSnapshot(false)
                        }
                    }
                    is StreamEvent.Error -> throw ev.throwable
                    is StreamEvent.ThinkingSignature,
                    is StreamEvent.ToolCallDelta,
                    is StreamEvent.Done -> Unit
                }
            }
            val totalElapsed = (nowMs() - t0).coerceAtLeast(0L)
            synchronized(stateLock) {
                slotResults[index] = slotResults[index].copy(
                    content = textBuf.toString(),
                    thinking = thinkBuf.toString(),
                    inputTokens = inTok,
                    outputTokens = outTok,
                    cachedTokens = cacheTok,
                    firstTokenMs = firstTokMs,
                    totalMs = totalElapsed,
                    status = ArenaSlotStatus.DONE,
                    error = null,
                )
            }
            emitSnapshot(true)
        } catch (e: CancellationException) {
            val totalElapsed = (nowMs() - t0).coerceAtLeast(0L)
            synchronized(stateLock) {
                slotResults[index] = slotResults[index].copy(
                    content = textBuf.toString(),
                    thinking = thinkBuf.toString(),
                    inputTokens = inTok,
                    outputTokens = outTok,
                    cachedTokens = cacheTok,
                    firstTokenMs = firstTokMs,
                    totalMs = totalElapsed,
                    status = ArenaSlotStatus.STOPPED,
                )
            }
            throw e
        } catch (t: Throwable) {
            val totalElapsed = (nowMs() - t0).coerceAtLeast(0L)
            val errMsg = (t.message?.takeIf { it.isNotBlank() } ?: t.javaClass.simpleName).take(240)
            DebugLog.w("Arena", "slot[$index] model=${slot.modelId} failed: $errMsg", t)
            synchronized(stateLock) {
                slotResults[index] = slotResults[index].copy(
                    content = textBuf.toString(),
                    thinking = thinkBuf.toString(),
                    inputTokens = inTok,
                    outputTokens = outTok,
                    cachedTokens = cacheTok,
                    firstTokenMs = firstTokMs,
                    totalMs = totalElapsed,
                    status = ArenaSlotStatus.ERROR,
                    error = errMsg,
                )
            }
            emitSnapshot(true)
        }
    }

    companion object {
        private const val MAX_FLATTENED_TOOL_ARGS = 120
        private const val MAX_FLATTENED_TOOL_RESULT = 600

        /** Wave 11 (#161 P1 #7)：解析对比模式的会话级推理强度与思考预算覆盖 */
        internal fun resolveArenaReasoning(
            session: ChatSession,
            settings: AppSettings,
        ): Pair<String, Int?> {
            val eff = resolveEffectiveReasoningEffort(
                sessionEffortOverride = session.reasoningEffortOverride,
                sessionDeepThink = session.deepThink,
                globalEffort = settings.reasoningEffort,
            )
            return eff to session.thinkingBudgetOverride
        }

        /** 默认网络流式实现：经由 ProviderGateway 走代理与自定义 Header，禁用工具，同步支持 Wave 10 会话推理与 400 自动降级 */
        val defaultStreamProvider: ArenaStreamProvider = { slot, systemPrompt, turns, settings, session, onEvent ->
            withContext(Dispatchers.IO) {
                val client = ProviderGateway.httpClient(slot.provider, settings.globalProxyUrl)
                val (initialEff, initialBudget) = resolveArenaReasoning(session, settings)
                var eff = initialEff
                var budgetVal = initialBudget
                var thinkingDropped = false
                while (true) {
                    val req = ProviderGateway.chatRequest(
                        p = slot.provider,
                        model = slot.modelId,
                        systemPrompt = systemPrompt,
                        turns = turns,
                        tools = emptyList(),
                        stream = true,
                        reasoningEffort = eff,
                        temperature = session.temperature,
                        topP = session.topP,
                        maxTokens = session.maxTokens,
                        thinkingBudgetOverride = budgetVal,
                    )
                    var emittedAny = false
                    try {
                        streamPost(client, req) { line ->
                            ProviderGateway.parseSseLine(slot.provider, line).forEach { ev ->
                                if (ev is StreamEvent.Delta || ev is StreamEvent.Reasoning) {
                                    emittedAny = true
                                }
                                onEvent(ev)
                            }
                        }
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        val msg = t.message.orEmpty()
                        val canDropThinking = !emittedAny &&
                            AgentEngine.shouldDropThinkingParamsOn400(
                                errorMessage = msg,
                                currentEffort = eff,
                                currentBudgetOverride = budgetVal,
                                alreadyDropped = thinkingDropped,
                            )
                        if (canDropThinking) {
                            thinkingDropped = true
                            eff = ""
                            budgetVal = null
                            DebugLog.w("Arena", "dropping thinking/reasoning for ${slot.modelId} after HTTP 400")
                            continue
                        }
                        throw t
                    }
                }
            }
        }

        /** 组装对比模式系统提示词（沿用 AgentEngine 规则，独立支持固定工作区文件与 Wave 10 @知识库 检索段落） */
        fun buildArenaSystemPrompt(
            session: ChatSession,
            settings: AppSettings,
            systemPromptOverride: String? = null,
            memoryText: String = "",
            pinnedFilesSection: String = "",
            workspaceRagSection: String = "",
        ): String {
            val basePrompt = systemPromptOverride?.takeIf { it.isNotBlank() }
                ?: session.systemPrompt?.takeIf { it.isNotBlank() }
                ?: settings.customSystemPrompt.ifBlank {
                    runCatching { builtinSystemPrompt(settings.jianshangMode) }.getOrDefault(DEFAULT_SYSTEM_PROMPT)
                }
            val extraSys = session.messages
                .filter { it.role == "system" && it.content.isNotBlank() }
                .joinToString("\n\n") { it.content }
            val memSection = if (settings.autoInjectMemory && memoryText.isNotBlank()) memoryText else ""
            val ragSection = if (session.workspaceRagEnabled && workspaceRagSection.isNotBlank()) workspaceRagSection else ""
            return AgentEngine.buildEffectiveSystemPrompt(
                basePrompt = basePrompt,
                skillSection = "",
                memorySection = memSection,
                extraSessionSystem = extraSys,
                sessionSummary = session.summary,
                webSearch = false,
                safetyBoundary = settings.safetyBoundary,
                pinnedFilesSection = pinnedFilesSection,
                workspaceRagSection = ragSection,
            )
        }

        /**
         * 构造对比模式出站轮次：
         * - 严格通过 `AgentEngine.filterActiveContextMessages` 过滤分割线前与 `excludedFromContext` 消息；
         * - 因对比模式固定 `tools = emptyList()`，将历史 `assistant.toolCalls` 与 `role == "tool"` 扁平化为纯文本摘要，
         *   并合并相邻同角色消息以保持严格的 `user / assistant` 交替协议，彻底避免 Anthropic / OpenAI-compat HTTP 400。
         */
        fun buildArenaTurns(
            session: ChatSession,
            prompt: String,
            systemPrompt: String,
            appendPromptTurn: Boolean = true,
        ): List<ChatTurn> {
            val activeMessages = AgentEngine.filterActiveContextMessages(
                session.messages,
                session.contextBoundaryMsgId,
            )
            val result = ArrayList<ChatTurn>(activeMessages.size + 2)
            result.add(ChatTurn("system", systemPrompt))

            fun appendPlainTurn(role: String, rawText: String) {
                val clean = rawText.trim()
                if (clean.isEmpty()) return
                val last = result.lastOrNull()
                if (last != null && last.role == role) {
                    result[result.lastIndex] = last.copy(content = "${last.content}\n\n$clean")
                } else {
                    result.add(ChatTurn(role = role, content = clean))
                }
            }

            for (m in activeMessages) {
                when (m.role) {
                    "user" -> {
                        val body = m.llmContent ?: m.content
                        appendPlainTurn("user", body)
                    }
                    "assistant" -> {
                        val text = buildString {
                            if (m.content.isNotBlank()) append(m.content.trim())
                            if (m.toolCalls.isNotEmpty()) {
                                val callSummary = m.toolCalls.joinToString("，") { tc ->
                                    val argsBrief = tc.argsJson.trim()
                                        .takeIf { it.isNotEmpty() && it != "{}" }
                                        ?.take(MAX_FLATTENED_TOOL_ARGS)
                                    if (argsBrief != null) "${tc.name}($argsBrief)" else tc.name
                                }
                                if (isNotEmpty()) append('\n')
                                append("[历史工具调用: ").append(callSummary).append(']')
                            }
                        }
                        appendPlainTurn("assistant", text)
                    }
                    "tool" -> {
                        // 仅当存在前置 assistant 轮次时归并工具结果摘要，丢弃孤立 tool 消息防协议错误
                        if (result.lastOrNull()?.role == "assistant") {
                            val name = m.toolName?.takeIf { it.isNotBlank() } ?: "tool"
                            val preview = m.toolResult.orEmpty().trim()
                                .take(MAX_FLATTENED_TOOL_RESULT)
                                .ifBlank { "(空)" }
                            appendPlainTurn("assistant", "[历史工具结果 $name]: $preview")
                        }
                    }
                }
            }

            val cleanPrompt = prompt.trim()
            if (appendPromptTurn && cleanPrompt.isNotEmpty()) {
                appendPlainTurn("user", cleanPrompt)
            }

            return result
        }

        /** 将选中的对比槽位结果转为可落盘的正式 assistant [Message] */
        fun toAdoptedMessage(
            slot: ArenaSlotResult,
            messageId: String = UUID.randomUUID().toString(),
            timestamp: Long = System.currentTimeMillis(),
        ): Message = Message(
            id = messageId,
            role = "assistant",
            content = slot.content.ifBlank { "(空回复)" },
            thinking = slot.thinking.takeIf { it.isNotBlank() },
            inputTokens = slot.inputTokens,
            outputTokens = slot.outputTokens,
            cachedTokens = slot.cachedTokens,
            firstTokenMs = slot.firstTokenMs,
            totalMs = slot.totalMs,
            model = slot.modelId,
            timestamp = timestamp,
        )

        /**
         * 为「采纳并分支保留另一条」构造独立分支会话：
         * 克隆基准会话历史（若尚未包含本轮提问则自动补齐），并写入另一槽位模型回复。
         */
        fun buildForkedSessionWithSlot(
            baseSession: ChatSession,
            prompt: String,
            otherSlot: ArenaSlotResult,
            newSessionId: String = UUID.randomUUID().toString(),
            nowMs: Long = System.currentTimeMillis(),
            ensureUserPrompt: Boolean = true,
        ): ChatSession {
            val cleanPrompt = prompt.trim()
            val needsUserMsg = ensureUserPrompt &&
                cleanPrompt.isNotEmpty() &&
                baseSession.messages.lastOrNull()?.let { it.role == "user" && it.content.trim() == cleanPrompt } != true
            val extraUser = if (needsUserMsg) {
                listOf(
                    Message(
                        id = UUID.randomUUID().toString(),
                        role = "user",
                        content = cleanPrompt,
                        timestamp = nowMs,
                    ),
                )
            } else {
                emptyList()
            }
            val assistantMsg = toAdoptedMessage(otherSlot, timestamp = nowMs)
            val shortModel = otherSlot.modelId.substringAfterLast('/').take(20)
            val baseTitle = baseSession.title.ifBlank { cleanPrompt.take(18).ifBlank { "新会话" } }
            return baseSession.copy(
                id = newSessionId,
                title = "$baseTitle · $shortModel",
                providerId = otherSlot.providerId,
                modelId = otherSlot.modelId,
                messages = baseSession.messages + extraUser + assistantMsg,
                createdAt = nowMs,
                updatedAt = nowMs,
                pinned = false,
            )
        }
    }
}
