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
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.Locale

data class VideoTask(val status: VideoStatus, val videoUrl: String?, val error: String?)

enum class VideoStatus { PENDING, RUNNING, SUCCEEDED, FAILED }

/** 生图与视频的厂商接口调用；密钥不会出现在任何返回文本中；支持代理、自定义头、Key 轮转、SSRF 防护与流式落盘下载 */
object MediaClient {
    internal const val MAX_API_BODY_BYTES = 4L * 1024L * 1024L
    internal const val MAX_IMAGE_DOWNLOAD = 25L * 1024L * 1024L
    private const val MAX_VIDEO_DOWNLOAD = 200L * 1024L * 1024L

    private val IPV4_OR_NUMERIC_HOST_REGEX = Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){1,3}|0x[0-9a-f]+|\\d+)$", RegexOption.IGNORE_CASE)

    private fun isBlockedIpv4Octets(b0: Int, b1: Int, b2: Int): Boolean =
        b0 == 0 ||
            b0 == 10 ||
            (b0 == 100 && b1 in 64..127) ||
            b0 == 127 ||
            (b0 == 169 && b1 == 254) ||
            (b0 == 172 && b1 in 16..31) ||
            (b0 == 192 && b1 == 168) ||
            (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) ||
            (b0 == 198 && (b1 == 18 || b1 == 19)) ||
            b0 >= 224

    internal fun isBlockedPrivateAddress(addr: InetAddress): Boolean {
        if (addr.isAnyLocalAddress ||
            addr.isLoopbackAddress ||
            addr.isLinkLocalAddress ||
            addr.isSiteLocalAddress ||
            addr.isMulticastAddress
        ) {
            return true
        }
        val bytes = addr.address
        return when (bytes.size) {
            4 -> isBlockedIpv4Octets(bytes[0].toInt() and 0xFF, bytes[1].toInt() and 0xFF, bytes[2].toInt() and 0xFF)
            16 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                if ((b0 and 0xFE) == 0xFC || (b0 == 0xFE && (b1 and 0xC0) == 0x80)) return true
                val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
                val mapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
                val compat = prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
                if (mapped || compat) {
                    isBlockedIpv4Octets(bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF, bytes[14].toInt() and 0xFF)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    internal fun validateMediaDownloadUrl(rawUrl: String): Result<HttpUrl> {
        val trimmed = rawUrl.trim()
        val parsed = trimmed.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("无效的媒体下载地址"))
        if (parsed.scheme !in setOf("http", "https")) {
            return Result.failure(IllegalArgumentException("媒体下载仅允许 http/https 协议"))
        }
        val host = parsed.host.trim().trim('[', ']').trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".arpa")
        ) {
            return Result.failure(IllegalArgumentException("禁止从本机或内网地址下载媒体: $host"))
        }
        if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) {
            val addr = runCatching { InetAddress.getByName(host) }.getOrNull()
                ?: return Result.failure(IllegalArgumentException("无效的媒体下载主机: $host"))
            if (isBlockedPrivateAddress(addr)) {
                return Result.failure(IllegalArgumentException("禁止从本机或内网保留 IP 下载媒体: $host"))
            }
        }
        return Result.success(parsed)
    }

    internal fun isBenchmarkFakeIpAddress(addr: InetAddress): Boolean {
        val bytes = addr.address
        return when (bytes.size) {
            4 -> {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                b0 == 198 && (b1 == 18 || b1 == 19)
            }
            16 -> {
                val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
                val mapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
                if (mapped) {
                    val b0 = bytes[12].toInt() and 0xFF
                    val b1 = bytes[13].toInt() and 0xFF
                    b0 == 198 && (b1 == 18 || b1 == 19)
                } else {
                    false
                }
            }
            else -> false
        }
    }

    internal fun isValidPublicDomainName(rawHost: String): Boolean {
        val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase(Locale.ROOT)
        if (host.isEmpty() || !host.contains('.')) return false
        if (host == "localhost" || host.endsWith(".localhost") ||
            host.endsWith(".local") || host.endsWith(".internal") || host.endsWith(".arpa")
        ) {
            return false
        }
        if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) return false
        return true
    }

    internal fun isBlockedResolvedAddressForHost(hostname: String, addr: InetAddress): Boolean {
        if (isValidPublicDomainName(hostname) && isBenchmarkFakeIpAddress(addr)) {
            return false
        }
        return isBlockedPrivateAddress(addr)
    }

    private val safeMediaRedirectInterceptor = Interceptor { chain ->
        val req = chain.request()
        validateMediaDownloadUrl(req.url.toString()).getOrElse {
            throw IOException(it.message ?: "不安全的媒体下载目标")
        }
        chain.proceed(req)
    }

    private val safePublicDns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addrs = Dns.SYSTEM.lookup(hostname)
            if (addrs.any { isBlockedResolvedAddressForHost(hostname, it) }) {
                throw IOException("媒体下载域名解析到内网或本机地址，已拒绝: $hostname")
            }
            return addrs
        }
    }

    /** 构造媒体下载专用客户端：禁用 HTTPS->HTTP 降级重定向，逐跳校验公网地址，直连时校验 DNS 解析结果 */
    internal fun buildMediaDownloadClient(proxyUrl: String = ""): OkHttpClient {
        val builder = llmClient(proxyUrl).newBuilder()
            .followSslRedirects(false)
            .addInterceptor(safeMediaRedirectInterceptor)
        if (proxyUrl.isBlank()) {
            builder.dns(safePublicDns)
        }
        return builder.build()
    }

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
        maxBodyBytes: Long = MAX_API_BODY_BYTES,
    ): String = withContext(Dispatchers.IO) {
        llmClientFor(p, globalProxyUrl).newCall(req).await().use { resp ->
            val rawBody = resp.body
            val bodyStr = if (rawBody == null) {
                ""
            } else {
                if (rawBody.contentLength() > maxBodyBytes) {
                    throw IOException("接口响应体超过 ${maxBodyBytes / (1024 * 1024)}MB 安全上限")
                }
                val out = ByteArrayOutputStream(minOf(maxBodyBytes, 16_384L).toInt())
                val buf = ByteArray(8192)
                var total = 0L
                rawBody.byteStream().use { ins ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = ins.read(buf)
                        if (n == -1) break
                        total += n.toLong()
                        if (total > maxBodyBytes) {
                            throw IOException("接口响应体超过 ${maxBodyBytes / (1024 * 1024)}MB 安全上限")
                        }
                        out.write(buf, 0, n)
                    }
                }
                out.toString(Charsets.UTF_8.name())
            }
            if (!resp.isSuccessful) {
                if (resp.code == 429 && usedKey.isNotBlank()) {
                    KeyRotator.reportLimit(p, usedKey)
                }
                throw IOException(redact(p, "HTTP ${resp.code}: ${bodyStr.take(500)}", usedKey))
            }
            bodyStr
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
     * 严格校验公网 http(s) 地址并禁用 HTTPS->HTTP 降级重定向；失败或取消时自动清理半截文件。
     */
    suspend fun downloadToFile(
        url: String,
        destFile: File,
        proxyUrl: String = "",
    ): Result<File> = try {
        val safeHttpUrl = validateMediaDownloadUrl(url).getOrThrow()
        val written = withContext(Dispatchers.IO) {
            destFile.parentFile?.mkdirs()
            val req = Request.Builder().url(safeHttpUrl).get().build()
            buildMediaDownloadClient(proxyUrl).newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载内容为空")
                if (body.contentLength() > MAX_VIDEO_DOWNLOAD) throw IOException("文件超过 200MB 上限")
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
                                if (total > MAX_VIDEO_DOWNLOAD) throw IOException("文件超过 200MB 上限")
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

    /** 下载远程图片到内存（严格限制 25MB、校验公网 http(s) 并禁用 HTTPS->HTTP 降级重定向） */
    suspend fun download(url: String, proxyUrl: String = ""): Result<ByteArray> = try {
        val safeHttpUrl = validateMediaDownloadUrl(url).getOrThrow()
        val data = withContext(Dispatchers.IO) {
            val req = Request.Builder().url(safeHttpUrl).get().build()
            buildMediaDownloadClient(proxyUrl).newCall(req).await().use { resp ->
                if (!resp.isSuccessful) throw IOException("下载失败 HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("下载内容为空")
                if (body.contentLength() > MAX_IMAGE_DOWNLOAD) throw IOException("图片超过 25MB 上限")
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                var total = 0L
                body.byteStream().use { input ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = input.read(buf)
                        if (n == -1) break
                        total += n
                        if (total > MAX_IMAGE_DOWNLOAD) throw IOException("图片超过 25MB 上限")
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
