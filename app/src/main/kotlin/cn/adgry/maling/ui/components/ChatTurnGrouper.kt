package cn.adgry.maling.ui.components

import cn.adgry.maling.data.DiffLine
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.net.URI
import java.util.Locale

/**
 * 统一思考与任务时间线中的单步节点（保持原始 `ChatSession.messages` 存储格式零变更）。
 */
sealed interface ProcessStep {
    data class Thought(
        val msgId: String,
        val text: String,
        val durationMs: Long,
        val isStreaming: Boolean,
    ) : ProcessStep

    data class ToolStep(
        val call: ToolCall,
        val resultMsg: Message?,
        val verbActive: String,
        val verbDone: String,
        val targetSummary: String,
        val isRunning: Boolean,
        val isError: Boolean,
        /** 非当前运行轮次中未完成（停止/取消/中断）的工具步骤，绝不误报为「已完成」 */
        val isAborted: Boolean = false,
    ) : ProcessStep

    data class TransitionNote(
        val msgId: String,
        val text: String,
    ) : ProcessStep
}

/**
 * 聊天流渲染项：将多轮 Agent 思考/工具调用消息无损归并为单个 [AssistantTurn]，彻底消除 `role == "tool"` 幽灵间距。
 */
sealed interface ChatRenderItem {
    val stableKey: String
    val showBoundaryAfter: Boolean
    fun containsMessageId(id: String): Boolean

    data class UserTurn(
        val message: Message,
        override val showBoundaryAfter: Boolean,
    ) : ChatRenderItem {
        override val stableKey: String get() = "u:${message.id}"
        override fun containsMessageId(id: String): Boolean = message.id == id
    }

    data class AssistantTurn(
        val leadMessageId: String,
        val anchorMessage: Message,
        val processSteps: List<ProcessStep>,
        val allMessageIds: Set<String>,
        val allToolCalls: List<ToolCall>,
        val totalThinkingMs: Long,
        val totalToolCount: Int,
        val hasFinalProse: Boolean,
        override val showBoundaryAfter: Boolean,
        /** 本轮次全部助手消息累计耗时（多轮工具调用聚合） */
        val totalDurationMs: Long = 0L,
        val totalInputTokens: Int = 0,
        val totalOutputTokens: Int = 0,
        val totalCachedTokens: Int = 0,
        val completedToolCount: Int = 0,
        val abortedToolCount: Int = 0,
        val errorToolCount: Int = 0,
    ) : ChatRenderItem {
        override val stableKey: String get() = "a:$leadMessageId"
        override fun containsMessageId(id: String): Boolean = id in allMessageIds
    }
}

/** 工具参数展开详情中的单个可读分段（已解码多行字符串，嵌套结构美化缩进）。 */
internal data class ToolArgSection(
    val key: String,
    val value: String,
    val truncated: Boolean,
)

/** 时间线中 `fs_edit` / `fs_write` 工具步骤的内联彩色统一 Diff 摘要。 */
internal data class InlineToolDiffPreview(
    val relativePath: String,
    val addedLines: Int,
    val removedLines: Int,
    val previewLines: List<String>,
    val truncated: Boolean = false,
)

private val GROUPER_JSON = Json {
    isLenient = true
    ignoreUnknownKeys = true
}

private val PRETTY_JSON = Json {
    prettyPrint = true
}

private val CONTAINER_WS_PREFIX_REGEX = Regex("""^/(?:root|home/user)/workspace/""")
private val WHITESPACE_RUN_REGEX = Regex("""\s+""")
private val RESULT_DIFF_COUNTS_REGEX = Regex("""\+(\d+)\s*/\s*-(\d+)""")
private const val MAX_INLINE_DIFF_PREVIEW_LINES = 18

private const val FULL_JSON_PARSE_MAX_CHARS = 4096
private const val LIVE_STREAM_SCAN_MAX_CHARS = 8_192
private const val LENIENT_SCAN_MAX_CHARS = 512_000
private const val LENIENT_VALUE_CAPTURE_MAX_CHARS = 512
private const val PRETTY_ARGS_MAX_PARSE_CHARS = 200_000
private const val MAX_ARG_KEY_CHARS = 64
private const val TOOL_STEP_CACHE_MAX = 512

private class PendingAssistantGroup(
    val assistantMsgs: MutableList<Message> = mutableListOf(),
    val absorbedToolIds: LinkedHashSet<String> = LinkedHashSet(),
    var showBoundaryAfter: Boolean = false,
)

/**
 * 将原始 [messages] 无损归并为 [ChatRenderItem] 列表：
 * - 跳过 `role == "system"`；
 * - 将 `role == "tool"` 吸收到对应 `AssistantTurn`（避免 `LazyColumn` 渲染空白项与 12dp 幽灵间距）；
 * - 将连续多轮 `assistant(thinking/toolCalls) -> tool -> ... -> assistant(final)` 合并为一个统一 [ChatRenderItem.AssistantTurn]；
 * - 严格尊重 [contextBoundaryMsgId]，绝不跨上下文分割线合并；孤儿 tool 消息恰为分割线时挂到上一个渲染项，分割线永不丢失。
 */
fun groupMessagesForDisplay(
    messages: List<Message>,
    toolResults: Map<String, Message>,
    contextBoundaryMsgId: String?,
    isSessionRunning: Boolean,
): List<ChatRenderItem> {
    if (messages.isEmpty()) return emptyList()

    // 合并传入的 toolResults 与消息列表中存在的 role == "tool" 条目，确保静态回放与单测同样可靠
    val mergedToolResults = LinkedHashMap<String, Message>(toolResults.size + 8)
    for (m in messages) {
        if (m.role == "tool") {
            val cid = m.toolCallId
            if (!cid.isNullOrBlank()) {
                mergedToolResults[cid] = m
            }
        }
    }
    mergedToolResults.putAll(toolResults)

    fun isBoundary(id: String): Boolean = !contextBoundaryMsgId.isNullOrBlank() && id == contextBoundaryMsgId

    // 先按规则收集渲染段，保留顺序以精确判断最后一段是否为 live trailing turn
    val rawSegments = ArrayList<Any>(messages.size)
    var activeGroup: PendingAssistantGroup? = null

    fun flushAssistantGroup() {
        val g = activeGroup ?: return
        if (g.assistantMsgs.isNotEmpty()) {
            rawSegments.add(g)
        }
        activeGroup = null
    }

    for (msg in messages) {
        when (msg.role) {
            "system" -> continue
            "user" -> {
                flushAssistantGroup()
                rawSegments.add(
                    ChatRenderItem.UserTurn(
                        message = msg,
                        showBoundaryAfter = isBoundary(msg.id),
                    ),
                )
            }
            "tool" -> {
                val group = activeGroup
                if (group != null) {
                    group.absorbedToolIds.add(msg.id)
                    if (isBoundary(msg.id)) {
                        group.showBoundaryAfter = true
                        flushAssistantGroup()
                    }
                } else {
                    // 孤儿 tool 消息：归入上一个已产出的助手段（便于定位跳转），若恰为分割线则把分割线挂到上一个渲染项
                    when (val prev = rawSegments.lastOrNull()) {
                        is PendingAssistantGroup -> {
                            prev.absorbedToolIds.add(msg.id)
                            if (isBoundary(msg.id)) prev.showBoundaryAfter = true
                        }
                        is ChatRenderItem.UserTurn -> {
                            if (isBoundary(msg.id)) {
                                rawSegments[rawSegments.lastIndex] = prev.copy(showBoundaryAfter = true)
                            }
                        }
                        else -> Unit
                    }
                }
            }
            "assistant" -> {
                val cur = activeGroup
                val canMergeIntoCur = cur != null &&
                    !cur.showBoundaryAfter &&
                    cur.assistantMsgs.lastOrNull()?.toolCalls?.isNotEmpty() == true
                val targetGroup = if (canMergeIntoCur) {
                    cur!!
                } else {
                    flushAssistantGroup()
                    PendingAssistantGroup().also { activeGroup = it }
                }
                targetGroup.assistantMsgs.add(msg)
                if (isBoundary(msg.id)) {
                    targetGroup.showBoundaryAfter = true
                    flushAssistantGroup()
                }
            }
            else -> {
                // 兼容罕见自定义角色，避免静默丢失
                flushAssistantGroup()
                rawSegments.add(
                    ChatRenderItem.UserTurn(
                        message = msg,
                        showBoundaryAfter = isBoundary(msg.id),
                    ),
                )
            }
        }
    }
    flushAssistantGroup()

    val result = ArrayList<ChatRenderItem>(rawSegments.size)
    rawSegments.forEachIndexed { segIdx, seg ->
        when (seg) {
            is ChatRenderItem.UserTurn -> result.add(seg)
            is PendingAssistantGroup -> {
                val isTrailingLiveTurn = isSessionRunning && segIdx == rawSegments.lastIndex
                result.add(
                    buildAssistantTurn(
                        group = seg,
                        toolResults = mergedToolResults,
                        isTrailingLiveTurn = isTrailingLiveTurn,
                        fallbackIndex = segIdx,
                    ),
                )
            }
        }
    }
    return result
}

private fun buildAssistantTurn(
    group: PendingAssistantGroup,
    toolResults: Map<String, Message>,
    isTrailingLiveTurn: Boolean,
    fallbackIndex: Int,
): ChatRenderItem.AssistantTurn {
    val msgs = group.assistantMsgs
    val leadId = msgs.first().id.ifBlank { "turn_$fallbackIndex" }
    val lastMsg = msgs.last()

    // 停止后遗留的空壳尾轮（无正文、无工具调用）不应把前面轮次已输出的正文挤进折叠的过渡说明：
    // 此时以最后一条带正文的助手消息作为锚点，空壳轮次的思考与中断状态仍完整保留在时间线中
    val anchorIdx = if (
        !isTrailingLiveTurn &&
        msgs.size > 1 &&
        lastMsg.content.isBlank() &&
        lastMsg.toolCalls.isEmpty()
    ) {
        msgs.indexOfLast { it.content.isNotBlank() }.takeIf { it >= 0 } ?: msgs.lastIndex
    } else {
        msgs.lastIndex
    }
    val anchor = msgs[anchorIdx]

    val steps = ArrayList<ProcessStep>()
    val allIds = LinkedHashSet<String>()
    allIds.addAll(group.absorbedToolIds)
    val allCalls = ArrayList<ToolCall>()
    var totalThinkingMs = 0L
    var totalDurationMs = 0L
    var totalInput = 0L
    var totalOutput = 0L
    var totalCached = 0L
    var completed = 0
    var aborted = 0
    var errors = 0

    msgs.forEachIndexed { idx, am ->
        allIds.add(am.id)
        val isAnchor = idx == anchorIdx
        val isLastRound = idx == msgs.lastIndex

        totalDurationMs += am.totalMs.coerceAtLeast(0L)
        totalInput += am.inputTokens.coerceAtLeast(0L)
        totalOutput += am.outputTokens.coerceAtLeast(0L)
        totalCached += am.cachedTokens.coerceAtLeast(0L)

        val thinkingText = am.thinking?.trim().orEmpty()
        val durMs = am.thinkingMs.coerceAtLeast(0L)
        totalThinkingMs += durMs
        if (thinkingText.isNotEmpty()) {
            val thoughtStreaming = isTrailingLiveTurn &&
                isLastRound &&
                am.content.isBlank() &&
                am.toolCalls.isEmpty()
            steps.add(
                ProcessStep.Thought(
                    msgId = am.id,
                    text = thinkingText,
                    durationMs = durMs,
                    isStreaming = thoughtStreaming,
                ),
            )
        }

        // 多轮工具调用中，非锚点轮次附带的简短过渡说明以 TransitionNote 保留在时间线内
        if (!isAnchor && am.content.isNotBlank()) {
            steps.add(
                ProcessStep.TransitionNote(
                    msgId = am.id,
                    text = am.content.trim(),
                ),
            )
        }

        for (tc in am.toolCalls) {
            allCalls.add(tc)
            val resMsg = toolResults[tc.id]
            if (resMsg != null) {
                allIds.add(resMsg.id)
            }
            val (verbActive, verbDone, targetSummary) = formatClaudeToolStep(tc)
            val status = resMsg?.toolStatus
            val isStepError = status == ToolStatus.ERROR || status == ToolStatus.DENIED
            val isStepDone = status == ToolStatus.DONE
            val isStepRunning = isTrailingLiveTurn && !isStepError && !isStepDone
            val isStepAborted = !isTrailingLiveTurn && !isStepDone && !isStepError
            when {
                isStepDone -> completed++
                isStepError -> errors++
                isStepAborted -> aborted++
            }
            steps.add(
                ProcessStep.ToolStep(
                    call = tc,
                    resultMsg = resMsg,
                    verbActive = verbActive,
                    verbDone = verbDone,
                    targetSummary = targetSummary,
                    isRunning = isStepRunning,
                    isError = isStepError,
                    isAborted = isStepAborted,
                ),
            )
        }
    }

    val hasFinalProse = anchor.content.isNotBlank() && (anchor.toolCalls.isEmpty() || !isTrailingLiveTurn)

    return ChatRenderItem.AssistantTurn(
        leadMessageId = leadId,
        anchorMessage = anchor,
        processSteps = steps,
        allMessageIds = allIds,
        allToolCalls = allCalls,
        totalThinkingMs = totalThinkingMs,
        totalToolCount = allCalls.size,
        hasFinalProse = hasFinalProse,
        showBoundaryAfter = group.showBoundaryAfter,
        totalDurationMs = totalDurationMs,
        totalInputTokens = totalInput.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        totalOutputTokens = totalOutput.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        totalCachedTokens = totalCached.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        completedToolCount = completed,
        abortedToolCount = aborted,
        errorToolCount = errors,
    )
}

private data class ToolStepCacheKey(
    val id: String,
    val name: String,
    val argsLength: Int,
    val argsHash: Int,
)

/** 有界 LRU 缓存：流式参数每次增长都会产生新键，上限 512 条，杜绝长会话无限增长。 */
private val toolStepFormatCache = object : LinkedHashMap<ToolStepCacheKey, Triple<String, String, String>>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<ToolStepCacheKey, Triple<String, String, String>>?): Boolean =
        size > TOOL_STEP_CACHE_MAX
}

internal fun toolStepFormatCacheSize(): Int = synchronized(toolStepFormatCache) { toolStepFormatCache.size }

/**
 * 将原始工具调用映射为自然中文 Claude 风格步骤文案，返回 `(verbActive, verbDone, targetSummary)`（有界记忆化）。
 */
fun formatClaudeToolStep(tc: ToolCall): Triple<String, String, String> {
    val key = ToolStepCacheKey(tc.id, tc.name, tc.argsJson.length, tc.argsJson.hashCode())
    synchronized(toolStepFormatCache) {
        toolStepFormatCache[key]?.let { return it }
    }
    val computed = computeClaudeToolStep(tc)
    synchronized(toolStepFormatCache) {
        toolStepFormatCache[key] = computed
    }
    return computed
}

private fun computeClaudeToolStep(tc: ToolCall): Triple<String, String, String> {
    val args = parseClaudeToolArgs(tc.argsJson)
    val rawName = tc.name.trim()
    val norm = rawName.lowercase(Locale.ROOT)

    return when (norm) {
        "web_search" -> {
            val q = firstArg(args, "query", "q", "keyword", "keywords")
            Triple("正在搜索", "已搜索", quoteBrief(q))
        }
        "browser_render", "http_request", "open_url" -> {
            val url = firstArg(args, "url", "uri", "link")
            Triple("正在查阅网页", "已查阅网页", extractHostOrBrief(url))
        }
        "fs_read", "fs_head", "fs_tail", "fs_stat", "fs_wc" -> {
            val path = firstArg(args, "path", "file", "file_path", "target")
            Triple("正在阅读", "已阅读", compactPath(path))
        }
        "fs_write" -> {
            val path = firstArg(args, "path", "file", "file_path", "target", "out")
            Triple("正在编写", "已编写", compactPath(path))
        }
        "fs_edit", "fs_patch" -> {
            val path = firstArg(args, "path", "file", "file_path", "target", "out")
            Triple("正在修改", "已修改", compactPath(path))
        }
        "fs_delete" -> {
            val path = firstArg(args, "path", "file", "file_path", "target")
            Triple("正在删除", "已删除", compactPath(path))
        }
        "fs_copy", "fs_move", "fs_rename", "fs_mkdir", "fs_chmod" -> {
            val path = firstArg(args, "dest", "dst", "target", "path", "src", "source")
            Triple("正在整理文件", "已整理文件", compactPath(path))
        }
        "fs_list" -> {
            val path = firstArg(args, "path", "dir", "directory")
            Triple("正在查看目录", "已查看目录", compactPath(path).ifBlank { "工作区" })
        }
        "fs_find", "fs_grep" -> {
            val pattern = firstArg(args, "pattern", "query", "name", "glob", "path")
            Triple("正在检索工作区", "已检索工作区", compactBrief(pattern, 32))
        }
        "python_run" -> {
            val target = firstArg(args, "file", "path", "script").let { p ->
                if (p.isNotBlank()) compactPath(p) else compactBrief(firstArg(args, "code", "command"), 30)
            }
            Triple("正在运行 Python", "已运行 Python", target)
        }
        "node_run" -> {
            val target = firstArg(args, "file", "path", "script").let { p ->
                if (p.isNotBlank()) compactPath(p) else compactBrief(firstArg(args, "code", "command"), 30)
            }
            Triple("正在运行 Node.js", "已运行 Node.js", target)
        }
        "linux_exec", "shell_exec", "pipeline_run", "sandbox_pkg_install" -> {
            val cmd = firstArg(args, "command", "cmd", "package", "packages", "pkg", "script")
            Triple("正在沙箱运行", "已沙箱运行", compactBrief(cmd, 34))
        }
        "apk_build", "jar_build", "native_build" -> {
            val target = firstArg(args, "project_dir", "dir", "path", "output", "name")
            Triple("正在构建产物", "已构建产物", compactPath(target))
        }
        "ssh_exec", "ssh_forward" -> {
            val target = firstArg(args, "command", "cmd", "host")
            Triple("正在远程执行", "已远程执行", compactBrief(target, 32))
        }
        "workspace_rag_search" -> {
            val q = firstArg(args, "query", "q", "question")
            Triple("正在检索知识库", "已检索知识库", quoteBrief(q))
        }
        "memory_read" -> {
            val q = firstArg(args, "query", "key", "topic", "tag")
            Triple("正在回忆", "已回忆", compactBrief(q, 28).ifBlank { "长期记忆" })
        }
        "memory_save" -> {
            val key = firstArg(args, "title", "key", "topic", "summary")
            Triple("正在更新长期记忆", "已更新长期记忆", compactBrief(key, 28))
        }
        "skill_list", "skill_read" -> {
            val name = firstArg(args, "name", "skill", "id", "path")
            Triple("正在查阅技能", "已查阅技能", compactBrief(name, 28))
        }
        "image_generate" -> {
            val prompt = firstArg(args, "prompt", "text")
            Triple("正在生成图片", "已生成图片", compactBrief(prompt, 28))
        }
        "video_generate", "video_status" -> {
            val target = firstArg(args, "prompt", "task_id", "id")
            Triple("正在生成视频", "已生成视频", compactBrief(target, 28))
        }
        "image_info", "image_convert" -> {
            val path = firstArg(args, "path", "src", "input", "image_path")
            Triple("正在处理图片", "已处理图片", compactPath(path))
        }
        "screenshot_take" -> Triple("正在查看屏幕", "已查看屏幕", "")
        "ui_snapshot" -> Triple("正在读取界面", "已读取界面", "")
        "ui_tap", "ui_scroll", "ui_back", "ui_home", "app_open", "app_list" -> {
            val target = firstArg(args, "text", "label", "app", "package", "direction")
            Triple("正在操作界面", "已操作界面", compactBrief(target, 26))
        }
        "calendar_list", "calendar_add", "calendar_open", "alarm_set", "notify", "notify_post" -> {
            val target = firstArg(args, "title", "message", "label", "summary")
            Triple("正在处理提醒", "已处理提醒", compactBrief(target, 28))
        }
        "clipboard_get", "clipboard_write" -> Triple("正在访问剪贴板", "已访问剪贴板", "")
        "bg_list", "bg_kill" -> {
            val target = firstArg(args, "id", "task_id", "pid")
            Triple("正在管理后台任务", "已管理后台任务", compactBrief(target, 24))
        }
        else -> {
            val isMcp = norm.startsWith("mcp__") || norm.startsWith("mcp_")
            val displayName = when {
                norm.startsWith("mcp__") -> rawName.removePrefix("mcp__").replace("__", " / ")
                norm.startsWith("mcp_") -> rawName.removePrefix("mcp_")
                else -> rawName.ifBlank { "工具" }
            }
            val hint = firstArg(args, "query", "path", "url", "title", "command", "name")
            val summary = when {
                hint.isNotBlank() -> "$displayName · ${compactBrief(hint, 22)}"
                else -> displayName
            }
            if (isMcp) {
                Triple("正在调用扩展", "已调用扩展", compactBrief(summary, 36))
            } else {
                Triple("正在调用工具", "已调用工具", compactBrief(summary, 36))
            }
        }
    }
}

/**
 * 构建 Claude 风格无边框折叠头摘要文案：
 * - 审批中：`需要确认操作`
 * - 运行中（尚未开始输出最终正文）：`正在阅读 README.md…` / `正在思考…` / `正在思考 · 4s`
 * - 已完成或正文已开始输出：`思考了 5 秒` / `完成 3 个步骤` / `思考了 6 秒 · 完成 3 个步骤`；
 *   存在中断或失败步骤时如实呈现为 `执行 3 个步骤 · 1 个已中断` / `执行 3 个步骤 · 1 个失败`，绝不误报为「完成」。
 */
fun buildTimelineHeaderSummary(
    turn: ChatRenderItem.AssistantTurn,
    isActiveRun: Boolean,
    liveElapsedSec: Int,
    awaitingApproval: Boolean,
): String {
    if (awaitingApproval) {
        return "需要确认操作"
    }

    val isProcessingPhase = isActiveRun && !turn.hasFinalProse
    if (isProcessingPhase) {
        val activeTool = turn.processSteps
            .lastOrNull { it is ProcessStep.ToolStep && it.isRunning } as? ProcessStep.ToolStep
        if (activeTool != null) {
            return if (activeTool.targetSummary.isNotBlank()) {
                "${activeTool.verbActive} ${activeTool.targetSummary}…"
            } else {
                "${activeTool.verbActive}…"
            }
        }
        return if (liveElapsedSec > 0) "正在思考 · ${liveElapsedSec}s" else "正在思考…"
    }

    val hasThoughtText = turn.processSteps.any { it is ProcessStep.Thought && it.text.isNotBlank() }
    val hasThought = hasThoughtText || turn.totalThinkingMs > 0L
    val recordedThinkSec = when {
        turn.totalThinkingMs > 0L -> ((turn.totalThinkingMs + 500L) / 1000L).toInt().coerceAtLeast(1)
        hasThoughtText && liveElapsedSec > 0 -> liveElapsedSec
        else -> 0
    }
    val thoughtPart = when {
        !hasThought -> ""
        recordedThinkSec > 0 -> "思考了 $recordedThinkSec 秒"
        else -> "已深度思考"
    }
    val toolPart = buildToolSummaryPart(turn)

    return when {
        thoughtPart.isNotEmpty() && toolPart.isNotEmpty() -> "$thoughtPart · $toolPart"
        thoughtPart.isNotEmpty() -> thoughtPart
        toolPart.isNotEmpty() -> toolPart
        else -> "查看思考过程"
    }
}

private fun buildToolSummaryPart(turn: ChatRenderItem.AssistantTurn): String {
    val total = turn.totalToolCount
    if (total <= 0) return ""
    val errors = turn.errorToolCount.coerceIn(0, total)
    val aborted = turn.abortedToolCount.coerceIn(0, total)
    if (errors == 0 && aborted == 0) return "完成 $total 个步骤"
    return buildString {
        append("执行 ")
        append(total)
        append(" 个步骤")
        if (errors > 0) {
            append(" · ")
            append(errors)
            append(" 个失败")
        }
        if (aborted > 0) {
            append(" · ")
            append(aborted)
            append(" 个已中断")
        }
    }
}

/**
 * 有界、容错的工具参数解析：
 * - 仅在参数已闭合（以 `}` 结尾）且不超过 4096 字符时进行完整 JSON 解析；
 * - 流式未闭合或超大载荷（如 `fs_write` 含 10KB+ `"content"` 位于 `"path"` 之前）时，
 *   通过 [scanJsonFieldsLenient] 原地跳过超长字符串值而不分配大缓冲区，确保尾部 `"path"` / `"command"` / `"query"` 字段 O(N) 稳定提取。
 * 返回键统一为 `Locale.ROOT` 小写。
 */
internal fun parseClaudeToolArgs(argsJson: String): Map<String, String> {
    val trimmed = argsJson.trim()
    if (trimmed.isEmpty() || trimmed == "{}") return emptyMap()
    val isClosed = trimmed.endsWith("}")
    if (isClosed && trimmed.length <= FULL_JSON_PARSE_MAX_CHARS) {
        val parsed = runCatching {
            val obj = GROUPER_JSON.parseToJsonElement(trimmed) as? JsonObject ?: return@runCatching null
            val map = LinkedHashMap<String, String>(obj.size)
            for ((k, v) in obj) {
                val str = (v as? JsonPrimitive)?.contentOrNull
                if (!str.isNullOrBlank()) {
                    map[k.lowercase(Locale.ROOT)] = str
                }
            }
            map
        }.getOrNull()
        if (parsed != null) return parsed
    }
    return scanJsonFieldsLenient(
        raw = trimmed,
        maxValueCaptureChars = LENIENT_VALUE_CAPTURE_MAX_CHARS,
        // 流式未闭合参数严格限扫 8 KB 防 80ms 主线程卡顿；闭合后允许扫描至 512 KB 且命中 LRU 缓存
        maxScanChars = if (isClosed) LENIENT_SCAN_MAX_CHARS else LIVE_STREAM_SCAN_MAX_CHARS,
    )
}

private class LenientStringRead(
    val value: String,
    val endIndex: Int,
    val closed: Boolean,
)

/**
 * 从 `start`（开引号之后）原地读取 JSON 字符串并解码转义至最多 [maxCaptureChars] 字符；
 * 超出上限后不再分配 `StringBuilder` 缓冲，直接原地线性跳过剩余字符直至遇到未转义闭合引号 `"`，
 * 避免 `fs_write`/`fs_edit` 超大 `content` 字段引发堆峰值或截断后续 `"path"` 键。
 */
private fun readJsonStringBounded(
    s: String,
    start: Int,
    limitEnd: Int,
    maxCaptureChars: Int,
    capture: Boolean,
): LenientStringRead {
    val sb = if (capture && maxCaptureChars > 0) StringBuilder(minOf(64, maxCaptureChars)) else null
    var i = start
    while (i < limitEnd) {
        val c = s[i]
        if (c == '"') {
            return LenientStringRead(sb?.toString().orEmpty(), i + 1, closed = true)
        }
        val canAppend = sb != null && sb.length < maxCaptureChars
        if (c != '\\') {
            if (canAppend) sb!!.append(c)
            i++
            continue
        }
        if (i + 1 >= limitEnd) {
            return LenientStringRead(sb?.toString().orEmpty(), limitEnd, closed = false)
        }
        val esc = s[i + 1]
        if (esc == 'u') {
            // 仅当后续 4 位全为合法十六进制数字时推进 i += 6，避免非法 \u1" 越过闭合引号
            val code = if (i + 6 <= limitEnd) {
                var acc = 0
                var validHex = true
                for (k in 2..5) {
                    val d = Character.digit(s[i + k], 16)
                    if (d < 0) {
                        validHex = false
                        break
                    }
                    acc = (acc shl 4) or d
                }
                if (validHex) acc else null
            } else {
                null
            }
            if (code != null) {
                if (canAppend) sb!!.append(code.toChar())
                i += 6
                continue
            }
            if (canAppend) sb!!.append('u')
            i += 2
            continue
        }
        if (canAppend) {
            when (esc) {
                '"' -> sb!!.append('"')
                '\\' -> sb!!.append('\\')
                '/' -> sb!!.append('/')
                'n' -> sb!!.append('\n')
                'r' -> sb!!.append('\r')
                't' -> sb!!.append('\t')
                'b' -> sb!!.append('\b')
                'f' -> sb!!.append('\u000C')
                else -> sb!!.append(esc)
            }
        }
        i += 2
    }
    return LenientStringRead(sb?.toString().orEmpty(), limitEnd, closed = false)
}

/**
 * 宽松 O(N) 扫描（半截或超大）JSON 文本中的 `"key": value` 字段：
 * - 字符串值最多捕获 [maxValueCaptureChars] 字符，超出部分原地跳过至闭合引号，零大缓冲分配；
 * - 追踪大/中括号嵌套深度：顶层键（`depth == 1`）严格优先并覆盖嵌套对象中的同名键；
 * - 未闭合的尾部字符串值以已读取部分返回。
 */
internal fun scanJsonFieldsLenient(
    raw: String,
    maxValueCaptureChars: Int = LENIENT_VALUE_CAPTURE_MAX_CHARS,
    maxScanChars: Int = LENIENT_SCAN_MAX_CHARS,
): Map<String, String> {
    val limitEnd = minOf(raw.length, maxScanChars)
    val out = LinkedHashMap<String, String>()
    val topLevelKeys = HashSet<String>()
    var depth = 0
    var i = 0
    while (i < limitEnd) {
        when (raw[i]) {
            '{', '[' -> {
                depth++
                i++
            }
            '}', ']' -> {
                if (depth > 0) depth--
                i++
            }
            '"' -> {
                val keyRead = readJsonStringBounded(raw, i + 1, limitEnd, maxCaptureChars = MAX_ARG_KEY_CHARS + 2, capture = true)
                if (!keyRead.closed) break
                var j = keyRead.endIndex
                while (j < limitEnd && raw[j].isWhitespace()) j++
                if (j >= limitEnd) break
                if (raw[j] != ':') {
                    // 纯字符串元素（如数组项），直接越过
                    i = keyRead.endIndex
                    continue
                }
                j++
                while (j < limitEnd && raw[j].isWhitespace()) j++
                if (j >= limitEnd) break
                val key = keyRead.value.trim().lowercase(Locale.ROOT)
                val isTopLevel = depth == 1
                val keyValid = key.isNotEmpty() && key.length <= MAX_ARG_KEY_CHARS
                val shouldRecord = keyValid && if (isTopLevel) key !in topLevelKeys else key !in out
                when (raw[j]) {
                    '"' -> {
                        val valueRead = readJsonStringBounded(
                            s = raw,
                            start = j + 1,
                            limitEnd = limitEnd,
                            maxCaptureChars = maxValueCaptureChars,
                            capture = shouldRecord,
                        )
                        if (shouldRecord && valueRead.value.isNotBlank()) {
                            out[key] = valueRead.value
                            if (isTopLevel) topLevelKeys.add(key)
                        }
                        if (!valueRead.closed) break
                        i = valueRead.endIndex
                    }
                    '{', '[' -> {
                        depth++
                        i = j + 1
                    }
                    else -> {
                        var e = j
                        while (e < limitEnd && raw[e] != ',' && raw[e] != '}' && raw[e] != ']' && !raw[e].isWhitespace()) e++
                        if (shouldRecord && e > j) {
                            val literal = raw.substring(j, minOf(e, j + maxValueCaptureChars))
                            if (literal.isNotEmpty() && literal != "null") {
                                out[key] = literal
                                if (isTopLevel) topLevelKeys.add(key)
                            }
                        }
                        i = if (e > j) e else j + 1
                    }
                }
            }
            else -> i++
        }
    }
    return out
}

/**
 * 将工具参数 JSON 转换为可读分段：字符串值完整解码（真实换行、去转义引号），嵌套结构美化缩进；
 * 超大或未闭合载荷回退为宽松提取，单段超长截断并标注总长度。
 */
internal fun formatToolArgsForDisplay(
    argsJson: String,
    maxValueChars: Int = 4000,
    maxSections: Int = 24,
): List<ToolArgSection> {
    val trimmed = argsJson.trim()
    if (trimmed.isEmpty() || trimmed == "{}") return emptyList()

    val obj = if (trimmed.length <= PRETTY_ARGS_MAX_PARSE_CHARS) {
        runCatching { GROUPER_JSON.parseToJsonElement(trimmed) as? JsonObject }.getOrNull()
    } else {
        null
    }

    val sections = ArrayList<ToolArgSection>()
    if (obj != null) {
        for ((k, v) in obj) {
            if (sections.size >= maxSections) break
            val text = when (v) {
                is JsonPrimitive -> v.content
                else -> runCatching { PRETTY_JSON.encodeToString(JsonElement.serializer(), v) }.getOrElse { v.toString() }
            }
            sections.add(clampArgSection(k, text, maxValueChars))
        }
        return sections
    }

    val lenient = scanJsonFieldsLenient(
        raw = trimmed,
        maxValueCaptureChars = maxValueChars + 1,
        maxScanChars = LENIENT_SCAN_MAX_CHARS,
    )
    if (lenient.isNotEmpty()) {
        for ((k, v) in lenient) {
            if (sections.size >= maxSections) break
            sections.add(clampArgSection(k, v, maxValueChars))
        }
        return sections
    }
    return listOf(clampArgSection("raw", trimmed, maxValueChars))
}

/**
 * 为已完成的 `fs_edit` / `fs_patch` / `fs_write` 步骤构建轻量内联统一 Diff 预览（最多 18 行），
 * 供 `ClaudeThoughtTimeline` 展示 `+N -M` 徽章与彩色 Diff 卡片。
 */
internal fun buildInlineToolDiffPreview(
    toolName: String,
    argsJson: String,
    resultText: String,
): InlineToolDiffPreview? {
    val norm = toolName.trim().lowercase(Locale.ROOT)
    if (norm != "fs_edit" && norm != "fs_patch" && norm != "fs_write") return null

    val trimmedArgs = argsJson.trim()
    val fullArgs: Map<String, String> = if (trimmedArgs.isNotEmpty() && trimmedArgs.length <= PRETTY_ARGS_MAX_PARSE_CHARS) {
        runCatching {
            val obj = GROUPER_JSON.parseToJsonElement(trimmedArgs) as? JsonObject ?: return@runCatching null
            val m = LinkedHashMap<String, String>(obj.size)
            for ((k, v) in obj) {
                val p = (v as? JsonPrimitive)?.contentOrNull
                if (p != null) m[k.lowercase(Locale.ROOT)] = p
            }
            m
        }.getOrNull() ?: scanJsonFieldsLenient(trimmedArgs, maxValueCaptureChars = 16_000, maxScanChars = LENIENT_SCAN_MAX_CHARS)
    } else {
        scanJsonFieldsLenient(trimmedArgs, maxValueCaptureChars = 16_000, maxScanChars = LENIENT_SCAN_MAX_CHARS)
    }

    val rawPath = firstArg(fullArgs, "path", "file", "file_path", "target", "out")
    val relPath = CONTAINER_WS_PREFIX_REGEX
        .replace(rawPath.trim().replace('\\', '/'), "")
        .trimStart('/')
    if (relPath.isEmpty()) return null

    val countMatch = RESULT_DIFF_COUNTS_REGEX.find(resultText)
    val resultAdded = countMatch?.groupValues?.getOrNull(1)?.toIntOrNull()
    val resultRemoved = countMatch?.groupValues?.getOrNull(2)?.toIntOrNull()

    if (norm == "fs_edit" || norm == "fs_patch") {
        val oldText = fullArgs["old_text"] ?: fullArgs["old_str"] ?: fullArgs["old"] ?: fullArgs["search"]
        val newText = fullArgs["new_text"] ?: fullArgs["new_str"] ?: fullArgs["new"] ?: fullArgs["replace"]
        if (oldText != null || newText != null) {
            val diff = FileCheckpointRepo.computeUnifiedDiff(
                before = oldText.orEmpty(),
                after = newText.orEmpty(),
                contextLines = 1,
                maxLines = 80,
            )
            val lines = diff.lines.take(MAX_INLINE_DIFF_PREVIEW_LINES).map { line ->
                val prefix = when (line.kind) {
                    DiffLine.Kind.ADD -> "+"
                    DiffLine.Kind.REMOVE -> "-"
                    DiffLine.Kind.CONTEXT -> " "
                }
                prefix + line.text
            }
            return InlineToolDiffPreview(
                relativePath = relPath,
                addedLines = resultAdded ?: diff.added,
                removedLines = resultRemoved ?: diff.removed,
                previewLines = lines,
                truncated = diff.lines.size > MAX_INLINE_DIFF_PREVIEW_LINES || diff.truncated,
            )
        }
        if (resultAdded != null && resultRemoved != null) {
            return InlineToolDiffPreview(
                relativePath = relPath,
                addedLines = resultAdded,
                removedLines = resultRemoved,
                previewLines = emptyList(),
                truncated = false,
            )
        }
        return null
    }

    // fs_write: 展示写入内容前 18 行作为新增预览，若结果已汇报 +N / -M 则优先采用准确统计
    val content = fullArgs["content"] ?: fullArgs["text"]
    if (content != null) {
        val normalized = content.replace("\r\n", "\n").replace('\r', '\n')
        val contentLines = if (normalized.isEmpty()) emptyList() else normalized.split('\n')
        val added = resultAdded ?: contentLines.size
        val removed = resultRemoved ?: 0
        return InlineToolDiffPreview(
            relativePath = relPath,
            addedLines = added,
            removedLines = removed,
            previewLines = contentLines.take(MAX_INLINE_DIFF_PREVIEW_LINES).map { "+$it" },
            truncated = contentLines.size > MAX_INLINE_DIFF_PREVIEW_LINES,
        )
    }
    if (resultAdded != null && resultRemoved != null) {
        return InlineToolDiffPreview(
            relativePath = relPath,
            addedLines = resultAdded,
            removedLines = resultRemoved,
            previewLines = emptyList(),
            truncated = false,
        )
    }
    return null
}

private fun clampArgSection(key: String, value: String, maxChars: Int): ToolArgSection {
    if (value.length <= maxChars) return ToolArgSection(key, value, truncated = false)
    var end = maxChars.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(value[end - 1])) end--
    return ToolArgSection(
        key = key,
        value = value.substring(0, end) + "\n…（已截断，共 ${value.length} 字符）",
        truncated = true,
    )
}

private fun firstArg(args: Map<String, String>, vararg keys: String): String {
    for (k in keys) {
        val v = args[k]?.trim()
        if (!v.isNullOrEmpty()) return v
    }
    return ""
}

private fun compactPath(raw: String): String {
    val trimmed = raw.trim().replace('\\', '/')
    if (trimmed.isEmpty()) return ""
    val stripped = CONTAINER_WS_PREFIX_REGEX.replace(trimmed, "").trimEnd('/')
    if (stripped.isEmpty()) return "/"
    val parts = stripped.split('/').filter { it.isNotEmpty() }
    val display = when {
        parts.size >= 2 && (parts.last().length + parts[parts.lastIndex - 1].length <= 28) ->
            "${parts[parts.lastIndex - 1]}/${parts.last()}"
        parts.isNotEmpty() -> parts.last()
        else -> stripped
    }
    return compactBrief(display, 32)
}

private fun extractHostOrBrief(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    val host = runCatching { URI(trimmed).host }.getOrNull()?.trim().orEmpty()
    return if (host.isNotEmpty()) host else compactBrief(trimmed, 32)
}

private fun quoteBrief(raw: String, maxChars: Int = 26): String {
    val brief = compactBrief(raw, maxChars)
    return if (brief.isEmpty()) "" else "「$brief」"
}

private fun compactBrief(raw: String, maxChars: Int): String {
    val singleLine = raw.replace(WHITESPACE_RUN_REGEX, " ").trim()
    if (singleLine.isEmpty()) return ""
    if (singleLine.length <= maxChars) return singleLine
    var end = (maxChars - 1).coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(singleLine[end - 1])) end--
    return singleLine.substring(0, end) + "…"
}
