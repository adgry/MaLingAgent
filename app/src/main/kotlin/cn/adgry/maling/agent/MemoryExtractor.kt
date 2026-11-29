package cn.adgry.maling.agent

import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.provider.ChatTurn
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.StreamEvent
import cn.adgry.maling.provider.streamPost
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Wave 32 Contract #1：AI 提取或离线规则识别出的长期记忆候选条目 */
data class MemoryCandidate(
    val key: String,
    val value: String,
    val category: String = "通用",
    val isUpdate: Boolean = false,
    val existingValue: String? = null,
)

/**
 * Wave 32 / Wave 33 (#494 P1 #2/#3, P2 #7) 一键「提取为长期记忆」引擎：
 * - 轻量单次 LLM 调用（`maxTokens = 640`、15s 超时、关闭推理链与工具、支持 GPT-5/o 系列 400 自动重试、截断/流错误自动无上限重试一次、严格重抛 `CancellationException`）；
 * - 容错 JSON 解析支持裸数组、单对象 `{"key":...,"value":...}`、单/多行 ```` ```json ```` 围栏块、带 `[...]` 前导说明文字的响应及 `{"memories":[...]}` 包装对象，并严格区分合法空数组 `[]` 与不可解析非 JSON 报错；
 * - 离线兜底规则分配免碰撞后缀键名（`user_note_N` / `user_preference_N` / `project_info_N`），跳过已有键与完全相同内容。
 */
object MemoryExtractor {

    private const val EXTRACT_TIMEOUT_MS = 15_000L
    internal const val MAX_TRANSCRIPT_CHARS = 8_000
    internal const val MAX_CANDIDATES = 8
    internal const val MAX_EXTRACT_TOKENS = 640
    private const val MAX_OUTPUT_CHARS = 12_000
    private const val MAX_SAN_KEY_LEN = 64
    private const val MAX_JSON_START_PROBES = 24

    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
    // Wave 33 (#494 P2 #7)：兼容单行 ```json [...]``` 与多行围栏代码块
    private val FENCE_JSON_RX = Regex("```(?:json)?\\s*([\\s\\S]*?)```", RegexOption.IGNORE_CASE)
    private val KEY_SPACE_SEP_RX = Regex("[\\s/\\\\:：]+")
    private val KEY_DISALLOWED_RX = Regex("[^a-zA-Z0-9._\\u4e00-\\u9fff-]")
    private val KEY_MULTI_DOT_RX = Regex("\\.{2,}")
    private val KEY_MULTI_UNDERSCORE_RX = Regex("_{2,}")

    private val REMEMBER_CN_RX = Regex("^(?:请)?(?:帮我)?记住[：:，,\\s]*(.+)$")
    private val REMEMBER_EN_RX = Regex("^(?:please\\s+)?remember(?:\\s+that)?[: ,]+(.+)$", RegexOption.IGNORE_CASE)
    private val PREF_CN_RX = Regex("^(?:我喜欢|我偏好|我习惯|以后(?:都|请)?|默认使用|请始终)[：:，,\\s]*(.+)$")
    private val PROJECT_CN_RX = Regex("^(?:项目(?:路径|目录|名称|架构|规范)|技术栈|工作目录|仓库地址)[：:\\s]+(.+)$")

    /** 清洗并规范化记忆键名，确保 100% 通过 `MemoryRepo.validateKey` */
    internal fun sanitizeMemoryKey(raw: String): String {
        val cleaned = raw.trim()
            .replace(KEY_SPACE_SEP_RX, "_")
            .replace(KEY_DISALLOWED_RX, "")
            .replace(KEY_MULTI_DOT_RX, "_")
            .replace(KEY_MULTI_UNDERSCORE_RX, "_")
            .trimStart('.', '_', '-')
            .trimEnd('_', '-')
            .take(MAX_SAN_KEY_LEN)
            .trimEnd('_', '-')
        if (cleaned.isEmpty()) return ""
        return if (MemoryRepo.validateKey(cleaned).isSuccess) cleaned else ""
    }

    /** 构造发给记忆提取器的对话摘录：跳过 tool/system/空消息，超长时优先保留最新对话并维持正序 */
    internal fun buildTranscript(
        messages: List<Message>,
        maxChars: Int = MAX_TRANSCRIPT_CHARS,
    ): String {
        val cap = maxChars.coerceAtLeast(120)
        val entries = messages.mapNotNull { m ->
            if (m.role != "user" && m.role != "assistant") return@mapNotNull null
            val text = m.content.trim()
            if (text.isEmpty()) return@mapNotNull null
            val roleLabel = if (m.role == "user") "用户" else "助手"
            "[$roleLabel] $text"
        }
        if (entries.isEmpty()) return ""

        val selectedRev = ArrayList<String>(entries.size)
        var used = 0
        for (i in entries.lastIndex downTo 0) {
            val block = entries[i]
            val sepLen = if (selectedRev.isEmpty()) 0 else 2
            if (used + sepLen + block.length <= cap) {
                selectedRev.add(block)
                used += sepLen + block.length
            } else {
                val remain = cap - used - sepLen
                if (selectedRev.isEmpty() && remain > 16) {
                    selectedRev.add(block.take(remain - 1) + "…")
                }
                break
            }
        }
        selectedRev.reverse()
        return selectedRev.joinToString("\n\n")
    }

    internal fun buildSystemPrompt(existingKeys: Map<String, String>): String = buildString {
        append(
            "你是长期记忆提炼助手。请从给定对话中提取值得跨会话长期记住的稳定信息（如用户偏好、常用规范、项目路径与技术栈、明确约定或长期事实），忽略一次性寒暄与临时排障细节。\n",
        )
        if (existingKeys.isNotEmpty()) {
            append("\n当前已有记忆键（若新信息属于同一主题请直接复用对应键名以便更新）：\n")
            existingKeys.entries.take(40).forEach { (k, v) ->
                val preview = v.replace('\n', ' ').trim().take(60)
                append("- ").append(k).append("：").append(preview).append('\n')
            }
        }
        append(
            "\n严格要求：\n" +
                "1. 仅输出合法 JSON 数组，不要输出任何额外说明或 Markdown 围栏；若无值得记住的长期信息请输出 []。\n" +
                "2. 最多输出 $MAX_CANDIDATES 条，每条格式为：{\"key\":\"简洁键名\",\"value\":\"精炼准确的记忆内容\",\"category\":\"偏好|项目|技术|约束|通用\"}。\n" +
                "3. key 仅使用字母、数字、中文、下划线或连字符（如 user_code_style、project_stack）。\n" +
                "4. value 使用对话原始语言，言简意赅且自包含。",
        )
    }

    /**
     * 容错解析模型输出的记忆候选 JSON（失败时静默返回空列表，保留给纯解析调用方）。
     */
    internal fun parseCandidatesJson(
        raw: String,
        existingKeys: Map<String, String> = emptyMap(),
    ): List<MemoryCandidate> = parseCandidatesJsonStrict(raw, existingKeys).getOrDefault(emptyList())

    /**
     * Wave 33 (#494 P1 #2 & P2 #7)：严格区分合法空结果（`[]` / `{"memories":[]}` -> `Result.success(emptyList())`）
     * 与不可解析的非 JSON / 截断文本（-> `Result.failure(...)`）；
     * 支持裸数组、单候选对象 `{"key":...,"value":...}`、单/多行围栏块及含 `[` 括号的前导自然语言。
     */
    internal fun parseCandidatesJsonStrict(
        raw: String,
        existingKeys: Map<String, String> = emptyMap(),
    ): Result<List<MemoryCandidate>> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalStateException("模型未返回有效记忆内容，请重试"))
        }

        val rootEl = parseJsonElementResilient(trimmed)
            ?: return Result.failure(IllegalStateException("模型输出非合法 JSON，无法解析记忆候选"))

        val rawItems: List<JsonElement> = when (rootEl) {
            is JsonArray -> rootEl
            is JsonObject -> {
                val nested = rootEl["memories"]
                    ?: rootEl["candidates"]
                    ?: rootEl["items"]
                    ?: rootEl["data"]
                when {
                    nested is JsonArray -> nested
                    isSingleCandidateObject(rootEl) -> listOf(rootEl)
                    else -> return Result.failure(IllegalStateException("模型返回的 JSON 缺少记忆列表字段"))
                }
            }
            else -> return Result.failure(IllegalStateException("模型输出非 JSON 数组或对象"))
        }

        val existingLookup = existingKeys.entries.associate { it.key.lowercase() to (it.key to it.value) }
        val seenKeys = HashSet<String>()
        val result = ArrayList<MemoryCandidate>()

        for (item in rawItems) {
            if (result.size >= MAX_CANDIDATES) break
            val obj = item as? JsonObject ?: continue
            val rawKey = obj.stringField("key", "name", "id").orEmpty()
            val value = obj.stringField("value", "content", "fact", "summary")?.trim().orEmpty()
            if (value.isEmpty()) continue
            val sanitizedKey = sanitizeMemoryKey(rawKey)
            if (sanitizedKey.isEmpty()) continue

            val existingMatch = existingKeys[sanitizedKey]?.let { sanitizedKey to it }
                ?: existingLookup[sanitizedKey.lowercase()]
            val finalKey = existingMatch?.first ?: sanitizedKey
            val dedupKey = finalKey.lowercase()
            if (!seenKeys.add(dedupKey)) continue

            val category = obj.stringField("category", "type", "tag")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.take(16)
                ?: "通用"

            result.add(
                MemoryCandidate(
                    key = finalKey,
                    value = value.take(2_000),
                    category = category,
                    isUpdate = existingMatch != null,
                    existingValue = existingMatch?.second,
                ),
            )
        }
        return Result.success(result)
    }

    /** Wave 33 (#494 P1 #2)：校验流式提取结果，拦截截断输出、流错误与不可解析非 JSON */
    internal fun evaluateExtractStreamResult(
        rawOutput: String,
        finishReason: String?,
        streamError: Throwable?,
        existingKeys: Map<String, String> = emptyMap(),
    ): Result<List<MemoryCandidate>> {
        val parsed = parseCandidatesJsonStrict(rawOutput, existingKeys)
        if (PromptEnhancer.isTruncatedFinishReason(finishReason) && parsed.isFailure) {
            return Result.failure(IllegalStateException("记忆提取输出被长度截断，请重试或缩小范围"))
        }
        if (streamError != null && parsed.isFailure) {
            return Result.failure(
                IllegalStateException(streamError.message?.take(120) ?: "记忆提取流式中断，请重试", streamError),
            )
        }
        return parsed
    }

    private fun isSingleCandidateObject(obj: JsonObject): Boolean =
        !obj.stringField("key", "name", "id").isNullOrEmpty() &&
            !obj.stringField("value", "content", "fact", "summary").isNullOrEmpty()

    private fun isRecognizedRootObject(obj: JsonObject): Boolean =
        (obj["memories"] is JsonArray) ||
            (obj["candidates"] is JsonArray) ||
            (obj["items"] is JsonArray) ||
            (obj["data"] is JsonArray) ||
            isSingleCandidateObject(obj)

    private fun parseJsonElementResilient(text: String): JsonElement? {
        val candidates = ArrayList<String>()
        FENCE_JSON_RX.findAll(text).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.isNotEmpty()) candidates.add(inner)
        }
        candidates.add(text)

        // 扫描所有可能的 `[` 起点与最后一个 `]`，兼容前导说明中带 `[用户]` 括号的情况
        val arrEnd = text.lastIndexOf(']')
        if (arrEnd > 0) {
            var searchFrom = 0
            var probes = 0
            while (probes < MAX_JSON_START_PROBES) {
                val arrStart = text.indexOf('[', searchFrom)
                if (arrStart < 0 || arrStart >= arrEnd) break
                candidates.add(text.substring(arrStart, arrEnd + 1))
                searchFrom = arrStart + 1
                probes++
            }
        }
        val objEnd = text.lastIndexOf('}')
        if (objEnd > 0) {
            var searchFrom = 0
            var probes = 0
            while (probes < MAX_JSON_START_PROBES) {
                val objStart = text.indexOf('{', searchFrom)
                if (objStart < 0 || objStart >= objEnd) break
                candidates.add(text.substring(objStart, objEnd + 1))
                searchFrom = objStart + 1
                probes++
            }
        }

        var fallbackParsedObj: JsonObject? = null
        for (candidate in candidates.distinct()) {
            val parsed = runCatching { lenientJson.parseToJsonElement(candidate) }.getOrNull() ?: continue
            when (parsed) {
                is JsonArray -> return parsed
                is JsonObject -> {
                    if (isRecognizedRootObject(parsed)) return parsed
                    if (fallbackParsedObj == null) fallbackParsedObj = parsed
                }
                else -> Unit
            }
        }
        return fallbackParsedObj
    }

    private fun JsonObject.stringField(vararg names: String): String? {
        for (name in names) {
            val prim = this[name] as? JsonPrimitive ?: continue
            val content = prim.contentOrNull?.trim()
            if (!content.isNullOrEmpty()) return content
        }
        return null
    }

    /**
     * Wave 33 (#494 P1 #3)：零成本离线兜底规则。
     * - 自动分配免碰撞后缀键名（`user_note_N` / `user_preference_N` / `project_info_N`），跳过 `existingKeys`（大小写不敏感）与本次已分配键；
     * - 自动跳过与 `existingKeys` 中内容完全一致的重复项，且保留同一对话中的多条偏好与项目事实。
     */
    internal fun extractOfflineFallback(
        messages: List<Message>,
        existingKeys: Map<String, String> = emptyMap(),
    ): List<MemoryCandidate> {
        val existingLowerKeys = existingKeys.keys.mapTo(HashSet()) { it.lowercase() }
        val existingExactValues = existingKeys.values.mapTo(HashSet()) { it.trim() }
        val seenKeys = HashSet<String>()
        val seenValues = HashSet<String>()
        val results = ArrayList<MemoryCandidate>()

        fun allocateUniqueKey(prefix: String): String {
            var n = 1
            while (true) {
                val candidate = "${prefix}_$n"
                val lower = candidate.lowercase()
                if (lower !in existingLowerKeys && lower !in seenKeys) {
                    return candidate
                }
                n++
            }
        }

        fun addCandidate(prefix: String, value: String, category: String) {
            if (results.size >= MAX_CANDIDATES) return
            val cleanVal = value.trim().take(500)
            if (cleanVal.length < 3) return
            if (cleanVal in existingExactValues || !seenValues.add(cleanVal)) return
            val safeKey = sanitizeMemoryKey(allocateUniqueKey(prefix))
            if (safeKey.isEmpty()) return
            if (!seenKeys.add(safeKey.lowercase())) return
            results.add(
                MemoryCandidate(
                    key = safeKey,
                    value = cleanVal,
                    category = category,
                    isUpdate = false,
                    existingValue = null,
                ),
            )
        }

        for (m in messages) {
            if (results.size >= MAX_CANDIDATES) break
            if (m.role != "user") continue
            for (rawLine in m.content.lineSequence()) {
                if (results.size >= MAX_CANDIDATES) break
                val line = rawLine.trim().trimStart('-', '*', '•', ' ')
                if (line.length < 4) continue

                val rememberCn = REMEMBER_CN_RX.matchEntire(line)
                if (rememberCn != null) {
                    val fact = rememberCn.groupValues[1].trim()
                    addCandidate("user_note", fact, "偏好")
                    continue
                }
                val rememberEn = REMEMBER_EN_RX.matchEntire(line)
                if (rememberEn != null) {
                    val fact = rememberEn.groupValues[1].trim()
                    addCandidate("user_note", fact, "偏好")
                    continue
                }
                val prefCn = PREF_CN_RX.matchEntire(line)
                if (prefCn != null) {
                    addCandidate("user_preference", line, "偏好")
                    continue
                }
                val projectCn = PROJECT_CN_RX.matchEntire(line)
                if (projectCn != null) {
                    addCandidate("project_info", line, "项目")
                    continue
                }
            }
        }
        return results
    }

    suspend fun extract(
        messages: List<Message>,
        existingKeys: Map<String, String> = emptyMap(),
        provider: ProviderConfig? = null,
        model: String = "",
        globalProxyUrl: String = "",
        apiKey: String? = null,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Result<List<MemoryCandidate>> {
        val transcript = buildTranscript(messages)
        if (transcript.isBlank()) {
            return Result.success(emptyList())
        }
        if (provider == null || model.isBlank()) {
            return Result.success(extractOfflineFallback(messages, existingKeys))
        }
        val effectiveProvider = provider.copy(
            apiKey = apiKey?.takeIf { it.isNotBlank() } ?: provider.apiKey,
            apiKeys = if (!apiKey.isNullOrBlank()) emptyList() else provider.apiKeys,
            customHeaders = if (extraHeaders.isEmpty()) provider.customHeaders else provider.customHeaders + extraHeaders,
        )
        val systemPrompt = buildSystemPrompt(existingKeys)
        val userPrompt = "请从以下对话中提取长期记忆候选（只返回 JSON 数组）：\n\n$transcript"
        val turns = if (effectiveProvider.type == ProviderType.ANTHROPIC) {
            listOf(ChatTurn(role = "user", content = userPrompt))
        } else {
            listOf(
                ChatTurn(role = "system", content = systemPrompt),
                ChatTurn(role = "user", content = userPrompt),
            )
        }
        val client = ProviderGateway.httpClient(effectiveProvider, globalProxyUrl)

        suspend fun executeOnce(temperature: Float?, maxTokens: Int?): Triple<String, String?, Throwable?> {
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
            var finishReason: String? = null
            var streamError: Throwable? = null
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
            return Triple(sb.toString(), finishReason, streamError)
        }

        return try {
            withTimeout(EXTRACT_TIMEOUT_MS) {
                var retriedWithoutCap = false
                val (rawOut, finishReason, streamError) = try {
                    executeOnce(temperature = 0.2f, maxTokens = MAX_EXTRACT_TOKENS)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    if (PromptEnhancer.isUnsupportedEnhanceParam400(e.message.orEmpty())) {
                        retriedWithoutCap = true
                        executeOnce(temperature = null, maxTokens = null)
                    } else {
                        throw e
                    }
                }
                val firstEval = evaluateExtractStreamResult(rawOut, finishReason, streamError, existingKeys)
                if (firstEval.isFailure && !retriedWithoutCap &&
                    (PromptEnhancer.isTruncatedFinishReason(finishReason) || streamError != null)
                ) {
                    val (retryRaw, retryFinish, retryErr) = executeOnce(temperature = null, maxTokens = null)
                    evaluateExtractStreamResult(retryRaw, retryFinish, retryErr, existingKeys)
                } else {
                    firstEval
                }
            }
        } catch (e: TimeoutCancellationException) {
            Result.failure(IllegalStateException("记忆提取超时（15 秒），请稍后重试", e))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(IllegalStateException(e.message?.take(120) ?: "记忆提取失败", e))
        }
    }
}
