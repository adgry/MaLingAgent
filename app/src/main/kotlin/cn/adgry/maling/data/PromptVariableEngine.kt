package cn.adgry.maling.data

import java.time.Clock
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Specification of a user-fillable variable discovered inside a prompt template:
 * - `{{主题}}` -> free text (`defaultValue = ""`, `options = emptyList()`)
 * - `{{语言=Kotlin}}` -> pre-filled default (`defaultValue = "Kotlin"`)
 * - `{{风格:简洁|详细|专业}}` -> choice chips (`options = listOf("简洁", "详细", "专业")`, `defaultValue = "简洁"`)
 */
data class PromptVarSpec(
    val name: String,
    val defaultValue: String = "",
    val options: List<String> = emptyList(),
)

/** Curated one-tap Starter Agent Recipe shown on the empty chat home screen. */
data class StarterRecipe(
    val id: String,
    val title: String,
    val subtitle: String,
    val promptTemplate: String,
    val iconKey: String,
    val launchArena: Boolean = false,
)

/**
 * Wave 6A pure-JVM interactive prompt variable & macro engine plus curated starter recipes.
 *
 * Built-in macros (auto-expanded without prompting the user):
 * `{{date}}`, `{{time}}`, `{{weekday}}`, `{{model}}`, `{{workspace}}`.
 */
object PromptVariableEngine {

    val BUILTIN_MACROS: Set<String> = setOf("date", "time", "weekday", "model", "workspace")

    private val PLACEHOLDER_REGEX = Regex("\\{\\{\\s*([^{}]+?)\\s*\\}\\}")
    private val DATE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
    private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    /** 6 curated Starter Agent Recipes spotlighting MaLingAgent's strongest capabilities. */
    val STARTER_AGENT_RECIPES: List<StarterRecipe> = listOf(
        StarterRecipe(
            id = "interactive_web",
            title = "制作交互网页",
            subtitle = "单文件 HTML 可视化原型",
            promptTemplate = "请在工作区制作一个单文件可离线运行的交互式 HTML 页面，主题是「{{主题}}」，视觉风格采用{{风格:极简现代|数据大屏|温暖纸感}}，支持手机端自适应布局并在完成后告诉我文件路径。",
            iconKey = "web",
            launchArena = false,
        ),
        StarterRecipe(
            id = "workspace_doc",
            title = "分析工作区文档",
            subtitle = "提炼核心结论、风险与行动项",
            promptTemplate = "请查看工作区中的「{{目标文件=最近更新的文档}}」，按{{输出形式:结构化摘要|对比表格|行动清单}}整理核心结论、关键数据与待跟进事项。",
            iconKey = "doc",
            launchArena = false,
        ),
        StarterRecipe(
            id = "sandbox_code",
            title = "写代码并沙盒验证",
            subtitle = "编写实现并用真实测试校验",
            promptTemplate = "请使用 {{语言:Python|Kotlin|Node.js|Shell}} 编写实现来完成以下任务：{{任务需求}}。并在内置沙盒环境中运行测试验证边界条件，附上验证结果。",
            iconKey = "code",
            launchArena = false,
        ),
        StarterRecipe(
            id = "dual_arena",
            title = "双模型同屏对比",
            subtitle = "同一提示词并行跑 2 个模型择优",
            promptTemplate = "请围绕「{{对比问题}}」给出高质量解答，重点体现{{评估维度:综合深度|代码严谨度|创意表达}}，结构清晰、结论明确。",
            iconKey = "arena",
            launchArena = true,
        ),
        StarterRecipe(
            id = "code_review",
            title = "代码审查与重构",
            subtitle = "排查安全漏洞与性能瓶颈",
            promptTemplate = "请审查工作区中的「{{审查范围=核心源码目录}}」，重点关注{{关注重点:全面审计|并发与安全|性能优化}}，按严重程度列出问题、文件行号及可落地的修复建议。",
            iconKey = "review",
            launchArena = false,
        ),
        StarterRecipe(
            id = "daily_notes",
            title = "整理今日纪要",
            subtitle = "自动带入日期与星期，生成清晰纪要",
            promptTemplate = "今天是 {{date}}（{{weekday}}）。请把以下零散记录整理成{{格式:会议纪要|日报总结|待办清单}}，突出结论、负责人与截止时间：\n\n{{原始素材}}",
            iconKey = "notes",
            launchArena = false,
        ),
    )

    /** Builds deterministic built-in macro values from an injectable [Clock]. */
    fun buildDefaultMacros(
        modelName: String = "",
        workspacePath: String = "",
        clock: Clock = Clock.systemDefaultZone(),
    ): Map<String, String> {
        val now = ZonedDateTime.now(clock)
        return mapOf(
            "date" to DATE_FMT.format(now),
            "time" to TIME_FMT.format(now),
            "weekday" to chineseWeekday(now.dayOfWeek),
            "model" to modelName.trim().ifBlank { "默认模型" },
            "workspace" to workspacePath.trim().ifBlank { "默认工作区" },
        )
    }

    /** Convenience overload building macro values from epoch milliseconds + timezone. */
    fun buildDefaultMacros(
        modelName: String,
        workspacePath: String,
        timestampMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Map<String, String> = buildDefaultMacros(
        modelName = modelName,
        workspacePath = workspacePath,
        clock = Clock.fixed(Instant.ofEpochMilli(timestampMs), zoneId),
    )

    /**
     * Parses all user-fillable variables from [template], deduplicated in first-appearance order
     * and excluding built-in macros (`date`, `time`, `weekday`, `model`, `workspace`).
     * If a variable appears bare first and with options/defaults later, the richer metadata wins
     * while preserving first-appearance order.
     */
    fun parseVariables(template: String): List<PromptVarSpec> {
        if (template.isEmpty()) return emptyList()
        val ordered = LinkedHashMap<String, PromptVarSpec>()
        for (match in PLACEHOLDER_REGEX.findAll(template)) {
            val rawToken = match.groupValues[1].trim()
            val parsed = parseToken(rawToken) ?: continue
            if (parsed.isBuiltinMacro) continue
            val spec = parsed.spec ?: continue
            val existing = ordered[spec.name]
            if (existing == null) {
                ordered[spec.name] = spec
            } else {
                val mergedOptions = existing.options.ifEmpty { spec.options }
                val mergedDefault = existing.defaultValue.ifEmpty {
                    spec.defaultValue.ifEmpty { mergedOptions.firstOrNull().orEmpty() }
                }
                ordered[spec.name] = existing.copy(
                    defaultValue = mergedDefault,
                    options = mergedOptions,
                )
            }
        }
        return ordered.values.toList()
    }

    /** Returns true if [template] contains at least one interactive user-fillable variable. */
    fun hasInteractiveVariables(template: String): Boolean = parseVariables(template).isNotEmpty()

    /**
     * Renders [template] in a single pass so user-supplied values containing `{{...}}` are never
     * re-expanded. Built-in macros read from [macros]; user variables resolve from [values]:
     * - If [values] explicitly contains the variable key (including `""` when a user clears an input),
     *   that exact value is used verbatim.
     * - If the variable key is absent from [values], it falls back to the parsed `defaultValue` or
     *   first choice option.
     */
    fun render(
        template: String,
        values: Map<String, String> = emptyMap(),
        macros: Map<String, String> = emptyMap(),
    ): String {
        if (template.isEmpty()) return ""
        val specsByName = parseVariables(template).associateBy { it.name }
        val normalizedMacros = HashMap<String, String>(macros.size)
        macros.forEach { (k, v) -> normalizedMacros[k.trim().lowercase(Locale.ROOT)] = v }

        return PLACEHOLDER_REGEX.replace(template) { match ->
            val rawToken = match.groupValues[1].trim()
            val parsed = parseToken(rawToken) ?: return@replace match.value
            if (parsed.isBuiltinMacro) {
                val macroKey = parsed.macroName!!
                normalizedMacros[macroKey] ?: match.value
            } else {
                val spec = parsed.spec ?: return@replace match.value
                val canonical = specsByName[spec.name] ?: spec
                if (values.containsKey(spec.name)) {
                    values[spec.name].orEmpty()
                } else {
                    canonical.defaultValue.ifEmpty { canonical.options.firstOrNull().orEmpty() }
                }
            }
        }
    }

    private data class ParsedToken(
        val isBuiltinMacro: Boolean,
        val macroName: String? = null,
        val spec: PromptVarSpec? = null,
    )

    private fun parseToken(rawToken: String): ParsedToken? {
        if (rawToken.isBlank()) return null

        val colonIdx = rawToken.indexOf(':')
        val eqIdx = rawToken.indexOf('=')

        // Bare token without ':' or '='
        if (colonIdx == -1 && eqIdx == -1) {
            val lower = rawToken.lowercase(Locale.ROOT)
            if (lower in BUILTIN_MACROS) {
                return ParsedToken(isBuiltinMacro = true, macroName = lower)
            }
            return ParsedToken(
                isBuiltinMacro = false,
                spec = PromptVarSpec(name = rawToken),
            )
        }

        // Choice chips form: {{name:opt1|opt2|opt3}}
        if (colonIdx > 0 && (eqIdx == -1 || colonIdx < eqIdx)) {
            val name = rawToken.substring(0, colonIdx).trim()
            if (name.isEmpty()) return null
            val options = rawToken.substring(colonIdx + 1)
                .split('|')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
            val defaultVal = options.firstOrNull().orEmpty()
            return ParsedToken(
                isBuiltinMacro = false,
                spec = PromptVarSpec(name = name, defaultValue = defaultVal, options = options),
            )
        }

        // Default value form: {{name=default}}
        if (eqIdx > 0) {
            val name = rawToken.substring(0, eqIdx).trim()
            if (name.isEmpty()) return null
            val defaultVal = rawToken.substring(eqIdx + 1).trim()
            return ParsedToken(
                isBuiltinMacro = false,
                spec = PromptVarSpec(name = name, defaultValue = defaultVal),
            )
        }

        return null
    }

    private fun chineseWeekday(day: DayOfWeek): String = when (day) {
        DayOfWeek.MONDAY -> "星期一"
        DayOfWeek.TUESDAY -> "星期二"
        DayOfWeek.WEDNESDAY -> "星期三"
        DayOfWeek.THURSDAY -> "星期四"
        DayOfWeek.FRIDAY -> "星期五"
        DayOfWeek.SATURDAY -> "星期六"
        DayOfWeek.SUNDAY -> "星期日"
    }
}
