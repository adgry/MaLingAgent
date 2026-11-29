package cn.adgry.maling.agent

import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.StreamEvent
import cn.adgry.maling.provider.streamPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout

/** Wave 30：输入区一键提示词增强模式 */
enum class PromptEnhanceMode(val label: String) {
    POLISH("清晰润色"),
    CODING_SPEC("编程规格"),
    DEEP_DIVE("结构化深挖"),
}

/**
 * Wave 30 / Wave 31 (#469 P1 #5) 轻量单次提示词增强器：
 * - 按输入长度动态缩放 `maxTokens`（`768..2048`），15s 超时、关闭推理链与工具调用、可随时取消；
 * - 超过 `MAX_INPUT_CHARS` 明确拒绝对话提示精简，绝不静默截断；
 * - 遇到 GPT-5 / o 系列模型因 `temperature` / `max_tokens` 报 HTTP 400 时自动降级省略参数重试一次；
 * - 检测 `StreamEvent.Done("length"/"max_tokens")` 截断并报错，防止截断残稿覆写用户输入区；
 * - 严格保留用户原始语言、代码块与 `@file` / `@memory` / `@kb` 等上下文引用标记。
 */
object PromptEnhancer {

    private const val ENHANCE_TIMEOUT_MS = 15_000L
    internal const val MAX_INPUT_CHARS = 4_000
    internal const val MIN_ENHANCE_MAX_TOKENS = 768
    internal const val MAX_ENHANCE_MAX_TOKENS = 2_048
    private const val MAX_OUTPUT_CHARS = 12_000

    private val META_PREFIX_RX = Regex(
        "^(?:好的[，,。！!]?\\s*)?(?:以下是|这是)?(?:为您)?(?:优化|润色|改写|增强|整理)后的(?:提示词|Prompt|内容|版本)(?:如下)?\\s*[:：]?\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val EN_META_PREFIX_RX = Regex(
        "^(?:sure[!,.]?\\s*)?(?:here(?:'s| is) the (?:improved|enhanced|polished|refined|rewritten) prompt)(?:\\s+below)?\\s*[:：]?\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val OPENING_FENCE_RX = Regex("^\\s*(`{3,}|~{3,})([A-Za-z0-9_-]*)\\s*$")
    private val CLOSING_FENCE_RX = Regex("^\\s*(`{3,}|~{3,})\\s*$")
    private val WRAPPER_FENCE_LANGS = setOf("", "markdown", "md", "text", "txt", "plain", "prompt")

    /** Wave 31 (#469 P1 #5)：按输入估算 token 比例动态计算润色输出上限（夹在 768..2048） */
    internal fun computeEnhanceMaxTokens(rawPrompt: String): Int {
        val estimatedInputTokens = (rawPrompt.trim().length / 2).coerceAtLeast(1)
        return (estimatedInputTokens * 2).coerceIn(MIN_ENHANCE_MAX_TOKENS, MAX_ENHANCE_MAX_TOKENS)
    }

    /** Wave 31 (#469 P1 #5)：识别推理/新一代模型（如 GPT-5 / o 系列）因 temperature 或 max_tokens 触发的 HTTP 400 */
    internal fun isUnsupportedEnhanceParam400(errorMessage: String): Boolean {
        if (!errorMessage.contains("HTTP 400", ignoreCase = true)) return false
        val lower = errorMessage.lowercase()
        return lower.contains("temperature") ||
            lower.contains("max_tokens") ||
            lower.contains("max_completion_tokens")
    }

    /** Wave 31 (#469 P1 #5)：识别输出因长度触顶而被截断的 finishReason */
    internal fun isTruncatedFinishReason(finishReason: String?): Boolean {
        val norm = finishReason?.trim()?.lowercase() ?: return false
        return norm == "length" || norm == "max_tokens" || norm == "max_output_tokens"
    }

    /** Wave 31 (#469 P1 #5)：校验并清洗流式润色输出，拦截 length/max_tokens 截断残稿 */
    internal fun evaluateEnhanceStreamResult(rawOutput: String, finishReason: String?): Result<String> {
        if (isTruncatedFinishReason(finishReason)) {
            return Result.failure(IllegalStateException("润色输出被长度截断，请重试或缩短内容"))
        }
        val cleaned = sanitizeEnhancedOutput(rawOutput)
        return if (cleaned.isBlank()) {
            Result.failure(IllegalStateException("模型未返回有效优化内容，请重试"))
        } else {
            Result.success(cleaned)
        }
    }

    fun buildSystemPrompt(mode: PromptEnhanceMode): String {
        val modeInstruction = when (mode) {
            PromptEnhanceMode.POLISH ->
                "你是提示词润色专家。请将用户的原始提示词优化得更清晰、具体、无歧义、逻辑顺畅，补全必要的上下文限定与期望输出形式，同时避免冗余与过度堆砌。"
            PromptEnhanceMode.CODING_SPEC ->
                "你是资深软件架构师与需求分析专家。请将用户的编程/调试提示词整理为结构化的工程规格说明，明确：1）目标与范围；2）输入条件、约束与边界情况；3）验收标准与预期输出格式（如代码改动、测试要点）。"
            PromptEnhanceMode.DEEP_DIVE ->
                "你是深度研究与分析顾问。请将用户的原始问题扩展为结构化的深挖提示词，明确分析背景与核心目标、需要覆盖的关键维度与权衡对比、可行方案或步骤，以及期望的呈现结构。"
        }
        return buildString {
            append(modeInstruction)
            append("\n\n必须严格遵守以下规则：\n")
            append("1. 保持用户原始语言（中文输入输出中文，英文输入输出英文，中英混排保持原表达习惯）。\n")
            append("2. 原样保留所有 @file、@memory、@kb、@路径 等引用标记、文件路径、代码片段、符号名与专有名词，绝不改写或删除。\n")
            append("3. 只直接输出优化后的提示词正文，不要添加任何开场白、说明、客套话，也不要用外层 ``` 代码块包裹整段结果。")
        }
    }

    /**
     * 清理模型偶发的开场白或外层 ``` 围栏包裹，同时严格保留正文内部的 Markdown 代码块与 `@file` 引用。
     */
    internal fun sanitizeEnhancedOutput(raw: String): String {
        var text = raw.replace("\r\n", "\n").trim()
        if (text.isEmpty()) return ""

        // 1. 剥离单行开场白前缀（仅当剥离后仍有实质内容）
        val lines = text.lines()
        val firstLine = lines.first().trim()
        val strippedFirst = firstLine
            .replace(META_PREFIX_RX, "")
            .replace(EN_META_PREFIX_RX, "")
            .trim()
        if (strippedFirst != firstLine) {
            text = if (strippedFirst.isNotEmpty()) {
                (listOf(strippedFirst) + lines.drop(1)).joinToString("\n").trim()
            } else {
                lines.drop(1).joinToString("\n").trim()
            }
        }

        // 2. 剥离偶发的外层围栏（如 ```markdown ... ``` 或 ``` ... ```），内部代码块完好保留
        text = stripOuterWrapperFence(text)

        // 3. 剥离整段被成对引号包裹的极端输出
        if (text.length >= 2) {
            val first = text.first()
            val last = text.last()
            val pairedQuote = (first == '"' && last == '"' && text.count { it == '"' } == 2) ||
                (first == '「' && last == '」' && text.count { it == '「' } == 1 && text.count { it == '」' } == 1)
            if (pairedQuote) {
                text = text.substring(1, text.length - 1).trim()
            }
        }
        return text
    }

    private fun stripOuterWrapperFence(input: String): String {
        val lines = input.lines()
        if (lines.size < 3) return input
        val openMatch = OPENING_FENCE_RX.matchEntire(lines.first()) ?: return input
        val closeMatch = CLOSING_FENCE_RX.matchEntire(lines.last()) ?: return input
        val openFence = openMatch.groupValues[1]
        val openLang = openMatch.groupValues[2].lowercase()
        val closeFence = closeMatch.groupValues[1]
        if (openFence.first() != closeFence.first() || closeFence.length < openFence.length) {
            return input
        }
        val innerLines = lines.subList(1, lines.size - 1)
        val hasInternalFence = innerLines.any {
            OPENING_FENCE_RX.matches(it) || CLOSING_FENCE_RX.matches(it)
        }
        // 外层围栏为常见文本/Markdown/无语言标记，或内部无任何围栏时，安全剥离外层围栏
        val isSafeOuterWrapper = openLang in WRAPPER_FENCE_LANGS || !hasInternalFence
        if (!isSafeOuterWrapper) return input
        // 若内部包含成对围栏，验证外层确为完整包裹（即内部围栏成对闭合，而非两个并列代码块）
        if (hasInternalFence) {
            var depth = 0
            for (line in innerLines) {
                val trimmed = line.trim()
                val isClose = CLOSING_FENCE_RX.matches(trimmed)
                val isOpen = OPENING_FENCE_RX.matches(trimmed)
                if (depth > 0 && isClose) {
                    depth--
                } else if (isOpen) {
                    depth++
                }
            }
            if (depth != 0) return input
        }
        return innerLines.joinToString("\n").trim()
    }

    suspend fun enhance(
        rawPrompt: String,
        mode: PromptEnhanceMode = PromptEnhanceMode.POLISH,
        provider: ProviderConfig,
        model: String,
        globalProxyUrl: String = "",
        apiKey: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Result<String> {
        val cleanInput = rawPrompt.trim()
        if (cleanInput.isEmpty()) {
            return Result.failure(IllegalArgumentException("请输入提示词后再优化"))
        }
        if (cleanInput.length > MAX_INPUT_CHARS) {
            return Result.failure(IllegalArgumentException("内容超过 ${MAX_INPUT_CHARS} 字上限，建议精简后再润色"))
        }
        val effectiveProvider = provider.copy(
            apiKey = apiKey?.takeIf { it.isNotBlank() } ?: provider.apiKey,
            apiKeys = if (!apiKey.isNullOrBlank()) emptyList() else provider.apiKeys,
            customHeaders = if (extraHeaders.isEmpty()) provider.customHeaders else provider.customHeaders + extraHeaders,
        )
        val systemPrompt = buildSystemPrompt(mode)
        val turns = if (effectiveProvider.type == ProviderType.ANTHROPIC) {
            listOf(ChatTurn(role = "user", content = cleanInput))
        } else {
            listOf(
                ChatTurn(role = "system", content = systemPrompt),
                ChatTurn(role = "user", content = cleanInput),
            )
        }
        val client = ProviderGateway.httpClient(effectiveProvider, globalProxyUrl)

        suspend fun executeOnce(temperature: Float?, maxTokens: Int?): Pair<String, String?> {
            val req = ProviderGateway.chatRequest(
                p = effectiveProvider,
                model = model,
                systemPrompt = systemPrompt,
                turns = turns,
                tools = emptyList(),
                stream = true,
                reasoningEffort = "off",
                temperature = temperature,
                maxTokens = maxTokens,
            )
            val sb = StringBuilder()
            var streamError: Throwable? = null
            var finishReason: String? = null
            streamPost(client, req) { line ->
                for (ev in ProviderGateway.parseSseLine(effectiveProvider, line)) {
                    when (ev) {
                        is StreamEvent.Delta -> {
                            if (ev.text.isNotEmpty() && sb.length < MAX_OUTPUT_CHARS) {
                                sb.append(ev.text)
                            }
                        }
                        is StreamEvent.Done -> {
                            if (!ev.finishReason.isNullOrBlank()) {
                                finishReason = ev.finishReason
                            }
                        }
                        is StreamEvent.Error -> {
                            streamError = ev.throwable
                        }
                        else -> Unit
                    }
                }
            }
            if (streamError != null && sb.isBlank()) {
                throw streamError!!
            }
            return sb.toString() to finishReason
        }

        return try {
            val (rawOut, finishReason) = withTimeout(ENHANCE_TIMEOUT_MS) {
                try {
                    executeOnce(
                        temperature = 0.35f,
                        maxTokens = computeEnhanceMaxTokens(cleanInput),
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (isUnsupportedEnhanceParam400(e.message.orEmpty())) {
                        executeOnce(temperature = null, maxTokens = null)
                    } else {
                        throw e
                    }
                }
            }
            evaluateEnhanceStreamResult(rawOut, finishReason)
        } catch (e: TimeoutCancellationException) {
            Result.failure(IllegalStateException("提示词优化超时（15 秒），请稍后重试", e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(IllegalStateException(e.message?.take(120) ?: "提示词优化失败", e))
        }
    }
}
