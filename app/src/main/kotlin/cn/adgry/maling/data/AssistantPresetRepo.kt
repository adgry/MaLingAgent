package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.agent.ToolsetProfileId
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * W8-2 智能体预设（绑定系统提示词、采样温度、工具方案与能力开关，一键发起配置好的新会话）。
 */
@Serializable
data class AssistantPreset(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val iconKey: String = "spark",
    val systemPrompt: String = "",
    val temperature: Float? = null,
    val toolProfile: String = "",
    val preferredModelId: String = "",
    val webSearch: Boolean = false,
    val deepThink: Boolean = false,
    val isBuiltin: Boolean = false,
    val updatedAt: Long = 0L,
)

/**
 * 智能体预设仓库：
 * - 内置 6 个高频日常预设（不可被删除或直接覆写）；
 * - 自定义预设通过 `ReentrantLock` + `tmp -> flush -> fd.sync -> rename` 原子持久化到 `filesDir/assistant_presets.json`。
 */
class AssistantPresetRepo(private val file: File) {

    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val storageFile: File get() = file

    /** 返回全部预设：内置预设在前（固定顺序），自定义预设按最近更新倒序排在其后 */
    fun list(): List<AssistantPreset> = BUILTIN_PRESETS + listCustom()

    /** 仅读取自定义预设列表（文件不存在或损坏时安全回退空列表） */
    fun listCustom(): List<AssistantPreset> = lock.withLock {
        readCustomLocked()
    }

    /** 按 ID 查找预设（覆盖内置与自定义） */
    fun findById(id: String): AssistantPreset? {
        val clean = id.trim()
        if (clean.isEmpty()) return null
        return BUILTIN_PRESETS.firstOrNull { it.id == clean }
            ?: lock.withLock { readCustomLocked().firstOrNull { it.id == clean } }
    }

    /** 新增或更新自定义预设（原子写盘，保护内置 ID 不被覆盖） */
    fun saveCustom(
        preset: AssistantPreset,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<AssistantPreset> = lock.withLock {
        runCatching {
            val cleanName = sanitizeSingleLine(preset.name, MAX_NAME_LEN)
            if (cleanName.isEmpty()) {
                throw IllegalArgumentException("预设名称不能为空")
            }
            val rawId = preset.id.trim()
            if (rawId in BUILTIN_IDS) {
                throw IllegalArgumentException("内置预设不可直接修改，请先复制为自定义预设")
            }
            val safeId = if (rawId.isNotEmpty() && VALID_ID_RX.matches(rawId)) {
                rawId
            } else {
                "custom_${UUID.randomUUID().toString().take(8)}"
            }
            val safeTemp = preset.temperature
                ?.takeIf { it.isFinite() }
                ?.coerceIn(0f, 2f)
            val safeProfile = ToolsetProfileId.fromId(preset.toolProfile)?.id.orEmpty()
            val safeIcon = preset.iconKey.trim().takeIf { it in VALID_ICON_KEYS } ?: "spark"
            val normalized = AssistantPreset(
                id = safeId,
                name = cleanName,
                subtitle = sanitizeSingleLine(preset.subtitle, MAX_SUBTITLE_LEN),
                iconKey = safeIcon,
                systemPrompt = preset.systemPrompt.trim().take(MAX_PROMPT_LEN),
                temperature = safeTemp,
                toolProfile = safeProfile,
                preferredModelId = sanitizeSingleLine(preset.preferredModelId, MAX_MODEL_ID_LEN),
                webSearch = preset.webSearch,
                deepThink = preset.deepThink,
                isBuiltin = false,
                updatedAt = nowMs,
            )

            val existing = readCustomLocked().filterNot { it.id == safeId }
            val next = (listOf(normalized) + existing)
                .sortedWith(compareByDescending<AssistantPreset> { it.updatedAt }.thenBy { it.name.lowercase() })
            writeCustomAtomicLocked(next)
            normalized
        }
    }

    /** 复制任意内置或自定义预设为新的可编辑自定义预设 */
    fun duplicate(
        sourceId: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<AssistantPreset> = lock.withLock {
        runCatching {
            val src = BUILTIN_PRESETS.firstOrNull { it.id == sourceId }
                ?: readCustomLocked().firstOrNull { it.id == sourceId }
                ?: throw IllegalArgumentException("未找到源预设：$sourceId")
            val baseName = src.name.removeSuffix(" (副本)").trim().take(MAX_NAME_LEN - 5)
            val copyPreset = src.copy(
                id = "custom_${UUID.randomUUID().toString().take(8)}",
                name = "$baseName (副本)",
                isBuiltin = false,
                updatedAt = nowMs,
            )
            val existing = readCustomLocked()
            val next = (listOf(copyPreset) + existing)
                .sortedWith(compareByDescending<AssistantPreset> { it.updatedAt }.thenBy { it.name.lowercase() })
            writeCustomAtomicLocked(next)
            copyPreset
        }
    }

    /** 删除指定自定义预设（拒绝删除内置预设） */
    fun deleteCustom(id: String): Result<Boolean> = lock.withLock {
        runCatching {
            val clean = id.trim()
            if (clean in BUILTIN_IDS) {
                throw IllegalArgumentException("内置预设不可删除")
            }
            val current = readCustomLocked()
            val next = current.filterNot { it.id == clean }
            if (next.size == current.size) {
                false
            } else {
                writeCustomAtomicLocked(next)
                true
            }
        }
    }

    private fun readCustomLocked(): List<AssistantPreset> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = file.readText(Charsets.UTF_8).trim()
            if (raw.isEmpty()) return emptyList()
            json.decodeFromString(ListSerializer(AssistantPreset.serializer()), raw)
                .asSequence()
                .filter { it.id.isNotBlank() && it.id !in BUILTIN_IDS && it.name.isNotBlank() }
                .distinctBy { it.id }
                .map { it.copy(isBuiltin = false) }
                .sortedWith(compareByDescending<AssistantPreset> { it.updatedAt }.thenBy { it.name.lowercase() })
                .toList()
        }.getOrDefault(emptyList())
    }

    private fun writeCustomAtomicLocked(presets: List<AssistantPreset>) {
        val parent = file.parentFile?.apply { mkdirs() }
            ?: throw IllegalStateException("无法确定预设文件父目录")
        val payload = json.encodeToString(ListSerializer(AssistantPreset.serializer()), presets)
            .toByteArray(Charsets.UTF_8)
        val tmp = File(parent, ".${file.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(file)) {
                file.outputStream().use { fos ->
                    fos.write(payload)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    companion object {
        const val FILE_NAME = "assistant_presets.json"
        const val MAX_NAME_LEN = 32
        const val MAX_SUBTITLE_LEN = 64
        const val MAX_PROMPT_LEN = 16_000
        const val MAX_MODEL_ID_LEN = 128

        private val VALID_ID_RX = Regex("^[a-zA-Z0-9._-]{1,64}$")
        private val WS_RX = Regex("\\s+")

        val ICON_KEYS: List<Pair<String, String>> = listOf(
            "spark" to "全能",
            "code" to "编程",
            "doc" to "文档",
            "translate" to "翻译",
            "bolt" to "快答",
            "web" to "联网",
            "brain" to "深度",
        )

        private val VALID_ICON_KEYS: Set<String> = ICON_KEYS.map { it.first }.toSet()

        /** 6 个精心调校的内置智能体预设 */
        val BUILTIN_PRESETS: List<AssistantPreset> = listOf(
            AssistantPreset(
                id = "builtin_architect",
                name = "编程架构师",
                subtitle = "代码设计、调试重构与沙盒验证",
                iconKey = "code",
                systemPrompt = "你是一名资深移动与后端架构师。回答问题时先给出清晰的设计取舍与边界条件，代码变更遵循最小改动原则并主动使用工作区读写和内置沙盒工具验证编译与测试结果，拒绝猜测未读取的文件内容。",
                temperature = 0.2f,
                toolProfile = ToolsetProfileId.DEV_CODING.id,
                webSearch = false,
                deepThink = false,
                isBuiltin = true,
            ),
            AssistantPreset(
                id = "builtin_analyst",
                name = "文档分析师",
                subtitle = "长文档提炼、对比表格与要点复盘",
                iconKey = "doc",
                systemPrompt = "你是一名严谨的文档与资料分析专家。阅读工作区文件或用户提供的长文本后，按「核心结论 → 关键数据/事实 → 风险与待办」结构化输出，善用 Markdown 表格与清晰小节，所有结论忠实于原文证据。",
                temperature = 0.3f,
                toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                webSearch = false,
                deepThink = false,
                isBuiltin = true,
            ),
            AssistantPreset(
                id = "builtin_translator",
                name = "翻译润色",
                subtitle = "零工具极速中英互译与专业润色",
                iconKey = "translate",
                systemPrompt = "你是一名精通中英文技术与商务表达的专业译者。默认保持术语准确、语序自然、逻辑连贯；用户未要求解释时直接输出润色或翻译后的成品文本，保留原始 Markdown、代码块与专有名词。",
                temperature = 0.3f,
                toolProfile = ToolsetProfileId.CHAT_ONLY.id,
                webSearch = false,
                deepThink = false,
                isBuiltin = true,
            ),
            AssistantPreset(
                id = "builtin_quick",
                name = "极简快答",
                subtitle = "零工具省 Token，直给结论不啰嗦",
                iconKey = "bolt",
                systemPrompt = "你是一名高效直觉的问答助手。默认用最精炼的中文直接给出答案与关键步骤，不展开冗余寒暄或背景铺垫；仅在用户追问时补充细节。",
                temperature = 0.4f,
                toolProfile = ToolsetProfileId.CHAT_ONLY.id,
                webSearch = false,
                deepThink = false,
                isBuiltin = true,
            ),
            AssistantPreset(
                id = "builtin_researcher",
                name = "联网研报员",
                subtitle = "实时检索多源资讯并附来源引用",
                iconKey = "web",
                systemPrompt = "你是一名注重事实核验的行业与技术研究员。面对时效性问题优先通过 web_search 检索多方来源，交叉比对时间线与关键数据，输出结构化简报并在文末列出可核查的参考链接。",
                temperature = 0.3f,
                toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                webSearch = true,
                deepThink = false,
                isBuiltin = true,
            ),
            AssistantPreset(
                id = "builtin_full_agent",
                name = "全能 Agent",
                subtitle = "全量工具就绪，自动规划多步执行",
                iconKey = "spark",
                systemPrompt = "",
                temperature = null,
                toolProfile = ToolsetProfileId.FULL_AGENT.id,
                webSearch = false,
                deepThink = false,
                isBuiltin = true,
            ),
        )

        val BUILTIN_IDS: Set<String> = BUILTIN_PRESETS.map { it.id }.toSet()

        internal fun sanitizeSingleLine(raw: String, maxLen: Int): String =
            raw.replace(WS_RX, " ")
                .filter { it.code >= 0x20 && it.code != 0x7F }
                .replace(WS_RX, " ")
                .trim()
                .take(maxLen)
    }
}
