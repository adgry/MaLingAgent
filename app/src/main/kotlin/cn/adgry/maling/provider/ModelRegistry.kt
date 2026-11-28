package cn.adgry.maling.provider

import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * 内置模型知识库（移植自 rikkahub ModelRegistry 思路，Apache-2.0）
 *
 * 按 modelId 关键词匹配推断模型能力：
 * - tools:         支持 function calling（决定请求是否携带 tools 参数）
 * - vision:        支持图片输入
 * - reasoning:     推理模型（思考过程）
 * - contextLength: 已知上下文长度
 * - kind:          用途分类（CHAT / IMAGE / VIDEO / OTHER）
 *
 * 未匹配的模型返回 [ModelMeta.UNKNOWN]（保守传 tools，由 400 降级重试兜底）。
 */
data class ModelMeta(
    val tools: Boolean?,
    val vision: Boolean = false,
    val maxOutput: Int? = null,
    val reasoning: Boolean = false,
    val contextLength: Int? = null,
    val kind: ModelKind = ModelKind.CHAT,
) {
    companion object {
        val UNKNOWN = ModelMeta(tools = null)
    }
}

/** 模型用途：聊天模型走对话端点，生图/视频走媒体工具，OTHER 为嵌入/语音/重排/审核等非聊天模型 */
enum class ModelKind { CHAT, IMAGE, VIDEO, OTHER }

private data class ModelRule(
    val keywords: List<String> = emptyList(), // 命中任一关键词（lowercase contains）
    val excludes: List<String> = emptyList(),
    val regex: Regex? = null,                 // 可选词边界正则（避免 o1/o3/o4 误匹配 turbo4/pro3 等）
    val meta: ModelMeta,
)

object ModelRegistry {

    private val T = true
    private val F = false

    private val rules = listOf(
        // ===== 非聊天模型（必须排在聊天规则之前，防止 qwen/gpt/gemini 等规则抢先命中）=====
        ModelRule(
            keywords = listOf("embedding", "embed-", "-embed", "bge", "whisper", "tts", "rerank", "moderation"),
            meta = ModelMeta(F, kind = ModelKind.OTHER),
        ),
        // ===== 媒体模型（必须排在聊天规则之前，否则 qwen/glm/doubao 等规则会先命中）=====
        ModelRule(
            keywords = listOf("cogvideo", "seedance", "veo", "kling", "sora", "hailuo", "video", "t2v", "i2v"),
            meta = ModelMeta(F, kind = ModelKind.VIDEO),
        ),
        ModelRule(
            keywords = listOf("gpt-image", "dall-e", "cogview", "wanx", "seedream", "flux", "stable-diffusion", "sdxl", "imagen", "text-to-image", "-image"),
            meta = ModelMeta(F, kind = ModelKind.IMAGE),
        ),

        // ===== OpenAI =====
        ModelRule(keywords = listOf("gpt-6"), meta = ModelMeta(T, vision = T, reasoning = T, contextLength = 1_048_576)),
        ModelRule(keywords = listOf("gpt-5"), meta = ModelMeta(T, vision = T, reasoning = T)),
        ModelRule(keywords = listOf("gpt-4o", "gpt-4.1", "gpt-4-turbo"), meta = ModelMeta(T, vision = T)),
        ModelRule(
            regex = Regex("(^|[^a-z0-9])o[134]($|[^a-z0-9])"),
            meta = ModelMeta(T, vision = T, reasoning = T),
        ),
        ModelRule(keywords = listOf("gpt-oss"), meta = ModelMeta(T, reasoning = T)),
        ModelRule(keywords = listOf("gpt-3.5"), meta = ModelMeta(T)),

        // ===== Anthropic =====
        // claude-3-opus/sonnet 与 4/5/6 系带思考；haiku 轻量不标推理
        ModelRule(
            keywords = listOf("claude-3-opus", "claude-3-7", "claude-4", "claude-5", "claude-6", "claude-7", "claude-8"),
            meta = ModelMeta(T, vision = T, reasoning = T, contextLength = 200_000),
        ),
        ModelRule(keywords = listOf("claude"), meta = ModelMeta(T, vision = T, contextLength = 200_000)),

        // ===== Google =====
        ModelRule(keywords = listOf("gemini-2.5", "gemini-3"), meta = ModelMeta(T, vision = T, reasoning = T)),
        ModelRule(keywords = listOf("gemini"), meta = ModelMeta(T, vision = T)),

        // ===== DeepSeek =====
        ModelRule(keywords = listOf("deepseek-coder"), meta = ModelMeta(F)), // 旧 coder 不支持
        ModelRule(keywords = listOf("deepseek-v4"), meta = ModelMeta(T, reasoning = T, contextLength = 1_048_576)),
        ModelRule(keywords = listOf("deepseek-v3"), meta = ModelMeta(T, reasoning = T, contextLength = 131_072)),
        ModelRule(keywords = listOf("deepseek-reasoner", "deepseek-r1"), meta = ModelMeta(T, reasoning = T, contextLength = 131_072)),
        ModelRule(keywords = listOf("deepseek-chat", "deepseek"), meta = ModelMeta(T, contextLength = 131_072)),

        // ===== 智谱 GLM =====
        ModelRule(keywords = listOf("glm-4v", "glm-5v", "glm-6v"), meta = ModelMeta(T, vision = T)),
        ModelRule(keywords = listOf("glm-4", "glm-5", "glm-6"), meta = ModelMeta(T, reasoning = T)),

        // ===== 月之暗面 Kimi =====
        ModelRule(keywords = listOf("kimi", "moonshot"), meta = ModelMeta(T, contextLength = 128_000)),

        // ===== 通义 Qwen =====
        ModelRule(keywords = listOf("qwen"), meta = ModelMeta(T, vision = T)),

        // ===== 阶跃 Step =====
        ModelRule(keywords = listOf("step-"), meta = ModelMeta(T, reasoning = T)),

        // ===== 字节豆包 =====
        ModelRule(keywords = listOf("doubao"), meta = ModelMeta(T, vision = T)),

        // ===== Meta Llama（llama-2 必须在通用 llama 之前，避免被遮蔽）=====
        ModelRule(keywords = listOf("llama-2", "llama2"), meta = ModelMeta(F)),
        ModelRule(keywords = listOf("llama"), meta = ModelMeta(T)),

        // ===== Mistral =====
        ModelRule(keywords = listOf("mistral", "mixtral"), meta = ModelMeta(T)),

        // ===== 明确不支持工具的 =====
        ModelRule(keywords = listOf("gemma"), meta = ModelMeta(F)),
    )

    /** 用户手动能力与单价覆盖：字段全可空，null=沿用自动识别（AppViewModel 在设置变化时整体灌入） */
    @kotlinx.serialization.Serializable
    data class ModelCapsOverride(
        val tools: Boolean? = null,
        val vision: Boolean? = null,
        val contextLength: Int? = null,
        val maxOutput: Int? = null,
        val reasoning: Boolean? = null,
        val inputPricePerM: Double? = null,
        val cachedInputPricePerM: Double? = null,
        val outputPricePerM: Double? = null,
    ) {
        fun isEmpty(): Boolean =
            tools == null &&
                vision == null &&
                contextLength == null &&
                maxOutput == null &&
                reasoning == null &&
                inputPricePerM == null &&
                cachedInputPricePerM == null &&
                outputPricePerM == null
    }

    /** 原子不可变快照（key 全部归一化为 trim().lowercase()，消除大小写失配与并发数据竞争） */
    private val userOverridesRef = AtomicReference<Map<String, ModelCapsOverride>>(emptyMap())

    /** 大小写不敏感地从持久化映射中查找某模型的用户覆盖项 */
    fun findOverride(
        overrides: Map<String, ModelCapsOverride>,
        modelId: String,
    ): ModelCapsOverride? {
        val norm = modelId.trim().lowercase(Locale.ROOT)
        if (norm.isEmpty() || overrides.isEmpty()) return null
        overrides[modelId]?.let { return it }
        overrides[norm]?.let { return it }
        return overrides.entries.firstOrNull { it.key.trim().lowercase(Locale.ROOT) == norm }?.value
    }

    /** 整体替换用户覆盖表（不可变快照，键大小写不敏感，并同步更新 ModelPricing 自定义单价表） */
    fun setOverrides(map: Map<String, ModelCapsOverride>) {
        if (map.isEmpty()) {
            userOverridesRef.set(emptyMap())
            cn.adgry.maling.util.ModelPricing.setPriceOverrides(emptyMap())
            return
        }
        val normalized = LinkedHashMap<String, ModelCapsOverride>(map.size)
        map.forEach { (k, v) ->
            val normKey = k.trim().lowercase(Locale.ROOT)
            if (normKey.isNotEmpty()) {
                normalized[normKey] = v
            }
        }
        val immutable = java.util.Collections.unmodifiableMap(normalized)
        userOverridesRef.set(immutable)
        cn.adgry.maling.util.ModelPricing.setPriceOverrides(immutable)
    }

    /** 纯内置识别（忽略全局用户覆盖，供 UI 展示自动推断值而无需修改全局状态） */
    fun lookupDefault(modelId: String): ModelMeta {
        val id = modelId.trim().lowercase(Locale.ROOT)
        if (id.isEmpty()) return ModelMeta.UNKNOWN
        return rules.firstOrNull { r ->
            val matched = (r.keywords.isNotEmpty() && r.keywords.any { id.contains(it) }) ||
                (r.regex != null && r.regex.containsMatchIn(id))
            matched && r.excludes.none { id.contains(it) }
        }?.meta ?: ModelMeta.UNKNOWN
    }

    /** 查询模型元数据（内置规则 + 大小写不敏感的用户覆盖，含 reasoning 覆盖） */
    fun lookup(modelId: String): ModelMeta {
        val id = modelId.trim().lowercase(Locale.ROOT)
        val rule = lookupDefault(id)
        val o = userOverridesRef.get()[id] ?: return rule
        return ModelMeta(
            tools = o.tools ?: rule.tools,
            vision = o.vision ?: rule.vision,
            maxOutput = o.maxOutput ?: rule.maxOutput,
            reasoning = o.reasoning ?: rule.reasoning,
            contextLength = o.contextLength ?: rule.contextLength,
            kind = rule.kind,
        )
    }

    /** 该模型请求是否应携带 tools */
    fun supportsTools(modelId: String): Boolean = lookup(modelId).tools ?: true

    /** 模型用途分类 */
    fun kindOf(modelId: String): ModelKind = lookup(modelId).kind

    /** 可作为聊天主模型（排除生图、视频及嵌入/语音/重排/审核等非聊天模型） */
    fun isChatModel(modelId: String): Boolean = kindOf(modelId) == ModelKind.CHAT
}
