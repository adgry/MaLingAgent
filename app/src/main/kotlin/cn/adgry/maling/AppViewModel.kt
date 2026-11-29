package cn.adgry.maling

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import cn.adgry.maling.agent.AgentEngine
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.agent.ArenaComparisonState
import cn.adgry.maling.agent.ArenaSlotConfig
import cn.adgry.maling.agent.ConversationBranchHelper
import cn.adgry.maling.agent.MemoryCandidate
import cn.adgry.maling.agent.MemoryExtractor
import cn.adgry.maling.agent.ModelArenaRunner
import cn.adgry.maling.agent.PromptEnhanceMode
import cn.adgry.maling.agent.PromptEnhancer
import cn.adgry.maling.agent.SmartTitleGenerator
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.agent.WorkflowMacroRunner
import cn.adgry.maling.agent.WorkflowRunState
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.AssistantPreset
import cn.adgry.maling.data.AssistantPresetRepo
import cn.adgry.maling.data.BatchExportHelper
import cn.adgry.maling.data.BookmarkRepo
import cn.adgry.maling.data.CharacterCard
import cn.adgry.maling.data.CharacterRepo
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.DraftRepo
import cn.adgry.maling.data.FallbackRoute
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.MessageBookmark
import cn.adgry.maling.data.MessageVersion
import cn.adgry.maling.data.MessageVersionHelper
import cn.adgry.maling.data.PluginManifest
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.data.PromptTemplate
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.RagHit
import cn.adgry.maling.data.RagIndexStats
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.data.WorkflowMacro
import cn.adgry.maling.data.WorkflowMacroRepo
import cn.adgry.maling.data.WorkspaceRagIndex
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.preview.ArtifactExtractor
import cn.adgry.maling.preview.ChatArtifact
import cn.adgry.maling.provider.MediaClient
import cn.adgry.maling.provider.ModelKind
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.provider.ProviderHealthChecker
import cn.adgry.maling.provider.ProviderHealthResult
import cn.adgry.maling.provider.ProviderHealthStatus
import cn.adgry.maling.provider.normalizeReasoningEffortLevel
import cn.adgry.maling.service.AgentForegroundService
import cn.adgry.maling.theme.CustomFonts
import cn.adgry.maling.tools.BuiltinTools
import cn.adgry.maling.tools.RagTools
import cn.adgry.maling.util.CostBudgetEvaluator
import cn.adgry.maling.util.CostBudgetLevel
import cn.adgry.maling.util.CostBudgetStatus
import cn.adgry.maling.util.DebugLog
import cn.adgry.maling.util.ProxySupport
import cn.adgry.maling.util.TtsPreferencesHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume

/** W4-1 失败/中断恢复信息（驱动聊天页底部内联「继续生成 / 重试 / 换模型」恢复条） */
data class AgentFailureInfo(
    val sessionId: String,
    val reason: String,
    val hasPartialOutput: Boolean,
    val msgId: String? = null,
)

/** Wave 30：会话级待发送排队提示词（支持运行中排队、编辑回填与立即实时引导注入） */
data class QueuedPrompt(
    val id: String,
    val text: String,
    val attachments: List<String> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
)

internal const val MAX_QUEUED_PROMPTS_PER_SESSION = 5

internal fun enqueueQueuedPrompt(
    current: Map<String, List<QueuedPrompt>>,
    sessionId: String,
    prompt: QueuedPrompt,
    maxPerSession: Int = MAX_QUEUED_PROMPTS_PER_SESSION,
): Pair<Map<String, List<QueuedPrompt>>, Boolean> {
    if (sessionId.isBlank()) return current to false
    val existing = current[sessionId].orEmpty()
    if (existing.size >= maxPerSession) return current to false
    val updated = current.toMutableMap()
    updated[sessionId] = existing + prompt
    return updated.toMap() to true
}

internal fun removeQueuedPromptFromMap(
    current: Map<String, List<QueuedPrompt>>,
    sessionId: String,
    promptId: String,
): Pair<Map<String, List<QueuedPrompt>>, QueuedPrompt?> {
    val existing = current[sessionId] ?: return current to null
    val target = existing.firstOrNull { it.id == promptId } ?: return current to null
    val remaining = existing.filterNot { it.id == promptId }
    val updated = current.toMutableMap()
    if (remaining.isEmpty()) updated.remove(sessionId) else updated[sessionId] = remaining
    return updated.toMap() to target
}

internal fun dequeueFirstQueuedPrompt(
    current: Map<String, List<QueuedPrompt>>,
    sessionId: String,
): Pair<Map<String, List<QueuedPrompt>>, QueuedPrompt?> {
    val existing = current[sessionId]
    if (existing.isNullOrEmpty()) return current to null
    val first = existing.first()
    val remaining = existing.drop(1)
    val updated = current.toMutableMap()
    if (remaining.isEmpty()) updated.remove(sessionId) else updated[sessionId] = remaining
    return updated.toMap() to first
}

/** Wave 31 (#469 P1 #1)：将未被消费的实时引导项原序插回会话待发送队列头部，防止运行异常/停止时丢字 */
internal fun restoreUnconsumedSteering(
    current: Map<String, List<QueuedPrompt>>,
    sessionId: String,
    unconsumed: List<QueuedPrompt>,
): Map<String, List<QueuedPrompt>> {
    if (sessionId.isBlank() || unconsumed.isEmpty()) return current
    val existing = current[sessionId].orEmpty()
    val restoredIds = unconsumed.mapTo(HashSet()) { it.id }
    val merged = unconsumed + existing.filterNot { it.id in restoredIds }
    val updated = current.toMutableMap()
    updated[sessionId] = merged
    return updated.toMap()
}

internal fun formatQueuedPromptPayload(prompt: QueuedPrompt): String {
    val cleanText = prompt.text.trim()
    val missingMentions = prompt.attachments
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { if (it.startsWith("@")) it else "@$it" }
        .filter { mention -> !cleanText.contains(mention) }
    return when {
        missingMentions.isEmpty() -> cleanText
        cleanText.isEmpty() -> missingMentions.joinToString(" ")
        else -> "${missingMentions.joinToString(" ")}\n$cleanText"
    }
}

internal fun shouldAutoDequeueNextPrompt(
    isCurrentRun: Boolean,
    wasCancelled: Boolean,
    runFailed: Boolean,
    genClean: Boolean,
    workflowRunning: Boolean,
    sessionDeleted: Boolean,
    hasQueuedItems: Boolean,
): Boolean = isCurrentRun && !wasCancelled && !runFailed && genClean && !workflowRunning && !sessionDeleted && hasQueuedItems

/** Wave 33 (#494 P1 #4)：批量保存记忆前清洗并对批内大小写不敏感碰撞键追加 `_2`/`_3` 消歧，防止同批后项静默覆写前项 */
internal fun disambiguateMemoryKeys(candidates: List<MemoryCandidate>): List<Pair<String, String>> {
    val usedLower = HashSet<String>()
    val resolved = ArrayList<Pair<String, String>>(candidates.size)
    for (c in candidates) {
        val baseKey = MemoryExtractor.sanitizeMemoryKey(c.key)
        val cleanValue = c.value.trim()
        if (baseKey.isEmpty() || cleanValue.isEmpty()) continue
        var finalKey = baseKey
        if (!usedLower.add(finalKey.lowercase())) {
            var suffix = 2
            while (true) {
                val suffixStr = "_$suffix"
                val maxBaseLen = (MemoryRepo.MAX_KEY_LEN - suffixStr.length).coerceAtLeast(1)
                val trimmedBase = baseKey.take(maxBaseLen).trimEnd('_', '-')
                val attempt = "${trimmedBase.ifEmpty { "note" }}$suffixStr"
                if (usedLower.add(attempt.lowercase())) {
                    finalKey = attempt
                    break
                }
                suffix++
            }
        }
        resolved.add(finalKey to cleanValue)
    }
    return resolved
}

class AppViewModel(app: Application) : AndroidViewModel(app) {

    private val appCtx = app as MaLingApp
    val settingsRepo get() = appCtx.settingsRepo
    val sessionRepo get() = appCtx.sessionRepo
    val pluginRepo get() = appCtx.pluginRepo
    val workspaceRepo get() = appCtx.workspaceRepo
    val checkpointRepo: FileCheckpointRepo = FileCheckpointRepo(app)
    val draftRepo: DraftRepo = DraftRepo(app)
    val assistantPresetRepo: AssistantPresetRepo = AssistantPresetRepo(app)
    val workflowMacroRepo: WorkflowMacroRepo = WorkflowMacroRepo(app)
    val bookmarkRepo: BookmarkRepo = BookmarkRepo(app)
    val memoryRepo: MemoryRepo = MemoryRepo(app)

    val settings = appCtx.settingsRepo.settings

    private val exportJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

    private val _assistantPresets = MutableStateFlow<List<AssistantPreset>>(AssistantPresetRepo.BUILTIN_PRESETS)
    val assistantPresets: StateFlow<List<AssistantPreset>> = _assistantPresets
    fun reloadAssistantPresets() {
        viewModelScope.launch(Dispatchers.IO) {
            _assistantPresets.value = runCatching { assistantPresetRepo.list() }
                .getOrDefault(AssistantPresetRepo.BUILTIN_PRESETS)
        }
    }

    // W12-1 多步智能体工作流宏仓库列表与运行态
    private val _workflowMacros = MutableStateFlow<List<WorkflowMacro>>(WorkflowMacroRepo.BUILTIN_MACROS)
    val workflowMacros: StateFlow<List<WorkflowMacro>> = _workflowMacros
    fun reloadWorkflowMacros() {
        viewModelScope.launch(Dispatchers.IO) {
            _workflowMacros.value = runCatching { workflowMacroRepo.loadAll() }
                .getOrDefault(WorkflowMacroRepo.BUILTIN_MACROS)
        }
    }

    private val _workflowRunState = MutableStateFlow(WorkflowRunState())
    val workflowRunState: StateFlow<WorkflowRunState> = _workflowRunState
    @Volatile private var workflowJob: Job? = null

    // W15 精选消息收藏夹与智能费用预算守护状态
    private val bookmarkMutex = Mutex()
    private val bookmarkGen = AtomicLong(0L)
    private val _bookmarks = MutableStateFlow<List<MessageBookmark>>(emptyList())
    val bookmarks: StateFlow<List<MessageBookmark>> = _bookmarks
    fun reloadBookmarks() {
        val gen = bookmarkGen.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            bookmarkMutex.withLock {
                if (bookmarkGen.get() != gen) return@withLock
                val loaded = runCatching { bookmarkRepo.loadAll() }.getOrDefault(emptyList())
                if (bookmarkGen.get() == gen) {
                    _bookmarks.value = loaded
                }
            }
        }
    }

    private val _costBudgetStatus = MutableStateFlow(OFF_COST_BUDGET_STATUS)
    val costBudgetStatus: StateFlow<CostBudgetStatus> = _costBudgetStatus
    private val costBudgetEvalGen = AtomicLong(0L)

    private val _plugins = MutableStateFlow<List<PluginManifest>>(emptyList())
    val plugins: StateFlow<List<PluginManifest>> = _plugins
    fun reloadPlugins() {
        viewModelScope.launch(Dispatchers.IO) {
            _plugins.value = runCatching { pluginRepo.list() }.getOrDefault(emptyList())
        }
    }

    private val _sessions = MutableStateFlow<List<ChatSession>>(emptyList())
    val sessions: StateFlow<List<ChatSession>> = _sessions
    fun reloadSessions() {
        val refreshToken = sessionsRefreshGen.incrementAndGet()
        viewModelScope.launch(Dispatchers.IO) {
            val diskList = runCatching { sessionRepo.list() }.getOrDefault(emptyList())
            applyDiskSessionsIfFresh(refreshToken, diskList)
            refreshCostBudgetStatus(preloadedSessions = diskList)
        }
    }

    private val _checkpoints = MutableStateFlow<List<FileCheckpoint>>(emptyList())
    val checkpoints: StateFlow<List<FileCheckpoint>> = _checkpoints
    fun refreshCheckpoints() {
        viewModelScope.launch(Dispatchers.IO) {
            _checkpoints.value = runCatching { checkpointRepo.list() }.getOrDefault(emptyList())
        }
    }

    private val _lastRunFailure = MutableStateFlow<AgentFailureInfo?>(null)
    val lastRunFailure: StateFlow<AgentFailureInfo?> = _lastRunFailure
    fun clearLastRunFailure() {
        _lastRunFailure.value = null
    }

    private val _retryStatus = MutableStateFlow<String?>(null)
    val retryStatus: StateFlow<String?> = _retryStatus

    // Wave 30 / Wave 31 (#469 P1 #1)：运行中实时引导（Steering）与会话级待发送队列（保留完整 QueuedPrompt 以支持未消费无损回填）
    private val promptQueueLock = Any()
    private val _queuedPromptsBySession = MutableStateFlow<Map<String, List<QueuedPrompt>>>(emptyMap())
    val queuedPromptsBySession: StateFlow<Map<String, List<QueuedPrompt>>> = _queuedPromptsBySession
    private val steeringQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<QueuedPrompt>>()

    // Wave 30：输入区一键提示词增强状态
    private val _isEnhancingPrompt = MutableStateFlow(false)
    val isEnhancingPrompt: StateFlow<Boolean> = _isEnhancingPrompt
    @Volatile private var enhancePromptJob: Job? = null

    // Wave 32 / Wave 33 Contract #1：一键 AI 长期记忆提取状态与响应版本计数
    private val _isExtractingMemory = MutableStateFlow(false)
    val isExtractingMemory: StateFlow<Boolean> = _isExtractingMemory
    private val _memoryVersion = MutableStateFlow(0L)
    val memoryVersion: StateFlow<Long> = _memoryVersion
    @Volatile private var extractMemoryJob: Job? = null

    private val _activeSession = MutableStateFlow<ChatSession?>(null)
    val activeSession: StateFlow<ChatSession?> = _activeSession

    // W6-1 双模型同屏对比引擎与运行任务
    val arenaRunner: ModelArenaRunner = ModelArenaRunner()
    val arenaState: StateFlow<ArenaComparisonState?> = arenaRunner.state
    @Volatile private var arenaJob: Job? = null

    // W6-2 / #103 P1 #4 & P2 #12：全局搜索跨会话消息定位（sessionId to messageId）与记忆定位键
    val pendingScrollTarget = MutableStateFlow<Pair<String, String>?>(null)
    val pendingScrollMessageId = MutableStateFlow<String?>(null)
    val pendingMemoryKey = MutableStateFlow<String?>(null)

    // Wave 10：离线工作区 BM25 知识库状态与提供商健康体检矩阵
    private val _ragStats = MutableStateFlow(RagIndexStats(0, 0, 0L))
    val ragStats: StateFlow<RagIndexStats> = _ragStats
    private val _ragIndexing = MutableStateFlow(false)
    val ragIndexing: StateFlow<Boolean> = _ragIndexing

    private val _providerHealthMap = MutableStateFlow<Map<String, ProviderHealthResult>>(emptyMap())
    val providerHealthMap: StateFlow<Map<String, ProviderHealthResult>> = _providerHealthMap
    private val _providerHealthChecking = MutableStateFlow(false)
    val providerHealthChecking: StateFlow<Boolean> = _providerHealthChecking
    private val _checkingProviderIds = MutableStateFlow<Set<String>>(emptySet())
    val checkingProviderIds: StateFlow<Set<String>> = _checkingProviderIds
    private val deletedProviderIds = ConcurrentHashMap.newKeySet<String>()
    private val autoTitledSessions = ConcurrentHashMap.newKeySet<String>()
    private val titleGen = ConcurrentHashMap<String, AtomicLong>()
    private val artifactSaveMutex = Mutex()

    private fun bumpTitleGen(sessionId: String): Long =
        titleGen.computeIfAbsent(sessionId) { AtomicLong(0L) }.incrementAndGet()

    private fun currentTitleGen(sessionId: String): Long =
        titleGen[sessionId]?.get() ?: 0L

    private data class RegenerateBackup(
        val priorVersions: List<MessageVersion>,
        val priorTail: List<Message>,
        val priorBoundaryMsgId: String?,
    )

    private data class AgentRunOutcome(
        val finalSession: ChatSession,
        val failedReason: String?,
        val wasCancelled: Boolean,
        val genClean: Boolean,
    )

    private data class AgentRunHandle(
        val job: Job,
        val outcome: Deferred<AgentRunOutcome>,
    )

    @Volatile var runningJob: Job? = null
    @Volatile private var runningSessionId: String? = null
    private val _activeRunningSessionId = MutableStateFlow<String?>(null)
    val activeRunningSessionId: StateFlow<String?> = _activeRunningSessionId
    val isRunning = MutableStateFlow(false)

    private fun setRunningSessionId(id: String?) {
        runningSessionId = id
        _activeRunningSessionId.value = id
    }

    // 会话写盘代数、删除集、刷新代数与打开顺序令牌（防消息/已删会话复活、Undo 竞态及冷启动新会话被覆盖）
    private val sessionGen = ConcurrentHashMap<String, Long>()
    private val deletedSessions = ConcurrentHashMap.newKeySet<String>()
    private val sessionSaveLocks = ConcurrentHashMap<String, Mutex>()
    private val pendingLocalNotices = ConcurrentHashMap<String, MutableList<Message>>()
    private val sessionsRefreshGen = AtomicLong(0L)
    private val initialSessionsLoaded = AtomicBoolean(false)
    @Volatile private var explicitNewChatRequested: Boolean = false
    private val openSessionSeq = AtomicLong(0L)

    private fun bumpGen(id: String): Long = sessionGen.merge(id, 1L, Long::plus) ?: 1L
    private fun saveLockFor(id: String): Mutex = sessionSaveLocks.computeIfAbsent(id) { Mutex() }

    private fun isSessionActivelyOwned(sessionId: String): Boolean =
        runningSessionId == sessionId ||
            (_workflowRunState.value.isRunning && _workflowRunState.value.sessionId == sessionId)

    private fun enqueuePendingLocalNotice(sessionId: String, msg: Message) {
        synchronized(pendingLocalNotices) {
            pendingLocalNotices.getOrPut(sessionId) { mutableListOf() }.add(msg)
        }
    }

    private fun drainPendingLocalNotices(sessionId: String): List<Message> =
        synchronized(pendingLocalNotices) {
            pendingLocalNotices.remove(sessionId)?.toList().orEmpty()
        }

    private fun clearPendingLocalNotices(sessionId: String) {
        synchronized(pendingLocalNotices) {
            pendingLocalNotices.remove(sessionId)
        }
    }

    private fun applyDiskSessionsIfFresh(refreshToken: Long, diskList: List<ChatSession>) {
        if (sessionsRefreshGen.get() != refreshToken) return
        val protectedIds = buildSet {
            runningSessionId?.let { add(it) }
            val wf = _workflowRunState.value
            if (wf.isRunning && wf.sessionId.isNotBlank()) add(wf.sessionId)
        }
        val liveById = if (protectedIds.isEmpty()) {
            emptyMap()
        } else {
            buildMap {
                _sessions.value.forEach {
                    if (it.id in protectedIds && !deletedSessions.contains(it.id)) put(it.id, it)
                }
                _activeSession.value?.let {
                    if (it.id in protectedIds && !deletedSessions.contains(it.id)) put(it.id, it)
                }
            }
        }
        val merged = diskList
            .filterNot { deletedSessions.contains(it.id) }
            .map { diskSession -> liveById[diskSession.id] ?: diskSession }
            .toMutableList()
        val presentIds = merged.mapTo(HashSet()) { it.id }
        liveById.forEach { (id, liveSession) ->
            if (id !in presentIds) merged.add(liveSession)
        }
        _sessions.value = sortSessions(merged)
    }

    private fun latestSessionMeta(id: String): ChatSession? =
        _activeSession.value?.takeIf { it.id == id }
            ?: _sessions.value.firstOrNull { it.id == id }

    private fun sortSessions(list: List<ChatSession>): List<ChatSession> =
        list.sortedWith(compareByDescending<ChatSession> { it.pinned }.thenByDescending { it.updatedAt })

    private fun updateSessionsCache(session: ChatSession) {
        if (deletedSessions.contains(session.id)) return
        val cur = _sessions.value.filter { it.id != session.id }
        _sessions.value = sortSessions(cur + session)
    }

    // 引擎只拥有 messages 文本/工具；会话级元数据与单消息钉选/排除标记以 UI 当前值优先（#102 P0 #1）
    private fun mergeMeta(base: ChatSession, from: ChatSession?): ChatSession {
        val cur = from ?: return base
        val curById = cur.messages.associateBy { it.id }
        val mergedMessages = base.messages.map { m ->
            val live = curById[m.id] ?: return@map m
            if (m.pinnedInContext == live.pinnedInContext && m.excludedFromContext == live.excludedFromContext) m
            else m.copy(pinnedInContext = live.pinnedInContext, excludedFromContext = live.excludedFromContext)
        }
        return base.copy(
            messages = mergedMessages,
            contextOverride = cur.contextOverride,
            deepThink = cur.deepThink,
            webSearch = cur.webSearch,
            providerId = cur.providerId,
            modelId = cur.modelId,
            title = cur.title,
            pinned = cur.pinned,
            temperature = cur.temperature,
            topP = cur.topP,
            maxTokens = cur.maxTokens,
            systemPrompt = cur.systemPrompt,
            contextBoundaryMsgId = cur.contextBoundaryMsgId,
            summary = cur.summary,
            pinnedWorkspaceFiles = cur.pinnedWorkspaceFiles,
            folder = cur.folder,
            tags = cur.tags,
            toolProfile = cur.toolProfile,
            workspaceRagEnabled = cur.workspaceRagEnabled,
            reasoningEffortOverride = cur.reasoningEffortOverride,
            thinkingBudgetOverride = cur.thinkingBudgetOverride,
            titleCustomized = cur.titleCustomized,
        )
    }

    val toast = MutableStateFlow<String?>(null)
    val navRequest = MutableStateFlow<String?>(null)           // "settings" 等页面跳转请求
    val settingsPageRequest = MutableStateFlow<String?>(null)  // 设置内子页跳转（stats 等）

    // 审批：挂起等待 UI 回调
    private val approvalWaiters = ConcurrentHashMap<String, (Boolean) -> Unit>()
    private val _pendingApproval = MutableStateFlow<Pair<ApprovalRequest, String>?>(null)
    val pendingApproval: StateFlow<Pair<ApprovalRequest, String>?> = _pendingApproval

    val engine = AgentEngine(
        settings = { latestSettings },
        plugins = { _plugins.value },
        requestApproval = { req -> awaitApproval(req) },
    )

    // 最新设置快照（供非挂起上下文读取）
    @Volatile private var latestSettings = AppSettings()

    // 前后台状态（W4-2：后台运行时推送审批/完成通知）
    private val appInForeground = AtomicBoolean(true)

    fun setAppInForeground(inForeground: Boolean) {
        appInForeground.set(inForeground)
        if (inForeground) {
            AgentForegroundService.cancelApprovalNotification(getApplication())
            if (latestSettings.dailyBudgetUsd > 0.0 || latestSettings.monthlyBudgetUsd > 0.0) {
                refreshCostBudgetStatus()
            }
        }
    }

    init {
        AgentForegroundService.onStopRequested = { stop() }
        AgentForegroundService.onApprovalAction = { toolCallId, approve ->
            respondApproval(granted = approve, always = false, expectedToolCallId = toolCallId)
        }
        viewModelScope.launch {
            var initializedBudgetObs = false
            var lastDailyBudget = 0.0
            var lastMonthlyBudget = 0.0
            var lastModelCaps: Map<String, ModelRegistry.ModelCapsOverride> = emptyMap()
            settings.collect {
                latestSettings = it
                val presentIds = it.providers.mapTo(HashSet()) { p -> p.id }
                deletedProviderIds.retainAll(presentIds)
                // 模型能力与自定义单价手动覆盖灌入注册表（大小写不敏感不可变快照，同步刷新 ModelPricing）
                runCatching { ModelRegistry.setOverrides(it.modelCaps) }
                val budgetInputsChanged = !initializedBudgetObs ||
                    it.dailyBudgetUsd != lastDailyBudget ||
                    it.monthlyBudgetUsd != lastMonthlyBudget ||
                    it.modelCaps != lastModelCaps
                if (budgetInputsChanged) {
                    initializedBudgetObs = true
                    lastDailyBudget = it.dailyBudgetUsd
                    lastMonthlyBudget = it.monthlyBudgetUsd
                    lastModelCaps = it.modelCaps
                    refreshCostBudgetStatus(
                        dailyLimit = it.dailyBudgetUsd,
                        monthlyLimit = it.monthlyBudgetUsd,
                    )
                }
            }
        }
        // Wave 20 (#297 P2 #2)：单事务合并执行全部 5 项一次性启动迁移（仅 1 次 DataStore 读取，已迁移零写盘）
        viewModelScope.launch {
            try {
                settingsRepo.runStartupMigrationsIfNeeded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w("Migration", "runStartupMigrationsIfNeeded failed: ${e.message}")
            }
        }
        // P1 #16 & #105 P1 & Wave 20 (#297 P1 #4)：角色卡目录与首屏会话列表均移至后台 IO 线程初始化
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { CharacterRepo.init(getApplication()) }
            val loaded = sortSessions(runCatching { sessionRepo.list() }.getOrDefault(emptyList()))
                .filterNot { deletedSessions.contains(it.id) }
            withContext(Dispatchers.Main.immediate) {
                initialSessionsLoaded.set(true)
                val curActive = _activeSession.value
                val merged = if (curActive != null && loaded.none { it.id == curActive.id } && !deletedSessions.contains(curActive.id)) {
                    sortSessions(loaded + curActive)
                } else {
                    loaded
                }
                _sessions.value = merged
                if (shouldAutoSelectFirstLoadedSession(curActive, loaded, explicitNewChatRequested)) {
                    openSessionSeq.incrementAndGet()
                    _activeSession.value = loaded.first()
                }
                refreshCostBudgetStatus(preloadedSessions = merged)
            }
        }
        // 等待内置插件/技能预置完成后再加载插件列表（消除首启空列表竞态）
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { withTimeoutOrNull(10_000L) { MaLingApp.seedReady.await() } }
            _plugins.value = runCatching { pluginRepo.list() }.getOrDefault(emptyList())
        }
        refreshCheckpoints()
        reloadAssistantPresets()
        reloadWorkflowMacros()
        reloadBookmarks()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { withTimeoutOrNull(1500L) { MaLingApp.initialSettingsReady.await() } }
            _ragStats.value = try {
                workspaceRagIndex().getStats()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                RagIndexStats(0, 0, 0L)
            }
        }
        viewModelScope.launch {
            engine.events.collect { ev ->
                when (ev) {
                    is AgentEngine.UiEvent.Error -> toast.value = ev.message
                    is AgentEngine.UiEvent.Finished -> Unit
                }
            }
        }
    }

    fun openSession(id: String?) {
        val reqSeq = openSessionSeq.incrementAndGet()
        if (_lastRunFailure.value?.sessionId != id) {
            _lastRunFailure.value = null
        }
        if (id == null) {
            explicitNewChatRequested = true
            val isPreInitialLoad = !initialSessionsLoaded.get()
            val s = ChatSession(
                id = UUID.randomUUID().toString(),
                contextOverride = if (pendingContext > 0) pendingContext else 0,
            )
            if (pendingContext > 0) pendingContext = 0
            deletedSessions.remove(s.id)
            bumpGen(s.id)
            _activeSession.value = s
            updateSessionsCache(s)
            if (!isPreInitialLoad) {
                saveSessionBg(s, refreshList = true)
            }
            return
        }
        explicitNewChatRequested = false
        deletedSessions.remove(id)
        val cached = _sessions.value.firstOrNull { it.id == id }
        if (cached != null) {
            _activeSession.value = cached
        } else {
            viewModelScope.launch {
                val loaded = withContext(Dispatchers.IO) { sessionRepo.get(id) }
                if (openSessionSeq.get() != reqSeq || deletedSessions.contains(id)) return@launch
                val target = loaded ?: ChatSession(id = UUID.randomUUID().toString()).also { saveSessionBg(it, refreshList = true) }
                _activeSession.value = target
                updateSessionsCache(target)
            }
        }
    }

    // 流式节流：80ms 合并 UI 更新（防 token 级全列表重组）；消息数变化强制立即透传
    @Volatile private var lastUiEmit = 0L
    private fun throttledUpdate(session: ChatSession, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val msgCountChanged = session.messages.size != _activeSession.value?.messages?.size
        if (force || msgCountChanged || now - lastUiEmit > 80) {
            lastUiEmit = now
            _activeSession.value = session
        }
    }

    /** IO 线程展开消息里的 @工作区文件 引用（支持根目录文件名与子目录相对路径 @dir/file） */
    private suspend fun expandMentions(display: String): Pair<String?, List<String>> = withContext(Dispatchers.IO) {
        val mentions = Regex("@([\\w\\u4e00-\\u9fa5./\\-]+)").findAll(display).map { it.groupValues[1].trimEnd('.', ',', ';', ')') }.filter { it.isNotBlank() }.toList()
        if (mentions.isEmpty()) return@withContext (null to emptyList())
        val rootEntries = runCatching { workspaceRepo.list() }.getOrDefault(emptyList())
        val sb = StringBuilder(display)
        val imagePaths = mutableListOf<String>()
        var matchedAny = false
        for (name in mentions.distinct()) {
            val entry = rootEntries.firstOrNull {
                it.relativePath.equals(name, ignoreCase = true) || it.name.equals(name, ignoreCase = true)
            } ?: run {
                val f = runCatching { workspaceRepo.resolve(name) }.getOrNull()
                if (f != null && f.isFile && f != workspaceRepo.root) {
                    val rel = runCatching { f.canonicalFile.relativeTo(workspaceRepo.root.canonicalFile).path }.getOrDefault(f.name)
                    WorkspaceRepo.Entry(
                        file = f,
                        name = f.name,
                        size = f.length(),
                        modified = f.lastModified(),
                        isDir = false,
                        relativePath = rel,
                    )
                } else null
            } ?: continue
            matchedAny = true
            if (!entry.isDir && entry.file.extension.lowercase() in setOf("png", "jpg", "jpeg", "webp")) {
                imagePaths += entry.relativePath
                sb.append("\n\n[图片 ").append(entry.name).append("]")
            } else if (workspaceRepo.isTextFile(entry)) {
                sb.append("\n\n[附件 ").append(entry.name).append("]\n")
                    .append(WorkspaceRepo.textPreview(entry.file, 15000))
            } else {
                sb.append("\n\n[附件 ").append(entry.name).append("]（二进制文件，大小 ")
                    .append(workspaceRepo.formatSize(entry.size)).append("，可用工具按相对路径访问）")
            }
        }
        if (matchedAny) (sb.toString() to imagePaths.toList()) else (null to emptyList())
    }

    /**
     * 发送用户消息。
     * Wave 25 (#382 P1 #2)：可选 `oneShotReasoningEffort`（如 `"high"`）仅对本次执行生效，
     * 不会持久改写会话的 `reasoningEffortOverride` / `deepThink`，且对全新空会话同样生效。
     */
    fun send(text: String, oneShotReasoningEffort: String? = null) {
        val display = text.trim()
        if (display.isEmpty() || isRunning.value || _workflowRunState.value.isRunning) return
        stopArena()
        val active = _activeSession.value
        val hasProvider = latestSettings.providers.any { it.enabled && (it.enabledModels.isNotEmpty() || !active?.modelId.isNullOrBlank()) }
        if (!hasProvider) {
            toast.value = "未配置可用 API 提供商，请先到「提供商」页添加并启用模型"
            return
        }
        val session = active ?: ChatSession(id = UUID.randomUUID().toString()).also {
            _activeSession.value = it
            updateSessionsCache(it)
        }
        val userMsg = Message(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = display,
            timestamp = System.currentTimeMillis(),
        )
        val updated = session.copy(
            messages = session.messages + userMsg,
            title = if (session.title == "新会话") deriveAutoSessionTitle(display) else session.title,
            updatedAt = System.currentTimeMillis(),
        )
        deletedSessions.remove(updated.id)
        _lastRunFailure.value = null
        _activeSession.value = updated
        updateSessionsCache(updated)
        bumpGen(updated.id)
        saveSessionBg(updated)
        viewModelScope.launch(Dispatchers.IO) { runCatching { draftRepo.clear(updated.id) } }
        dispatchSession(
            session = updated,
            promptText = display,
            expandMentionsForMsgId = if (display.contains('@')) userMsg.id else null,
            oneShotReasoningEffort = oneShotReasoningEffort,
        )
    }

    /** Wave 30：向指定会话的待发送队列追加一条提示词（每会话上限 5 条） */
    fun enqueuePrompt(
        sessionId: String,
        text: String,
        attachments: List<String> = emptyList(),
    ): Boolean {
        val cleanText = text.trim()
        val cleanAttachments = attachments.map { it.trim() }.filter { it.isNotEmpty() }
        if (sessionId.isBlank() || (cleanText.isEmpty() && cleanAttachments.isEmpty())) return false
        val item = QueuedPrompt(
            id = UUID.randomUUID().toString(),
            text = cleanText,
            attachments = cleanAttachments,
            createdAt = System.currentTimeMillis(),
        )
        val added = synchronized(promptQueueLock) {
            val (nextMap, ok) = enqueueQueuedPrompt(_queuedPromptsBySession.value, sessionId, item)
            if (ok) _queuedPromptsBySession.value = nextMap
            ok
        }
        if (!added) {
            toast.value = "当前会话排队已达上限（${MAX_QUEUED_PROMPTS_PER_SESSION} 条）"
        }
        return added
    }

    /** Wave 30：移除指定会话队列中的某条待发送提示词 */
    fun removeQueuedPrompt(sessionId: String, promptId: String) {
        synchronized(promptQueueLock) {
            val (nextMap, _) = removeQueuedPromptFromMap(_queuedPromptsBySession.value, sessionId, promptId)
            _queuedPromptsBySession.value = nextMap
        }
    }

    /** Wave 30：弹出指定待发送提示词供输入框回填编辑 */
    fun popQueuedPromptForEdit(sessionId: String, promptId: String): QueuedPrompt? =
        synchronized(promptQueueLock) {
            val (nextMap, popped) = removeQueuedPromptFromMap(_queuedPromptsBySession.value, sessionId, promptId)
            if (popped != null) _queuedPromptsBySession.value = nextMap
            popped
        }

    /**
     * Wave 30 / Wave 31 (#469 P1 #1)：将队列中的某条提示词立即作为「实时引导」注入正在运行的 AgentEngine。
     * 仅当目标会话正由 AgentEngine 运行且队列项存在时消费并返回 true；若提交瞬间运行刚结束则立刻无损插回队首。
     */
    fun steerActiveRun(sessionId: String, promptId: String): Boolean {
        if (runningSessionId != sessionId || runningJob?.isActive != true) return false
        val popped = popQueuedPromptForEdit(sessionId, promptId) ?: return false
        val payload = formatQueuedPromptPayload(popped)
        if (payload.isBlank()) return false
        steeringQueues.computeIfAbsent(sessionId) { ConcurrentLinkedQueue() }.offer(popped)
        if (runningSessionId != sessionId || runningJob?.isActive != true) {
            restoreUnconsumedSteeringForSession(sessionId)
            return false
        }
        toast.value = "已提交实时引导，当前步骤完成后立即生效"
        return true
    }

    private fun drainSteeringPrompts(sessionId: String): String? {
        val q = steeringQueues[sessionId] ?: return null
        val items = mutableListOf<String>()
        while (true) {
            val next = q.poll() ?: break
            val payload = formatQueuedPromptPayload(next).trim()
            if (payload.isNotEmpty()) items.add(payload)
        }
        return if (items.isEmpty()) null else items.joinToString("\n\n")
    }

    /** Wave 31 (#469 P1 #1)：将未及消费的实时引导项原序插回会话待发送队列头部，绝不静默丢弃 */
    private fun restoreUnconsumedSteeringForSession(sessionId: String) {
        val q = steeringQueues.remove(sessionId) ?: return
        val leftover = mutableListOf<QueuedPrompt>()
        while (true) {
            val next = q.poll() ?: break
            leftover.add(next)
        }
        if (leftover.isEmpty() || deletedSessions.contains(sessionId)) return
        synchronized(promptQueueLock) {
            _queuedPromptsBySession.value = restoreUnconsumedSteering(
                current = _queuedPromptsBySession.value,
                sessionId = sessionId,
                unconsumed = leftover,
            )
        }
    }

    private fun restoreAllUnconsumedSteering() {
        val sessionIds = steeringQueues.keys.toList()
        sessionIds.forEach { restoreUnconsumedSteeringForSession(it) }
    }

    private fun dispatchNextQueuedPrompt(sessionId: String) {
        if (isRunning.value || _workflowRunState.value.isRunning || deletedSessions.contains(sessionId)) return
        // Wave 31 (#469 P2 #9)：先校验目标会话与可用提供商，再出队；校验不通过时绝不丢失排队项
        val target = findSession(sessionId)
            ?: _activeSession.value?.takeIf { it.id == sessionId }
            ?: return
        val hasProvider = latestSettings.providers.any { it.enabled && (it.enabledModels.isNotEmpty() || !target.modelId.isNullOrBlank()) }
        if (!hasProvider) {
            toast.value = "未配置可用 API 提供商，排队消息未发送"
            return
        }
        val nextPrompt = synchronized(promptQueueLock) {
            val (nextMap, first) = dequeueFirstQueuedPrompt(_queuedPromptsBySession.value, sessionId)
            if (first != null) _queuedPromptsBySession.value = nextMap
            first
        } ?: return
        val payload = formatQueuedPromptPayload(nextPrompt)
        if (payload.isBlank()) return
        val now = System.currentTimeMillis()
        val userMsg = Message(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = payload,
            timestamp = now,
        )
        val updated = target.copy(
            messages = target.messages + userMsg,
            title = if (target.title == "新会话") deriveAutoSessionTitle(payload) else target.title,
            updatedAt = now,
        )
        deletedSessions.remove(updated.id)
        _lastRunFailure.value = null
        if (_activeSession.value?.id == updated.id) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        bumpGen(updated.id)
        saveSessionBg(updated)
        dispatchSession(
            session = updated,
            promptText = payload,
            expandMentionsForMsgId = if (payload.contains('@')) userMsg.id else null,
        )
    }

    /** Wave 30：一键轻量提示词增强（可随时取消，不修改会话历史） */
    fun enhancePrompt(
        rawPrompt: String,
        mode: PromptEnhanceMode = PromptEnhanceMode.POLISH,
        onResult: (Result<String>) -> Unit,
    ) {
        val clean = rawPrompt.trim()
        if (clean.isEmpty()) {
            onResult(Result.failure(IllegalArgumentException("请输入提示词后再优化")))
            return
        }
        val sessionSeed = _activeSession.value ?: ChatSession(id = "")
        val (provider, model) = resolveTitleProviderAndModel(sessionSeed)
        if (provider == null || model == null) {
            val err = IllegalStateException("未配置可用聊天模型，请先在「提供商」页启用模型")
            toast.value = err.message
            onResult(Result.failure(err))
            return
        }
        cancelEnhancePrompt()
        val proxyUrl = latestSettings.globalProxyUrl
        lateinit var myJob: Job
        myJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val res = withContext(Dispatchers.IO) {
                    PromptEnhancer.enhance(
                        rawPrompt = clean,
                        mode = mode,
                        provider = provider,
                        model = model,
                        globalProxyUrl = proxyUrl,
                    )
                }
                if (enhancePromptJob === myJob) {
                    onResult(res)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (enhancePromptJob === myJob) {
                    onResult(Result.failure(e))
                }
            } finally {
                if (enhancePromptJob === myJob) {
                    enhancePromptJob = null
                    _isEnhancingPrompt.value = false
                }
            }
        }
        enhancePromptJob = myJob
        _isEnhancingPrompt.value = true
        myJob.start()
    }

    /** Wave 30：取消正在进行的一键提示词增强 */
    fun cancelEnhancePrompt() {
        val job = enhancePromptJob
        enhancePromptJob = null
        _isEnhancingPrompt.value = false
        job?.cancel()
    }

    /**
     * Wave 32 Contract #1：从指定消息列表提取长期记忆候选条目。
     * - 遵守费用预算硬上限（预算已超限时降级为零成本离线规则提取）；
     * - 未配置可用聊天模型时同样自动走离线规则提取，绝不报错阻塞；
     * - 支持随时取消与任务身份守卫，避免竞态覆写。
     */
    fun extractMemoriesFromMessages(
        messages: List<Message>,
        onResult: (Result<List<MemoryCandidate>>) -> Unit,
    ) {
        if (messages.isEmpty()) {
            onResult(Result.success(emptyList()))
            return
        }
        cancelExtractMemories()
        val sessionSeed = _activeSession.value ?: ChatSession(id = "")
        val budgetExceeded = _costBudgetStatus.value.level == CostBudgetLevel.EXCEEDED
        val (resolvedProvider, resolvedModel) = if (budgetExceeded) {
            null to null
        } else {
            resolveTitleProviderAndModel(sessionSeed)
        }
        val proxyUrl = latestSettings.globalProxyUrl
        lateinit var myJob: Job
        myJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val res = withContext(Dispatchers.IO) {
                    val existingKeys = runCatching {
                        memoryRepo.list().associate { it.key to it.content }
                    }.getOrDefault(emptyMap())
                    MemoryExtractor.extract(
                        messages = messages,
                        existingKeys = existingKeys,
                        provider = resolvedProvider,
                        model = resolvedModel.orEmpty(),
                        globalProxyUrl = proxyUrl,
                    )
                }
                if (extractMemoryJob === myJob) {
                    onResult(res)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (extractMemoryJob === myJob) {
                    onResult(Result.failure(e))
                }
            } finally {
                if (extractMemoryJob === myJob) {
                    extractMemoryJob = null
                    _isExtractingMemory.value = false
                }
            }
        }
        extractMemoryJob = myJob
        _isExtractingMemory.value = true
        myJob.start()
    }

    /** Wave 32 Contract #1：取消正在进行的长期记忆提取 */
    fun cancelExtractMemories() {
        val job = extractMemoryJob
        extractMemoryJob = null
        _isExtractingMemory.value = false
        job?.cancel()
    }

    /** Wave 32 / Wave 33 (#494 P1 #4 & P2 #10)：在 IO 线程去重/消歧批内冲突键名后批量持久化记忆，并于主线程递增 memoryVersion */
    fun saveMemoryCandidates(
        candidates: List<MemoryCandidate>,
        onComplete: (Int) -> Unit = {},
    ) {
        if (candidates.isEmpty()) {
            onComplete(0)
            return
        }
        viewModelScope.launch {
            val savedCount = withContext(Dispatchers.IO) {
                val resolvedEntries = disambiguateMemoryKeys(candidates)
                var count = 0
                for ((safeKey, cleanValue) in resolvedEntries) {
                    if (memoryRepo.save(safeKey, cleanValue).isSuccess) {
                        count++
                    }
                }
                count
            }
            if (savedCount > 0) {
                _memoryVersion.value += 1L
            }
            toast.value = if (savedCount > 0) "已保存 $savedCount 条长期记忆" else "未保存有效记忆条目"
            onComplete(savedCount)
        }
    }

    /** Wave 32 / Wave 33 (#494 P1 #4 & P2 #10)：自由选词页一键「存为记忆」（IO 线程原子落盘，主线程递增 memoryVersion 并回调结果） */
    fun saveQuickMemoryNote(
        key: String,
        content: String,
        onComplete: (Boolean) -> Unit = {},
    ) {
        val cleanContent = content.trim()
        if (cleanContent.isEmpty()) {
            toast.value = "记忆内容不能为空"
            onComplete(false)
            return
        }
        viewModelScope.launch {
            val (savedKey, ok) = withContext(Dispatchers.IO) {
                val safeKey = MemoryExtractor.sanitizeMemoryKey(key)
                    .ifEmpty { "note_${System.currentTimeMillis() % 1_000_000L}" }
                val res = memoryRepo.save(safeKey, cleanContent)
                safeKey to res.isSuccess
            }
            if (ok) {
                _memoryVersion.value += 1L
            }
            toast.value = if (ok) "已保存记忆「$savedKey」" else "保存记忆失败，请检查键名"
            onComplete(ok)
        }
    }

    /** 统一路由：按当前选中模型类型决定走媒体直通还是 Agent 循环（供 send / resend / editAndResend / regenerateWithModel 共用） */
    private fun dispatchSession(
        session: ChatSession,
        promptText: String,
        expandMentionsForMsgId: String? = null,
        regenerateBackup: RegenerateBackup? = null,
        oneShotReasoningEffort: String? = null,
    ) {
        val mProvider = latestSettings.providers.find { it.id == session.providerId && it.enabled }
            ?: latestSettings.providers.firstOrNull { it.enabled }
        val mModelId = session.modelId ?: mProvider?.enabledModels?.firstOrNull { ModelRegistry.isChatModel(it) }
        val kind = mModelId?.let { ModelRegistry.kindOf(it) } ?: ModelKind.CHAT
        when {
            mProvider != null && mModelId != null && (kind == ModelKind.IMAGE || kind == ModelKind.VIDEO) ->
                sendMediaDirect(session, mProvider, mModelId, promptText, regenerateBackup)
            mProvider != null && mModelId != null && kind == ModelKind.OTHER -> {
                toast.value = "当前模型（$mModelId）为非聊天模型，请切换聊天或生图模型"
                if (regenerateBackup != null && regenerateBackup.priorTail.isNotEmpty()) {
                    val restored = session.copy(
                        messages = session.messages + regenerateBackup.priorTail,
                        contextBoundaryMsgId = regenerateBackup.priorBoundaryMsgId ?: session.contextBoundaryMsgId,
                        updatedAt = System.currentTimeMillis(),
                    )
                    bumpGen(restored.id)
                    if (_activeSession.value?.id == restored.id) _activeSession.value = restored
                    updateSessionsCache(restored)
                    saveSessionBg(restored)
                }
            }
            else ->
                startAgent(
                    session = session,
                    expandMentionsForMsgId = expandMentionsForMsgId,
                    regenerateBackup = regenerateBackup,
                    oneShotReasoningEffort = oneShotReasoningEffort,
                )
        }
    }

    /** 生图/视频模型直通：绑定 runningJob，可被 stop() / deleteSession() 取消，不破坏新任务的 isRunning */
    private fun sendMediaDirect(
        session: ChatSession,
        provider: ProviderConfig,
        modelId: String,
        display: String,
        regenerateBackup: RegenerateBackup? = null,
    ) {
        val startGen = sessionGen[session.id] ?: 0L
        lateinit var myJob: Job
        myJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var completedReply: Message? = null
            try {
                val reply: Message = if (ModelRegistry.kindOf(modelId) == ModelKind.VIDEO) {
                    Message(
                        id = UUID.randomUUID().toString(),
                        role = "assistant",
                        model = modelId,
                        content = "当前是视频模型（$modelId）。视频生成请用 video_generate 工具，或换选聊天/生图模型。",
                        timestamp = System.currentTimeMillis(),
                    )
                } else {
                    val globalProxy = latestSettings.globalProxyUrl
                    MediaClient.generateImages(provider.copy(imageModel = modelId), display, "1024x1024", 1, globalProxy)
                        .mapCatching { imgs ->
                            val paths = withContext(Dispatchers.IO) {
                                imgs.mapIndexed { i, bytes ->
                                    val name = "gen_" + System.currentTimeMillis() + (if (imgs.size > 1) "_$i" else "") + ".png"
                                    File(workspaceRepo.root, name).writeBytes(bytes)
                                    name
                                }
                            }
                            Message(
                                id = UUID.randomUUID().toString(),
                                role = "assistant",
                                model = modelId,
                                content = "已生成 ${paths.size} 张图片（已存工作区）：\n" + paths.joinToString("\n"),
                                imagePaths = paths,
                                timestamp = System.currentTimeMillis(),
                            )
                        }
                        .getOrElse { e ->
                            if (e is CancellationException) throw e
                            DebugLog.e("Media", "generate direct failed model=$modelId", e)
                            Message(
                                id = UUID.randomUUID().toString(),
                                role = "assistant",
                                model = modelId,
                                content = "生图失败：${e.message}",
                                timestamp = System.currentTimeMillis(),
                            )
                        }
                }
                completedReply = if (regenerateBackup != null && regenerateBackup.priorVersions.isNotEmpty()) {
                    MessageVersionHelper.attachNewVersion(reply, regenerateBackup.priorVersions)
                } else {
                    reply
                }
                val genClean = sessionGen[session.id] == startGen && !deletedSessions.contains(session.id)
                if (genClean) {
                    val base = mergeMeta(session, latestSessionMeta(session.id))
                    val updated = base.copy(messages = base.messages + completedReply, updatedAt = System.currentTimeMillis())
                    if (_activeSession.value?.id == updated.id) _activeSession.value = updated
                    updateSessionsCache(updated)
                    saveSessionBg(updated)
                }
            } catch (e: CancellationException) {
                if (completedReply == null && regenerateBackup != null && regenerateBackup.priorTail.isNotEmpty()) {
                    val genClean = sessionGen[session.id] == startGen && !deletedSessions.contains(session.id)
                    if (genClean) {
                        val base = mergeMeta(session, latestSessionMeta(session.id))
                        val restored = base.copy(
                            messages = base.messages + regenerateBackup.priorTail,
                            contextBoundaryMsgId = regenerateBackup.priorBoundaryMsgId ?: base.contextBoundaryMsgId,
                            updatedAt = System.currentTimeMillis(),
                        )
                        if (_activeSession.value?.id == restored.id) _activeSession.value = restored
                        updateSessionsCache(restored)
                        saveSessionBg(restored)
                    }
                }
                throw e
            } finally {
                if (runningJob === myJob) {
                    runningJob = null
                    setRunningSessionId(null)
                    isRunning.value = false
                }
            }
        }
        runningJob = myJob
        setRunningSessionId(session.id)
        isRunning.value = true
        myJob.start()
    }

    /** 重发：截断该提问之后的所有消息（含回答），保留提问本身重新生成（含媒体直通路由） */
    fun resendFrom(msgId: String) {
        val s = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，稍后重发"; return }
        stopArena()
        val idx = s.messages.indexOfFirst { it.id == msgId && it.role == "user" }
        if (idx < 0) return
        val kept = s.messages.take(idx + 1)
        val rewound = s.copy(
            messages = kept,
            contextBoundaryMsgId = s.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        _lastRunFailure.value = null
        bumpGen(rewound.id)
        _activeSession.value = rewound
        updateSessionsCache(rewound)
        saveSessionBg(rewound)
        val targetMsg = kept.last()
        dispatchSession(
            rewound,
            targetMsg.content,
            expandMentionsForMsgId = if (targetMsg.llmContent == null && targetMsg.content.contains('@')) targetMsg.id else null,
        )
    }

    private fun buildRegenerateBackup(session: ChatSession, targetMsgId: String, userIdx: Int): RegenerateBackup? {
        if (userIdx < 0 || userIdx + 1 >= session.messages.size) return null
        val priorTail = session.messages.subList(userIdx + 1, session.messages.size)
        val clickedAssistant = session.messages.firstOrNull { it.id == targetMsgId && it.role == "assistant" }
        val oldAssistant = clickedAssistant ?: priorTail.lastOrNull { it.role == "assistant" }
        val priorVersions = oldAssistant?.let { MessageVersionHelper.prepareRegenerateBase(it) }.orEmpty()
        if (priorVersions.isEmpty() && priorTail.isEmpty()) return null
        return RegenerateBackup(
            priorVersions = priorVersions,
            priorTail = priorTail,
            priorBoundaryMsgId = session.contextBoundaryMsgId,
        )
    }

    /** #94 P1 / Wave 10：重新生成——保留旧助手回复快照作为版本历史，失败或取消时无损回退原回复 */
    fun regenerateFrom(msgId: String) {
        val s = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，稍后重试"; return }
        stopArena()
        val userIdx = resolveRegenerateUserIndex(s.messages, msgId)
        if (userIdx < 0) { toast.value = "前面没有可重发的提问"; return }
        val backup = buildRegenerateBackup(s, msgId, userIdx)
        val kept = s.messages.take(userIdx + 1)
        val rewound = s.copy(
            messages = kept,
            contextBoundaryMsgId = s.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        _lastRunFailure.value = null
        bumpGen(rewound.id)
        _activeSession.value = rewound
        updateSessionsCache(rewound)
        saveSessionBg(rewound)
        val targetMsg = kept.last()
        dispatchSession(
            rewound,
            targetMsg.content,
            expandMentionsForMsgId = if (targetMsg.llmContent == null && targetMsg.content.contains('@')) targetMsg.id else null,
            regenerateBackup = backup,
        )
    }

    /** Wave 10 / Wave 11 (#161 P2 #11)：切换助手消息的再生历史版本（运行/对比期间静默忽略；空闲态 bumpGen 防乱序落盘） */
    fun switchMessageVersion(messageId: String, delta: Int) {
        if (isRunning.value || arenaState.value?.isRunning == true || _workflowRunState.value.isRunning) return
        val cur = _activeSession.value ?: return
        val target = cur.messages.firstOrNull { it.id == messageId } ?: return
        val switched = MessageVersionHelper.switchVersion(target, delta)
        if (switched == target) return
        val updated = cur.copy(
            messages = cur.messages.map { if (it.id == messageId) switched else it },
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
    }

    /** Wave 10 / Wave 11 (#161 P2 #11)：删除当前激活的回复版本并切换到相邻版本（运行/对比期间静默忽略；空闲态 bumpGen 防乱序落盘） */
    fun deleteActiveMessageVersion(messageId: String) {
        if (isRunning.value || arenaState.value?.isRunning == true || _workflowRunState.value.isRunning) return
        val cur = _activeSession.value ?: return
        val target = cur.messages.firstOrNull { it.id == messageId } ?: return
        val nextMsg = MessageVersionHelper.deleteActiveVersion(target)
        if (nextMsg == target) return
        val updated = cur.copy(
            messages = cur.messages.map { if (it.id == messageId) nextMsg else it },
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
        toast.value = "已删除当前回复版本"
    }

    /** S1：仅编辑消息文本（不触发重新发送） */
    fun editMessageOnly(msgId: String, newContent: String) {
        val cur = _activeSession.value ?: return
        val trimmed = newContent.trim()
        if (trimmed.isEmpty()) return
        if (isRunning.value || _workflowRunState.value.isRunning) stop()
        if (cur.messages.none { it.id == msgId }) return
        val updated = cur.copy(
            messages = cur.messages.map { m ->
                if (m.id == msgId) {
                    if (m.role == "user") m.copy(content = trimmed, llmContent = null, imagePaths = emptyList())
                    else m.copy(content = trimmed)
                } else m
            },
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(updated.id)
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    /** S1 / W22 (#329 #1)：非破坏式编辑用户消息并重发（将原提问与后续回复快照为可切换分支，不丢失历史） */
    fun editAndResend(msgId: String, newContent: String) {
        val s = _activeSession.value ?: return
        val trimmed = newContent.trim()
        if (trimmed.isEmpty()) return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，稍后重发"; return }
        stopArena()
        val editRes = ConversationBranchHelper.createBranchOnEdit(
            messages = s.messages,
            targetMsgId = msgId,
            newContent = trimmed,
            currentBoundaryMsgId = s.contextBoundaryMsgId,
        ) ?: return
        val rewound = s.copy(
            messages = editRes.messages,
            contextBoundaryMsgId = editRes.contextBoundaryMsgId,
            updatedAt = System.currentTimeMillis(),
        )
        _lastRunFailure.value = null
        bumpGen(rewound.id)
        _activeSession.value = rewound
        updateSessionsCache(rewound)
        saveSessionBg(rewound)
        dispatchSession(
            rewound,
            trimmed,
            expandMentionsForMsgId = if (trimmed.contains('@')) editRes.editedMessage.id else null,
        )
    }

    /** W22 (#329 #1)：切换用户消息的非破坏式对话分支（`< 1 / N >`，自动写回当前分支尾部并恢复目标分支对话树） */
    fun switchUserBranch(msgId: String, delta: Int) {
        if (isRunning.value || arenaState.value?.isRunning == true || _workflowRunState.value.isRunning) return
        val cur = _activeSession.value ?: return
        val res = ConversationBranchHelper.switchBranch(
            messages = cur.messages,
            targetMsgId = msgId,
            delta = delta,
            currentBoundaryMsgId = cur.contextBoundaryMsgId,
        ) ?: return
        val updated = cur.copy(
            messages = res.messages,
            contextBoundaryMsgId = res.contextBoundaryMsgId,
            updatedAt = System.currentTimeMillis(),
        )
        _lastRunFailure.value = null
        bumpGen(updated.id)
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    /** S1：从任意消息分叉出新会话（克隆至 msgId，标题追加 " (分支)" 并自动切换） */
    fun forkSessionFrom(msgId: String) {
        val cur = _activeSession.value ?: return
        val idx = cur.messages.indexOfFirst { it.id == msgId }
        if (idx < 0) return
        val kept = cur.messages.take(idx + 1)
        val now = System.currentTimeMillis()
        val forked = cur.copy(
            id = UUID.randomUUID().toString(),
            title = "${cur.title.ifBlank { "新会话" }} (分支)",
            messages = kept,
            createdAt = now,
            updatedAt = now,
            pinned = false,
            contextBoundaryMsgId = cur.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
        )
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(forked.id)
        bumpGen(forked.id)
        _activeSession.value = forked
        updateSessionsCache(forked)
        saveSessionBg(forked, refreshList = true)
        toast.value = "已创建会话分支"
    }

    /** B4 / #94 P1 / Wave 10：换模型重答（切换指定 providerId/modelId 并保留既有回复作为可切换版本） */
    fun regenerateWithModel(msgId: String, providerId: String, modelId: String) {
        val s = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，稍后重试"; return }
        stopArena()
        val userIdx = resolveRegenerateUserIndex(s.messages, msgId)
        if (userIdx < 0) { toast.value = "前面没有可重发的提问"; return }
        val backup = buildRegenerateBackup(s, msgId, userIdx)
        val kept = s.messages.take(userIdx + 1)
        val updated = s.copy(
            providerId = providerId,
            modelId = modelId,
            messages = kept,
            contextBoundaryMsgId = s.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        _lastRunFailure.value = null
        bumpGen(updated.id)
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
        val targetMsg = kept.last()
        dispatchSession(
            updated,
            targetMsg.content,
            expandMentionsForMsgId = if (targetMsg.llmContent == null && targetMsg.content.contains('@')) targetMsg.id else null,
            regenerateBackup = backup,
        )
    }

    /** W4-1：在失败或中断保留部分内容后继续生成（追加轻量续写轮次并清除恢复条） */
    fun continueLastTurn() {
        val cur = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) {
            toast.value = "回复进行中，请稍候"
            return
        }
        stopArena()
        _lastRunFailure.value = null
        val hasProvider = latestSettings.providers.any { it.enabled && (it.enabledModels.isNotEmpty() || !cur.modelId.isNullOrBlank()) }
        if (!hasProvider) {
            toast.value = "未配置可用 API 提供商，请先到「提供商」页添加并启用模型"
            return
        }
        val prompt = "请紧接着刚才未完成的内容继续输出，不要重复已输出的部分。"
        val userMsg = Message(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = prompt,
            timestamp = System.currentTimeMillis(),
        )
        val updated = cur.copy(
            messages = cur.messages + userMsg,
            updatedAt = System.currentTimeMillis(),
        )
        deletedSessions.remove(updated.id)
        _activeSession.value = updated
        updateSessionsCache(updated)
        bumpGen(updated.id)
        saveSessionBg(updated)
        startAgent(updated)
    }

    /** A5：将工作区文件回滚到指定检查点 */
    fun rollbackCheckpoint(checkpointId: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                checkpointRepo.rollback(workspaceRepo.root, checkpointId)
            }
            res.fold(
                onSuccess = { msg ->
                    toast.value = msg
                    refreshCheckpoints()
                },
                onFailure = { e ->
                    toast.value = "回滚失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    /**
     * Wave 24 (#362 #1) + Wave 25 (#383 P1 #3)：批量回滚单轮 AI 回复修改的多个工作区文件检查点（同文件按最早变更前检查点恢复，
     * 在 `Dispatchers.IO` 串行执行并刷新检查点列表；运行中拒绝回滚，且任何部分/全部失败均返回 `Result.failure`）。
     */
    suspend fun rollbackTurnCheckpoints(checkpointIds: List<String>): Result<String> {
        if (isRunning.value || _workflowRunState.value.isRunning) {
            return Result.failure(IllegalStateException("任务执行中，请先停止后再回滚文件"))
        }
        val uniqueIds = checkpointIds.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (uniqueIds.isEmpty()) {
            return Result.failure(IllegalArgumentException("没有可回滚的文件检查点"))
        }
        return withContext(Dispatchers.IO) {
            try {
                val wsRoot = workspaceRepo.root
                val resolved = uniqueIds.mapNotNull { id -> checkpointRepo.get(id) }
                val orderedPerFile = resolved
                    .groupBy { it.relPath.lowercase(Locale.ROOT) }
                    .values
                    .map { group -> group.minBy { it.timestamp } }
                    .sortedBy { it.timestamp }
                val targets = if (orderedPerFile.isNotEmpty()) {
                    orderedPerFile.map { it.id to it.relPath }
                } else {
                    uniqueIds.map { it to it }
                }
                var restoredCount = 0
                val failures = mutableListOf<String>()
                for ((cpId, label) in targets) {
                    currentCoroutineContext().ensureActive()
                    val res = checkpointRepo.rollback(wsRoot, cpId)
                    if (res.isSuccess) {
                        restoredCount++
                    } else {
                        failures += "$label: ${res.exceptionOrNull()?.message ?: "回滚失败"}"
                    }
                }
                _checkpoints.value = runCatching { checkpointRepo.list() }.getOrDefault(_checkpoints.value)
                when {
                    failures.isEmpty() -> Result.success("已恢复 $restoredCount 个文件")
                    restoredCount > 0 -> Result.failure(
                        IllegalStateException("已恢复 $restoredCount 个文件，${failures.size} 个失败：${failures.first()}"),
                    )
                    else -> Result.failure(IllegalStateException(failures.joinToString("；")))
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }
    }

    /** A5：清空全部文件变更检查点 */
    fun clearCheckpoints() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { checkpointRepo.clearAll() }
            _checkpoints.value = emptyList()
            toast.value = "已清空文件变更检查点"
        }
    }

    /** 恢复备份或全量刷新后重载会话、插件、角色卡与检查点数据 */
    fun reloadAllData() {
        viewModelScope.launch {
            explicitNewChatRequested = false
            sessionsRefreshGen.incrementAndGet()
            openSessionSeq.incrementAndGet()
            val preIds = buildSet {
                addAll(sessionGen.keys)
                _sessions.value.forEach { add(it.id) }
                _activeSession.value?.id?.let { add(it) }
            }
            preIds.forEach { bumpGen(it) }
            val (loadedSessions, loadedPlugins, loadedCheckpoints) = withContext(Dispatchers.IO) {
                runCatching { CharacterRepo.init(getApplication()) }
                // Wave 19 (#280 P1 #3)：备份恢复后清空自定义字体与原生 Typeface 缓存并递增 cacheVersion，恢复的字体无需重启即时生效
                runCatching { CustomFonts.clearCache() }
                val s = sortSessions(runCatching { sessionRepo.list() }.getOrDefault(emptyList()))
                val p = runCatching { pluginRepo.list() }.getOrDefault(emptyList())
                val c = runCatching { checkpointRepo.list() }.getOrDefault(emptyList())
                _assistantPresets.value = runCatching { assistantPresetRepo.list() }
                    .getOrDefault(AssistantPresetRepo.BUILTIN_PRESETS)
                _workflowMacros.value = runCatching { workflowMacroRepo.loadAll() }
                    .getOrDefault(WorkflowMacroRepo.BUILTIN_MACROS)
                val bmGen = bookmarkGen.incrementAndGet()
                bookmarkMutex.withLock {
                    val loadedBookmarks = runCatching { bookmarkRepo.loadAll() }.getOrDefault(emptyList())
                    if (bookmarkGen.get() == bmGen) {
                        _bookmarks.value = loadedBookmarks
                    }
                }
                _ragStats.value = runCatching { workspaceRagIndex().getStats() }
                    .getOrDefault(RagIndexStats(0, 0, 0L))
                Triple(s, p, c)
            }
            initialSessionsLoaded.set(true)
            deletedSessions.clear()
            synchronized(pendingLocalNotices) { pendingLocalNotices.clear() }
            loadedSessions.forEach { bumpGen(it.id) }
            _sessions.value = loadedSessions
            _plugins.value = loadedPlugins
            _checkpoints.value = loadedCheckpoints
            val curId = _activeSession.value?.id
            _activeSession.value = curId?.let { id -> loadedSessions.firstOrNull { it.id == id } }
                ?: loadedSessions.firstOrNull()
            _lastRunFailure.value = null
            refreshCostBudgetStatus(preloadedSessions = loadedSessions)
        }
    }

    private fun startAgent(
        session: ChatSession,
        expandMentionsForMsgId: String? = null,
        regenerateBackup: RegenerateBackup? = null,
        manageFgs: Boolean = true,
        notifyCompletion: Boolean = true,
        fgsStatusPrefix: String? = null,
        fgsStepOverride: Int? = null,
        fgsStartMsOverride: Long? = null,
        oneShotReasoningEffort: String? = null,
    ): AgentRunHandle {
        _lastRunFailure.value = null
        val startGen = sessionGen[session.id] ?: 0L
        val baseMessageCount = session.messages.size
        val normalizedOneShotEffort = oneShotReasoningEffort
            ?.let { normalizeReasoningEffortLevel(it).ifBlank { null } }
        val outcomeDeferred = CompletableDeferred<AgentRunOutcome>()
        lateinit var myJob: Job
        myJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var lastSave = 0L
            var finalSession = session
            var wasCancelled = false
            var runFailed = false
            var failedReason: String? = null
            val fgsStartMs = fgsStartMsOverride ?: System.currentTimeMillis()
            var lastFgsUpdateMs = fgsStartMs
            var lastFgsStatus = if (fgsStatusPrefix != null) "$fgsStatusPrefix · 正在思考…" else "正在思考…"
            var lastFgsStep = fgsStepOverride ?: 1
            try {
                if (manageFgs) {
                    AgentForegroundService.startOrUpdate(
                        context = getApplication(),
                        statusText = lastFgsStatus,
                        stepCount = lastFgsStep,
                        elapsedSec = 0,
                        isNewRun = true,
                    )
                }
                // 若含 @引用，在 IO 线程展开工作区附件内容，不阻塞主线程
                if (expandMentionsForMsgId != null) {
                    val target = finalSession.messages.firstOrNull { it.id == expandMentionsForMsgId }
                    if (target != null) {
                        val (expandedLlm, imgPaths) = expandMentions(target.content)
                        if (expandedLlm != null || imgPaths.isNotEmpty()) {
                            finalSession = finalSession.copy(
                                messages = finalSession.messages.map { m ->
                                    if (m.id == expandMentionsForMsgId) m.copy(llmContent = expandedLlm, imagePaths = imgPaths) else m
                                }
                            )
                            val genClean = sessionGen[session.id] == startGen && !deletedSessions.contains(session.id)
                            if (genClean && _activeSession.value?.id == session.id) {
                                _activeSession.value = mergeMeta(finalSession, latestSessionMeta(session.id))
                            }
                        }
                    }
                }
                // Wave 25 (#382 P1 #2)：仅向本次 engine.run 注入瞬时推理强度，不改写会话持久元数据
                val sessionForRun = if (normalizedOneShotEffort != null) {
                    finalSession.copy(
                        reasoningEffortOverride = normalizedOneShotEffort,
                        deepThink = false,
                    )
                } else {
                    finalSession
                }
                engine.run(
                    session = sessionForRun,
                    checkpointRepo = checkpointRepo,
                    onStatus = { status ->
                        if (runningJob === myJob) {
                            _retryStatus.value = status
                            if (!status.isNullOrBlank()) {
                                toast.value = status
                                val elapsed = ((System.currentTimeMillis() - fgsStartMs) / 1000L).toInt().coerceAtLeast(0)
                                val fgsLabel = if (fgsStatusPrefix != null) "$fgsStatusPrefix · $status" else status
                                lastFgsStatus = fgsLabel
                                lastFgsUpdateMs = System.currentTimeMillis()
                                AgentForegroundService.startOrUpdate(
                                    context = getApplication(),
                                    statusText = fgsLabel,
                                    stepCount = fgsStepOverride ?: lastFgsStep,
                                    elapsedSec = elapsed,
                                    isNewRun = false,
                                )
                            }
                        }
                    },
                    onFailure = { reason, hasPartialOutput, msgId ->
                        runFailed = true
                        failedReason = reason.ifBlank { "步骤执行失败" }
                        if (!deletedSessions.contains(session.id)) {
                            _lastRunFailure.value = AgentFailureInfo(
                                sessionId = session.id,
                                reason = reason,
                                hasPartialOutput = hasPartialOutput,
                                msgId = msgId,
                            )
                        }
                    },
                    onCheckpointCaptured = { refreshCheckpoints() },
                    consumeSteeringPrompt = { drainSteeringPrompts(session.id) },
                ) { s ->
                    val merged = mergeMeta(s, latestSessionMeta(s.id))
                    finalSession = merged
                    val genClean = sessionGen[session.id] == startGen && !deletedSessions.contains(session.id)
                    val stillActive = _activeSession.value?.id == session.id
                    if (stillActive && genClean) throttledUpdate(merged)
                    val now = System.currentTimeMillis()
                    if (now - lastSave > 4500L && genClean) {
                        lastSave = now
                        saveSessionBg(merged, syncToDisk = false)
                    }
                    // W4-2：节流更新后台保活通知（工具/步骤变化立即更新，流式期间每 2s 更新一次）
                    if (runningJob === myJob) {
                        val activeTool = merged.messages.lastOrNull {
                            it.role == "tool" && (it.toolStatus == ToolStatus.RUNNING || it.toolStatus == ToolStatus.AWAITING_APPROVAL)
                        }
                        val stepCount = fgsStepOverride
                            ?: merged.messages.count { it.role == "assistant" && it.timestamp >= fgsStartMs }.coerceAtLeast(1)
                        val baseStatus = when {
                            activeTool != null && activeTool.toolStatus == ToolStatus.AWAITING_APPROVAL ->
                                "等待审批：${activeTool.toolName ?: "工具"}"
                            activeTool != null ->
                                "执行工具：${activeTool.toolName ?: "工具"}"
                            else ->
                                "正在生成回复…"
                        }
                        val statusText = if (fgsStatusPrefix != null) "$fgsStatusPrefix · $baseStatus" else baseStatus
                        if (statusText != lastFgsStatus || stepCount != lastFgsStep || now - lastFgsUpdateMs >= 2000L) {
                            lastFgsStatus = statusText
                            lastFgsStep = stepCount
                            lastFgsUpdateMs = now
                            val elapsedSec = ((now - fgsStartMs) / 1000L).toInt().coerceAtLeast(0)
                            AgentForegroundService.startOrUpdate(
                                context = getApplication(),
                                statusText = statusText,
                                stepCount = stepCount,
                                elapsedSec = elapsedSec,
                                isNewRun = false,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                wasCancelled = true
                throw e
            } catch (e: Exception) {
                runFailed = true
                val errMsg = "请求失败: " + (e.message ?: "未知错误").take(80)
                failedReason = errMsg
                toast.value = errMsg
                if (!deletedSessions.contains(session.id)) {
                    val lastAsst = finalSession.messages.lastOrNull { it.role == "assistant" }
                    val hasPartial = lastAsst != null &&
                        (lastAsst.content.isNotBlank() || !lastAsst.thinking.isNullOrBlank() || lastAsst.toolCalls.isNotEmpty())
                    _lastRunFailure.value = AgentFailureInfo(
                        sessionId = session.id,
                        reason = errMsg,
                        hasPartialOutput = hasPartial,
                        msgId = lastAsst?.id,
                    )
                }
            } finally {
                // P0-5 / Wave 31 (#469 P1 #1)：仅当当前任务仍是活跃 runningJob 时才清理运行态，并将未消费的实时引导项插回队首
                val isCurrentRun = runningJob === myJob
                if (isCurrentRun) {
                    runningJob = null
                    setRunningSessionId(null)
                    restoreUnconsumedSteeringForSession(session.id)
                    isRunning.value = false
                    _pendingApproval.value = null
                    _retryStatus.value = null
                    if (manageFgs) {
                        AgentForegroundService.stop(getApplication())
                    }
                }
                val genClean = sessionGen[session.id] == startGen && !deletedSessions.contains(session.id)
                if (genClean) {
                    finalSession = mergeMeta(finalSession, latestSessionMeta(finalSession.id))
                    if (wasCancelled) {
                        // P1-A：用户主动停止——保留部分文本时激活「继续生成」恢复条；首 token 前停止移除空壳但仍激活「重试本轮」恢复条
                        val last = finalSession.messages.lastOrNull()
                        if (last != null && last.role == "assistant" &&
                            last.content.isBlank() && last.toolCalls.isEmpty() &&
                            last.thinking.isNullOrBlank() && last.toolResult.isNullOrBlank()
                        ) {
                            finalSession = finalSession.copy(messages = finalSession.messages.dropLast(1))
                            _lastRunFailure.value = AgentFailureInfo(
                                sessionId = finalSession.id,
                                reason = "已停止生成",
                                hasPartialOutput = false,
                                msgId = null,
                            )
                        } else {
                            val lastAsst = finalSession.messages.lastOrNull { it.role == "assistant" }
                            val hasPartial = lastAsst != null &&
                                (lastAsst.content.isNotBlank() || !lastAsst.thinking.isNullOrBlank() || lastAsst.toolCalls.isNotEmpty())
                            _lastRunFailure.value = AgentFailureInfo(
                                sessionId = finalSession.id,
                                reason = if (hasPartial) "已停止生成，可继续输出或重试本轮" else "已停止生成",
                                hasPartialOutput = hasPartial,
                                msgId = if (hasPartial) lastAsst?.id else null,
                            )
                        }
                    } else if (runFailed) {
                        // 失败场景：若有部分输出则完整保留；若为 0 token 空壳则移除空壳（底部恢复条已展示原因与重试入口）
                        val last = finalSession.messages.lastOrNull()
                        if (last != null && last.role == "assistant" &&
                            last.content.isBlank() && last.toolCalls.isEmpty() &&
                            last.thinking.isNullOrBlank() && last.toolResult.isNullOrBlank()
                        ) {
                            finalSession = finalSession.copy(messages = finalSession.messages.dropLast(1))
                        }
                    } else {
                        // 正常完成但返回空回复兜底
                        runCatching {
                            val last = finalSession.messages.lastOrNull { it.role == "assistant" }
                            if (last != null && last.content.isBlank() && last.toolCalls.isEmpty() &&
                                last.thinking.isNullOrBlank() && last.toolResult.isNullOrBlank()
                            ) {
                                val fixed = last.copy(content = EMPTY_REPLY_FALLBACK)
                                finalSession = finalSession.copy(messages = finalSession.messages.map { if (it.id == last.id) fixed else it })
                            }
                        }
                        // W4-2：后台运行完成时推送结果通知
                        if (notifyCompletion && !appInForeground.get()) {
                            val snippet = finalSession.messages
                                .lastOrNull { it.role == "assistant" && it.content.isNotBlank() }
                                ?.content
                                ?.trim()
                                ?.take(160)
                                .orEmpty()
                            AgentForegroundService.notifyCompletion(
                                context = getApplication(),
                                title = finalSession.title.ifBlank { "对话已完成" },
                                snippet = snippet.ifBlank { "点击返回查看回复" },
                            )
                        }
                    }
                    // Wave 10 / Wave 11 (#161 P1 #8)：再生版本仅挂载至非工具调用的正文助手消息；0-token 失败/取消无损恢复原回复
                    if (regenerateBackup != null) {
                        val addedMessages = if (finalSession.messages.size > baseMessageCount) {
                            finalSession.messages.subList(baseMessageCount, finalSession.messages.size)
                        } else {
                            emptyList()
                        }
                        val anyNewAssistant = addedMessages.any { it.role == "assistant" }
                        val attachTarget = addedMessages.lastOrNull {
                            it.role == "assistant" && it.toolCalls.isEmpty() && it.content.isNotBlank()
                        }
                        if (!anyNewAssistant && regenerateBackup.priorTail.isNotEmpty()) {
                            finalSession = finalSession.copy(
                                messages = finalSession.messages + regenerateBackup.priorTail,
                                contextBoundaryMsgId = regenerateBackup.priorBoundaryMsgId ?: finalSession.contextBoundaryMsgId,
                            )
                        } else if (attachTarget != null && regenerateBackup.priorVersions.isNotEmpty()) {
                            val versioned = MessageVersionHelper.attachNewVersion(
                                attachTarget,
                                regenerateBackup.priorVersions,
                            )
                            finalSession = finalSession.copy(
                                messages = finalSession.messages.map { if (it.id == attachTarget.id) versioned else it },
                            )
                        }
                    }
                    val deferredNotices = drainPendingLocalNotices(finalSession.id)
                    if (deferredNotices.isNotEmpty()) {
                        finalSession = finalSession.copy(
                            messages = finalSession.messages + deferredNotices,
                            updatedAt = System.currentTimeMillis(),
                        )
                    }
                    // W22 (#329 #3)：首轮非自定义标题会话——即时本地提炼标题 + 后台可选轻量 LLM 精炼
                    var pendingLlmTitleArgs: Triple<String, String, String>? = null
                    if (!wasCancelled && !runFailed && !finalSession.titleCustomized) {
                        val completedAssts = finalSession.messages.filter {
                            it.role == "assistant" && it.model != "local" && it.toolCalls.isEmpty() && it.content.isNotBlank()
                        }
                        if (completedAssts.size == 1) {
                            val firstUser = finalSession.messages.firstOrNull { it.role == "user" && it.content.isNotBlank() }?.content.orEmpty()
                            val firstAsst = completedAssts.first().content
                            if (firstUser.isNotBlank() && firstAsst != EMPTY_REPLY_FALLBACK) {
                                val localTitle = SmartTitleGenerator.deriveSmartLocalTitle(firstUser, firstAsst)
                                if (localTitle.isNotBlank() && localTitle != "新会话") {
                                    finalSession = finalSession.copy(title = localTitle)
                                }
                                if (latestSettings.autoGenerateTitle &&
                                    _costBudgetStatus.value.level != CostBudgetLevel.EXCEEDED &&
                                    autoTitledSessions.add(finalSession.id)
                                ) {
                                    pendingLlmTitleArgs = Triple(finalSession.id, firstUser, firstAsst)
                                }
                            }
                        }
                    }
                    if (_activeSession.value?.id == finalSession.id) {
                        _activeSession.value = finalSession
                        lastUiEmit = 0L
                    }
                    updateSessionsCache(finalSession)
                    saveSessionBg(finalSession)
                    refreshCostBudgetStatus()
                    pendingLlmTitleArgs?.let { (sid, uText, aText) ->
                        launchBackgroundAutoTitle(sid, uText, aText)
                    }
                }
                outcomeDeferred.complete(
                    AgentRunOutcome(
                        finalSession = finalSession,
                        failedReason = if (runFailed) (failedReason ?: "步骤执行失败") else null,
                        wasCancelled = wasCancelled,
                        genClean = genClean,
                    ),
                )
                // Wave 30：仅当正常完成（非用户 Stop、非失败、非工作流模式）且该会话有排队消息时，自动出队发送下一条
                if (shouldAutoDequeueNextPrompt(
                        isCurrentRun = isCurrentRun,
                        wasCancelled = wasCancelled,
                        runFailed = runFailed,
                        genClean = genClean,
                        workflowRunning = _workflowRunState.value.isRunning,
                        sessionDeleted = deletedSessions.contains(finalSession.id),
                        hasQueuedItems = !_queuedPromptsBySession.value[finalSession.id].isNullOrEmpty(),
                    )
                ) {
                    val nextSessionId = finalSession.id
                    viewModelScope.launch { dispatchNextQueuedPrompt(nextSessionId) }
                }
            }
        }
        myJob.invokeOnCompletion { cause ->
            if (!outcomeDeferred.isCompleted) {
                outcomeDeferred.complete(
                    AgentRunOutcome(
                        finalSession = session,
                        failedReason = if (cause == null || cause is CancellationException) null else (cause.message ?: "运行异常"),
                        wasCancelled = cause is CancellationException,
                        genClean = false,
                    ),
                )
            }
        }
        runningJob = myJob
        setRunningSessionId(session.id)
        isRunning.value = true
        myJob.start()
        return AgentRunHandle(job = myJob, outcome = outcomeDeferred)
    }

    fun stop() {
        val wJob = workflowJob
        workflowJob = null
        _workflowRunState.value = WorkflowRunState()
        wJob?.cancel()
        val job = runningJob
        runningJob = null
        setRunningSessionId(null)
        restoreAllUnconsumedSteering()
        job?.cancel()
        stopArena()
        _pendingApproval.value = null
        _retryStatus.value = null
        isRunning.value = false
        AgentForegroundService.stop(getApplication())
        // 会话结束：清工具会话授权（下次重新审批）
        engine.engineSessionAllows.clear()
    }

    /**
     * P0 #4：停止并等待运行中的智能体、工作流与双模型对比彻底收尾，同时递增全量会话代数并排空在途会话落盘锁，
     * 确保备份恢复（BackupSyncScreen）写入磁盘时不会与任何残留 saveSessionBg 并发竞态。
     */
    suspend fun stopAndJoin() {
        val wJob = workflowJob
        val job = runningJob
        val aJob = arenaJob
        workflowJob = null
        runningJob = null
        setRunningSessionId(null)
        restoreAllUnconsumedSteering()
        arenaJob = null
        _workflowRunState.value = WorkflowRunState()
        _pendingApproval.value = null
        _retryStatus.value = null
        isRunning.value = false
        AgentForegroundService.stop(getApplication())
        engine.engineSessionAllows.clear()
        val knownIds = buildSet {
            addAll(sessionGen.keys)
            _sessions.value.forEach { add(it.id) }
            _activeSession.value?.id?.let { add(it) }
        }
        knownIds.forEach { bumpGen(it) }
        wJob?.cancel()
        job?.cancel()
        aJob?.cancel()
        wJob?.cancelAndJoin()
        job?.cancelAndJoin()
        aJob?.cancelAndJoin()
        withContext(Dispatchers.IO) {
            val allIds = buildSet {
                addAll(knownIds)
                addAll(sessionSaveLocks.keys)
            }
            allIds.forEach { id ->
                bumpGen(id)
                saveLockFor(id).withLock { /* drain any in-flight disk save/delete */ }
            }
        }
    }

    // ============ W6-1 双模型同屏对比 ============

    fun startArenaCompare(prompt: String, slotA: ArenaSlotConfig, slotB: ArenaSlotConfig) {
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) return
        if (isRunning.value || _workflowRunState.value.isRunning) stop()
        stopArena()
        _lastRunFailure.value = null

        val session = _activeSession.value ?: ChatSession(
            id = UUID.randomUUID().toString(),
            contextOverride = if (pendingContext > 0) pendingContext else 0,
        ).also {
            if (pendingContext > 0) pendingContext = 0
            deletedSessions.remove(it.id)
            bumpGen(it.id)
            _activeSession.value = it
            updateSessionsCache(it)
            saveSessionBg(it)
        }
        viewModelScope.launch(Dispatchers.IO) { runCatching { draftRepo.clear(session.id) } }

        lateinit var myArenaJob: Job
        myArenaJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val (memText, pinnedSection) = withContext(Dispatchers.IO) {
                    val mem = if (latestSettings.autoInjectMemory) {
                        runCatching {
                            AgentEngine.loadMemoryContext(
                                File(getApplication<Application>().filesDir, "memory"),
                                AgentEngine.MAX_MEMORY_INJECT_BYTES,
                            )
                        }.getOrDefault("")
                    } else ""
                    val pinned = if (session.pinnedWorkspaceFiles.isNotEmpty()) {
                        runCatching {
                            AgentEngine.loadPinnedWorkspaceFiles(workspaceRepo.root, session.pinnedWorkspaceFiles)
                        }.getOrDefault("")
                    } else ""
                    mem to pinned
                }
                arenaRunner.compare(
                    session = session,
                    prompt = cleanPrompt,
                    slots = listOf(slotA, slotB),
                    settings = latestSettings,
                    memoryText = memText,
                    pinnedFilesSection = pinnedSection,
                    appendPromptTurn = true,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast.value = "双模型对比失败：${e.message ?: "未知错误"}"
            } finally {
                if (arenaJob === myArenaJob) {
                    arenaJob = null
                }
            }
        }
        arenaJob = myArenaJob
        myArenaJob.start()
    }

    fun stopArena() {
        val job = arenaJob
        arenaJob = null
        job?.cancel()
    }

    /** #102 P0 #2：停止在途双模型对比并立即失效旧 runId 清空面板，避免被取消的协程复活卡片 */
    fun clearArena() {
        stopArena()
        arenaRunner.clear()
    }

    fun adoptArenaSlot(index: Int, forkOther: Boolean = false) {
        val state = arenaState.value ?: return
        if (index !in state.slots.indices) return
        if (state.isRunning) stopArena()

        val chosen = state.slots[index]
        val baseSession = _activeSession.value?.takeIf { it.id == state.sessionId }
            ?: findSession(state.sessionId)
            ?: return
        val now = System.currentTimeMillis()
        val cleanPrompt = state.prompt.trim()
        val needsUserMsg = cleanPrompt.isNotEmpty() &&
            baseSession.messages.lastOrNull()?.let { it.role == "user" && it.content.trim() == cleanPrompt } != true
        val extraUser = if (needsUserMsg) {
            listOf(
                Message(
                    id = UUID.randomUUID().toString(),
                    role = "user",
                    content = cleanPrompt,
                    timestamp = now,
                ),
            )
        } else {
            emptyList()
        }
        val adoptedMsg = ModelArenaRunner.toAdoptedMessage(chosen, timestamp = now + 1)
        val nextTitle = if (baseSession.title == "新会话" && cleanPrompt.isNotEmpty()) {
            deriveAutoSessionTitle(cleanPrompt)
        } else {
            baseSession.title
        }
        val updated = baseSession.copy(
            title = nextTitle,
            providerId = chosen.providerId,
            modelId = chosen.modelId,
            messages = baseSession.messages + extraUser + adoptedMsg,
            updatedAt = now + 1,
        )
        deletedSessions.remove(updated.id)
        bumpGen(updated.id)
        if (_activeSession.value?.id == updated.id) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        saveSessionBg(updated)
        refreshCostBudgetStatus()

        val shortChosen = chosen.modelId.substringAfterLast('/')
        val otherSlot = if (forkOther && state.slots.size >= 2) {
            state.slots[if (index == 0) 1 else 0].takeIf { it.content.isNotBlank() }
        } else {
            null
        }
        if (otherSlot != null) {
            val forked = ModelArenaRunner.buildForkedSessionWithSlot(
                baseSession = baseSession.copy(title = nextTitle),
                prompt = state.prompt,
                otherSlot = otherSlot,
                nowMs = now + 2,
            )
            deletedSessions.remove(forked.id)
            bumpGen(forked.id)
            updateSessionsCache(forked)
            saveSessionBg(forked, refreshList = true)
            toast.value = "已采纳 $shortChosen，并将另一条回复保存为分支"
        } else {
            toast.value = if (forkOther) "已采纳 $shortChosen 的回复（另一槽位无有效内容，未建分支）" else "已采纳 $shortChosen 的回复"
        }
        clearArena()
    }

    /** 串行化异步落盘（按 sessionId 互斥锁防并发撕裂，校验代数与删除标记防已删会话复活；流式快照可跳过 fd.sync） */
    private fun saveSessionBg(
        s: ChatSession,
        refreshList: Boolean = false,
        syncToDisk: Boolean = true,
    ) {
        val expectedGen = sessionGen[s.id] ?: 0L
        val refreshToken = if (refreshList) sessionsRefreshGen.incrementAndGet() else 0L
        viewModelScope.launch(Dispatchers.IO) {
            saveLockFor(s.id).withLock {
                if (deletedSessions.contains(s.id)) return@withLock
                if ((sessionGen[s.id] ?: 0L) != expectedGen) return@withLock
                runCatching { sessionRepo.save(s, syncToDisk = syncToDisk) }
            }
            if (refreshList && sessionsRefreshGen.get() == refreshToken) {
                val diskList = runCatching { sessionRepo.list() }.getOrDefault(emptyList())
                applyDiskSessionsIfFresh(refreshToken, diskList)
            }
        }
    }

    fun clearActiveSession() {
        val cur = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) stop()
        clearPendingLocalNotices(cur.id)
        bumpTitleGen(cur.id)
        val cleared = cur.copy(messages = emptyList(), contextBoundaryMsgId = null, updatedAt = System.currentTimeMillis())
        bumpGen(cleared.id)
        _activeSession.value = cleared
        updateSessionsCache(cleared)
        saveSessionBg(cleared)
        refreshCostBudgetStatus()
    }

    @Volatile var pendingContext: Int = 0
    val chatScrollMap = ConcurrentHashMap<String, Int>()

    fun clearMessages() {
        val cur = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) stop()
        clearPendingLocalNotices(cur.id)
        bumpTitleGen(cur.id)
        val cleared = cur.copy(messages = emptyList(), summary = null, contextBoundaryMsgId = null, updatedAt = System.currentTimeMillis())
        bumpGen(cleared.id)
        _activeSession.value = cleared
        updateSessionsCache(cleared)
        saveSessionBg(cleared)
        refreshCostBudgetStatus()
    }

    /** P1-3 / #102 P1 #7：安全压缩（遵守分割线、按工具调用原子组切分、跳过已排除消息，写入的 summary 自动注入上下文） */
    fun compactNow() {
        val cur = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，请先停止再压缩"; return }
        stopArena()
        val res = AgentEngine.compactMessagesSafe(
            messages = cur.messages,
            keepHeadGroups = 2,
            keepTailGroups = 4,
            contextBoundaryMsgId = cur.contextBoundaryMsgId,
        )
        if (res == null) {
            toast.value = "会话太短，无需压缩"
            return
        }
        val (kept, summary) = res
        val combinedSummary = listOfNotNull(
            cur.summary?.takeIf { it.isNotBlank() },
            summary.takeIf { it.isNotBlank() },
        ).joinToString("\n\n").ifBlank { null }
        val compacted = cur.copy(
            messages = kept,
            summary = combinedSummary,
            contextBoundaryMsgId = cur.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(compacted.id)
        _activeSession.value = compacted
        updateSessionsCache(compacted)
        saveSessionBg(compacted)
        toast.value = "已安全压缩上下文并生成摘要"
    }

    fun exportSession() {
        val cur = _activeSession.value ?: return
        val md = exportSessionMarkdown(cur.id)
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val ws = BuiltinTools.workspaceRoot()
                File(ws, "session-${cur.id.take(6)}.md").writeText(md)
            }
        }
    }

    /** A2：导出指定会话为 Markdown 文本 */
    fun exportSessionMarkdown(sessionId: String): String {
        val target = findSession(sessionId) ?: return ""
        return renderSessionMarkdown(target)
    }

    private fun renderSessionMarkdown(target: ChatSession): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return buildString {
            append("# ").append(target.title.ifBlank { "会话" }).append("\n\n")
            append("> 导出时间：").append(fmt.format(Date()))
            target.modelId?.takeIf { it.isNotBlank() }?.let { append(" · 模型：").append(it) }
            append("\n\n")
            if (!target.summary.isNullOrBlank()) {
                append("## 历史摘要\n\n").append(target.summary.trim()).append("\n\n---\n\n")
            }
            target.messages.filter { it.role != "tool" && it.role != "system" }.forEach { m ->
                val speaker = if (m.role == "user") "**用户**" else "**AI**"
                append(speaker)
                if (m.timestamp > 0L) append("（").append(fmt.format(Date(m.timestamp))).append("）")
                append("：\n\n")
                if (!m.thinking.isNullOrBlank()) {
                    append("<details>\n<summary>思考过程</summary>\n\n")
                    append(m.thinking.trim()).append("\n\n</details>\n\n")
                }
                append(m.content).append("\n\n")
                if (target.contextBoundaryMsgId == m.id) {
                    append("---\n*（新上下文分割线）*\n---\n\n")
                }
            }
        }
    }

    /** A2：导出指定会话为格式化 JSON */
    fun exportSessionJson(sessionId: String): String {
        val target = findSession(sessionId) ?: return ""
        return exportJson.encodeToString(ChatSession.serializer(), target)
    }

    private fun findSession(sessionId: String): ChatSession? =
        _activeSession.value?.takeIf { it.id == sessionId }
            ?: _sessions.value.firstOrNull { it.id == sessionId }
            ?: runCatching { sessionRepo.get(sessionId) }.getOrNull()

    fun appendLocalNotice(text: String) {
        val cur = _activeSession.value ?: return
        val noticeMsg = Message(
            id = UUID.randomUUID().toString(),
            role = "assistant",
            content = text,
            model = "local",
            timestamp = System.currentTimeMillis(),
        )
        if (isSessionActivelyOwned(cur.id)) {
            // #193 P2 #9：运行中不 bumpGen 以免丢弃在途流式回复，延迟至本轮收尾时安全追加
            enqueuePendingLocalNotice(cur.id, noticeMsg)
            toast.value = "回复进行中，本地提示将在本轮结束后追加"
            return
        }
        val withNotice = cur.copy(
            messages = cur.messages + noticeMsg,
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(withNotice.id)
        _activeSession.value = withNotice
        updateSessionsCache(withNotice)
        saveSessionBg(withNotice)
    }

    fun setSessionContext(ctx: Int) {
        val cur = _activeSession.value
        if (cur == null) {
            pendingContext = ctx
            return
        }
        val updated = cur.copy(contextOverride = ctx, updatedAt = System.currentTimeMillis())
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    fun toggleSessionFlag(flag: String) {
        val cur = _activeSession.value ?: return
        val updated = when (flag) {
            "deepThink" -> cur.copy(deepThink = !cur.deepThink, updatedAt = System.currentTimeMillis())
            "webSearch" -> cur.copy(webSearch = !cur.webSearch, updatedAt = System.currentTimeMillis())
            else -> return
        }
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    fun updateSessionModel(providerId: String, modelId: String) {
        val cur = _activeSession.value ?: return
        val updated = cur.copy(providerId = providerId, modelId = modelId, updatedAt = System.currentTimeMillis())
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    /** B1：更新当前会话采样参数（temperature / topP / maxTokens）与会话级系统提示词 */
    fun updateSessionParams(
        temperature: Float? = null,
        topP: Float? = null,
        maxTokens: Int? = null,
        systemPrompt: String? = null,
        clearSystemPrompt: Boolean = false,
    ) {
        val cur = _activeSession.value ?: return
        val nextPrompt = when {
            clearSystemPrompt -> null
            systemPrompt != null -> systemPrompt.trim().ifBlank { null }
            else -> cur.systemPrompt
        }
        val updated = cur.copy(
            temperature = temperature,
            topP = topP,
            maxTokens = maxTokens?.takeIf { it > 0 },
            systemPrompt = nextPrompt,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    /** B2 / #193 P2 #9：可逆上下文分割线——插入后仅将分割线之后的消息发给 LLM，运行中不 bumpGen 经 mergeMeta 无损合入 */
    fun insertContextBoundary() {
        val cur = _activeSession.value ?: return
        val lastId = cur.messages.lastOrNull { it.role != "system" }?.id
        if (lastId == null) {
            toast.value = "当前暂无对话消息"
            return
        }
        val updated = cur.copy(contextBoundaryMsgId = lastId, updatedAt = System.currentTimeMillis())
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (!isSessionActivelyOwned(updated.id)) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
        toast.value = "已开启新上下文（上方消息不计入后续对话）"
    }

    /** B2 / #193 P2 #9：撤销上下文分割线，恢复完整历史上下文（运行中不 bumpGen 经 mergeMeta 无损合入） */
    fun clearContextBoundary() {
        val cur = _activeSession.value ?: return
        if (cur.contextBoundaryMsgId == null) return
        val updated = cur.copy(contextBoundaryMsgId = null, updatedAt = System.currentTimeMillis())
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (!isSessionActivelyOwned(updated.id)) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
        toast.value = "已撤销上下文分割线"
    }

    /** B2 / #193 P2 #9：编辑/清空会话压缩摘要（运行中不 bumpGen 经 mergeMeta 无损合入） */
    fun updateSessionSummary(summary: String?) {
        val cur = _activeSession.value ?: return
        val updated = cur.copy(summary = summary?.trim()?.ifBlank { null }, updatedAt = System.currentTimeMillis())
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (!isSessionActivelyOwned(updated.id)) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
    }

    /** S2 / W22 / W23 (#351 P1 #3)：重命名会话（标记 titleCustomized = true 并递增 titleGen 阻断在途异步改名） */
    fun renameSession(sessionId: String, newTitle: String) {
        val trimmed = newTitle.trim()
        if (trimmed.isEmpty()) return
        val target = findSession(sessionId) ?: return
        bumpTitleGen(sessionId)
        val updated = target.copy(
            title = trimmed,
            titleCustomized = true,
            updatedAt = System.currentTimeMillis(),
        )
        if (_activeSession.value?.id == sessionId) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        if (!isSessionActivelyOwned(updated.id)) {
            saveSessionBg(updated)
        }
    }

    /** W22 (#329 #3)：设置首轮回复后自动智能命名开关 */
    fun setAutoGenerateTitle(enabled: Boolean) {
        saveSettings { it.copy(autoGenerateTitle = enabled) }
    }

    /** W22 / W23 (#351 P1 #3)：一键 AI 智能重命名指定会话（titleGen 围栏防覆写中途手动改名或已清空会话） */
    fun aiRenameSession(sessionId: String) {
        val target = findSession(sessionId) ?: return
        val firstUser = target.messages.firstOrNull { it.role == "user" && it.content.isNotBlank() }?.content.orEmpty()
        val firstAsst = target.messages.firstOrNull {
            it.role == "assistant" && it.model != "local" && it.content.isNotBlank()
        }?.content.orEmpty()
        if (firstUser.isBlank() && firstAsst.isBlank()) {
            toast.value = "该对话暂无内容，无法智能命名"
            return
        }
        val expectedTitleGen = bumpTitleGen(sessionId)
        val (provider, model) = resolveTitleProviderAndModel(target)
        viewModelScope.launch {
            val llmTitle = if (provider != null && model != null) {
                SmartTitleGenerator.generateLlmTitle(
                    provider = provider,
                    model = model,
                    userText = firstUser,
                    assistantText = firstAsst,
                    globalProxyUrl = latestSettings.globalProxyUrl,
                )
            } else {
                null
            }
            val nextTitle = llmTitle ?: SmartTitleGenerator.deriveSmartLocalTitle(firstUser, firstAsst)
            if (nextTitle.isBlank() || nextTitle == "新会话") {
                toast.value = "未能提炼出有效标题"
                return@launch
            }
            if (currentTitleGen(sessionId) != expectedTitleGen || deletedSessions.contains(sessionId)) return@launch
            val latest = latestSessionMeta(sessionId) ?: findSession(sessionId) ?: return@launch
            if (latest.messages.isEmpty()) return@launch
            val updated = latest.copy(
                title = nextTitle,
                titleCustomized = true,
            )
            if (_activeSession.value?.id == sessionId) {
                _activeSession.value = updated
            }
            updateSessionsCache(updated)
            if (!isSessionActivelyOwned(updated.id)) {
                saveSessionBg(updated)
            }
            toast.value = "已重命名为「$nextTitle」"
        }
    }

    private fun resolveTitleProviderAndModel(session: ChatSession): Pair<ProviderConfig?, String?> {
        val provider = latestSettings.providers.find { it.id == session.providerId && it.enabled && it.enabledModels.isNotEmpty() }
            ?: latestSettings.providers.firstOrNull { it.enabled && it.enabledModels.isNotEmpty() }
            ?: return null to null
        val chatModels = provider.enabledModels.filter { ModelRegistry.isChatModel(it) }
        val model = session.modelId?.takeIf { chatModels.contains(it) }
            ?: chatModels.firstOrNull()
            ?: return null to null
        return provider to model
    }

    private fun launchBackgroundAutoTitle(sessionId: String, userText: String, assistantText: String) {
        val snap = latestSessionMeta(sessionId) ?: return
        val (provider, model) = resolveTitleProviderAndModel(snap)
        if (provider == null || model == null) return
        val expectedTitleGen = currentTitleGen(sessionId)
        val proxyUrl = latestSettings.globalProxyUrl
        viewModelScope.launch {
            val llmTitle = SmartTitleGenerator.generateLlmTitle(
                provider = provider,
                model = model,
                userText = userText,
                assistantText = assistantText,
                globalProxyUrl = proxyUrl,
            ) ?: return@launch
            if (currentTitleGen(sessionId) != expectedTitleGen || deletedSessions.contains(sessionId)) return@launch
            val latest = latestSessionMeta(sessionId) ?: return@launch
            if (latest.messages.isEmpty() || latest.titleCustomized || latest.title == llmTitle) return@launch
            val updated = latest.copy(title = llmTitle)
            if (_activeSession.value?.id == sessionId) {
                _activeSession.value = updated
            }
            updateSessionsCache(updated)
            if (!isSessionActivelyOwned(updated.id)) {
                saveSessionBg(updated)
            }
        }
    }

    /** S2：置顶/取消置顶会话（置顶会话自动排在抽屉顶部） */
    fun togglePinSession(sessionId: String) {
        val target = findSession(sessionId) ?: return
        val updated = target.copy(pinned = !target.pinned)
        if (_activeSession.value?.id == sessionId) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    // ============ W6-4 单消息钉选/排除与工作区固定文件（#102 P0 #1：绝不 bumpGen，流式期间经 mergeMeta 无损合入） ============

    fun togglePinMessageInContext(msgId: String) {
        val cur = _activeSession.value ?: return
        val target = cur.messages.firstOrNull { it.id == msgId } ?: return
        val nextPinned = !target.pinnedInContext
        val updated = cur.copy(
            messages = cur.messages.map { m ->
                if (m.id == msgId) {
                    m.copy(
                        pinnedInContext = nextPinned,
                        excludedFromContext = if (nextPinned) false else m.excludedFromContext,
                    )
                } else m
            },
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            saveSessionBg(updated)
        }
        toast.value = if (nextPinned) "已钉选到上下文（压缩时保留）" else "已取消钉选"
    }

    fun toggleExcludeMessageFromContext(msgId: String) {
        val cur = _activeSession.value ?: return
        val target = cur.messages.firstOrNull { it.id == msgId } ?: return
        val nextExcluded = !target.excludedFromContext
        val updated = cur.copy(
            messages = cur.messages.map { m ->
                if (m.id == msgId) {
                    m.copy(
                        excludedFromContext = nextExcluded,
                        pinnedInContext = if (nextExcluded) false else m.pinnedInContext,
                    )
                } else m
            },
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            saveSessionBg(updated)
        }
        toast.value = if (nextExcluded) "已排除出模型上下文（仅不发送，历史保留）" else "已恢复计入模型上下文"
    }

    /**
     * Wave 19 (#280 P1 #1)：整轮原子排除 / 恢复（思考、工具调用与工具结果同步标记，
     * 与 `AgentEngine.filterActiveContextMessages` 语义一致；排除时同步取消钉选；绝不 bumpGen，流式期间经 mergeMeta 无损合入）。
     */
    fun toggleExcludeMessageGroup(ids: Set<String>, targetExcluded: Boolean) {
        if (ids.isEmpty()) return
        val cur = _activeSession.value ?: return
        if (cur.messages.none { it.id in ids }) return
        val nextMessages = cur.messages.map { m ->
            if (m.id !in ids) return@map m
            val nextPinned = if (targetExcluded) false else m.pinnedInContext
            if (m.excludedFromContext == targetExcluded && m.pinnedInContext == nextPinned) m
            else m.copy(excludedFromContext = targetExcluded, pinnedInContext = nextPinned)
        }
        if (nextMessages != cur.messages) {
            val updated = cur.copy(messages = nextMessages, updatedAt = System.currentTimeMillis())
            _activeSession.value = updated
            updateSessionsCache(updated)
            if (runningSessionId != updated.id) {
                saveSessionBg(updated)
            }
        }
        toast.value = if (targetExcluded) "已将本轮排除出模型上下文（仅不发送，历史保留）" else "已恢复本轮计入模型上下文"
    }

    /**
     * Wave 30：批量排除或恢复指定消息计入模型上下文（运行中会话拒绝操作，防流式竞态）。
     */
    fun excludeMessagesFromContext(sessionId: String, messageIds: Set<String>, excluded: Boolean) {
        if (sessionId.isBlank() || messageIds.isEmpty()) return
        if (isSessionActivelyOwned(sessionId)) {
            toast.value = "当前会话正在运行，请先停止后再批量操作"
            return
        }
        val target = findSession(sessionId) ?: return
        var matched = 0
        val nextMessages = target.messages.map { m ->
            if (m.id !in messageIds) return@map m
            matched++
            val nextPinned = if (excluded) false else m.pinnedInContext
            if (m.excludedFromContext == excluded && m.pinnedInContext == nextPinned) m
            else m.copy(excludedFromContext = excluded, pinnedInContext = nextPinned)
        }
        if (matched == 0) return
        if (nextMessages != target.messages) {
            val updated = target.copy(messages = nextMessages, updatedAt = System.currentTimeMillis())
            if (_activeSession.value?.id == updated.id) {
                _activeSession.value = updated
            }
            updateSessionsCache(updated)
            saveSessionBg(updated)
        }
        toast.value = if (excluded) {
            "已将 $matched 条消息排除出模型上下文（历史保留）"
        } else {
            "已恢复 $matched 条消息计入模型上下文"
        }
    }

    /**
     * Wave 19 (#280 P1 #1)：整轮原子钉选 / 取消钉选（压缩时整轮保留；钉选时同步取消排除；绝不 bumpGen，流式期间经 mergeMeta 无损合入）。
     */
    fun togglePinMessageGroup(ids: Set<String>, targetPinned: Boolean) {
        if (ids.isEmpty()) return
        val cur = _activeSession.value ?: return
        if (cur.messages.none { it.id in ids }) return
        val nextMessages = cur.messages.map { m ->
            if (m.id !in ids) return@map m
            val nextExcluded = if (targetPinned) false else m.excludedFromContext
            if (m.pinnedInContext == targetPinned && m.excludedFromContext == nextExcluded) m
            else m.copy(pinnedInContext = targetPinned, excludedFromContext = nextExcluded)
        }
        if (nextMessages != cur.messages) {
            val updated = cur.copy(messages = nextMessages, updatedAt = System.currentTimeMillis())
            _activeSession.value = updated
            updateSessionsCache(updated)
            if (runningSessionId != updated.id) {
                saveSessionBg(updated)
            }
        }
        toast.value = if (targetPinned) "已将本轮钉选到上下文（压缩时保留）" else "已取消本轮钉选"
    }

    fun togglePinWorkspaceFile(relPath: String) {
        val cur = _activeSession.value ?: return
        val stripped = stripRepeatedDotSlash(relPath)
        if (stripped.isEmpty()) return
        val alreadyPinned = cur.pinnedWorkspaceFiles.any {
            it == stripped || it == relPath.trim() || stripRepeatedDotSlash(it) == stripped
        }
        val nextList: List<String>
        val displayRel: String
        if (alreadyPinned) {
            nextList = cur.pinnedWorkspaceFiles.filterNot {
                it == stripped || it == relPath.trim() || stripRepeatedDotSlash(it) == stripped
            }
            displayRel = stripped
        } else {
            val validated = normalizePinnedWorkspaceRelPath(stripped, workspaceRepo.root)
            if (validated == null) {
                toast.value = "无法固定该文件（路径无效、为符号链接或超出工作区）"
                return
            }
            if (cur.pinnedWorkspaceFiles.any { stripRepeatedDotSlash(it) == validated }) {
                nextList = cur.pinnedWorkspaceFiles.filterNot { stripRepeatedDotSlash(it) == validated }
                displayRel = validated
            } else {
                nextList = cur.pinnedWorkspaceFiles + validated
                displayRel = validated
            }
        }
        val updated = cur.copy(
            pinnedWorkspaceFiles = nextList,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            saveSessionBg(updated)
        }
        val nowPinned = updated.pinnedWorkspaceFiles.size > cur.pinnedWorkspaceFiles.size
        toast.value = if (nowPinned) "已固定到上下文：$displayRel" else "已取消固定：$displayRel"
    }

    /** Wave 21 (#299 #2)：从 `@知识库` 补全一键固定工作区文件到当前会话并开启 @知识库（流式期间不 bumpGen，无损合入） */
    fun pinWorkspaceFileAndEnableRag(relativePath: String) {
        val stripped = stripRepeatedDotSlash(relativePath)
        if (stripped.isEmpty()) return
        val validated = normalizePinnedWorkspaceRelPath(stripped, workspaceRepo.root)
        if (validated == null) {
            toast.value = "无法固定该文件（路径无效、为符号链接或超出工作区）"
            return
        }
        val existing = _activeSession.value
        val cur = existing ?: ChatSession(
            id = UUID.randomUUID().toString(),
            contextOverride = if (pendingContext > 0) pendingContext else 0,
        ).also {
            if (pendingContext > 0) pendingContext = 0
            explicitNewChatRequested = false
            openSessionSeq.incrementAndGet()
            deletedSessions.remove(it.id)
            bumpGen(it.id)
        }
        val alreadyPinned = cur.pinnedWorkspaceFiles.any { stripRepeatedDotSlash(it) == validated }
        val nextPinned = if (alreadyPinned) cur.pinnedWorkspaceFiles else cur.pinnedWorkspaceFiles + validated
        val updated = cur.copy(
            pinnedWorkspaceFiles = nextPinned,
            workspaceRagEnabled = true,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (!isSessionActivelyOwned(updated.id)) {
            saveSessionBg(updated, refreshList = existing == null)
        }
        if (_ragStats.value.indexedFileCount == 0 && !_ragIndexing.value) {
            rebuildWorkspaceRagIndex(force = false)
        }
        toast.value = if (alreadyPinned) {
            "「$validated」已在上下文中，已开启 @知识库"
        } else {
            "已固定「$validated」并开启 @知识库"
        }
    }

    // ============ W21 Claude Projects（项目空间） ============

    fun resolveProjectForSession(session: ChatSession?): ProjectSpace? =
        resolveProjectForFolder(latestSettings.projects, session?.folder)

    fun saveProject(project: ProjectSpace) {
        val clean = sanitizeProjectSpace(project)
        if (clean == null) {
            toast.value = "项目名称不能为空"
            return
        }
        val existingList = latestSettings.projects
        val duplicateName = existingList.firstOrNull {
            it.id != clean.id && it.name.equals(clean.name, ignoreCase = true)
        }
        if (duplicateName != null) {
            toast.value = "已存在同名项目空间「${duplicateName.name}」"
            return
        }
        val isNew = existingList.none { it.id == clean.id }
        val (nextProjects, oldNameIfRenamed) = upsertProjectInList(existingList, clean)
        latestSettings = latestSettings.copy(projects = nextProjects)
        saveSettings { s ->
            val (persisted, _) = upsertProjectInList(s.projects, clean)
            s.copy(projects = persisted)
        }
        if (oldNameIfRenamed != null && oldNameIfRenamed != clean.name) {
            // Wave 22 (#327 P1 #1)：重命名项目时严格保留历史会话原有 updatedAt，绝不打乱抽屉时间线
            val updatedSessions = _sessions.value.map { s ->
                if (s.folder.equals(oldNameIfRenamed, ignoreCase = true)) {
                    val u = s.copy(folder = clean.name)
                    if (_activeSession.value?.id == u.id) {
                        _activeSession.value = u
                    }
                    if (!isSessionActivelyOwned(u.id)) {
                        saveSessionBg(u)
                    }
                    u
                } else s
            }
            val active = _activeSession.value
            if (active != null && active.folder.equals(oldNameIfRenamed, ignoreCase = true) && updatedSessions.none { it.id == active.id }) {
                val u = active.copy(folder = clean.name)
                _activeSession.value = u
                if (!isSessionActivelyOwned(u.id)) {
                    saveSessionBg(u)
                }
                _sessions.value = sortSessions(updatedSessions + u)
            } else {
                _sessions.value = sortSessions(updatedSessions)
            }
        }
        toast.value = if (isNew) "已创建项目空间「${clean.name}」" else "已保存项目空间「${clean.name}」"
    }

    fun deleteProject(projectId: String) {
        val (nextProjects, removed) = removeProjectFromList(latestSettings.projects, projectId)
        if (removed == null) return
        latestSettings = latestSettings.copy(projects = nextProjects)
        saveSettings { s -> s.copy(projects = s.projects.filterNot { it.id == projectId }) }
        toast.value = "已删除项目空间「${removed.name}」（历史对话已保留）"
    }

    fun createSessionInProject(projectId: String) {
        val project = latestSettings.projects.firstOrNull { it.id == projectId } ?: return
        clearArena()
        _lastRunFailure.value = null
        val consumedContext = pendingContext.takeIf { it > 0 } ?: 0
        if (pendingContext > 0) pendingContext = 0
        val session = buildSessionForProject(
            project = project,
            pendingContext = consumedContext,
            nowMs = System.currentTimeMillis(),
        )
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(session.id)
        bumpGen(session.id)
        _activeSession.value = session
        updateSessionsCache(session)
        saveSessionBg(session, refreshList = true)
        if (project.workspaceRagEnabled && _ragStats.value.indexedFileCount == 0 && !_ragIndexing.value) {
            rebuildWorkspaceRagIndex(force = false)
        }
        navRequest.value = "chat"
        toast.value = "已在「${project.name}」中开启新对话"
    }

    // ============ W6-6 会话分组、标签与批量管理 ============

    fun setSessionFolderAndTags(sessionId: String, folder: String, tags: List<String>) {
        val target = findSession(sessionId) ?: return
        val cleanFolder = BatchExportHelper.normalizeFolderName(folder)
        val cleanTags = BatchExportHelper.normalizeTags(tags)
        val updated = target.copy(
            folder = cleanFolder,
            tags = cleanTags,
            updatedAt = System.currentTimeMillis(),
        )
        if (_activeSession.value?.id == sessionId) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            saveSessionBg(updated)
        }
    }

    fun batchMoveSessions(sessionIds: Set<String>, folder: String) {
        if (sessionIds.isEmpty()) return
        val cleanFolder = BatchExportHelper.normalizeFolderName(folder)
        val now = System.currentTimeMillis()
        var moved = 0
        val updatedList = _sessions.value.map { s ->
            if (s.id in sessionIds) {
                moved++
                val u = s.copy(folder = cleanFolder, updatedAt = now)
                if (_activeSession.value?.id == u.id) {
                    _activeSession.value = u
                }
                if (runningSessionId != u.id) {
                    saveSessionBg(u)
                }
                u
            } else s
        }
        val active = _activeSession.value
        if (active != null && active.id in sessionIds && updatedList.none { it.id == active.id }) {
            moved++
            val u = active.copy(folder = cleanFolder, updatedAt = now)
            _activeSession.value = u
            if (runningSessionId != u.id) {
                saveSessionBg(u)
            }
            _sessions.value = sortSessions(updatedList + u)
        } else {
            _sessions.value = sortSessions(updatedList)
        }
        if (moved > 0) {
            toast.value = if (cleanFolder.isEmpty()) "已将 $moved 个会话移出分组" else "已将 $moved 个会话移至「$cleanFolder」"
        }
    }

    fun batchDeleteSessions(sessionIds: Set<String>): List<ChatSession> {
        if (sessionIds.isEmpty()) return emptyList()
        val fromCache = _sessions.value.filter { it.id in sessionIds }
        val active = _activeSession.value?.takeIf { it.id in sessionIds && fromCache.none { c -> c.id == it.id } }
        val removed = if (active != null) fromCache + active else fromCache
        if (removed.isEmpty()) return emptyList()

        val refreshToken = sessionsRefreshGen.incrementAndGet()
        val delGens = LinkedHashMap<String, Long>(removed.size)
        removed.forEach { s ->
            deletedSessions.add(s.id)
            clearPendingLocalNotices(s.id)
            delGens[s.id] = bumpGen(s.id)
            if (runningSessionId == s.id) stop()
            if (_workflowRunState.value.sessionId == s.id) {
                stopWorkflowMacro()
            }
            if (arenaState.value?.sessionId == s.id) {
                clearArena()
            }
            if (_activeSession.value?.id == s.id) _activeSession.value = null
            if (_lastRunFailure.value?.sessionId == s.id) _lastRunFailure.value = null
        }
        _sessions.value = _sessions.value.filterNot { it.id in sessionIds }
        refreshCostBudgetStatus()

        viewModelScope.launch(Dispatchers.IO) {
            var anyDeleted = false
            delGens.forEach { (id, delGen) ->
                val actuallyDeleted = saveLockFor(id).withLock {
                    if (!deletedSessions.contains(id) || (sessionGen[id] ?: 0L) != delGen) {
                        return@withLock false
                    }
                    runCatching { sessionRepo.delete(id) }
                    runCatching { draftRepo.clear(id) }
                    true
                }
                if (actuallyDeleted) anyDeleted = true
            }
            if (anyDeleted && sessionsRefreshGen.get() == refreshToken) {
                val diskList = runCatching { sessionRepo.list() }.getOrDefault(emptyList())
                applyDiskSessionsIfFresh(refreshToken, diskList)
            }
        }
        return removed
    }

    /** #102 P1 #6：在单个 IO 协程内串行加锁落盘全部恢复会话，并以单调 refreshToken 阻断过期批量删除刷新覆写 */
    fun restoreDeletedSessions(sessions: List<ChatSession>) {
        if (sessions.isEmpty()) return
        explicitNewChatRequested = false
        val refreshToken = sessionsRefreshGen.incrementAndGet()
        openSessionSeq.incrementAndGet()
        val expectedGens = LinkedHashMap<String, Long>(sessions.size)
        sessions.forEach { s ->
            deletedSessions.remove(s.id)
            expectedGens[s.id] = bumpGen(s.id)
        }
        val restoredIds = sessions.mapTo(HashSet()) { it.id }
        _sessions.value = sortSessions(_sessions.value.filterNot { it.id in restoredIds } + sessions)
        if (_activeSession.value == null) {
            _activeSession.value = sessions.first()
        }
        viewModelScope.launch(Dispatchers.IO) {
            sessions.forEach { s ->
                val expectedGen = expectedGens[s.id] ?: return@forEach
                saveLockFor(s.id).withLock {
                    if (deletedSessions.contains(s.id)) return@withLock
                    if ((sessionGen[s.id] ?: 0L) != expectedGen) return@withLock
                    runCatching { sessionRepo.save(s) }
                }
            }
            if (sessionsRefreshGen.get() == refreshToken) {
                val diskList = runCatching { sessionRepo.list() }.getOrDefault(emptyList())
                applyDiskSessionsIfFresh(refreshToken, diskList)
            }
        }
    }

    suspend fun batchExportSessionsZip(
        sessions: List<ChatSession>,
        destZip: File,
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            BatchExportHelper.exportSessionsToZip(
                sessions = sessions,
                destZip = destZip,
                markdownOf = { s -> renderSessionMarkdown(s) },
                jsonOf = { s -> exportJson.encodeToString(ChatSession.serializer(), s) },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    fun getPreferences(): android.content.SharedPreferences =
        getApplication<Application>().getSharedPreferences("maling_stats", android.content.Context.MODE_PRIVATE)

    /** P1-3 / #102 P1 #7：手动压缩（遵守分割线、保持工具调用配对合法、跳过已排除消息，摘要同步写入 session.summary） */
    fun compactSessionNow() {
        val s = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) { toast.value = "回复进行中，请先停止再压缩"; return }
        stopArena()
        val res = AgentEngine.compactMessagesSafe(
            messages = s.messages,
            keepHeadGroups = 2,
            keepTailGroups = 6,
            contextBoundaryMsgId = s.contextBoundaryMsgId,
        )
        if (res == null) {
            toast.value = "会话太短，无需压缩"
            return
        }
        val (kept, summary) = res
        val stamped = summary.takeIf { it.isNotBlank() }?.let {
            "（前文摘要：手动压缩于 ${SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date())}）\n" +
                it.removePrefix("（前文摘要：较早对话已压缩）\n")
        }
        val combinedSummary = listOfNotNull(s.summary?.takeIf { it.isNotBlank() }, stamped)
            .joinToString("\n\n")
            .ifBlank { null }
        val compacted = s.copy(
            messages = kept,
            summary = combinedSummary,
            contextBoundaryMsgId = s.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(compacted.id)
        _activeSession.value = compacted
        updateSessionsCache(compacted)
        saveSessionBg(compacted, refreshList = true)
        toast.value = "已安全压缩：摘要将自动注入后续对话"
    }

    // 角色卡开聊（设定→system，开场白→assistant 首条）
    fun startWithCharacter(c: CharacterCard) {
        val now = System.currentTimeMillis()
        var msgs = buildList {
            val sys = buildString {
                append("你将扮演角色：").append(c.name).append("\n")
                if (c.description.isNotBlank()) append("【角色设定】\n").append(c.description).append("\n")
                if (c.personality.isNotBlank()) append("【性格】\n").append(c.personality).append("\n")
                if (c.scenario.isNotBlank()) append("【场景】\n").append(c.scenario).append("\n")
                if (c.systemPrompt.isNotBlank()) append("【系统指令】\n").append(c.systemPrompt).append("\n")
                if (c.postHistoryInstructions.isNotBlank()) append("【持续指令】\n").append(c.postHistoryInstructions).append("\n")
            }
            add(Message(id = UUID.randomUUID().toString(), role = "system", content = sys, timestamp = now))
            if (c.firstMes.isNotBlank()) {
                add(Message(id = UUID.randomUUID().toString(), role = "assistant", content = c.firstMes, timestamp = now))
            }
        }
        val book = c.characterBook
        if (book != null && book.entries.isNotEmpty()) {
            val lore = book.entries.filter { it.enabled }.joinToString("\n") { "【lore】" + it.content }
            if (lore.isNotBlank()) {
                msgs = msgs + Message(id = UUID.randomUUID().toString(), role = "system", content = lore, timestamp = now)
            }
        }
        val withChar = ChatSession(
            id = UUID.randomUUID().toString(),
            title = "角色 · " + c.name,
            messages = msgs,
            createdAt = now,
            updatedAt = now,
        )
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(withChar.id)
        bumpGen(withChar.id)
        _activeSession.value = withChar
        updateSessionsCache(withChar)
        saveSessionBg(withChar, refreshList = true)
    }

    /** 先保存新卡再删旧名，防保存失败导致角色卡丢失（P1-10） */
    fun updateCharacter(old: CharacterCard, new: CharacterCard): Boolean {
        val saved = CharacterRepo.save(new)
        if (saved && old.name != new.name) {
            CharacterRepo.delete(old.name)
        }
        return saved
    }

    fun importCharacter(jsonText: String): Boolean {
        val c = CharacterRepo.importFromJson(jsonText) ?: return false
        return CharacterRepo.save(c)
    }

    fun rewindTo(msgId: String) {
        val s = _activeSession.value ?: return
        if (isRunning.value || _workflowRunState.value.isRunning) stop()
        val idx = s.messages.indexOfFirst { it.id == msgId }
        if (idx < 0) return
        val kept = s.messages.take(idx)
        val rewound = s.copy(
            messages = kept,
            contextBoundaryMsgId = s.contextBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } },
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(rewound.id)
        _activeSession.value = rewound
        updateSessionsCache(rewound)
        saveSessionBg(rewound, refreshList = true)
    }

    fun deleteMessage(msgId: String) = deleteMessageGroup(setOf(msgId))

    /**
     * Wave 19 (#280 P1 #1)：原子删除整轮多步回复（思考 / 工具调用 / 工具结果 / 中间与最终正文）并仅落盘一次：
     * - 仅当本会话正被智能体或工作流占用时才停止运行，绝不误杀其他会话的后台任务；
     * - 若上下文分割线所在消息被删，分割线前移至其之前最近的保留消息，保持原有隐藏范围（全部被删时清空）。
     */
    fun deleteMessageGroup(ids: Set<String>) {
        if (ids.isEmpty()) return
        val cur = _activeSession.value ?: return
        if (cur.messages.none { it.id in ids }) return
        if (isSessionActivelyOwned(cur.id)) stop()
        val kept = cur.messages.filter { it.id !in ids }
        val updated = cur.copy(
            messages = kept,
            contextBoundaryMsgId = relocateBoundaryAfterDelete(cur.messages, cur.contextBoundaryMsgId, ids),
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(updated.id)
        _activeSession.value = updated
        updateSessionsCache(updated)
        saveSessionBg(updated)
    }

    /**
     * Wave 30：批量删除指定会话中的多条消息（运行中会话拒绝删除；同步维护 contextBoundaryMsgId 并仅落盘一次）。
     */
    fun deleteMessagesBatch(sessionId: String, messageIds: Set<String>) {
        if (sessionId.isBlank() || messageIds.isEmpty()) return
        if (isSessionActivelyOwned(sessionId)) {
            toast.value = "当前会话正在运行，请先停止后再批量删除"
            return
        }
        val target = findSession(sessionId) ?: return
        val removedCount = target.messages.count { it.id in messageIds }
        if (removedCount == 0) return
        val kept = target.messages.filter { it.id !in messageIds }
        val updated = target.copy(
            messages = kept,
            contextBoundaryMsgId = relocateBoundaryAfterDelete(target.messages, target.contextBoundaryMsgId, messageIds),
            updatedAt = System.currentTimeMillis(),
        )
        bumpGen(updated.id)
        if (_activeSession.value?.id == updated.id) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        saveSessionBg(updated)
        toast.value = "已删除 $removedCount 条消息"
    }

    /** P0-4 / P0 #2：删除会话前标记已删、递增代数并取消该会话上运行中的任务；锁内复验代数与删除标记防 Undo 竞态误删 */
    fun deleteSession(id: String) {
        deletedSessions.add(id)
        clearPendingLocalNotices(id)
        steeringQueues.remove(id)
        synchronized(promptQueueLock) {
            if (_queuedPromptsBySession.value.containsKey(id)) {
                _queuedPromptsBySession.value = _queuedPromptsBySession.value - id
            }
        }
        val delGen = bumpGen(id)
        val refreshToken = sessionsRefreshGen.incrementAndGet()
        if (runningSessionId == id) {
            stop()
        }
        if (_workflowRunState.value.sessionId == id) {
            stopWorkflowMacro()
        }
        if (arenaState.value?.sessionId == id) {
            clearArena()
        }
        if (_activeSession.value?.id == id) {
            _activeSession.value = null
        }
        if (_lastRunFailure.value?.sessionId == id) {
            _lastRunFailure.value = null
        }
        _sessions.value = _sessions.value.filter { it.id != id }
        refreshCostBudgetStatus()
        viewModelScope.launch(Dispatchers.IO) {
            val actuallyDeleted = saveLockFor(id).withLock {
                if (!deletedSessions.contains(id) || (sessionGen[id] ?: 0L) != delGen) {
                    return@withLock false
                }
                runCatching { sessionRepo.delete(id) }
                runCatching { draftRepo.clear(id) }
                true
            }
            if (actuallyDeleted && sessionsRefreshGen.get() == refreshToken) {
                val diskList = runCatching { sessionRepo.list() }.getOrDefault(emptyList())
                applyDiskSessionsIfFresh(refreshToken, diskList)
            }
        }
    }

    /** P0-4 / S2：支持 Snackbar Undo 撤销删除会话 */
    fun restoreDeletedSession(session: ChatSession) {
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(session.id)
        bumpGen(session.id)
        _activeSession.value = session
        updateSessionsCache(session)
        saveSessionBg(session, refreshList = true)
    }

    // ============ 审批 ============
    private suspend fun awaitApproval(req: ApprovalRequest): Boolean =
        suspendCancellableCoroutine { cont ->
            approvalWaiters[req.toolCall.id] = { granted ->
                if (cont.isActive) cont.resume(granted)
            }
            val runningSession = runningSessionId?.let { rid ->
                _sessions.value.firstOrNull { it.id == rid }
            } ?: _activeSession.value
            val providerName = latestSettings.providers.find { p -> p.id == runningSession?.providerId }?.name ?: ""
            _pendingApproval.value = req to providerName
            if (!appInForeground.get()) {
                AgentForegroundService.notifyApprovalNeeded(
                    context = getApplication(),
                    toolName = req.toolCall.name,
                    reason = req.reason,
                    toolCallId = req.toolCall.id,
                )
            }
            cont.invokeOnCancellation {
                approvalWaiters.remove(req.toolCall.id)
                if (_pendingApproval.value?.first?.toolCall?.id == req.toolCall.id) {
                    _pendingApproval.value = null
                }
                AgentForegroundService.cancelApprovalNotification(getApplication())
            }
        }

    fun respondApproval(granted: Boolean, always: Boolean = false, expectedToolCallId: String? = null) {
        val pending = _pendingApproval.value ?: return
        if (!AgentForegroundService.matchesPendingApproval(expectedToolCallId, pending.first.toolCall.id)) {
            return
        }
        AgentForegroundService.cancelApprovalNotification(getApplication())
        if (granted && always) {
            val toolName = pending.first.toolCall.name
            // 仅本会话内记住（引擎内存集合，重启/停止后失效），不永久写入 DataStore
            engine.engineSessionAllows.add(toolName)
        }
        approvalWaiters.remove(pending.first.toolCall.id)?.invoke(granted)
        _pendingApproval.value = null
    }

    // ============ 提供商与设置操作 ============
    fun upsertProvider(p: ProviderConfig) {
        deletedProviderIds.remove(p.id)
        viewModelScope.launch {
            settingsRepo.update { s ->
                val exists = s.providers.any { it.id == p.id }
                val list = if (exists) s.providers.map { if (it.id == p.id) p else it } else s.providers + p
                val fixed = if (p.isDefault) list.map { it.copy(isDefault = it.id == p.id) } else list
                s.copy(providers = fixed)
            }
        }
    }

    fun deleteProvider(id: String) {
        deletedProviderIds.add(id)
        while (true) {
            val curMap = _providerHealthMap.value
            if (id !in curMap) break
            if (_providerHealthMap.compareAndSet(curMap, curMap - id)) break
        }
        viewModelScope.launch {
            settingsRepo.update { s ->
                s.copy(
                    providers = s.providers.filter { it.id != id },
                    fallbackRoutes = s.fallbackRoutes.filterNot { it.providerId == id },
                )
            }
        }
    }

    fun setDefaultProvider(id: String) {
        viewModelScope.launch {
            settingsRepo.update { s -> s.copy(providers = s.providers.map { it.copy(isDefault = it.id == id) }) }
        }
    }

    /** S5：更新全局代理地址（经 ProxySupport 校验，支持空串清空） */
    fun updateGlobalProxy(proxyUrl: String) {
        val trimmed = proxyUrl.trim()
        val err = ProxySupport.validateProxyUrl(trimmed)
        if (err != null) {
            toast.value = err
            return
        }
        saveSettings { it.copy(globalProxyUrl = trimmed) }
        toast.value = if (trimmed.isEmpty()) "已清除全局代理" else "全局代理已保存"
    }

    /** B3：任务运行期间保持屏幕常亮开关 */
    fun updateKeepScreenOn(enabled: Boolean) {
        saveSettings { it.copy(keepScreenOnWhileRunning = enabled) }
    }

    /** A1：自动注入长期记忆开关 */
    fun updateAutoInjectMemory(enabled: Boolean) {
        saveSettings { it.copy(autoInjectMemory = enabled) }
    }

    /** S4：保存提示词模板列表 */
    fun savePromptTemplates(templates: List<PromptTemplate>) {
        saveSettings { it.copy(promptTemplates = templates) }
    }

    // ============ W8-1 工具配置方案 ============

    /** W8-1 / Wave 11 (#161 P2 #11)：切换当前会话的工具配置方案（空闲态 bumpGen 防乱序落盘；流式期间由 mergeMeta 无损合入） */
    fun setSessionToolProfile(profileId: String) {
        val cur = _activeSession.value ?: return
        val normalized = ToolsetProfileId.fromId(profileId)?.id.orEmpty()
        if (cur.toolProfile == normalized) return
        val updated = cur.copy(
            toolProfile = normalized,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
        val label = ToolsetProfileId.fromId(normalized)?.label ?: "跟随全局"
        toast.value = "当前会话工具方案：$label"
    }

    /** W8-1：一键应用全局内置工具配置方案 */
    fun applyGlobalToolProfile(profileId: String) {
        val profile = ToolsetProfiles.findById(profileId) ?: return
        saveSettings { it.copy(enabledTools = profile.tools) }
        toast.value = "全局工具方案已切换为：${profile.id.label}（${profile.toolCount} 个工具）"
    }

    // ============ W8-2 智能体预设 ============

    /** W8-2 / Wave 9 (#131 P2 #12)：使用指定智能体预设创建并切换到新会话（同步停止并清空 Arena、消费 pendingContext） */
    fun startWithAssistantPreset(preset: AssistantPreset) {
        clearArena()
        _lastRunFailure.value = null
        val consumedContext = pendingContext.takeIf { it > 0 } ?: 0
        if (pendingContext > 0) pendingContext = 0
        val session = buildSessionFromAssistantPreset(
            preset = preset,
            providers = latestSettings.providers,
            pendingContext = consumedContext,
            nowMs = System.currentTimeMillis(),
        )
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(session.id)
        bumpGen(session.id)
        _activeSession.value = session
        updateSessionsCache(session)
        saveSessionBg(session, refreshList = true)
        navRequest.value = "chat"
        toast.value = "已使用预设「${session.title}」开启新对话"
    }

    fun saveCustomAssistantPreset(preset: AssistantPreset) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { assistantPresetRepo.saveCustom(preset) }
            res.fold(
                onSuccess = { saved ->
                    _assistantPresets.value = withContext(Dispatchers.IO) { assistantPresetRepo.list() }
                    toast.value = "已保存预设「${saved.name}」"
                },
                onFailure = { e ->
                    toast.value = e.message ?: "保存预设失败"
                },
            )
        }
    }

    fun duplicateAssistantPreset(preset: AssistantPreset) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { assistantPresetRepo.duplicate(preset.id) }
            res.fold(
                onSuccess = { copy ->
                    _assistantPresets.value = withContext(Dispatchers.IO) { assistantPresetRepo.list() }
                    toast.value = "已复制为自定义预设「${copy.name}」"
                },
                onFailure = { e ->
                    toast.value = e.message ?: "复制预设失败"
                },
            )
        }
    }

    fun deleteCustomAssistantPreset(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { assistantPresetRepo.deleteCustom(id) }
            res.fold(
                onSuccess = { deleted ->
                    if (deleted) {
                        _assistantPresets.value = withContext(Dispatchers.IO) { assistantPresetRepo.list() }
                        toast.value = "已删除自定义预设"
                    }
                },
                onFailure = { e ->
                    toast.value = e.message ?: "删除预设失败"
                },
            )
        }
    }

    // ============ W8-5 语音朗读持久化偏好 ============

    fun updateTtsPrefs(rate: Float? = null, autoRead: Boolean? = null) {
        if (rate == null && autoRead == null) return
        val safeRate = rate?.let { TtsPreferencesHelper.clampRate(it) }
        saveSettings { s ->
            s.copy(
                ttsSpeechRate = safeRate ?: s.ttsSpeechRate,
                ttsAutoReadReplies = autoRead ?: s.ttsAutoReadReplies,
            )
        }
    }

    // ============ Wave 10：工作区离线知识库、会话级推理控制、线路体检/容灾与成品落盘 ============

    private fun workspaceRagIndex(): WorkspaceRagIndex = RagTools.getIndex(
        workspaceRoot = workspaceRepo.root,
        filesDir = getApplication<Application>().filesDir,
    )

    /** Wave 10 / Wave 11 (#161 P2 #11)：切换当前会话自动检索 @知识库 开关（空闲态 bumpGen 防乱序落盘；流式期间由 mergeMeta 无损合入） */
    fun setSessionWorkspaceRagEnabled(enabled: Boolean) {
        val cur = _activeSession.value ?: return
        if (cur.workspaceRagEnabled != enabled) {
            val updated = cur.copy(
                workspaceRagEnabled = enabled,
                updatedAt = System.currentTimeMillis(),
            )
            _activeSession.value = updated
            updateSessionsCache(updated)
            if (runningSessionId != updated.id) {
                bumpGen(updated.id)
                saveSessionBg(updated)
            }
        }
        if (enabled && _ragStats.value.indexedFileCount == 0 && !_ragIndexing.value) {
            rebuildWorkspaceRagIndex(force = false)
        }
    }

    /** Wave 10：在 Dispatchers.IO 重建或增量刷新离线 BM25 工作区知识库索引 */
    fun rebuildWorkspaceRagIndex(force: Boolean = true) {
        if (!_ragIndexing.compareAndSet(false, true)) return
        viewModelScope.launch {
            try {
                val stats = withContext(Dispatchers.IO) {
                    workspaceRagIndex().rebuildIndex(force = force)
                }
                _ragStats.value = stats
                toast.value = "知识库索引完成：${stats.indexedFileCount} 个文件 · ${stats.totalChunks} 个片段"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w("RAG", "rebuildWorkspaceRagIndex failed: ${e.message}", e)
                toast.value = "知识库索引失败：${e.message ?: "未知错误"}"
            } finally {
                _ragIndexing.value = false
            }
        }
    }

    /** Wave 10 / Wave 11 (#161 P1 #5)：在 Dispatchers.IO 先增量刷新索引再执行工作区知识库测试检索并刷新统计 */
    suspend fun searchWorkspaceRag(query: String, topK: Int = 6): List<RagHit> = withContext(Dispatchers.IO) {
        val clean = query.trim()
        if (clean.isEmpty()) return@withContext emptyList()
        val idx = workspaceRagIndex()
        val refreshedStats = try {
            idx.rebuildIndex(force = false)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            DebugLog.w("RAG", "searchWorkspaceRag incremental rebuild failed: ${e.message}", e)
            runCatching { idx.getStats() }.getOrDefault(_ragStats.value)
        }
        _ragStats.value = refreshedStats
        val hits = try {
            idx.search(clean, topK = topK.coerceIn(1, 20))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            DebugLog.w("RAG", "searchWorkspaceRag failed: ${e.message}", e)
            emptyList()
        }
        val afterStats = try {
            idx.getStats()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            _ragStats.value
        }
        _ragStats.value = afterStats
        hits
    }

    /** Wave 10 / Wave 11 (#161 P2 #11)：设置当前会话推理强度覆盖（null=跟随全局；非空时自动关闭旧 deepThink；空闲态 bumpGen 防乱序落盘） */
    fun setSessionReasoningEffort(effortOverride: String?) {
        val cur = _activeSession.value ?: return
        val normalized = effortOverride?.let { normalizeReasoningEffortLevel(it).ifBlank { null } }
        val nextDeepThink = if (normalized != null) false else cur.deepThink
        if (cur.reasoningEffortOverride == normalized && cur.deepThink == nextDeepThink) return
        val updated = cur.copy(
            reasoningEffortOverride = normalized,
            deepThink = nextDeepThink,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
    }

    /** Wave 10 / Wave 11 (#161 P2 #11)：设置当前会话思考预算覆盖（1024..64000，null=自动默认；空闲态 bumpGen 防乱序落盘） */
    fun setSessionThinkingBudget(budgetOverride: Int?) {
        val cur = _activeSession.value ?: return
        val clamped = budgetOverride?.coerceIn(1024, 64_000)
        if (cur.thinkingBudgetOverride == clamped) return
        val updated = cur.copy(
            thinkingBudgetOverride = clamped,
            updatedAt = System.currentTimeMillis(),
        )
        _activeSession.value = updated
        updateSessionsCache(updated)
        if (runningSessionId != updated.id) {
            bumpGen(updated.id)
            saveSessionBg(updated)
        }
    }

    private fun liveProviderIds(): Set<String> {
        val ids = latestSettings.providers.mapTo(HashSet()) { it.id }
        ids.removeAll(deletedProviderIds)
        return ids
    }

    /** Wave 10 / Wave 11 (#162 P1 #6)：批量并行巡检全部 API 提供商健康状态与延迟（仅合并存活提供商，绝不复活已删项或覆盖并发单测结果） */
    fun checkAllProvidersHealth() {
        if (!_providerHealthChecking.compareAndSet(false, true)) return
        val providers = latestSettings.providers.filterNot { it.id in deletedProviderIds }
        val proxyUrl = latestSettings.globalProxyUrl
        if (providers.isEmpty()) {
            _providerHealthChecking.value = false
            toast.value = "暂无已配置的 API 提供商"
            return
        }
        viewModelScope.launch {
            try {
                val results = withContext(Dispatchers.IO) {
                    ProviderHealthChecker.checkAll(providers, globalProxyUrl = proxyUrl)
                }
                val liveIds = liveProviderIds()
                val liveResults = results.filterKeys { it in liveIds }
                while (true) {
                    val curMap = _providerHealthMap.value
                    val merged = (curMap + liveResults).filterKeys { it in liveIds }
                    if (_providerHealthMap.compareAndSet(curMap, merged)) break
                }
                val ok = liveResults.values.count {
                    it.status == ProviderHealthStatus.OK || it.status == ProviderHealthStatus.SLOW
                }
                val err = liveResults.values.count {
                    it.status == ProviderHealthStatus.AUTH_ERROR || it.status == ProviderHealthStatus.UNREACHABLE
                }
                toast.value = "体检完成：$ok 可用 · $err 异常"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w("Health", "checkAllProvidersHealth failed: ${e.message}", e)
                toast.value = "体检失败：${e.message ?: "未知错误"}"
            } finally {
                _providerHealthChecking.value = false
            }
        }
    }

    /** Wave 10 / Wave 11 (#162 P1 #6)：单点探测指定 API 提供商健康状态与延迟（按 providerId 并发去重并严格过滤已删项） */
    fun checkSingleProviderHealth(providerId: String) {
        if (providerId in deletedProviderIds) return
        val provider = latestSettings.providers.firstOrNull { it.id == providerId } ?: return
        while (true) {
            val cur = _checkingProviderIds.value
            if (providerId in cur) return
            if (_checkingProviderIds.compareAndSet(cur, cur + providerId)) break
        }
        val proxyUrl = latestSettings.globalProxyUrl
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    ProviderHealthChecker.checkSingle(provider, globalProxyUrl = proxyUrl)
                }
                val liveIds = liveProviderIds()
                while (true) {
                    val curMap = _providerHealthMap.value
                    val nextMap = if (provider.id in liveIds) {
                        (curMap + (provider.id to result)).filterKeys { it in liveIds }
                    } else {
                        curMap.filterKeys { it in liveIds }
                    }
                    if (_providerHealthMap.compareAndSet(curMap, nextMap)) break
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.w("Health", "checkSingleProviderHealth failed id=$providerId: ${e.message}", e)
            } finally {
                while (true) {
                    val cur = _checkingProviderIds.value
                    if (providerId !in cur) break
                    if (_checkingProviderIds.compareAndSet(cur, cur - providerId)) break
                }
            }
        }
    }

    /** Wave 10：保存零 Token 自动容灾备用线路链 */
    fun updateFallbackRoutes(routes: List<FallbackRoute>) {
        val cleaned = routes
            .map { FallbackRoute(it.providerId.trim(), it.modelId.trim()) }
            .filter { it.providerId.isNotEmpty() && it.modelId.isNotEmpty() }
            .distinct()
        saveSettings { it.copy(fallbackRoutes = cleaned) }
        toast.value = "已保存 ${cleaned.size} 条备用线路"
    }

    /** Wave 10 / Wave 11 (#162 P1 #9)：将 Artifact Studio 成品安全落盘到工作区 `artifacts/<name>`（Mutex 串行防连点同名覆写、防穿越、自动去重） */
    fun saveArtifactToWorkspace(artifact: ChatArtifact, fileName: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                artifactSaveMutex.withLock {
                    runCatching {
                        val safeName = sanitizeArtifactLeafName(fileName, artifact)
                        val artifactsDir = File(workspaceRepo.root.canonicalFile, "artifacts").apply { mkdirs() }
                        val uniqueName = resolveUniqueArtifactFileName(artifactsDir, safeName)
                        val relPath = "artifacts/$uniqueName"
                        workspaceRepo.writeTextFile(relPath, artifact.content).getOrThrow()
                        relPath
                    }
                }
            }
            res.fold(
                onSuccess = { relPath ->
                    toast.value = "已保存到工作区：$relPath"
                },
                onFailure = { e ->
                    toast.value = "保存成品失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    /**
     * Wave 20 (#301 共享契约)：将文本 / CSV 文件安全落盘到工作区（遵循 `WorkspaceConfig.dir`），
     * 严格拒绝目录穿越、绝对路径与空字符，Mutex 串行防并发重名覆盖，返回保存后的相对路径。
     */
    suspend fun saveWorkspaceTextFile(fileName: String, content: String): Result<String> =
        withContext(Dispatchers.IO) {
            artifactSaveMutex.withLock {
                try {
                    val raw = fileName.trim()
                    val normalized = raw.replace('\\', '/')
                    if (normalized.isEmpty() || normalized.contains('\u0000') || normalized.startsWith('/')) {
                        return@withLock Result.failure(IllegalArgumentException("非法文件名：不能为空或绝对路径"))
                    }
                    val segments = normalized.split('/')
                    if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
                        return@withLock Result.failure(IllegalArgumentException("非法路径：不允许包含目录穿越"))
                    }
                    val dirSegments = segments.dropLast(1).map { sanitizeWorkspaceLeafName(it, fallback = "exports") }
                    val leafName = sanitizeWorkspaceLeafName(segments.last(), fallback = "export.txt")
                    val rootCanon = workspaceRepo.root.canonicalFile.apply { mkdirs() }
                    val targetDir = dirSegments.fold(rootCanon) { acc, seg -> File(acc, seg) }.apply { mkdirs() }
                    val targetDirCanon = targetDir.canonicalFile
                    if (targetDirCanon != rootCanon && !targetDirCanon.path.startsWith(rootCanon.path + File.separator)) {
                        return@withLock Result.failure(SecurityException("目标路径超出工作区边界"))
                    }
                    val uniqueName = resolveUniqueArtifactFileName(targetDirCanon, leafName)
                    val relPath = (dirSegments + uniqueName).joinToString("/")
                    workspaceRepo.writeTextFile(relPath, content).getOrThrow()
                    Result.success(relPath)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
        }

    /** Wave 16 (#239 P1 #2)：挂起版代码片段落盘（返回 `Result<relPath>`，不发全局 toast，供 `CodeFullscreenDialog` 本地 Snackbar 展示） */
    suspend fun saveCodeSnippetToWorkspaceSuspend(fileName: String, content: String): Result<String> =
        withContext(Dispatchers.IO) {
            artifactSaveMutex.withLock {
                try {
                    val safeName = sanitizeWorkspaceLeafName(fileName, fallback = "snippet.txt")
                    val snippetsDir = File(workspaceRepo.root.canonicalFile, "snippets").apply { mkdirs() }
                    val uniqueName = resolveUniqueArtifactFileName(snippetsDir, safeName)
                    val relPath = "snippets/$uniqueName"
                    workspaceRepo.writeTextFile(relPath, content).getOrThrow()
                    Result.success(relPath)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Result.failure(e)
                }
            }
        }

    /** Wave 15：将代码全屏阅读器中的代码片段安全落盘到工作区 `snippets/<name>`（Mutex 串行防连点同名覆写、防穿越、自动去重） */
    fun saveCodeSnippetToWorkspace(fileName: String, content: String) {
        viewModelScope.launch {
            saveCodeSnippetToWorkspaceSuspend(fileName, content).fold(
                onSuccess = { relPath ->
                    toast.value = "已保存到工作区：$relPath"
                },
                onFailure = { e ->
                    toast.value = "保存代码片段失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    private fun sanitizeWorkspaceLeafName(rawName: String, fallback: String): String {
        val leaf = rawName
            .replace('\\', '/')
            .substringAfterLast('/')
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .replace(Regex("[:*?\"<>|]"), "_")
            .replace("..", "_")
            .trim()
            .trimStart('.')
            .take(80)
        return if (leaf.isEmpty() || leaf == "." || leaf == "..") fallback else leaf
    }

    private fun sanitizeArtifactLeafName(rawName: String, artifact: ChatArtifact): String =
        sanitizeWorkspaceLeafName(rawName, fallback = ArtifactExtractor.suggestedFileName(artifact))

    private fun resolveUniqueArtifactFileName(dir: File, baseName: String): String {
        if (!File(dir, baseName).exists()) return baseName
        val dot = baseName.lastIndexOf('.')
        val stem = if (dot > 0) baseName.substring(0, dot) else baseName
        val ext = if (dot > 0) baseName.substring(dot) else ""
        var n = 2
        while (n < 10_000) {
            val candidate = "${stem}_$n$ext"
            if (!File(dir, candidate).exists()) return candidate
            n++
        }
        return "${stem}_${System.currentTimeMillis()}$ext"
    }

    // ============ W12-1 多步智能体工作流宏 ============

    fun saveCustomWorkflowMacro(macro: WorkflowMacro) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { workflowMacroRepo.saveCustom(macro) }
            res.fold(
                onSuccess = { saved ->
                    _workflowMacros.value = withContext(Dispatchers.IO) {
                        runCatching { workflowMacroRepo.loadAll() }.getOrDefault(WorkflowMacroRepo.BUILTIN_MACROS)
                    }
                    toast.value = "已保存工作流：${saved.name}"
                },
                onFailure = { e ->
                    toast.value = e.message ?: "保存工作流失败"
                },
            )
        }
    }

    fun duplicateWorkflowMacro(macro: WorkflowMacro) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { workflowMacroRepo.duplicate(macro) }
            res.fold(
                onSuccess = {
                    _workflowMacros.value = withContext(Dispatchers.IO) {
                        runCatching { workflowMacroRepo.loadAll() }.getOrDefault(WorkflowMacroRepo.BUILTIN_MACROS)
                    }
                    toast.value = "已复制为自定义工作流"
                },
                onFailure = { e ->
                    toast.value = e.message ?: "复制工作流失败"
                },
            )
        }
    }

    fun deleteCustomWorkflowMacro(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) { workflowMacroRepo.deleteCustom(id) }
            res.fold(
                onSuccess = { deleted ->
                    if (deleted) {
                        _workflowMacros.value = withContext(Dispatchers.IO) {
                            runCatching { workflowMacroRepo.loadAll() }.getOrDefault(WorkflowMacroRepo.BUILTIN_MACROS)
                        }
                        toast.value = "已删除工作流"
                    }
                },
                onFailure = { e ->
                    toast.value = e.message ?: "删除工作流失败"
                },
            )
        }
    }

    /**
     * W12-1 / Wave 13 (#193 P0 #2, P1 #3, P1 #4, P2 #9)：
     * 在当前空会话或新建会话中按顺序自动执行多步工作流宏：
     * - 严格预检提供商非空启用模型与聊天模型能力，失败绝不留孤儿会话；
     * - 全程维持单个连续前台保活服务（Android 16 后台不中断），仅在全部结束/失败/停止时停服并推单次完成通知；
     * - 通过 per-run `AgentRunHandle.outcome` 直接获取本步权威 `finalSession` 与失败原因，彻底免疫切会话与异步磁盘刷新竞态。
     */
    fun runWorkflowMacro(macro: WorkflowMacro, userValues: Map<String, String>) {
        if (isRunning.value || arenaState.value?.isRunning == true || _workflowRunState.value.isRunning) {
            toast.value = "当前有任务正在执行，请等待完成或先停止"
            return
        }
        if (macro.steps.isEmpty()) {
            toast.value = "该工作流没有可执行步骤"
            return
        }
        val active = _activeSession.value
        val reusableSession = active?.takeIf { it.messages.isEmpty() }
        val explicitModelId = reusableSession?.modelId?.takeIf { it.isNotBlank() }
        if (explicitModelId != null && !ModelRegistry.isChatModel(explicitModelId)) {
            toast.value = "当前模型（$explicitModelId）为非聊天模型，请切换聊天模型后再运行工作流"
            return
        }
        val sessionProvider = reusableSession?.providerId?.let { pid ->
            latestSettings.providers.find { it.id == pid && it.enabled }
        }
        val targetProvider = sessionProvider
            ?: latestSettings.providers.firstOrNull { it.enabled && it.enabledModels.isNotEmpty() }
        if (targetProvider == null || targetProvider.enabledModels.isEmpty()) {
            toast.value = "未配置可用 API 提供商，请先到「提供商」页添加并启用模型"
            return
        }
        val chatModels = targetProvider.enabledModels.filter { ModelRegistry.isChatModel(it) }
        if (chatModels.isEmpty()) {
            toast.value = "当前提供商（${targetProvider.name.ifBlank { targetProvider.id }}）没有可用的聊天模型，请先启用聊天模型后再运行工作流"
            return
        }

        clearArena()
        _lastRunFailure.value = null
        val cleanProfile = ToolsetProfileId.fromId(macro.toolProfile)?.id.orEmpty()
        val cleanTitle = macro.name.trim().ifBlank { "多步工作流" }
        val now = System.currentTimeMillis()
        val targetSession = if (reusableSession != null) {
            reusableSession.copy(
                title = if (reusableSession.title == "新会话" || reusableSession.title.isBlank()) cleanTitle else reusableSession.title,
                toolProfile = if (cleanProfile.isNotEmpty()) cleanProfile else reusableSession.toolProfile,
                updatedAt = now,
            )
        } else {
            val consumedContext = pendingContext.takeIf { it > 0 } ?: 0
            if (pendingContext > 0) pendingContext = 0
            ChatSession(
                id = UUID.randomUUID().toString(),
                title = cleanTitle,
                createdAt = now,
                updatedAt = now,
                contextOverride = consumedContext,
                toolProfile = cleanProfile,
            )
        }
        explicitNewChatRequested = false
        openSessionSeq.incrementAndGet()
        deletedSessions.remove(targetSession.id)
        bumpGen(targetSession.id)
        _activeSession.value = targetSession
        updateSessionsCache(targetSession)
        saveSessionBg(targetSession, refreshList = reusableSession == null)
        navRequest.value = "chat"

        val sessionId = targetSession.id
        val totalSteps = macro.steps.size
        val workflowStartMs = System.currentTimeMillis()
        lateinit var myWorkflowJob: Job
        myWorkflowJob = viewModelScope.launch(start = CoroutineStart.LAZY) {
            var currentWorkflowSession = targetSession
            var workflowStartedFgs = false
            try {
                val firstTitle = macro.steps.first().title.ifBlank { "步骤 1" }
                AgentForegroundService.startOrUpdate(
                    context = getApplication(),
                    statusText = "工作流 [1/$totalSteps] $firstTitle",
                    stepCount = 1,
                    elapsedSec = 0,
                    isNewRun = true,
                )
                workflowStartedFgs = true

                val res = WorkflowMacroRunner.runSequential(
                    sessionId = sessionId,
                    macro = macro,
                    userValues = userValues,
                    onState = { state ->
                        if (workflowJob === myWorkflowJob) {
                            _workflowRunState.value = state
                        }
                    },
                ) { stepIdx, step, renderedPrompt ->
                    val stepTitle = step.title.ifBlank { "步骤 ${stepIdx + 1}" }
                    val stepPrefix = "工作流 [${stepIdx + 1}/$totalSteps] $stepTitle"
                    val elapsedSec = ((System.currentTimeMillis() - workflowStartMs) / 1000L).toInt().coerceAtLeast(0)
                    AgentForegroundService.startOrUpdate(
                        context = getApplication(),
                        statusText = stepPrefix,
                        stepCount = stepIdx + 1,
                        elapsedSec = elapsedSec,
                        isNewRun = false,
                    )
                    val (postStepSession, stepOutput) = executeWorkflowStep(
                        currentSession = currentWorkflowSession,
                        renderedPrompt = renderedPrompt,
                        fgsStatusPrefix = stepPrefix,
                        fgsStepNumber = stepIdx + 1,
                        workflowStartMs = workflowStartMs,
                    )
                    currentWorkflowSession = postStepSession
                    stepOutput
                }
                res.fold(
                    onSuccess = { outputs ->
                        if (workflowJob === myWorkflowJob) {
                            _workflowRunState.value = WorkflowRunState()
                            toast.value = "工作流「$cleanTitle」已完成（$totalSteps 步）"
                            if (!appInForeground.get()) {
                                val snippet = outputs.lastOrNull { it.isNotBlank() }
                                    ?.trim()
                                    ?.take(160)
                                    .orEmpty()
                                AgentForegroundService.notifyCompletion(
                                    context = getApplication(),
                                    title = "工作流已完成：$cleanTitle",
                                    snippet = snippet.ifBlank { "共完成 $totalSteps 个步骤，点击返回查看结果" },
                                )
                            }
                        }
                    },
                    onFailure = { e ->
                        if (e is CancellationException) throw e
                        if (workflowJob === myWorkflowJob) {
                            val errText = e.message ?: "步骤执行失败"
                            toast.value = "工作流中断：$errText"
                            if (!appInForeground.get()) {
                                AgentForegroundService.notifyCompletion(
                                    context = getApplication(),
                                    title = "工作流已中断：$cleanTitle",
                                    snippet = errText.take(160),
                                )
                            }
                        }
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } finally {
                if (runningSessionId != sessionId && !deletedSessions.contains(sessionId)) {
                    val trailingNotices = drainPendingLocalNotices(sessionId)
                    if (trailingNotices.isNotEmpty()) {
                        val base = mergeMeta(currentWorkflowSession, latestSessionMeta(sessionId))
                        val flushed = base.copy(
                            messages = base.messages + trailingNotices,
                            updatedAt = System.currentTimeMillis(),
                        )
                        bumpGen(flushed.id)
                        if (_activeSession.value?.id == sessionId) {
                            _activeSession.value = flushed
                        }
                        updateSessionsCache(flushed)
                        saveSessionBg(flushed)
                    }
                }
                if (workflowJob === myWorkflowJob) {
                    workflowJob = null
                    if (workflowStartedFgs) {
                        AgentForegroundService.stop(getApplication())
                    }
                }
            }
        }
        workflowJob = myWorkflowJob
        _workflowRunState.value = WorkflowRunState(
            sessionId = sessionId,
            macroId = macro.id,
            macroName = macro.name,
            currentStepIndex = 0,
            totalSteps = totalSteps,
            stepTitle = macro.steps.first().title,
            isRunning = true,
            error = null,
        )
        myWorkflowJob.start()
    }

    private suspend fun executeWorkflowStep(
        currentSession: ChatSession,
        renderedPrompt: String,
        fgsStatusPrefix: String,
        fgsStepNumber: Int,
        workflowStartMs: Long,
    ): Pair<ChatSession, String> {
        val sessionId = currentSession.id
        currentCoroutineContext().ensureActive()
        if (deletedSessions.contains(sessionId)) {
            throw CancellationException("会话已删除")
        }
        val cleanPrompt = renderedPrompt.trim()
        if (cleanPrompt.isEmpty()) {
            throw IllegalStateException("步骤提示词为空")
        }
        val latestSession = mergeMeta(currentSession, latestSessionMeta(sessionId))
        val userMsg = Message(
            id = UUID.randomUUID().toString(),
            role = "user",
            content = cleanPrompt,
            timestamp = System.currentTimeMillis(),
        )
        val baseMessageCount = latestSession.messages.size + 1
        val updated = latestSession.copy(
            messages = latestSession.messages + userMsg,
            updatedAt = System.currentTimeMillis(),
        )
        deletedSessions.remove(updated.id)
        _lastRunFailure.value = null
        bumpGen(updated.id)
        if (_activeSession.value?.id == updated.id) {
            _activeSession.value = updated
        }
        updateSessionsCache(updated)
        saveSessionBg(updated)

        val handle = startAgent(
            session = updated,
            expandMentionsForMsgId = if (cleanPrompt.contains('@')) userMsg.id else null,
            manageFgs = false,
            notifyCompletion = false,
            fgsStatusPrefix = fgsStatusPrefix,
            fgsStepOverride = fgsStepNumber,
            fgsStartMsOverride = workflowStartMs,
        )
        val outcome = try {
            handle.outcome.await()
        } catch (e: CancellationException) {
            handle.job.cancel()
            throw e
        }
        currentCoroutineContext().ensureActive()
        if (outcome.wasCancelled || handle.job.isCancelled || deletedSessions.contains(sessionId)) {
            throw CancellationException("工作流已停止")
        }
        if (!outcome.genClean) {
            throw CancellationException("工作流会话已被外部重置")
        }
        if (outcome.failedReason != null) {
            throw IllegalStateException(outcome.failedReason.ifBlank { "步骤执行失败" })
        }
        val afterSession = outcome.finalSession
        val addedMessages = if (afterSession.messages.size > baseMessageCount) {
            afterSession.messages.subList(baseMessageCount, afterSession.messages.size)
        } else {
            emptyList()
        }
        val lastNonToolAssistant = addedMessages.lastOrNull {
            it.role == "assistant" && it.model != "local" && it.toolCalls.isEmpty()
        }
        val finalContent = if (lastNonToolAssistant != null) {
            lastNonToolAssistant.content.trim()
        } else {
            addedMessages.lastOrNull {
                it.role == "assistant" && it.model != "local" && it.content.isNotBlank()
            }?.content?.trim().orEmpty()
        }
        if (finalContent.isEmpty() || finalContent == EMPTY_REPLY_FALLBACK) {
            throw IllegalStateException("模型未返回有效文本输出，已中止后续步骤")
        }
        return afterSession to finalContent
    }

    fun stopWorkflowMacro() {
        val prevState = _workflowRunState.value
        val wJob = workflowJob
        workflowJob = null
        _workflowRunState.value = WorkflowRunState()
        wJob?.cancel()
        if (prevState.isRunning || wJob != null) {
            if (runningJob != null || isRunning.value) {
                stop()
            } else {
                AgentForegroundService.stop(getApplication())
                engine.engineSessionAllows.clear()
            }
        }
    }

    fun dismissWorkflowRunError() {
        if (!_workflowRunState.value.isRunning) {
            _workflowRunState.value = WorkflowRunState()
        }
    }

    // ============ W15 精选消息收藏夹与智能费用预算守护 ============

    fun toggleBookmark(session: ChatSession, msg: Message) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                bookmarkMutex.withLock {
                    runCatching {
                        val (added, updated) = bookmarkRepo.toggle(
                            sessionId = session.id,
                            sessionTitle = session.title,
                            messageId = msg.id,
                            role = msg.role,
                            model = msg.model?.takeIf { it.isNotBlank() } ?: session.modelId.orEmpty(),
                            content = msg.content,
                        )
                        bookmarkGen.incrementAndGet()
                        _bookmarks.value = updated
                        added
                    }
                }
            }
            res.fold(
                onSuccess = { added ->
                    toast.value = if (added) "已加入收藏夹" else "已取消收藏"
                },
                onFailure = { e ->
                    toast.value = "收藏操作失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    fun updateBookmarkMeta(id: String, note: String, tags: List<String>) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                bookmarkMutex.withLock {
                    runCatching {
                        val updated = bookmarkRepo.updateMeta(id, note, tags)
                        bookmarkGen.incrementAndGet()
                        _bookmarks.value = updated
                    }
                }
            }
            res.fold(
                onSuccess = {
                    toast.value = "已更新收藏备注"
                },
                onFailure = { e ->
                    toast.value = "更新收藏失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    fun removeBookmark(id: String) {
        viewModelScope.launch {
            val res = withContext(Dispatchers.IO) {
                bookmarkMutex.withLock {
                    runCatching {
                        val updated = bookmarkRepo.remove(id)
                        bookmarkGen.incrementAndGet()
                        _bookmarks.value = updated
                    }
                }
            }
            res.fold(
                onSuccess = {
                    toast.value = "已移除收藏"
                },
                onFailure = { e ->
                    toast.value = "移除收藏失败：${e.message ?: "未知错误"}"
                },
            )
        }
    }

    fun openBookmarkedMessage(sessionId: String, messageId: String) {
        val sid = sessionId.trim()
        val mid = messageId.trim()
        if (sid.isEmpty() || deletedSessions.contains(sid)) {
            toast.value = "原对话已删除，内容仍保留在收藏夹中"
            return
        }
        val inMemory = _activeSession.value?.takeIf { it.id == sid }
            ?: _sessions.value.firstOrNull { it.id == sid }
        if (inMemory != null) {
            if (mid.isNotEmpty() && inMemory.messages.any { it.id == mid }) {
                pendingScrollTarget.value = sid to mid
            } else if (mid.isNotEmpty()) {
                toast.value = "已打开原对话（该消息已被删除或编辑，内容仍保留在收藏夹中）"
            }
            if (_activeSession.value?.id != sid) {
                openSession(sid)
            }
            navRequest.value = "chat"
            return
        }
        val reqSeq = openSessionSeq.incrementAndGet()
        viewModelScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                runCatching { sessionRepo.get(sid) }.getOrNull()
            }
            if (openSessionSeq.get() != reqSeq) return@launch
            if (loaded == null || deletedSessions.contains(sid)) {
                toast.value = "原对话已删除，内容仍保留在收藏夹中"
                return@launch
            }
            explicitNewChatRequested = false
            if (_lastRunFailure.value?.sessionId != sid) {
                _lastRunFailure.value = null
            }
            if (mid.isNotEmpty() && loaded.messages.any { it.id == mid }) {
                pendingScrollTarget.value = sid to mid
            } else if (mid.isNotEmpty()) {
                toast.value = "已打开原对话（该消息已被删除或编辑，内容仍保留在收藏夹中）"
            }
            _activeSession.value = loaded
            updateSessionsCache(loaded)
            navRequest.value = "chat"
        }
    }

    fun updateCostBudgets(dailyUsd: Double, monthlyUsd: Double) {
        val d = sanitizeBudgetValue(dailyUsd)
        val m = sanitizeBudgetValue(monthlyUsd)
        latestSettings = latestSettings.copy(dailyBudgetUsd = d, monthlyBudgetUsd = m)
        saveSettings { it.copy(dailyBudgetUsd = d, monthlyBudgetUsd = m) }
        refreshCostBudgetStatus(dailyLimit = d, monthlyLimit = m)
        toast.value = if (d <= 0.0 && m <= 0.0) "已关闭费用预算预警" else "费用预算已更新"
    }

    private fun sanitizeBudgetValue(raw: Double): Double {
        if (!raw.isFinite() || raw <= 0.0) return 0.0
        val clamped = raw.coerceAtMost(CostBudgetEvaluator.MAX_BUDGET_USD)
        return CostBudgetEvaluator.sanitizeBudgetUsd(clamped.toString()) ?: 0.0
    }

    private fun refreshCostBudgetStatus(
        preloadedSessions: List<ChatSession>? = null,
        dailyLimit: Double = latestSettings.dailyBudgetUsd,
        monthlyLimit: Double = latestSettings.monthlyBudgetUsd,
    ) {
        val safeDaily = sanitizeBudgetValue(dailyLimit)
        val safeMonthly = sanitizeBudgetValue(monthlyLimit)
        val gen = costBudgetEvalGen.incrementAndGet()
        if (safeDaily <= 0.0 && safeMonthly <= 0.0) {
            _costBudgetStatus.value = OFF_COST_BUDGET_STATUS
            return
        }
        val liveSnapshot = buildMap<String, ChatSession> {
            _sessions.value.forEach { if (!deletedSessions.contains(it.id)) put(it.id, it) }
            _activeSession.value?.let { if (!deletedSessions.contains(it.id)) put(it.id, it) }
        }
        // Wave 16 (#238 P1 #3)：首屏会话加载完成后走纯内存 Dispatchers.Default 快速通道，每轮对话零磁盘复扫
        if (preloadedSessions == null && initialSessionsLoaded.get()) {
            val inMemorySessions = liveSnapshot.values.toList()
            viewModelScope.launch(Dispatchers.Default) {
                val status = runCatching {
                    CostBudgetEvaluator.evaluate(
                        sessions = inMemorySessions,
                        dailyLimitUsd = safeDaily,
                        monthlyLimitUsd = safeMonthly,
                    )
                }.getOrDefault(OFF_COST_BUDGET_STATUS)
                if (costBudgetEvalGen.get() == gen) {
                    _costBudgetStatus.value = status
                }
            }
            return
        }
        val dispatcher = if (preloadedSessions != null) Dispatchers.Default else Dispatchers.IO
        viewModelScope.launch(dispatcher) {
            val baseList = preloadedSessions
                ?: runCatching { sessionRepo.list() }.getOrDefault(emptyList())
            val mergedById = LinkedHashMap<String, ChatSession>(baseList.size + liveSnapshot.size)
            baseList.forEach { s ->
                if (!deletedSessions.contains(s.id)) mergedById[s.id] = s
            }
            liveSnapshot.forEach { (id, live) ->
                val existing = mergedById[id]
                if (existing == null || live.updatedAt >= existing.updatedAt) {
                    mergedById[id] = live
                }
            }
            val status = runCatching {
                CostBudgetEvaluator.evaluate(
                    sessions = mergedById.values.toList(),
                    dailyLimitUsd = safeDaily,
                    monthlyLimitUsd = safeMonthly,
                )
            }.getOrDefault(OFF_COST_BUDGET_STATUS)
            if (costBudgetEvalGen.get() == gen) {
                _costBudgetStatus.value = status
            }
        }
    }

    fun saveSettings(transform: (AppSettings) -> AppSettings) {
        viewModelScope.launch { settingsRepo.update(transform) }
    }

    override fun onCleared() {
        val wJob = workflowJob
        workflowJob = null
        _workflowRunState.value = WorkflowRunState()
        wJob?.cancel()
        clearArena()
        AgentForegroundService.onStopRequested = null
        AgentForegroundService.onApprovalAction = null
        AgentForegroundService.stop(getApplication())
        super.onCleared()
    }

    companion object {
        private val OFF_COST_BUDGET_STATUS = CostBudgetStatus(
            dailySpentUsd = 0.0,
            dailyLimitUsd = 0.0,
            monthlySpentUsd = 0.0,
            monthlyLimitUsd = 0.0,
            dailyRatio = 0f,
            monthlyRatio = 0f,
            level = CostBudgetLevel.OFF,
            summaryText = "",
        )
        private const val EMPTY_REPLY_FALLBACK = "（模型未返回正文：可能被截断或接口异常，请重试或换模型）"
        private val LEADING_MENTION_REGEX = Regex("^(?:\\s*@[^\\s]+)+[\\s,，、:：\\-—]*")

        /** Wave 21 (#299 #4)：规范化项目空间字段（空名称返回 null，去重固定文件并校验工具方案/推理强度） */
        internal fun sanitizeProjectSpace(
            project: ProjectSpace,
            nowMs: Long = System.currentTimeMillis(),
        ): ProjectSpace? {
            val cleanName = BatchExportHelper.normalizeFolderName(project.name)
            if (cleanName.isEmpty()) return null
            val cleanId = project.id.trim().ifEmpty { UUID.randomUUID().toString() }
            val cleanPinned = project.pinnedWorkspaceFiles
                .map { stripRepeatedDotSlash(it) }
                .filter { it.isNotEmpty() && !it.startsWith("/") && !it.contains("..") }
                .distinct()
            val cleanProfile = ToolsetProfileId.fromId(project.defaultToolProfile)?.id.orEmpty()
            val cleanEffort = project.defaultReasoningEffort
                ?.let { normalizeReasoningEffortLevel(it).ifBlank { null } }
            return project.copy(
                id = cleanId,
                name = cleanName,
                description = project.description.trim().take(240),
                instructions = project.instructions.trim().take(12_000),
                pinnedWorkspaceFiles = cleanPinned,
                defaultToolProfile = cleanProfile,
                defaultReasoningEffort = cleanEffort,
                updatedAt = nowMs,
            )
        }

        /** Wave 21 (#299 #4)：纯函数更新/插入项目空间列表，并在重命名时返回旧名称 */
        internal fun upsertProjectInList(
            existing: List<ProjectSpace>,
            cleanProject: ProjectSpace,
        ): Pair<List<ProjectSpace>, String?> {
            val prev = existing.firstOrNull { it.id == cleanProject.id }
            val oldNameIfRenamed = prev?.name?.takeIf { it != cleanProject.name }
            val updated = (existing.filterNot { it.id == cleanProject.id } + cleanProject)
                .sortedByDescending { it.updatedAt }
            return updated to oldNameIfRenamed
        }

        /** Wave 21 (#299 #4)：纯函数按 ID 移除项目空间 */
        internal fun removeProjectFromList(
            existing: List<ProjectSpace>,
            projectId: String,
        ): Pair<List<ProjectSpace>, ProjectSpace?> {
            val target = existing.firstOrNull { it.id == projectId } ?: return existing to null
            return existing.filterNot { it.id == projectId } to target
        }

        /** Wave 21 (#299 #4)：按会话 folder 大小写不敏感解析所属项目空间 */
        internal fun resolveProjectForFolder(
            projects: List<ProjectSpace>,
            folder: String?,
        ): ProjectSpace? {
            val clean = folder?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return projects.firstOrNull { it.name.equals(clean, ignoreCase = true) }
        }

        /**
         * Wave 21 / Wave 22 (#327 P1 #1)：纯 JVM 构造归属指定项目空间的新会话。
         * 仅绑定 `folder = project.name.trim()`，保持 `toolProfile` / `workspaceRagEnabled` /
         * `reasoningEffortOverride` / `pinnedWorkspaceFiles` 为空默认，使会话在运行与预算分析时
         * 始终动态继承项目空间的最新配置（除非用户后续在单会话内显式覆盖）。
         */
        internal fun buildSessionForProject(
            project: ProjectSpace,
            pendingContext: Int = 0,
            nowMs: Long = System.currentTimeMillis(),
            sessionId: String = UUID.randomUUID().toString(),
        ): ChatSession = ChatSession(
            id = sessionId,
            title = "新会话",
            createdAt = nowMs,
            updatedAt = nowMs,
            contextOverride = if (pendingContext > 0) pendingContext else 0,
            folder = project.name.trim(),
            toolProfile = "",
            workspaceRagEnabled = false,
            reasoningEffortOverride = null,
            pinnedWorkspaceFiles = emptyList(),
        )

        /** Wave 9 (#131 P2 #12)：纯 JVM 构造预设新会话（消费 pendingContext，规范化温度/工具方案/偏好模型） */
        internal fun buildSessionFromAssistantPreset(
            preset: AssistantPreset,
            providers: List<ProviderConfig>,
            pendingContext: Int = 0,
            nowMs: Long = System.currentTimeMillis(),
            sessionId: String = UUID.randomUUID().toString(),
        ): ChatSession {
            val cleanPrompt = preset.systemPrompt.trim().ifBlank { null }
            val cleanProfile = ToolsetProfileId.fromId(preset.toolProfile)?.id.orEmpty()
            val cleanTemp = preset.temperature?.takeIf { it.isFinite() }?.coerceIn(0f, 2f)
            val prefModel = preset.preferredModelId.trim().takeIf { it.isNotEmpty() }
            val matchedProvider = prefModel?.let { modelId ->
                providers.firstOrNull { it.enabled && it.enabledModels.contains(modelId) }
            }
            return ChatSession(
                id = sessionId,
                title = preset.name.trim().ifBlank { "新会话" },
                providerId = matchedProvider?.id,
                modelId = if (matchedProvider != null) prefModel else null,
                createdAt = nowMs,
                updatedAt = nowMs,
                contextOverride = if (pendingContext > 0) pendingContext else 0,
                systemPrompt = cleanPrompt,
                deepThink = preset.deepThink,
                webSearch = preset.webSearch,
                temperature = cleanTemp,
                toolProfile = cleanProfile,
            )
        }

        /** #105 P1：冷启动 IO 列表返回时，仅在当前无活跃会话且未显式通过 shortcut/openSession(null) 新建对话时自动选中首条历史 */
        internal fun shouldAutoSelectFirstLoadedSession(
            curActive: ChatSession?,
            loaded: List<ChatSession>,
            explicitNewChatRequested: Boolean,
        ): Boolean = curActive == null && loaded.isNotEmpty() && !explicitNewChatRequested

        /**
         * Wave 19 (#280 P1 #1)：批量删除后重算上下文分割线（纯 JVM 可测）：
         * - 分割线消息未被删除 -> 原样保留；
         * - 分割线消息被删除 -> 前移至其之前最近的保留且非 system 消息，保持「之前的历史不计入上下文」语义；
         * - 分割线之前的消息全部被删 -> 清空（已无可隐藏的历史）。
         */
        internal fun relocateBoundaryAfterDelete(
            messages: List<Message>,
            boundaryMsgId: String?,
            deletedIds: Set<String>,
        ): String? {
            val bid = boundaryMsgId ?: return null
            if (bid !in deletedIds) return bid
            val idx = messages.indexOfFirst { it.id == bid }
            if (idx < 0) return null
            for (i in idx - 1 downTo 0) {
                val m = messages[i]
                if (m.id !in deletedIds && m.role != "system") return m.id
            }
            return null
        }

        /** #102 P2 #11：剥离重复的 `./` 前缀（含反斜杠归一化） */
        internal fun stripRepeatedDotSlash(rawPath: String): String {
            var norm = rawPath.trim().replace('\\', '/')
            while (norm.startsWith("./")) {
                norm = norm.removePrefix("./")
            }
            return norm.trim()
        }

        /** #102 P2 #11：规范化并按工作区 canonical 边界校验待固定的相对路径 */
        internal fun normalizePinnedWorkspaceRelPath(rawPath: String, workspaceRoot: File?): String? {
            val norm = stripRepeatedDotSlash(rawPath)
            if (norm.isEmpty() || norm.startsWith("/")) return null
            val root = workspaceRoot ?: return null
            val rootCanon = runCatching { root.canonicalFile }.getOrNull() ?: return null
            if (!rootCanon.isDirectory) return null
            val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else rootCanon.path + File.separator
            val canon = AgentEngine.resolveSafePinnedWorkspaceFile(rootCanon, rootPrefix, norm) ?: return null
            return runCatching { canon.relativeTo(rootCanon).invariantSeparatorsPath }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

        /**
         * #94 P1：解析「重新生成 / 换模型重试」应回退到的目标 user 消息索引：
         * - 若目标消息本身 role == "user"（如首 token 前失败/停止移除空壳后回退到尾部 user），直接返回 idx；
         * - 否则向前查找最近的 role == "user" 消息。
         */
        internal fun resolveRegenerateUserIndex(messages: List<Message>, msgId: String): Int {
            val idx = messages.indexOfFirst { it.id == msgId }
            if (idx < 0) return -1
            if (messages[idx].role == "user") return idx
            return messages.subList(0, idx).indexOfLast { it.role == "user" }
        }

        /** #72 P2-1：推导自动会话标题时剥离前导 @文件名 附件标记，避免标题变成 "@annotated_1795..." */
        internal fun deriveAutoSessionTitle(rawInput: String, maxLen: Int = 20): String {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return "新会话"
            val stripped = trimmed.replace(LEADING_MENTION_REGEX, "").trim()
            val base = if (stripped.isNotEmpty()) stripped else trimmed
            val firstLine = base.lineSequence().firstOrNull { it.isNotBlank() }?.trim() ?: base
            return firstLine.take(maxLen).ifBlank { "新会话" }
        }

        val FACTORY: ViewModelProvider.Factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T =
                AppViewModel(MaLingApp.instance) as T
        }
    }
}
