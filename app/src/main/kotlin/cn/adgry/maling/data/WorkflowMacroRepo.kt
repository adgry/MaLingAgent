package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.agent.ToolsetProfileId
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 多步工作流的单个执行步骤 */
@Serializable
data class WorkflowStep(
    val title: String,
    val promptTemplate: String,
)

/**
 * W12-1 多步智能体工作流宏（串联多个提示词步骤，支持用户输入变量与 `{{prev_output}}` 自动衔接）。
 */
@Serializable
data class WorkflowMacro(
    val id: String,
    val name: String,
    val description: String = "",
    val iconKey: String = "auto_awesome",
    val toolProfile: String = "",
    val steps: List<WorkflowStep>,
    val isBuiltin: Boolean = false,
    val createdAt: Long = 0L,
)

/**
 * 多步工作流仓库：
 * - 内置 4 套精选多步工作流（不可删除或直接覆写，支持复制为自定义版本）；
 * - 自定义工作流通过 `ReentrantLock` + `tmp -> flush -> fd.sync -> rename` 原子持久化到 `filesDir/workflow_macros.json`，
 *   读取强制 4 MB 上界防损坏或异常大文件触发 OOM。
 */
class WorkflowMacroRepo(private val file: File) {

    constructor(context: Context) : this(File(context.filesDir, FILE_NAME))

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val storageFile: File get() = file

    /** 返回全部工作流：内置精选在前，自定义工作流按创建时间倒序排在其后 */
    fun loadAll(): List<WorkflowMacro> = BUILTIN_MACROS + loadCustom()

    /** 仅加载自定义工作流（文件不存在、超限或损坏时安全回退空列表） */
    fun loadCustom(): List<WorkflowMacro> = lock.withLock {
        readCustomLocked()
    }

    /** 按 ID 查找工作流（覆盖内置与自定义） */
    fun findById(id: String): WorkflowMacro? {
        val clean = id.trim()
        if (clean.isEmpty()) return null
        return BUILTIN_MACROS.firstOrNull { it.id == clean }
            ?: lock.withLock { readCustomLocked().firstOrNull { it.id == clean } }
    }

    /** 新增或更新自定义工作流（原子写盘，保护内置 ID 不被覆写） */
    fun saveCustom(
        macro: WorkflowMacro,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<WorkflowMacro> = lock.withLock {
        runCatching {
            val normalized = normalizeCustomMacro(macro, nowMs, rejectBuiltin = true)
            val existing = readCustomLocked().filterNot { it.id == normalized.id }
            val next = (listOf(normalized) + existing)
                .sortedWith(compareByDescending<WorkflowMacro> { it.createdAt }.thenBy { it.name.lowercase() })
                .take(MAX_CUSTOM_MACROS)
            writeCustomAtomicLocked(next)
            normalized
        }
    }

    /** 复制任意内置或自定义工作流为新的可编辑自定义工作流 */
    fun duplicate(
        macro: WorkflowMacro,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<WorkflowMacro> = lock.withLock {
        runCatching {
            val baseName = sanitizeSingleLine(macro.name, MAX_NAME_LEN)
                .removeSuffix(" (副本)")
                .trim()
                .ifEmpty { "工作流" }
                .take(MAX_NAME_LEN - 5)
            val copyDraft = macro.copy(
                id = "wf_${UUID.randomUUID().toString().take(8)}",
                name = "$baseName (副本)",
                isBuiltin = false,
                createdAt = nowMs,
            )
            val normalized = normalizeCustomMacro(copyDraft, nowMs, rejectBuiltin = false)
            val existing = readCustomLocked()
            val next = (listOf(normalized) + existing)
                .sortedWith(compareByDescending<WorkflowMacro> { it.createdAt }.thenBy { it.name.lowercase() })
                .take(MAX_CUSTOM_MACROS)
            writeCustomAtomicLocked(next)
            normalized
        }
    }

    /** 删除指定自定义工作流（拒绝删除内置工作流） */
    fun deleteCustom(id: String): Result<Boolean> = lock.withLock {
        runCatching {
            val clean = id.trim()
            if (clean in BUILTIN_IDS) {
                throw IllegalArgumentException("内置工作流不可删除")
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

    /** 整体替换自定义工作流列表（供导入/备份还原或批量同步使用，自动过滤非法项与内置 ID） */
    fun replaceCustomMacros(
        list: List<WorkflowMacro>,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<List<WorkflowMacro>> = lock.withLock {
        runCatching {
            val cleaned = list.asSequence()
                .filter { it.id.trim() !in BUILTIN_IDS }
                .mapNotNull { candidate ->
                    runCatching { normalizeCustomMacro(candidate, nowMs, rejectBuiltin = true) }.getOrNull()
                }
                .distinctBy { it.id }
                .sortedWith(compareByDescending<WorkflowMacro> { it.createdAt }.thenBy { it.name.lowercase() })
                .take(MAX_CUSTOM_MACROS)
                .toList()
            writeCustomAtomicLocked(cleaned)
            cleaned
        }
    }

    private fun normalizeCustomMacro(
        macro: WorkflowMacro,
        nowMs: Long,
        rejectBuiltin: Boolean,
    ): WorkflowMacro {
        val cleanName = sanitizeSingleLine(macro.name, MAX_NAME_LEN)
        if (cleanName.isEmpty()) {
            throw IllegalArgumentException("工作流名称不能为空")
        }
        val rawId = macro.id.trim()
        if (rejectBuiltin && rawId in BUILTIN_IDS) {
            throw IllegalArgumentException("内置工作流不可直接修改，请先复制为自定义工作流")
        }
        val safeId = if (rawId.isNotEmpty() && rawId !in BUILTIN_IDS && VALID_ID_RX.matches(rawId)) {
            rawId
        } else {
            "wf_${UUID.randomUUID().toString().take(8)}"
        }
        val cleanSteps = macro.steps
            .take(MAX_STEPS)
            .mapIndexedNotNull { idx, step ->
                val prompt = step.promptTemplate.trim().take(MAX_STEP_PROMPT_LEN)
                if (prompt.isEmpty()) return@mapIndexedNotNull null
                val title = sanitizeSingleLine(step.title, MAX_STEP_TITLE_LEN)
                    .ifEmpty { "步骤 ${idx + 1}" }
                WorkflowStep(title = title, promptTemplate = prompt)
            }
        if (cleanSteps.isEmpty()) {
            throw IllegalArgumentException("工作流至少需要 1 个包含有效提示词的步骤")
        }
        val safeIcon = macro.iconKey.trim().takeIf { it in VALID_ICON_KEYS } ?: "auto_awesome"
        val safeProfile = ToolsetProfileId.fromId(macro.toolProfile)?.id.orEmpty()
        val safeCreatedAt = if (rawId.isEmpty() || macro.createdAt <= 0L) nowMs else macro.createdAt
        return WorkflowMacro(
            id = safeId,
            name = cleanName,
            description = sanitizeSingleLine(macro.description, MAX_DESC_LEN),
            iconKey = safeIcon,
            toolProfile = safeProfile,
            steps = cleanSteps,
            isBuiltin = false,
            createdAt = safeCreatedAt,
        )
    }

    private fun readCustomLocked(): List<WorkflowMacro> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = readBoundedUtf8(file, MAX_FILE_BYTES)?.trim().orEmpty()
            if (raw.isEmpty()) return emptyList()
            json.decodeFromString(ListSerializer(WorkflowMacro.serializer()), raw)
                .asSequence()
                .filter { it.id.isNotBlank() && it.id.trim() !in BUILTIN_IDS }
                .mapNotNull { m ->
                    runCatching { normalizeCustomMacro(m, m.createdAt.takeIf { ts -> ts > 0L } ?: 0L, rejectBuiltin = true) }
                        .getOrNull()
                }
                .distinctBy { it.id }
                .sortedWith(compareByDescending<WorkflowMacro> { it.createdAt }.thenBy { it.name.lowercase() })
                .take(MAX_CUSTOM_MACROS)
                .toList()
        }.getOrDefault(emptyList())
    }

    private fun writeCustomAtomicLocked(macros: List<WorkflowMacro>) {
        val parent = file.parentFile?.apply { mkdirs() }
            ?: throw IllegalStateException("无法确定工作流文件父目录")
        val payload = json.encodeToString(ListSerializer(WorkflowMacro.serializer()), macros)
            .toByteArray(Charsets.UTF_8)
        if (payload.size.toLong() > MAX_FILE_BYTES) {
            throw IllegalArgumentException("工作流数据超过 4MB 上限，请精简步骤内容")
        }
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
        const val FILE_NAME = "workflow_macros.json"
        const val MAX_FILE_BYTES = 4L * 1024L * 1024L // 4 MB
        const val MAX_CUSTOM_MACROS = 100
        const val MAX_STEPS = 10
        const val MAX_NAME_LEN = 40
        const val MAX_DESC_LEN = 120
        const val MAX_STEP_TITLE_LEN = 48
        const val MAX_STEP_PROMPT_LEN = 12_000

        private const val IO_BUF_SIZE = 16 * 1024
        private val VALID_ID_RX = Regex("^[a-zA-Z0-9._-]{1,64}$")
        private val WS_RX = Regex("\\s+")

        val ICON_KEYS: List<Pair<String, String>> = listOf(
            "auto_awesome" to "智能",
            "search" to "调研",
            "code" to "代码",
            "description" to "文档",
            "translate" to "多语",
            "bolt" to "效率",
        )

        private val VALID_ICON_KEYS: Set<String> = ICON_KEYS.map { it.first }.toSet()

        /** 4 套精选内置多步智能体工作流 */
        val BUILTIN_MACROS: List<WorkflowMacro> = listOf(
            WorkflowMacro(
                id = "builtin_deep_research",
                name = "深度调研简报",
                description = "先多源检索事实与数据，再交叉比对洞察，最终产出结构化调研简报",
                iconKey = "search",
                toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                steps = listOf(
                    WorkflowStep(
                        title = "多源检索事实与数据",
                        promptTemplate = "请围绕主题「{{topic}}」展开系统资料调研（如可用请优先使用联网搜索与知识库工具）。请收集可核验的关键事实、时间线、代表方案/数据指标以及不同观点，按来源清晰列出原始笔记，不臆造未查证信息。",
                    ),
                    WorkflowStep(
                        title = "交叉对比与核心洞察",
                        promptTemplate = "基于上一步关于「{{topic}}」的调研笔记：\n\n{{prev_output}}\n\n请进行交叉核验与深度分析：提炼 3-5 条核心洞察，用 Markdown 表格对比关键维度与优劣势，并明确标出信息缺口或潜在风险。",
                    ),
                    WorkflowStep(
                        title = "生成结构化调研简报",
                        promptTemplate = "请整合以下关于「{{topic}}」的分析结果，输出一份可直接汇报的中文调研简报：\n\n{{prev_output}}\n\n要求包含：1）一页纸核心结论；2）关键数据与对比表；3）风险与落地建议；4）参考来源清单。",
                    ),
                ),
                isBuiltin = true,
                createdAt = 1L,
            ),
            WorkflowMacro(
                id = "builtin_code_review",
                name = "代码审查与重构",
                description = "先定位逻辑缺陷与安全隐患，再给出最小重构方案并补充回归测试清单",
                iconKey = "code",
                toolProfile = ToolsetProfileId.DEV_CODING.id,
                steps = listOf(
                    WorkflowStep(
                        title = "定位缺陷与安全风险",
                        promptTemplate = "请针对目标「{{target}}」执行全面代码审查（请读取相关工作区源码核实，勿凭空猜测）。按 P0/P1/P2 分级列出逻辑漏洞、并发竞态、资源泄漏、边界条件与安全隐患，并注明具体位置与复现路径。",
                    ),
                    WorkflowStep(
                        title = "最小化重构方案",
                        promptTemplate = "基于上一步对「{{target}}」的审查报告：\n\n{{prev_output}}\n\n请按最小改动原则给出具体重构与修复方案，提供清晰的关键代码片段或补丁说明，确保兼容性并消除所有 P0/P1 问题。",
                    ),
                    WorkflowStep(
                        title = "回归测试与验收清单",
                        promptTemplate = "结合以下对「{{target}}」的修复方案：\n\n{{prev_output}}\n\n请编写覆盖核心路径与边界条件的单元测试用例设计，并给出分项验收检查清单。",
                    ),
                ),
                isBuiltin = true,
                createdAt = 2L,
            ),
            WorkflowMacro(
                id = "builtin_doc_digest",
                name = "文档精读与思维导图",
                description = "精读长文档提炼结构要点，生成 Mermaid 思维导图并整理行动复盘清单",
                iconKey = "description",
                toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                steps = listOf(
                    WorkflowStep(
                        title = "结构化提炼核心要点",
                        promptTemplate = "请精读「{{doc_topic}}」（如为工作区文件路径请先读取文件内容，否则直接依据提供的材料分析）。忠实原文提炼：核心主旨、章节脉络、关键数据/术语定义与重要结论。",
                    ),
                    WorkflowStep(
                        title = "绘制 Mermaid 思维导图",
                        promptTemplate = "基于上一步关于「{{doc_topic}}」的精读提炼：\n\n{{prev_output}}\n\n请输出一张清晰的分层 Mermaid 思维导图（使用 ```mermaid 代码块与 flowchart TD / mindmap 语法，节点文字简明扼要，避免特殊未转义符号），便于直接在成品预览中查看。",
                    ),
                    WorkflowStep(
                        title = "复盘问答与行动清单",
                        promptTemplate = "结合以下关于「{{doc_topic}}」的要点与脑图：\n\n{{prev_output}}\n\n请总结 3-5 个值得深入思考的复盘问题，以及按优先级排序的可执行待办清单。",
                    ),
                ),
                isBuiltin = true,
                createdAt = 3L,
            ),
            WorkflowMacro(
                id = "builtin_multilingual_polish",
                name = "专业多语润色终稿",
                description = "零工具极速三步精修：先直译对齐术语，再挑刺打磨地道表达，最后输出可发布终稿",
                iconKey = "translate",
                toolProfile = ToolsetProfileId.CHAT_ONLY.id,
                steps = listOf(
                    WorkflowStep(
                        title = "精准直译与术语对齐",
                        promptTemplate = "请将以下内容精准翻译/改写为「{{target_lang}}」，保留原有 Markdown 格式、代码块与专有名词，并在文末附上关键术语对照表：\n\n{{text}}",
                    ),
                    WorkflowStep(
                        title = "地道表达与语病挑刺",
                        promptTemplate = "请以「{{target_lang}}」母语资深编辑视角审校以下译稿：\n\n{{prev_output}}\n\n逐条指出生硬直译、歧义、语气不统一或逻辑断层，并给出更自然专业的替代表达。",
                    ),
                    WorkflowStep(
                        title = "输出可发布终稿",
                        promptTemplate = "请充分吸收以下审校意见，生成最终可直接发布的「{{target_lang}}」成稿（保留原文档结构与格式，无需再输出解释过程）：\n\n{{prev_output}}",
                    ),
                ),
                isBuiltin = true,
                createdAt = 4L,
            ),
        )

        val BUILTIN_IDS: Set<String> = BUILTIN_MACROS.map { it.id }.toSet()

        internal fun sanitizeSingleLine(raw: String, maxLen: Int): String =
            raw.replace(WS_RX, " ")
                .filter { it.code >= 0x20 && it.code != 0x7F }
                .replace(WS_RX, " ")
                .trim()
                .take(maxLen)

        internal fun readBoundedUtf8(file: File, maxBytes: Long): String? {
            if (!file.isFile || file.length() > maxBytes) return null
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(IO_BUF_SIZE)
            var total = 0L
            file.inputStream().buffered(IO_BUF_SIZE).use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    bos.write(buf, 0, n)
                }
            }
            return bos.toString(Charsets.UTF_8.name())
        }
    }
}
