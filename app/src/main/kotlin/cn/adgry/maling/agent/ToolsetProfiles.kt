package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings

/**
 * W8-1 内置工具配置方案标识（支持按会话或全局一键切换工具集，控制 Schema Token 预算）。
 */
enum class ToolsetProfileId(
    val id: String,
    val label: String,
    val subtitle: String,
) {
    CHAT_ONLY(
        id = "chat_only",
        label = "纯对话",
        subtitle = "关闭全部工具与外部扩展，零 Schema 占用",
    ),
    LIGHT_OFFICE(
        id = "light_office",
        label = "轻办公",
        subtitle = "工作区文档、联网搜索与长期记忆",
    ),
    DEV_CODING(
        id = "dev_coding",
        label = "开发编程",
        subtitle = "全量文件读写、Linux/Python/Node 沙盒与终端",
    ),
    FULL_AGENT(
        id = "full_agent",
        label = "全能 Agent",
        subtitle = "启用全部内置工具、媒体生成与无障碍能力",
    );

    companion object {
        fun fromId(raw: String?): ToolsetProfileId? {
            val norm = raw?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            return entries.firstOrNull { it.id == norm }
        }
    }
}

/** 单个工具配置方案的完整定义 */
data class ToolsetProfile(
    val id: ToolsetProfileId,
    val tools: Set<String>,
    val allowExternalTools: Boolean,
) {
    val toolCount: Int get() = tools.size
    val estimatedSchemaTokens: Long get() = tools.size.toLong() * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA
}

/**
 * 工具配置方案单一事实源（供 `AgentEngine` 出站请求与 `ContextBudgetAnalyzer` 预算展示共用，
 * 确保界面估算与真实发往模型的工具列表完全一致）。
 */
object ToolsetProfiles {

    private val LIGHT_OFFICE_TOOLS: Set<String> = setOf(
        "fs_read", "fs_write", "fs_edit", "fs_list", "fs_find", "fs_grep", "fs_mkdir", "fs_rename",
        "workspace_rag_search",
        "web_search", "browser_render", "http_request",
        "memory_save", "memory_read", "skill_list", "skill_read",
    )

    private val DEV_CODING_TOOLS: Set<String> = setOf(
        // 全量 16 个工作区文件系统工具
        "fs_read", "fs_write", "fs_edit", "fs_list", "fs_delete",
        "fs_copy", "fs_move", "fs_mkdir", "fs_rename", "fs_grep", "fs_find",
        "fs_chmod", "fs_tail", "fs_head", "fs_stat", "fs_wc",
        // 工作区知识库、沙盒、终端、SSH、搜索、记忆与技能
        "workspace_rag_search",
        "linux_exec", "shell_exec", "python_run", "node_run",
        "sandbox_pkg_install", "pipeline_run", "bg_list", "bg_kill",
        "ssh_exec", "web_search",
        "memory_save", "memory_read", "skill_list", "skill_read",
    )

    val all: List<ToolsetProfile> = listOf(
        ToolsetProfile(
            id = ToolsetProfileId.CHAT_ONLY,
            tools = emptySet(),
            allowExternalTools = false,
        ),
        ToolsetProfile(
            id = ToolsetProfileId.LIGHT_OFFICE,
            tools = LIGHT_OFFICE_TOOLS,
            allowExternalTools = true,
        ),
        ToolsetProfile(
            id = ToolsetProfileId.DEV_CODING,
            tools = DEV_CODING_TOOLS,
            allowExternalTools = true,
        ),
        ToolsetProfile(
            id = ToolsetProfileId.FULL_AGENT,
            tools = AppSettings.defaultTools(),
            allowExternalTools = true,
        ),
    )

    private val byId: Map<ToolsetProfileId, ToolsetProfile> = all.associateBy { it.id }

    /** 按枚举获取方案定义 */
    fun of(id: ToolsetProfileId): ToolsetProfile = byId.getValue(id)

    /** 按持久化字符串 ID 查找方案（空串或未知值返回 null） */
    fun findById(raw: String?): ToolsetProfile? = ToolsetProfileId.fromId(raw)?.let { byId[it] }

    /**
     * 解析当前会话实际生效的内置工具集合：
     * - `sessionProfile` 为空或未识别时继承全局 `globalEnabled`；
     * - 否则返回对应方案的确定性工具集（如 `"chat_only"` 返回 `emptySet()`）。
     */
    fun resolveEnabledTools(sessionProfile: String, globalEnabled: Set<String>): Set<String> {
        val profile = findById(sessionProfile) ?: return globalEnabled
        return profile.tools
    }

    /**
     * 当前方案是否允许注入外部工具（MCP / 插件 / 自定义 shell 工具）：
     * 仅 `"chat_only"` 明确禁止以实现真正的 0 工具纯对话。
     */
    fun allowsExternalTools(sessionProfile: String): Boolean =
        findById(sessionProfile)?.allowExternalTools ?: true

    /** 根据工具集合反推匹配的内置方案 ID（若为用户自定义组合则返回 null） */
    fun inferProfile(enabled: Set<String>): String? =
        all.firstOrNull { it.tools == enabled }?.id?.id

    /** 估算从当前 `fromCount` 个工具切换到 `toProfile` 可节省的 Schema Token 数（恒 >= 0） */
    fun estimateSavedTokens(fromCount: Int, toProfile: ToolsetProfileId): Long {
        val targetCount = of(toProfile).toolCount
        val reduced = (fromCount.coerceAtLeast(0) - targetCount).coerceAtLeast(0)
        return reduced.toLong() * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA
    }

    /** 格式化节省量提示（如 `"省 ~8.8k tok"`；未节省时返回空串） */
    fun formatSavedBadge(savedTokens: Long): String {
        if (savedTokens <= 0L) return ""
        return "省 ~${ContextBudgetAnalyzer.formatTokenCount(savedTokens)} tok"
    }
}
