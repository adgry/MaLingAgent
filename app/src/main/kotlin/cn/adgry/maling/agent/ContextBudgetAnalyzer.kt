package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.data.Message
import java.io.File
import java.util.Locale

/** 上下文占用构成切片（供堆叠进度条与图例展示） */
data class ContextSlice(
    val label: String,
    val tokens: Long,
    val colorKey: String,
)

/** 上下文预算分析报告（W4-3 / W6-4） */
data class ContextBudgetReport(
    val totalTokens: Long,
    val maxContextTokens: Long,
    val usageRatio: Float,
    val slices: List<ContextSlice>,
    val activeMessageCount: Int,
    val hiddenBeforeBoundaryCount: Int,
    val enabledToolCount: Int,
    val cachedTokensLastTurn: Long,
    val pinnedMessageCount: Int = 0,
    val excludedMessageCount: Int = 0,
    val workspaceRagEnabled: Boolean = false,
)

/**
 * 纯 JVM 上下文预算分析引擎（W4-3）：
 * - CJK 感知 Token 估算（汉字/全角约 1.5 字符/token，ASCII/拉丁约 4 字符/token）；
 * - 精准按 [ChatSession.contextBoundaryMsgId] 区分有效历史与已隔离旧消息；
 * - 显式计入工具 Schema 开销（单工具平均 ~145 tokens），让用户直观看到 60 工具约占 8.7k tokens；
 * - 拆解系统提示、长期记忆、工具定义、固定文件、历史摘要与对话历史，并提取上轮服务端缓存命中。
 */
object ContextBudgetAnalyzer {

    const val KEY_SYSTEM = "system"
    const val KEY_MEMORY = "memory"
    const val KEY_TOOLS = "tools"
    const val KEY_PINNED = "pinned"
    const val KEY_RAG = "rag"
    const val KEY_SUMMARY = "summary"
    const val KEY_HISTORY = "history"

    /** 单个工具 JSON Schema（名称 + 描述 + 参数属性）的平均 Token 估算 */
    const val TOKENS_PER_TOOL_SCHEMA = 145L

    /** 未提供有效窗口上限时的兜底上下文窗口（128k） */
    const val DEFAULT_CONTEXT_WINDOW = 128_000L

    /** 视觉消息单张图片的近似 Token 开销 */
    const val TOKENS_PER_IMAGE = 1_024L

    /** 单条消息的角色与 JSON 结构封装开销 */
    const val MESSAGE_FRAMING_TOKENS = 4L

    /** 单个 tool_call 结构（id/name/arguments 键）的封装开销 */
    const val TOOL_CALL_FRAMING_TOKENS = 8L

    /** 工作区固定文件 UTF-8 字节到 Token 的折算比例（代码与中文均接近 ~4 字节/token） */
    const val BYTES_PER_PINNED_TOKEN = 4L

    /** 单固定文件上限（24 KB）与总预算上限（64 KB），与 AgentEngine / PinnedFilesPickerSheet 对齐 */
    const val PINNED_FILE_MAX_SINGLE_BYTES = 24L * 1024L
    const val PINNED_FILES_MAX_TOTAL_BYTES = 64L * 1024L

    /** 联网搜索指引片段的近似 Token 开销 */
    private const val WEB_SEARCH_GUIDANCE_TOKENS = 55L

    /** Wave 10：@知识库引用指引与未传入实时检索正文时的保守估算开销 */
    const val WORKSPACE_RAG_GUIDANCE_TOKENS = 42L
    const val WORKSPACE_RAG_ESTIMATED_TOKENS = 600L

    /**
     * W6-4：计算实际会注入上下文的固定工作区文件总字节数。
     * 严格校验规范路径在 workspaceRoot 内，跳过符号链接、点文件、二进制文件与超出 24KB/64KB 上限的项。
     */
    fun computePinnedWorkspaceBytes(workspaceRoot: File?, relPaths: List<String>): Long {
        if (workspaceRoot == null || relPaths.isEmpty()) return 0L
        val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return 0L
        if (!rootCanon.isDirectory) return 0L
        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else rootCanon.path + File.separator
        val seenCanon = HashSet<String>()
        var total = 0L
        for (raw in relPaths) {
            val canon = AgentEngine.resolveSafePinnedWorkspaceFile(rootCanon, rootPrefix, raw) ?: continue
            if (!seenCanon.add(canon.path)) continue
            val size = canon.length()
            if (size <= 0L || size > PINNED_FILE_MAX_SINGLE_BYTES) continue
            if (total + size > PINNED_FILES_MAX_TOTAL_BYTES) continue
            if (FileCheckpointRepo.isBinaryFile(canon)) continue
            total += size
        }
        return total
    }

    /**
     * CJK 感知纯 Kotlin Token 估算：
     * - CJK 表意文字、日韩假名/谚文、全角标点及辅助平面表情：按 1.5 字符 ≈ 1 token（即 2/3 token/字符）；
     * - ASCII / 拉丁字符及其他普通字符：按 4 字符 ≈ 1 token（即 1/4 token/字符）；
     * - 使用精确整数通分 `(cjk * 8 + other * 3 + 11) / 12` 向上取整，无浮点误差。
     */
    fun estimateTokens(text: String): Long {
        if (text.isBlank()) return 0L
        var cjkOrWideCount = 0L
        var otherCount = 0L
        var i = 0
        val len = text.length
        while (i < len) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (isCjkOrWideCodePoint(cp)) {
                cjkOrWideCount++
            } else {
                otherCount++
            }
        }
        if (cjkOrWideCount == 0L && otherCount == 0L) return 0L
        return ((cjkOrWideCount * 8L) + (otherCount * 3L) + 11L) / 12L
    }

    /** 根据会话覆盖档位与模型默认上限解析有效上下文窗口（恒 > 0） */
    fun resolveEffectiveWindow(session: ChatSession, modelContextLength: Int?): Long =
        session.contextOverride.takeIf { it > 0 }?.toLong()
            ?: modelContextLength?.takeIf { it > 0 }?.toLong()
            ?: DEFAULT_CONTEXT_WINDOW

    /**
     * W8-1 / Wave 22 (#327 P1 #3)：结合会话工具方案（及所属项目默认方案）与全局启用工具集，
     * 解析实际发往模型的有效工具总数（`chat_only` 返回 0，禁用所有内置与外部工具）。
     */
    fun resolveEffectiveToolCount(
        session: ChatSession,
        settings: AppSettings,
        externalToolCount: Int = 0,
    ): Int {
        val activeProject = AgentEngine.resolveProjectSpace(settings, session.folder)
        val effectiveProfile = session.toolProfile.ifBlank { activeProject?.defaultToolProfile.orEmpty() }
        val builtinCount = ToolsetProfiles.resolveEnabledTools(effectiveProfile, settings.enabledTools).size
        val extCount = if (ToolsetProfiles.allowsExternalTools(effectiveProfile)) {
            externalToolCount.coerceAtLeast(0)
        } else {
            0
        }
        return builtinCount + extCount
    }

    /** Wave 22 (#327 P1 #3)：合并会话与其所属项目的固定工作区文件列表（供 UI 预算检查器计算字节数） */
    fun resolvePinnedFilesForSession(session: ChatSession, settings: AppSettings): List<String> {
        val activeProject = AgentEngine.resolveProjectSpace(settings, session.folder)
        return AgentEngine.mergeProjectPinnedFiles(activeProject, session.pinnedWorkspaceFiles)
    }

    /**
     * 汇总当前会话的出站上下文预算构成。
     *
     * @param session 当前会话
     * @param settings 应用设置（决定 autoInjectMemory / safetyBoundary 及项目空间继承项）
     * @param systemPrompt 基础系统提示词（可含技能目录段落）
     * @param memoryText 自动注入的长期记忆文本（仅当 settings.autoInjectMemory=true 时计入）
     * @param enabledToolCount 当前启用并会发往模型的工具总数
     * @param effectiveWindow 当前有效上下文窗口上限（<=0 时回退会话覆盖或 128k 默认值）
     * @param pinnedWorkspaceBytes 固定注入工作区文件的总字节数（默认 0；若为 0 且传入 [workspaceRoot]，自动按项目+会话合并列表计算）
     */
    fun analyze(
        session: ChatSession,
        settings: AppSettings,
        systemPrompt: String,
        memoryText: String,
        enabledToolCount: Int,
        effectiveWindow: Long,
        pinnedWorkspaceBytes: Long = 0L,
        externalToolCount: Int? = null,
        workspaceRagText: String = "",
        workspaceRoot: File? = null,
    ): ContextBudgetReport {
        val maxWindow = when {
            effectiveWindow > 0L -> effectiveWindow
            session.contextOverride > 0 -> session.contextOverride.toLong()
            else -> DEFAULT_CONTEXT_WINDOW
        }

        // Wave 22 (#327 P1 #3)：完整解析所属项目空间的指令、工具方案、固定知识文件与 @知识库 RAG 继承
        val activeProject = AgentEngine.resolveProjectSpace(settings, session.folder)
        val effectiveToolProfile = session.toolProfile.ifBlank { activeProject?.defaultToolProfile.orEmpty() }
        val effectiveRagEnabled = session.workspaceRagEnabled || (activeProject?.workspaceRagEnabled == true)

        // 1. 系统提示：基础提示词 + 项目专属指令（若调用方尚未拼入）+ 会话内 system 消息 + 可选联网/安全边界片段
        val effectiveTools = ToolsetProfiles.resolveEnabledTools(effectiveToolProfile, settings.enabledTools)
        val projectSection = AgentEngine.buildProjectInstructionsSection(activeProject)
        val projectInstructionTokens = if (projectSection.isNotEmpty() && !systemPrompt.contains("[项目空间指令 ·")) {
            estimateTokens(projectSection)
        } else {
            0L
        }
        val extraSystemTokens = session.messages
            .asSequence()
            .filter { it.role == "system" && it.content.isNotBlank() }
            .sumOf { estimateTokens(it.content) }
        val safetyTokens = if (settings.safetyBoundary) estimateTokens(SAFETY_BOUNDARY) else 0L
        val webSearchTokens = if (session.webSearch && ("web_search" in effectiveTools)) WEB_SEARCH_GUIDANCE_TOKENS else 0L
        val systemTokens = estimateTokens(systemPrompt) + projectInstructionTokens + extraSystemTokens + safetyTokens + webSearchTokens

        // 2. 自动注入记忆
        val memoryTokens = if (settings.autoInjectMemory) estimateTokens(memoryText) else 0L

        // 3. 工具 Schema 定义开销（Wave 9 #131 P2 #9 + Wave 22：所有已知 ToolsetProfileId（含项目默认方案）均统一解析工具数）
        val resolvedProfile = ToolsetProfiles.findById(effectiveToolProfile)
        val safeToolCount = if (resolvedProfile != null) {
            val extCount = externalToolCount ?: settings.customTools.count { it.enabled }
            resolveEffectiveToolCount(
                session = session,
                settings = settings,
                externalToolCount = extCount,
            )
        } else {
            enabledToolCount.coerceAtLeast(0)
        }
        val toolsTokens = safeToolCount * TOKENS_PER_TOOL_SCHEMA

        // 4. 固定注入的工作区文件（支持项目+会话合并后的自动字节统计）
        val safePinnedBytes = when {
            pinnedWorkspaceBytes > 0L -> pinnedWorkspaceBytes
            workspaceRoot != null -> computePinnedWorkspaceBytes(
                workspaceRoot,
                AgentEngine.mergeProjectPinnedFiles(activeProject, session.pinnedWorkspaceFiles),
            )
            else -> 0L
        }
        val pinnedTokens = if (safePinnedBytes > 0L) {
            (safePinnedBytes + BYTES_PER_PINNED_TOKEN - 1L) / BYTES_PER_PINNED_TOKEN
        } else {
            0L
        }

        // 4.5 Wave 10 / Wave 22：会话或所属项目自动注入 @知识库 检索片段估算
        val ragTokens = if (effectiveRagEnabled) {
            if (workspaceRagText.isNotBlank()) {
                estimateTokens(workspaceRagText) + WORKSPACE_RAG_GUIDANCE_TOKENS
            } else {
                WORKSPACE_RAG_ESTIMATED_TOKENS
            }
        } else {
            0L
        }

        // 5. 历史压缩摘要
        val summaryTokens = session.summary
            ?.takeIf { it.isNotBlank() }
            ?.let { estimateTokens(it) }
            ?: 0L

        // 6. 上下文分割线切分 + W6-4 排除消息过滤：严格对齐 AgentEngine.filterActiveContextMessages
        val boundaryId = session.contextBoundaryMsgId?.takeIf { it.isNotBlank() }
        val boundaryIdx = if (boundaryId != null) {
            session.messages.indexOfFirst { it.id == boundaryId }
        } else {
            -1
        }
        val hiddenMessages: List<Message>
        val postBoundaryMessages: List<Message>
        if (boundaryIdx >= 0) {
            hiddenMessages = session.messages.subList(0, boundaryIdx + 1).filter { it.role != "system" }
            postBoundaryMessages = session.messages.subList(boundaryIdx + 1, session.messages.size).filter { it.role != "system" }
        } else {
            hiddenMessages = emptyList()
            postBoundaryMessages = session.messages.filter { it.role != "system" }
        }

        val activeMessages = AgentEngine.filterActiveContextMessages(postBoundaryMessages, null)
        val pinnedMessageCount = activeMessages.count { it.pinnedInContext }
        val excludedMessageCount = postBoundaryMessages.count { it.excludedFromContext }

        val historyTokens = activeMessages.sumOf { estimateMessageTokens(it) }

        // 7. 最近一轮已结算助手消息的服务端缓存命中 Token
        val cachedTokensLastTurn = activeMessages
            .lastOrNull { it.role == "assistant" && (it.inputTokens > 0L || it.outputTokens > 0L || it.cachedTokens > 0L) }
            ?.cachedTokens
            ?.coerceAtLeast(0L)
            ?: 0L

        val slices = buildList {
            if (systemTokens > 0L) add(ContextSlice(label = "系统提示", tokens = systemTokens, colorKey = KEY_SYSTEM))
            if (memoryTokens > 0L) add(ContextSlice(label = "长期记忆", tokens = memoryTokens, colorKey = KEY_MEMORY))
            if (toolsTokens > 0L) add(ContextSlice(label = "工具定义", tokens = toolsTokens, colorKey = KEY_TOOLS))
            if (pinnedTokens > 0L) add(ContextSlice(label = "固定文件", tokens = pinnedTokens, colorKey = KEY_PINNED))
            if (ragTokens > 0L) add(ContextSlice(label = "知识库检索", tokens = ragTokens, colorKey = KEY_RAG))
            if (summaryTokens > 0L) add(ContextSlice(label = "历史摘要", tokens = summaryTokens, colorKey = KEY_SUMMARY))
            if (historyTokens > 0L) add(ContextSlice(label = "对话历史", tokens = historyTokens, colorKey = KEY_HISTORY))
        }

        val totalTokens = slices.sumOf { it.tokens }
        val usageRatio = (totalTokens.toDouble() / maxWindow.toDouble()).toFloat().coerceAtLeast(0f)

        return ContextBudgetReport(
            totalTokens = totalTokens,
            maxContextTokens = maxWindow,
            usageRatio = usageRatio,
            slices = slices,
            activeMessageCount = activeMessages.size,
            hiddenBeforeBoundaryCount = hiddenMessages.size,
            enabledToolCount = safeToolCount,
            cachedTokensLastTurn = cachedTokensLastTurn,
            pinnedMessageCount = pinnedMessageCount,
            excludedMessageCount = excludedMessageCount,
            workspaceRagEnabled = effectiveRagEnabled,
        )
    }

    /** 格式化已用 Token 数为紧凑字符串（如 12.4k / 850） */
    fun formatTokenCount(tokens: Long): String {
        val safe = tokens.coerceAtLeast(0L)
        return if (safe >= 1_000L) {
            String.format(Locale.US, "%.1fk", safe / 1_000.0)
        } else {
            safe.toString()
        }
    }

    /** 格式化上下文窗口上限（如 1048k / 128k / 32k） */
    fun formatWindowCap(maxTokens: Long): String {
        val safe = maxTokens.coerceAtLeast(0L)
        return if (safe >= 1_000L) {
            "${safe / 1_000L}k"
        } else {
            safe.toString()
        }
    }

    private fun estimateMessageTokens(m: Message): Long = when (m.role) {
        "user" -> {
            val body = m.llmContent ?: m.content
            val textTok = estimateTokens(body)
            val imgTok = m.imagePaths.size.toLong() * TOKENS_PER_IMAGE
            if (textTok == 0L && imgTok == 0L) 0L else textTok + imgTok + MESSAGE_FRAMING_TOKENS
        }
        "assistant" -> {
            val textTok = estimateTokens(m.content)
            val toolCallTok = m.toolCalls.sumOf { tc ->
                estimateTokens(tc.name) + estimateTokens(tc.argsJson) + TOOL_CALL_FRAMING_TOKENS
            }
            // Anthropic 多轮工具调用需回传带签名的 thinking 块；普通推理文本不回传
            val signedThinkingTok = if (!m.thinkingSignature.isNullOrBlank() && !m.thinking.isNullOrBlank()) {
                estimateTokens(m.thinking)
            } else {
                0L
            }
            if (textTok == 0L && toolCallTok == 0L && signedThinkingTok == 0L) {
                0L
            } else {
                textTok + toolCallTok + signedThinkingTok + MESSAGE_FRAMING_TOKENS
            }
        }
        "tool" -> {
            val resTok = estimateTokens(m.toolResult.orEmpty())
            val nameTok = estimateTokens(m.toolName.orEmpty())
            resTok + nameTok + MESSAGE_FRAMING_TOKENS
        }
        else -> {
            val textTok = estimateTokens(m.content)
            if (textTok == 0L) 0L else textTok + MESSAGE_FRAMING_TOKENS
        }
    }

    private fun isCjkOrWideCodePoint(cp: Int): Boolean =
        cp in 0x4E00..0x9FFF ||      // CJK 统一表意文字
            cp in 0x3400..0x4DBF ||  // CJK 扩展 A
            cp in 0xF900..0xFAFF ||  // CJK 兼容表意文字
            cp in 0x3000..0x30FF ||  // CJK 标点与日文假名
            cp in 0xFF00..0xFFEF ||  // 全角符号与标点（，。！？等）
            cp in 0xAC00..0xD7AF ||  // 韩文音节
            cp in 0x20000..0x2FA1F || // CJK 扩展 B–F 及兼容补充
            cp > 0xFFFF              // 辅助平面表情符号等高 Token 字符
}
