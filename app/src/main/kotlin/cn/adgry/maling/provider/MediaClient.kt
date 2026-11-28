package cn.adgry.maling.provider

import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

data class VideoTask(val status: VideoStatus, val videoUrl: String?, val error: String?)

enum class VideoStatus { PENDING, RUNNING, SUCCEEDED, FAILED }

/** 生图与视频的厂商接口调用；密钥不会出现在任何返回文本中；支持代理、自定义头、Key 轮转与流式落盘下载 */
object MediaClient {
    private const val MAX_DOWNLOAD = 200L * 1024 * 1024

    private fun redact(p: ProviderConfig, s: String, usedKey: String = ""): String {
        var out = s
        if (usedKey.isNotBlank()) out = out.replace(usedKey, "***")
        if (p.apiKey.isNotBlank()) out = out.replace(p.apiKey, "***")
        p.apiKeys.forEach { ke ->
            if (ke.key.isNotBlank()) out = out.replace(ke.key, "***")
        }
        return out
    }

    private fun authed(p: ProviderConfig, url: String): Pair<Request.Builder, String> {
        val key = KeyRotator.acquire(p)
        val builder = Request.Builder()
            .url(url)
            .apply { if (key.isNotBlank()) header("Authorization", "Bearer $key") }
            .applyCustomHeaders(p.customHeaders)
        return builder to key
    }

    private suspend fun call(
        p: ProviderConfig,
        req: Request,
        usedKey: String,
        globalProxyUrl: String = "",
    ): String = withContext(Dispatchers.IO) {
        llmClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            val body = resp.body?.string() ?: ""
            if (!resp.isSuccessful) {
                if (resp.code == 429 && usedKey.isNotBlank()) {
                    KeyRotator.reportLimit(p, usedKey)
                }
                throw IOException(redact(p, "HTTP ${resp.code}: ${body.take(500)}", usedKey))
            }
            body
        }
    }

    /** 点路径取值 a.b.c，数组用数字下标；取不到返回 null */
    internal fun pick(root: JsonElement, path: String): JsonElement? {
        var cur: JsonElement = root
        for (seg in path.trim('.').split('.').filter { it.isNotEmpty() }) {
            val node = cur
            cur = when (node) {
                is JsonObject -> node[seg]
                is JsonArray -> seg.toIntOrNull()?.let { node.getOrNull(it) }
                else -> null
            } ?: return null
        }
        return cur
    }

    private fun text(root: JsonElement, path: String): String? =
        (pick(root, path) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    suspend fun generateImages(
        p: ProviderConfig,
        prompt: String,
        size: String,
        n: Int,
        globalProxyUrl: String = "",
    ): Result<List<ByteArray>> = try {
        val url = p.imageEndpoint.ifBlank { "${p.endpoint()}/images/generations" }
        val body = buildJsonObject {
            put("model", p.imageModel)
            put("prompt", prompt)
            put("size", size)
            put("n", n)
        }
        val (builder, key) = authed(p, url)
        val resp = call(p, builder.post(jsonBody(body)).build(), key, globalProxyUrl)
        val data = (LlmJson.parseToJsonElement(resp) as? JsonObject)?.get("data") as? JsonArray
            ?: throw IOException("响应中没有图片数据: " + redact(p, resp.take(300), key))
        val resolvedProxy = ProxySupport.resolveProxyUrl(p.proxyUrl, globalProxyUrl)
        val out = data.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null
            val b64 = (o["b64_json"] as? JsonPrimitive)?.contentOrNull
            val u = (o["url"] as? JsonPrimitive)?.contentOrNull
            when {
                !b64.isNullOrBlank() -> java.util.Base64.getMimeDecoder().decode(b64)
                !u.isNullOrBlank() -> download(u, resolvedProxy).getOrThrow()
                else -> null
            }
        }
        if (out.isEmpty()) throw IOException("响应中没有图片数据: " + redact(p, resp.take(300), key))
        Result.success(out)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    suspend fun submitVideo(
        p: ProviderConfig,
        prompt: String,
        imageBase64: String?,
        duration: Int?,
        globalProxyUrl: String = "",
    ): Result<String> = try {
        if (p.videoSubmitUrl.isBlank()) throw IOException("未配置视频提交地址")
        val body = buildJsonObject {
            put("model", p.videoModel)
            put("prompt", prompt)
            if (!imageBase64.isNullOrBlank()) put("image", imageBase64)
            if (duration != null) put("duration", duration)
        }
        val (builder, key) = authed(p, p.videoSubmitUrl)
        val resp = call(p, builder.post(jsonBody(body)).build(), key, globalProxyUrl)
        val root = LlmJson.parseToJsonElement(resp)
        val taskId = text(root, p.videoTaskIdPath)
            ?: throw IOException("响应中没有任务 ID: " + redact(p, resp.take(300), key))
        Result.success(taskId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    suspend fun queryVideo(
        p: ProviderConfig,
        taskId: String,
        globalProxyUrl: String = "",
    ): Result<VideoTask> = try {
        if (p.videoStatusUrl.isBlank()) throw IOException("未配置视频查询地址")
        val url = p.videoStatusUrl.replace("{{task_id}}", java.net.URLEncoder.encode(taskId, "UTF-8"))
        val (builder, key) = authed(p, url)
        val resp = call(p, builder.get().build(), key, globalProxyUrl)
        val root = LlmJson.parseToJsonElement(resp)
        val st = text(root, p.videoStatusPath)?.lowercase().orEmpty()
        val videoUrl = text(root, p.videoResultPath)
        val task = when {
            p.videoFailValues.any { it.equals(st, true) } -> VideoTask(VideoStatus.FAILED, null, failReason(p, root, resp, key))
            p.videoSuccessValues.any { it.equals(st, true) } ->
                if (videoUrl != null) VideoTask(VideoStatus.SUCCEEDED, videoUrl, null)
                else VideoTask(VideoStatus.FAILED, null, "任务已成功但响应中没有视频地址: " + redact(p, resp.take(300), key))
            st in PENDING_WORDS -> VideoTask(VideoStatus.PENDING, null, null)
            else -> VideoTask(VideoStatus.RUNNING, null, null)
        }
        Result.success(task)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    private val PENDING_WORDS = setOf("pending", "queued", "submitted", "waiting")

    private fun failReason(p: ProviderConfig, root: JsonElement, raw: String, usedKey: String = ""): String {
        val r = listOf("error.message", "error", "message", "fail_reason", "reason").firstNotNullOfOrNull { text(root, it) }
        return redact(p, r ?: "任务失败: " + raw.take(300), usedKey)
    }

    /**
     * 流式下载大文件（视频等）直接写入磁盘文件，避免将 200MB 视频整块缓冲在内存中导致 OOM。
     * 厂商返回的 URL 通常带签名且有时效，不附加密钥头；失败或取消时自动清理半截文件。
     */
    suspend fun downloadToFile(
        url: String,
        destFile: File,
        proxyUrl: String = "",
    ): Result<File> = try {
        val written = withContext(Dispatchers.IO) {
            destFile.parentFile?.mkdirs()
            val req = Request.Builder().url(url).get().build()
            llmClient(proxyUrl).newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载内容为空")
                if (body.contentLength() > MAX_DOWNLOAD) throw IOException("文件超过 200MB 上限")
                val tmp = File(destFile.parentFile, "${destFile.name}.part")
                try {
                    body.byteStream().use { input ->
                        tmp.outputStream().use { output ->
                            val buf = ByteArray(8192)
                            var total = 0L
                            while (true) {
                                coroutineContext.ensureActive()
                                val n = input.read(buf)
                                if (n == -1) break
                                total += n
                                if (total > MAX_DOWNLOAD) throw IOException("文件超过 200MB 上限")
                                output.write(buf, 0, n)
                            }
                            output.flush()
                        }
                    }
                    if (destFile.exists()) destFile.delete()
                    if (!tmp.renameTo(destFile)) {
                        tmp.inputStream().use { ins -> destFile.outputStream().use { outs -> ins.copyTo(outs) } }
                        tmp.delete()
                    }
                    destFile
                } catch (e: Throwable) {
                    runCatching { tmp.delete() }
                    throw e
                }
            }
        }
        Result.success(written)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

    /** 下载远程文件到内存（适合图片等小文件；大视频请使用 [downloadToFile]） */
    suspend fun download(url: String, proxyUrl: String = ""): Result<ByteArray> = try {
        val data = withContext(Dispatchers.IO) {
            val req = Request.Builder().url(url).get().build()
            llmClient(proxyUrl).newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载内容为空")
                if (body.contentLength() > MAX_DOWNLOAD) throw IOException("文件超过 200MB 上限")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0L
                body.byteStream().use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > MAX_DOWNLOAD) throw IOException("文件超过 200MB 上限")
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray()
            }
        }
        Result.success(data)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }
}
