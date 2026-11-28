package cn.adgry.maling.agent

import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.StreamEvent
import cn.adgry.maling.provider.streamPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/**
 * W22 (#329 #3) 智能对话标题生成器：
 * - `deriveSmartLocalTitle`：零延迟纯 JVM 本地规则提炼（去除客套前缀、优先提取回复有效标题/关键主题，控制在 6~18 字）；
 * - `generateLlmTitle`：后台轻量单次请求（`maxTokens = 28`，12s 超时，静默吞掉网络错误并严格重抛 `CancellationException`）。
 */
object SmartTitleGenerator {

    private const val MAX_TITLE_LEN = 18
    private const val LLM_TITLE_TIMEOUT_MS = 12_000L

    private val LEADING_MENTION_RX = Regex("^(?:\\s*@[^\\s]+)+[\\s,，、:：\\-—]*")
    private val HEADING_RX = Regex("^#{1,3}\\s+(.+)$")
    private val FENCE_RX = Regex("^\\s*(?:`{3,}|~{3,})")
    private val WHITESPACE_RX = Regex("\\s+")
    // 仅清除 Markdown 强调/行内代码/标题符号，保留标识符与文件名中的单下划线（如 w19_check.json、fs_edit）
    private val MARKDOWN_INLINE_RX = Regex("[*`~#\\[\\]]+|(?<![A-Za-z0-9])_+|_+(?![A-Za-z0-9])")
    private val TITLE_PREFIX_RX = Regex("^(?:标题|主题|对话标题|title)\\s*[:：\\-—]\\s*", RegexOption.IGNORE_CASE)
    private val POLITE_PREFIX_RX = Regex(
        "^(?:你好|您好|嗨|哈喽|请问|麻烦你?|请帮我|帮我|帮忙|能不能帮我|能否帮我|可以帮我|请给我|给我|我想让你|请你|请|" +
            "hello|hi|hey|please\\s+help\\s+me\\s+(?:to\\s+)?|help\\s+me\\s+(?:to\\s+)?|can\\s+you\\s+(?:please\\s+)?(?:help\\s+me\\s+)?|" +
            "could\\s+you\\s+(?:please\\s+)?(?:help\\s+me\\s+)?|please\\s+)[\\s,，、:：!！?？\\-—]*",
        RegexOption.IGNORE_CASE,
    )
    private val GENERIC_HEADINGS = setOf(
        "总结", "小结", "结论", "回复", "回答", "概述", "简介", "说明", "背景", "前言", "目录", "步骤", "注意事项",
        "summary", "overview", "conclusion", "answer", "introduction", "notes", "steps",
    )

    private const val TITLE_SYSTEM_PROMPT =
        "你是对话标题提炼助手。请根据用户提问与助手回复，生成一个简洁准确的中文（或与对话一致语言的）标题，控制在 6~14 个字以内。只输出标题文本，不要加引号、序号、标点或任何解释。"

    fun deriveSmartLocalTitle(userText: String, assistantText: String): String {
        extractMeaningfulHeading(assistantText)?.let { heading ->
            cleanTitleText(heading, MAX_TITLE_LEN)?.let { return it }
        }
        val cleanedUser = stripPolitePrefixes(
            userText.trim()
                .replace(LEADING_MENTION_RX, "")
                .lineSequence()
                .firstOrNull { it.isNotBlank() }
                .orEmpty(),
        )
        cleanTitleText(cleanedUser, MAX_TITLE_LEN)?.let { return it }

        val firstAsstLine = extractFirstPlainLine(assistantText)
        cleanTitleText(firstAsstLine, MAX_TITLE_LEN)?.let { return it }

        return cleanTitleText(userText.trim(), MAX_TITLE_LEN) ?: "新会话"
    }

    internal fun cleanGeneratedTitle(raw: String, maxLen: Int = MAX_TITLE_LEN): String? {
        val firstLine = raw.lineSequence()
            .map { it.trim() }
            .firstOrNull { it.isNotEmpty() }
            ?: return null
        val noLabel = firstLine.replace(TITLE_PREFIX_RX, "").trim()
        return cleanTitleText(noLabel, maxLen)
    }

    suspend fun generateLlmTitle(
        provider: ProviderConfig,
        model: String,
        userText: String,
        assistantText: String,
        globalProxyUrl: String = "",
    ): String? {
        val cleanUser = userText.trim().take(500)
        val cleanAsst = assistantText.trim().take(600)
        if (cleanUser.isEmpty() && cleanAsst.isEmpty()) return null
        return try {
            withTimeoutOrNull(LLM_TITLE_TIMEOUT_MS) {
                val prompt = buildString {
                    append("用户提问：").append(cleanUser).append("\n\n")
                    if (cleanAsst.isNotEmpty()) {
                        append("助手回复摘要：").append(cleanAsst)
                    }
                }
                // Anthropic 由 chatRequest(..., systemPrompt=...) 独立下发；OpenAI-Compat / Ollama 仅读取 turns 中的 system 消息
                val turns = if (provider.type == ProviderType.ANTHROPIC) {
                    listOf(ChatTurn(role = "user", content = prompt))
                } else {
                    listOf(
                        ChatTurn(role = "system", content = TITLE_SYSTEM_PROMPT),
                        ChatTurn(role = "user", content = prompt),
                    )
                }
                val req = ProviderGateway.chatRequest(
                    p = provider,
                    model = model,
                    systemPrompt = TITLE_SYSTEM_PROMPT,
                    turns = turns,
                    tools = emptyList(),
                    stream = true,
                    reasoningEffort = "off",
                    temperature = 0.2f,
                    maxTokens = 64,
                )
                val client = ProviderGateway.httpClient(provider, globalProxyUrl)
                val sb = StringBuilder()
                streamPost(client, req) { line ->
                    for (ev in ProviderGateway.parseSseLine(provider, line)) {
                        if (ev is StreamEvent.Delta && ev.text.isNotEmpty()) {
                            if (sb.length < 120) sb.append(ev.text)
                        }
                    }
                }
                cleanGeneratedTitle(sb.toString())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }
    }

    private fun extractMeaningfulHeading(markdown: String): String? {
        if (markdown.isBlank()) return null
        var inFence = false
        for (rawLine in markdown.lineSequence()) {
            val line = rawLine.trim()
            if (FENCE_RX.containsMatchIn(line)) {
                inFence = !inFence
                continue
            }
            if (inFence) continue
            val m = HEADING_RX.find(line) ?: continue
            val candidate = cleanTitleText(m.groupValues[1], MAX_TITLE_LEN) ?: continue
            if (candidate.lowercase() in GENERIC_HEADINGS) continue
            if (candidate.length >= 3) return candidate
        }
        return null
    }

    private fun extractFirstPlainLine(markdown: String): String {
        var inFence = false
        for (rawLine in markdown.lineSequence()) {
            val line = rawLine.trim()
            if (FENCE_RX.containsMatchIn(line)) {
                inFence = !inFence
                continue
            }
            if (inFence || line.isEmpty() || line.startsWith("```") || line.startsWith("|")) continue
            return line
        }
        return ""
    }

    private fun stripPolitePrefixes(raw: String): String {
        var cur = raw.trim()
        repeat(4) {
            val next = cur.replace(POLITE_PREFIX_RX, "").trim()
            if (next == cur || next.length < 2) return cur
            cur = next
        }
        return cur
    }

    private fun cleanTitleText(raw: String, maxLen: Int): String? {
        val stripped = raw
            .replace(MARKDOWN_INLINE_RX, "")
            .replace(WHITESPACE_RX, " ")
            .trim()
            .trimEnd('。', '.', '！', '!', '？', '?', '：', ':', '，', ',', '；', ';', '、', '-', '—')
            .trim()
            .trim('"', '\'', '“', '”', '‘', '’', '「', '」', '『', '』', '《', '》', '【', '】', '(', ')', '（', '）')
            .trimEnd('。', '.', '！', '!', '？', '?', '：', ':', '，', ',', '；', ';', '、', '-', '—')
            .trim()
        if (stripped.length < 2) return null
        return stripped.take(maxLen)
            .trimEnd('。', '.', '！', '!', '？', '?', '：', ':', '，', ',', '；', ';', '、', '-', '—')
            .trim()
            .takeIf { it.length >= 2 }
    }
}
