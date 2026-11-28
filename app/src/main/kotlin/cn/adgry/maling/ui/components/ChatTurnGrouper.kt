package cn.adgry.maling.ui.components

import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import kotlinx.serialization.json.Json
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
    ) : ChatRenderItem {
        override val stableKey: String get() = "a:$leadMessageId"
        override fun containsMessageId(id: String): Boolean = id in allMessageIds
    }
}

private val GROUPER_JSON = Json {
    isLenient = true
    ignoreUnknownKeys = true
}

private val FALLBACK_JSON_FIELD_REGEX = Regex("\"([A-Za-z0-9_]+)\"\\s*:\\s*\"([^\"\\r\\n]{1,240})\"")
private val CONTAINER_WS_PREFIX_REGEX = Regex("""^/(?:root|home/user)/workspace/""")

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
 * - 严格尊重 [contextBoundaryMsgId]，绝不跨上下文分割线合并。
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
                        showBoundaryAfter = !contextBoundaryMsgId.isNullOrBlank() && msg.id == contextBoundaryMsgId,
                    ),
                )
            }
            "tool" -> {
                val group = activeGroup
                if (group != null) {
                    group.absorbedToolIds.add(msg.id)
                    if (!contextBoundaryMsgId.isNullOrBlank() && msg.id == contextBoundaryMsgId) {
                        group.showBoundaryAfter = true
                        flushAssistantGroup()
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
                if (!contextBoundaryMsgId.isNullOrBlank() && msg.id == contextBoundaryMsgId) {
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
                        showBoundaryAfter = !contextBoundaryMsgId.isNullOrBlank() && msg.id == contextBoundaryMsgId,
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
    val anchor = msgs.last()

    val steps = ArrayList<ProcessStep>()
    val allIds = LinkedHashSet<String>()
    allIds.addAll(group.absorbedToolIds)
    val allCalls = ArrayList<ToolCall>()
    var totalThinkingMs = 0L

    msgs.forEachIndexed { idx, am ->
        allIds.add(am.id)
        val isAnchor = idx == msgs.lastIndex

        val thinkingText = am.thinking?.trim().orEmpty()
        if (thinkingText.isNotEmpty()) {
            val thoughtStreaming = isTrailingLiveTurn &&
                isAnchor &&
                am.content.isBlank() &&
                am.toolCalls.isEmpty()
            val durMs = am.thinkingMs.coerceAtLeast(0L)
            totalThinkingMs += durMs
            steps.add(
                ProcessStep.Thought(
                    msgId = am.id,
                    text = thinkingText,
                    durationMs = durMs,
                    isStreaming = thoughtStreaming,
                ),
            )
        } else if (am.thinkingMs > 0L) {
            totalThinkingMs += am.thinkingMs
        }

        // 多轮工具调用中，中间轮次附带的简短过渡说明以 TransitionNote 保留在时间线内
        if (!isAnchor && am.content.isNotBlank()) {
            steps.add(
                ProcessStep.TransitionNote(
                    msgId = am.id,
                    text = am.content.trim(),
                ),
            )
        }

        if (am.toolCalls.isNotEmpty()) {
            for (tc in am.toolCalls) {
                allCalls.add(tc)
                val resMsg = toolResults[tc.id]
                if (resMsg != null) {
                    allIds.add(resMsg.id)
                }
                val (verbActive, verbDone, targetSummary) = formatClaudeToolStep(tc)
                val status = resMsg?.toolStatus
                val isStepRunning = isTrailingLiveTurn && (
                    status == null ||
                        status == ToolStatus.PENDING ||
                        status == ToolStatus.RUNNING ||
                        status == ToolStatus.AWAITING_APPROVAL
                    )
                val isStepError = status == ToolStatus.ERROR || status == ToolStatus.DENIED
                steps.add(
                    ProcessStep.ToolStep(
                        call = tc,
                        resultMsg = resMsg,
                        verbActive = verbActive,
                        verbDone = verbDone,
                        targetSummary = targetSummary,
                        isRunning = isStepRunning,
                        isError = isStepError,
                    ),
                )
            }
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
    )
}

/**
 * 将原始工具调用映射为自然中文 Claude 风格步骤文案，返回 `(verbActive, verbDone, targetSummary)`。
 */
fun formatClaudeToolStep(tc: ToolCall): Triple<String, String, String> {
    val args = parseArgsMap(tc.argsJson)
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
        "fs_write", "fs_edit", "fs_patch" -> {
            val path = firstArg(args, "path", "file", "file_path", "target", "out")
            Triple("正在编写", "已编写", compactPath(path))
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
 * - 审批中：`需要确认操作`（或附带动作名）
 * - 运行中（尚未开始输出最终正文）：`正在阅读 README.md…` / `正在思考…` / `正在思考 · 4s`
 * - 已完成或正文已开始输出：`思考了 5 秒` / `完成 3 个步骤` / `思考了 6 秒 · 完成 3 个步骤`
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

    val hasThought = turn.processSteps.any { it is ProcessStep.Thought && it.text.isNotBlank() }
    val recordedThinkSec = when {
        turn.totalThinkingMs > 0L -> ((turn.totalThinkingMs + 500L) / 1000L).toInt().coerceAtLeast(1)
        hasThought && liveElapsedSec > 0 -> liveElapsedSec
        else -> 0
    }
    val thoughtPart = when {
        !hasThought -> ""
        recordedThinkSec > 0 -> "思考了 $recordedThinkSec 秒"
        else -> "已深度思考"
    }
    val toolPart = if (turn.totalToolCount > 0) "完成 ${turn.totalToolCount} 个步骤" else ""

    return when {
        thoughtPart.isNotEmpty() && toolPart.isNotEmpty() -> "$thoughtPart · $toolPart"
        thoughtPart.isNotEmpty() -> thoughtPart
        toolPart.isNotEmpty() -> toolPart
        else -> "查看思考过程"
    }
}

private fun parseArgsMap(argsJson: String): Map<String, String> {
    val trimmed = argsJson.trim()
    if (trimmed.isEmpty() || trimmed == "{}") return emptyMap()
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

    // 流式半截 JSON 兜底提取，避免参数未闭合时丢失关键目标名
    val fallback = LinkedHashMap<String, String>()
    for (m in FALLBACK_JSON_FIELD_REGEX.findAll(trimmed)) {
        val k = m.groupValues[1].lowercase(Locale.ROOT)
        val v = m.groupValues[2]
        if (k !in fallback && v.isNotBlank()) {
            fallback[k] = v
        }
    }
    return fallback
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
    val singleLine = raw.replace(Regex("""\s+"""), " ").trim()
    if (singleLine.isEmpty()) return ""
    return if (singleLine.length > maxChars) singleLine.take(maxChars - 1) + "…" else singleLine
}
