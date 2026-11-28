package cn.adgry.maling.agent

import cn.adgry.maling.data.WorkflowMacro
import cn.adgry.maling.data.WorkflowStep
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import java.util.Locale
import kotlin.coroutines.coroutineContext

/**
 * W12-1 多步工作流运行态（供顶部 HUD 横幅与视图模型实时订阅）。
 */
data class WorkflowRunState(
    val sessionId: String = "",
    val macroId: String = "",
    val macroName: String = "",
    val currentStepIndex: Int = 0,
    val totalSteps: Int = 0,
    val stepTitle: String = "",
    val isRunning: Boolean = false,
    val error: String? = null,
)

/**
 * W12-1 多步工作流纯 JVM 模板解析与串行编排器：
 * - 支持提取所有步骤中的去重用户变量（自动排除内置保留变量 `prev_output` / `step_index` / `total_steps`）；
 * - 单趟非递归替换（用户文本或上一步模型回复中即使出现 `{{...}}` 也不会被二次展开或注入）；
 * - `prev_output` 自动限长至 `16,000` 字符并附清晰截断提示，防止上下文爆炸。
 */
object WorkflowMacroRunner {

    const val MAX_PREV_OUTPUT_CHARS = 16_000
    const val TRUNCATION_MARKER = "\n\n…（上一步输出已截断，仅保留前 16,000 字符）"

    private val PLACEHOLDER_RX = Regex("\\{\\{\\s*([a-zA-Z0-9_\\u4e00-\\u9fff-]+)\\s*\\}\\}")

    private val RESERVED_LOWER: Set<String> = setOf(
        "prev_output",
        "step_index",
        "total_steps",
    )

    private val FRIENDLY_LABELS: Map<String, String> = mapOf(
        "topic" to "调研主题",
        "target" to "目标文件 / 代码模块",
        "doc_topic" to "文档路径或内容主题",
        "text" to "待润色 / 翻译文本",
        "target_lang" to "目标语言（如 英文 / 简体中文）",
    )

    /** 跨全部步骤按首次出现顺序提取去重的用户输入变量（排除 `prev_output` / `step_index` 等保留占位符） */
    fun extractUserVariables(macro: WorkflowMacro): List<String> {
        val ordered = LinkedHashSet<String>()
        val seenLower = HashSet<String>()
        for (step in macro.steps) {
            PLACEHOLDER_RX.findAll(step.promptTemplate).forEach { match ->
                val rawKey = match.groupValues[1].trim()
                if (rawKey.isEmpty()) return@forEach
                val lower = rawKey.lowercase(Locale.US)
                if (lower in RESERVED_LOWER) return@forEach
                if (seenLower.add(lower)) {
                    ordered.add(rawKey)
                }
            }
        }
        return ordered.toList()
    }

    /**
     * 单趟非递归渲染步骤提示词：
     * - `{{prev_output}}` -> 截断至 `MAX_PREV_OUTPUT_CHARS` 字符的上一步正文；
     * - `{{step_index}}` -> 1-based 步骤序号；
     * - `{{total_steps}}` -> 总步骤数；
     * - 其余键优先精确匹配 `userValues`，其次大小写不敏感匹配；未提供键时原样保留字面文本；
     * - 使用 `Regex.replace` 单趟扫描拼接，替换值内任意 `{{...}}` 或 `$1` 均按字面输出，绝不二次展开。
     */
    fun renderStepPrompt(
        step: WorkflowStep,
        userValues: Map<String, String>,
        prevOutput: String,
        stepIndex: Int,
        totalSteps: Int,
    ): String {
        val cappedPrev = capPrevOutput(prevOutput)
        val humanStepIndex = (stepIndex + 1).coerceAtLeast(1).toString()
        val safeTotal = totalSteps.coerceAtLeast(1).toString()
        val lowerValues: Map<String, String> by lazy(LazyThreadSafetyMode.NONE) {
            val map = HashMap<String, String>(userValues.size)
            for ((k, v) in userValues) {
                map.putIfAbsent(k.trim().lowercase(Locale.US), v)
            }
            map
        }

        return PLACEHOLDER_RX.replace(step.promptTemplate) { match ->
            val rawKey = match.groupValues[1].trim()
            val lower = rawKey.lowercase(Locale.US)
            when (lower) {
                "prev_output" -> cappedPrev
                "step_index" -> humanStepIndex
                "total_steps" -> safeTotal
                else -> when {
                    userValues.containsKey(rawKey) -> userValues[rawKey].orEmpty()
                    lowerValues.containsKey(lower) -> lowerValues[lower].orEmpty()
                    else -> match.value
                }
            }
        }
    }

    /** 将上一步产物安全截断在 `MAX_PREV_OUTPUT_CHARS` 字符以内并追加截断标记 */
    fun capPrevOutput(prevOutput: String): String {
        if (prevOutput.length <= MAX_PREV_OUTPUT_CHARS) return prevOutput
        return prevOutput.take(MAX_PREV_OUTPUT_CHARS) + TRUNCATION_MARKER
    }

    /** 为常见内置变量提供友好中文输入提示标签 */
    fun labelForVariable(varName: String): String =
        FRIENDLY_LABELS[varName.trim().lowercase(Locale.US)] ?: varName

    /** 标识该变量是否更适合多行文本框输入 */
    fun isMultilineVariable(varName: String): Boolean {
        val lower = varName.trim().lowercase(Locale.US)
        return lower == "text" || lower == "content" || lower == "code" || lower == "doc_topic"
    }

    /**
     * 串行执行多步工作流（纯协程编排，供 ViewModel 与单元测试共用）：
     * - 每步自动更新 [WorkflowRunState] 并将上一步返回文本传入下一步 `{{prev_output}}`；
     * - 收到 [CancellationException] 时立即终止、广播 `isRunning = false` 并重抛；
     * - 某一步抛出普通异常时停止后续步骤并通过 [onState] 汇报 `error`。
     */
    suspend fun runSequential(
        sessionId: String,
        macro: WorkflowMacro,
        userValues: Map<String, String>,
        onState: (WorkflowRunState) -> Unit,
        executeStep: suspend (stepIndex: Int, step: WorkflowStep, renderedPrompt: String) -> String,
    ): Result<List<String>> {
        val total = macro.steps.size
        if (total == 0) {
            return Result.failure(IllegalArgumentException("工作流没有可执行步骤"))
        }
        val outputs = ArrayList<String>(total)
        var prevOutput = ""
        for ((idx, step) in macro.steps.withIndex()) {
            coroutineContext.ensureActive()
            onState(
                WorkflowRunState(
                    sessionId = sessionId,
                    macroId = macro.id,
                    macroName = macro.name,
                    currentStepIndex = idx,
                    totalSteps = total,
                    stepTitle = step.title,
                    isRunning = true,
                    error = null,
                ),
            )
            val rendered = renderStepPrompt(
                step = step,
                userValues = userValues,
                prevOutput = prevOutput,
                stepIndex = idx,
                totalSteps = total,
            )
            val stepOutput = try {
                executeStep(idx, step, rendered)
            } catch (e: CancellationException) {
                onState(
                    WorkflowRunState(
                        sessionId = sessionId,
                        macroId = macro.id,
                        macroName = macro.name,
                        currentStepIndex = idx,
                        totalSteps = total,
                        stepTitle = step.title,
                        isRunning = false,
                        error = null,
                    ),
                )
                throw e
            } catch (e: Throwable) {
                onState(
                    WorkflowRunState(
                        sessionId = sessionId,
                        macroId = macro.id,
                        macroName = macro.name,
                        currentStepIndex = idx,
                        totalSteps = total,
                        stepTitle = step.title,
                        isRunning = false,
                        error = e.message ?: "步骤执行失败",
                    ),
                )
                return Result.failure(e)
            }
            outputs.add(stepOutput)
            prevOutput = stepOutput
        }
        onState(
            WorkflowRunState(
                sessionId = sessionId,
                macroId = macro.id,
                macroName = macro.name,
                currentStepIndex = total - 1,
                totalSteps = total,
                stepTitle = macro.steps.last().title,
                isRunning = false,
                error = null,
            ),
        )
        return Result.success(outputs)
    }
}
