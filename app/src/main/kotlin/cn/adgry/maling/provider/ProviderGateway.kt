package cn.adgry.maling.provider

import cn.adgry.maling.data.ModelTestResult
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request

/** 提供商网关：统一入口，按类型路由；网络读取统一在 IO 线程执行 */
object ProviderGateway {

    fun httpClient(p: ProviderConfig, globalProxyUrl: String = ""): OkHttpClient =
        llmClientFor(p, globalProxyUrl)

    suspend fun listModels(p: ProviderConfig, globalProxyUrl: String = ""): List<String> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        DebugLog.i("Provider", "listModels start name=${p.name} type=${p.type} url=${p.baseUrl}")
        try {
            val models = when (p.type) {
                ProviderType.OPENAI_COMPAT -> OpenAiCompatProvider.listModels(p, globalProxyUrl)
                ProviderType.ANTHROPIC -> AnthropicProvider.listModels(p, globalProxyUrl)
                ProviderType.OLLAMA -> OllamaProvider.listModels(p, globalProxyUrl)
            }
            DebugLog.i("Provider", "listModels ok name=${p.name} count=${models.size} cost=${System.currentTimeMillis() - t0}ms")
            models
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            DebugLog.e("Provider", "listModels failed name=${p.name} cost=${System.currentTimeMillis() - t0}ms", e)
            throw e
        }
    }

    /** 协议感知的连接测试：OpenAI 测 /models、Anthropic 测 /v1/models、Ollama 测 /api/tags */
    suspend fun testConnection(p: ProviderConfig, globalProxyUrl: String = ""): Result<String> = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        DebugLog.i("Provider", "testConnection start name=${p.name} type=${p.type} url=${p.baseUrl}")
        try {
            val res = when (p.type) {
                ProviderType.OPENAI_COMPAT -> OpenAiCompatProvider.testConnection(p, globalProxyUrl)
                ProviderType.ANTHROPIC -> AnthropicProvider.testConnection(p, globalProxyUrl)
                ProviderType.OLLAMA -> OllamaProvider.testConnection(p, globalProxyUrl)
            }
            res.onSuccess {
                DebugLog.i("Provider", "testConnection ok name=${p.name} detail=$it cost=${System.currentTimeMillis() - t0}ms")
            }.onFailure {
                DebugLog.e("Provider", "testConnection failed name=${p.name} cost=${System.currentTimeMillis() - t0}ms", it)
            }
        } catch (e: CancellationException) {
            throw e
        }
    }

    suspend fun testModel(p: ProviderConfig, model: String, globalProxyUrl: String = ""): ModelTestResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        DebugLog.i("Provider", "testModel start name=${p.name} type=${p.type} model=$model")
        try {
            val result = when (p.type) {
                ProviderType.OPENAI_COMPAT -> OpenAiCompatProvider.testModel(p, model, globalProxyUrl)
                ProviderType.ANTHROPIC -> AnthropicProvider.testModel(p, model, globalProxyUrl)
                ProviderType.OLLAMA -> OllamaProvider.testModel(p, model, globalProxyUrl)
            }
            DebugLog.i("Provider", "testModel done name=${p.name} model=$model result=$result cost=${System.currentTimeMillis() - t0}ms")
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            DebugLog.e("Provider", "testModel failed name=${p.name} model=$model cost=${System.currentTimeMillis() - t0}ms", e)
            throw e
        }
    }

    fun chatRequest(
        p: ProviderConfig,
        model: String,
        systemPrompt: String,
        turns: List<ChatTurn>,
        tools: List<JsonObject>,
        stream: Boolean,
        reasoningEffort: String = "",
        temperature: Float? = null,
        topP: Float? = null,
        maxTokens: Int? = null,
        thinkingBudgetOverride: Int? = null,
    ): Request = when (p.type) {
        ProviderType.OPENAI_COMPAT -> OpenAiCompatProvider.chatRequest(
            p = p,
            model = model,
            turns = turns,
            tools = tools,
            stream = stream,
            reasoningEffort = reasoningEffort,
            temperature = temperature,
            topP = topP,
            maxTokens = maxTokens,
            thinkingBudgetOverride = thinkingBudgetOverride,
        )
        ProviderType.ANTHROPIC -> AnthropicProvider.chatRequest(
            p = p,
            model = model,
            systemPrompt = systemPrompt,
            turns = turns,
            tools = tools,
            stream = stream,
            reasoningEffort = reasoningEffort,
            temperature = temperature,
            topP = topP,
            maxTokens = maxTokens,
            thinkingBudgetOverride = thinkingBudgetOverride,
        )
        ProviderType.OLLAMA -> OllamaProvider.chatRequest(
            p = p,
            model = model,
            turns = turns,
            tools = tools,
            stream = stream,
            reasoningEffort = reasoningEffort,
            temperature = temperature,
            topP = topP,
            maxTokens = maxTokens,
        )
    }

    fun parseSseLine(p: ProviderConfig, line: String): List<StreamEvent> = when (p.type) {
        ProviderType.OPENAI_COMPAT -> OpenAiCompatProvider.parseSseLine(line)
        ProviderType.ANTHROPIC -> AnthropicProvider.parseSseLine(line)
        ProviderType.OLLAMA -> OllamaProvider.parseLine(line)
    }
}
