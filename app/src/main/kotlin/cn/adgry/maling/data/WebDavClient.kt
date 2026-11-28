package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** WebDAV 云同步配置（独立持久化于私有 webdav_config.json，不改动 Models.kt） */
@Serializable
data class WebDavConfig(
    val url: String = "",
    val username: String = "",
    val password: String = "",
    val remoteDir: String = "/MaLingAgent",
)

/** 远端 WebDAV 备份条目 */
data class RemoteBackupItem(
    val name: String,
    val href: String,
    val sizeBytes: Long,
    val lastModified: String,
    val lastModifiedMs: Long,
    val encrypted: Boolean,
)

/**
 * 纯 OkHttp WebDAV 同步客户端（兼容坚果云 / Nextcloud / OwnCloud / Alist / 群晖等标准 WebDAV）。
 * - 共享单一 `baseClient` 连接池与调度器（按代理经 `baseClient.newBuilder()` 派生，杜绝线程/连接池泄漏）
 * - 协程取消实时触发 `call.cancel()` 且显式重抛 `CancellationException`
 * - 统一复用 ProxySupport 全局代理（适配鸿蒙卓易通网络环境）
 * - 强制 `followSslRedirects(false)` 拦截 HTTPS → HTTP 降级重定向
 * - 纯 JVM XML 解析，零第三方 SDK，支持完整单元测试
 */
object WebDavClient {

    private const val CONFIG_FILE_NAME = "webdav_config.json"
    private const val MAX_PROPFIND_XML_BYTES = 4L * 1024L * 1024L // 4 MB
    private const val IO_BUFFER_SIZE = 16 * 1024
    private val configLock = ReentrantLock()

    private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
    private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()

    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(false)
        .build()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val PROPFIND_BODY = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:propfind xmlns:D="DAV:">
          <D:prop>
            <D:displayname/>
            <D:getcontentlength/>
            <D:getlastmodified/>
            <D:resourcetype/>
          </D:prop>
        </D:propfind>
    """.trimIndent()

    // ============ 配置持久化（独立私有 webdav_config.json） ============

    fun loadConfig(context: Context): WebDavConfig = loadConfig(context.filesDir)

    fun loadConfig(filesDir: File): WebDavConfig = configLock.withLock {
        val file = File(filesDir, CONFIG_FILE_NAME)
        if (!file.isFile) return@withLock WebDavConfig()
        runCatching {
            json.decodeFromString(WebDavConfig.serializer(), file.readText(Charsets.UTF_8))
        }.getOrDefault(WebDavConfig())
    }

    fun saveConfig(context: Context, config: WebDavConfig): Result<Unit> = saveConfig(context.filesDir, config)

    fun saveConfig(filesDir: File, config: WebDavConfig): Result<Unit> = runCatching {
        configLock.withLock {
            filesDir.mkdirs()
            val target = File(filesDir, CONFIG_FILE_NAME)
            val payloadBytes = json.encodeToString(WebDavConfig.serializer(), config).toByteArray(Charsets.UTF_8)
            val tmp = File(filesDir, ".$CONFIG_FILE_NAME.${UUID.randomUUID().toString().take(8)}.tmp")
            try {
                tmp.outputStream().use { fos ->
                    fos.write(payloadBytes)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                runCatching {
                    tmp.setReadable(false, false)
                    tmp.setReadable(true, true)
                    tmp.setWritable(false, false)
                    tmp.setWritable(true, true)
                }
                if (!tmp.renameTo(target)) {
                    if (target.exists()) {
                        val bak = File(filesDir, ".$CONFIG_FILE_NAME.bak")
                        bak.delete()
                        if (target.renameTo(bak)) {
                            if (tmp.renameTo(target)) {
                                bak.delete()
                            } else {
                                bak.renameTo(target)
                                target.outputStream().use { fos ->
                                    fos.write(payloadBytes)
                                    fos.flush()
                                    runCatching { fos.fd.sync() }
                                }
                            }
                        } else {
                            target.outputStream().use { fos ->
                                fos.write(payloadBytes)
                                fos.flush()
                                runCatching { fos.fd.sync() }
                            }
                        }
                    } else {
                        target.outputStream().use { fos ->
                            fos.write(payloadBytes)
                            fos.flush()
                            runCatching { fos.fd.sync() }
                        }
                    }
                }
                runCatching {
                    target.setReadable(false, false)
                    target.setReadable(true, true)
                    target.setWritable(false, false)
                    target.setWritable(true, true)
                }
            } finally {
                if (tmp.exists()) tmp.delete()
            }
        }
    }

    fun clearConfig(context: Context): Boolean = clearConfig(context.filesDir)

    fun clearConfig(filesDir: File): Boolean = configLock.withLock {
        runCatching {
            val f = File(filesDir, CONFIG_FILE_NAME)
            !f.exists() || f.delete()
        }.getOrDefault(false)
    }

    // ============ URL 校验与路径规范化 ============

    /** 校验 WebDAV 服务地址，仅允许 http:// 或 https:// 且必须包含合法主机名 */
    fun validateUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return "请输入 WebDAV 服务器地址"
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return "WebDAV 地址格式无效"
        val scheme = uri.scheme?.lowercase(Locale.US)
        if (scheme != "http" && scheme != "https") {
            return "WebDAV 地址仅支持 https:// 或 http://"
        }
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return "WebDAV 地址缺少主机名"
        if (trimmed.toHttpUrlOrNull() == null) return "WebDAV 地址格式无效"
        return null
    }

    /** 判断是否为非本机明文 HTTP 连接（供界面提醒优先使用 HTTPS） */
    fun isInsecureHttp(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("http", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.US)?.removeSurrounding("[", "]").orEmpty()
        return host !in setOf("localhost", "127.0.0.1", "::1")
    }

    /** 去除首尾空白与末尾斜杠 */
    fun normalizeBaseUrl(rawUrl: String): String = rawUrl.trim().trimEnd('/')

    /** 规范化远端目录路径（返回 "" 或 "/a/b"，禁止路径穿越 ..） */
    fun normalizeRemoteDir(rawDir: String): String {
        val cleaned = rawDir.trim().replace('\\', '/')
        if (cleaned.isEmpty() || cleaned == "/") return ""
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        for (seg in segments) {
            if (seg == "." || seg == ".." || seg.contains('\u0000')) {
                throw IllegalArgumentException("远端目录路径不能包含 . 或 ..")
            }
        }
        return "/" + segments.joinToString("/")
    }

    /** 校验远端备份文件名（禁止路径分隔符与穿越字符） */
    fun validateRemoteFileName(fileName: String): String {
        val trimmed = fileName.trim()
        require(
            trimmed.isNotEmpty() &&
                trimmed != "." &&
                trimmed != ".." &&
                !trimmed.contains('/') &&
                !trimmed.contains('\\') &&
                !trimmed.contains("..") &&
                !trimmed.contains('\u0000'),
        ) { "远端文件名非法：$fileName" }
        return trimmed
    }

    /** 组合基础地址、远端目录与可选文件名（对路径段自动 percent-encode） */
    fun buildRemoteUrl(baseUrl: String, remoteDir: String, fileName: String? = null): String {
        validateUrl(baseUrl)?.let { throw IllegalArgumentException(it) }
        val normalizedBase = normalizeBaseUrl(baseUrl)
        val parsed = normalizedBase.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("WebDAV 地址格式无效")
        val builder = parsed.newBuilder()
        val normDir = normalizeRemoteDir(remoteDir)
        if (normDir.isNotEmpty()) {
            normDir.removePrefix("/").split('/').forEach { seg ->
                builder.addPathSegment(seg)
            }
        }
        if (fileName != null) {
            builder.addPathSegment(validateRemoteFileName(fileName))
        }
        return builder.build().toString()
    }

    // ============ OkHttp 共享连接池客户端与可取消执行 ============

    internal fun buildClient(proxyUrl: String? = null): OkHttpClient {
        val proxy = ProxySupport.parseProxy(proxyUrl) ?: return baseClient
        return baseClient.newBuilder()
            .proxy(proxy)
            .build()
    }

    private suspend fun <T> executeCancellable(
        client: OkHttpClient,
        request: Request,
        block: suspend (Response) -> T,
    ): T {
        coroutineContext.ensureActive()
        val call = client.newCall(request)
        val response = suspendCancellableCoroutine<Response> { cont ->
            cont.invokeOnCancellation { runCatching { call.cancel() } }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (cont.isActive) {
                        cont.resume(response)
                    } else {
                        runCatching { response.close() }
                    }
                }
            })
        }
        val cancelHandle = coroutineContext.job.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { call.cancel() }
                runCatching { response.close() }
            }
        }
        return try {
            response.use { resp ->
                coroutineContext.ensureActive()
                checkSslDowngrade(request.url.toString(), resp)
                block(resp)
            }
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw e
        } finally {
            cancelHandle.dispose()
        }
    }

    private fun Request.Builder.withAuth(config: WebDavConfig): Request.Builder {
        header("User-Agent", AppConfig.USER_AGENT_PREFIX)
        if (config.username.isNotBlank() || config.password.isNotEmpty()) {
            header("Authorization", Credentials.basic(config.username, config.password, Charsets.UTF_8))
        }
        return this
    }

    private fun checkSslDowngrade(requestUrl: String, resp: Response) {
        if (resp.isRedirect && requestUrl.startsWith("https://", ignoreCase = true)) {
            val loc = resp.header("Location").orEmpty()
            if (loc.startsWith("http://", ignoreCase = true)) {
                throw SecurityException("服务器尝试从 HTTPS 降级重定向至不安全的 HTTP，已拦截")
            }
        }
    }

    private fun friendlyHttpError(code: Int, action: String): String = when (code) {
        401, 403 -> "$action 失败（HTTP $code）：认证失败，请检查用户名与应用专用密码"
        404 -> "$action 失败（HTTP 404）：远端路径不存在"
        405 -> "$action 失败（HTTP 405）：服务器不支持该 WebDAV 方法"
        409 -> "$action 失败（HTTP 409）：父目录尚未创建或路径冲突"
        507 -> "$action 失败（HTTP 507）：云端存储空间不足"
        else -> "$action 失败（HTTP $code）"
    }

    private suspend fun readResponseUtf8Capped(resp: Response, maxBytes: Long): String {
        val body = resp.body ?: return ""
        val declaredLen = body.contentLength()
        if (declaredLen > maxBytes) {
            throw SecurityException("响应内容超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(IO_BUFFER_SIZE)
        var total = 0L
        body.byteStream().use { ins ->
            while (true) {
                coroutineContext.ensureActive()
                val n = ins.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw SecurityException("响应内容超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                }
                out.write(buf, 0, n)
            }
        }
        return out.toString("UTF-8")
    }

    // ============ WebDAV 协议操作 ============

    /** 测试 WebDAV 服务器连通性与凭证有效性 */
    suspend fun testConnection(config: WebDavConfig, proxyUrl: String = ""): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                coroutineContext.ensureActive()
                validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
                val targetUrl = normalizeBaseUrl(config.url) + "/"
                val client = buildClient(proxyUrl)
                val propReq = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .header("Depth", "0")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()

                val propOutcome: String? = executeCancellable(client, propReq) { resp ->
                    if (resp.code in 200..299) {
                        val hint = if (isInsecureHttp(config.url)) "（当前为明文 HTTP，建议改用 HTTPS）" else ""
                        "连接成功（HTTP ${resp.code}）$hint"
                    } else if (resp.code == 405) {
                        null
                    } else {
                        throw IOException(friendlyHttpError(resp.code, "连接测试"))
                    }
                }
                if (propOutcome != null) {
                    return@withContext Result.success(propOutcome)
                }

                // 部分 WebDAV 根路径禁止 PROPFIND，降级用 OPTIONS 探测
                val optReq = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .method("OPTIONS", null)
                    .build()
                val optOutcome = executeCancellable(client, optReq) { resp ->
                    if (resp.code in 200..299) {
                        val hint = if (isInsecureHttp(config.url)) "（当前为明文 HTTP，建议改用 HTTPS）" else ""
                        "连接成功（HTTP ${resp.code}）$hint"
                    } else {
                        throw IOException(friendlyHttpError(resp.code, "连接测试"))
                    }
                }
                Result.success(optOutcome)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

    /** 逐级确保远端目录存在（MKCOL，已存在返回 405 视为成功） */
    suspend fun ensureDirectory(
        config: WebDavConfig,
        remotePath: String = config.remoteDir,
        proxyUrl: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
            val normDir = normalizeRemoteDir(remotePath)
            if (normDir.isEmpty()) return@withContext Result.success(Unit)
            val client = buildClient(proxyUrl)
            val segments = normDir.removePrefix("/").split('/')
            val currentPath = StringBuilder()
            for (seg in segments) {
                coroutineContext.ensureActive()
                currentPath.append('/').append(seg)
                val dirUrl = buildRemoteUrl(config.url, currentPath.toString()).trimEnd('/') + "/"
                val req = Request.Builder()
                    .url(dirUrl)
                    .withAuth(config)
                    .method("MKCOL", null)
                    .build()
                executeCancellable(client, req) { resp ->
                    // 201 Created / 200 / 204 / 405(已存在) / 301(目录已存在规范化重定向) 均视为就绪
                    if (resp.code !in 200..299 && resp.code != 405 && resp.code != 301) {
                        throw IOException(friendlyHttpError(resp.code, "创建远端目录 $currentPath"))
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 流式上传本地备份文件至 WebDAV（直接从磁盘 PUT，避免整包加载进堆内存） */
    suspend fun uploadFile(
        config: WebDavConfig,
        remoteFileName: String,
        file: File,
        proxyUrl: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val safeName = validateRemoteFileName(remoteFileName)
            require(file.isFile) { "待上传备份文件不存在" }
            ensureDirectory(config, config.remoteDir, proxyUrl).getOrThrow()
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .put(file.asRequestBody(OCTET_MEDIA_TYPE))
                .build()
            executeCancellable(client, req) { resp ->
                if (resp.code !in 200..299) {
                    throw IOException(friendlyHttpError(resp.code, "上传备份"))
                }
            }
            Result.success(safeName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 上传备份字节流至 WebDAV 远端目录（自动建目录后 PUT） */
    suspend fun uploadBytes(
        config: WebDavConfig,
        remoteFileName: String,
        bytes: ByteArray,
        proxyUrl: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val safeName = validateRemoteFileName(remoteFileName)
            ensureDirectory(config, config.remoteDir, proxyUrl).getOrThrow()
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .put(bytes.toRequestBody(OCTET_MEDIA_TYPE))
                .build()
            executeCancellable(client, req) { resp ->
                if (resp.code !in 200..299) {
                    throw IOException(friendlyHttpError(resp.code, "上传备份"))
                }
            }
            Result.success(safeName)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 流式下载 WebDAV 备份直接落盘至目标文件（零堆峰值 + 严格限额防 OOM） */
    suspend fun downloadToFile(
        config: WebDavConfig,
        remoteFileName: String,
        destFile: File,
        proxyUrl: String = "",
        maxBytes: Long = BackupManager.MAX_ENCRYPTED_BYTES,
    ): Result<File> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val safeName = validateRemoteFileName(remoteFileName)
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .get()
                .build()
            executeCancellable(client, req) { resp ->
                if (!resp.isSuccessful) {
                    throw IOException(friendlyHttpError(resp.code, "下载备份"))
                }
                val body = resp.body ?: throw IOException("下载备份失败：响应体为空")
                val declaredLen = body.contentLength()
                if (declaredLen > maxBytes) {
                    throw SecurityException("云端备份体积超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                }
                destFile.parentFile?.mkdirs()
                val buf = ByteArray(IO_BUFFER_SIZE)
                var total = 0L
                body.byteStream().use { ins ->
                    destFile.outputStream().buffered(IO_BUFFER_SIZE).use { out ->
                        while (true) {
                            coroutineContext.ensureActive()
                            val n = ins.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) {
                                throw SecurityException("云端备份体积超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                            }
                            out.write(buf, 0, n)
                        }
                        out.flush()
                    }
                }
            }
            Result.success(destFile)
        } catch (e: CancellationException) {
            runCatching { destFile.delete() }
            throw e
        } catch (e: Throwable) {
            runCatching { destFile.delete() }
            Result.failure(e)
        }
    }

    /** 从 WebDAV 下载备份字节流（严格流式读取并限额防 OOM） */
    suspend fun downloadBytes(
        config: WebDavConfig,
        remoteFileName: String,
        proxyUrl: String = "",
        maxBytes: Long = BackupManager.MAX_ENCRYPTED_BYTES,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val safeName = validateRemoteFileName(remoteFileName)
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .get()
                .build()
            val bytes = executeCancellable(client, req) { resp ->
                if (!resp.isSuccessful) {
                    throw IOException(friendlyHttpError(resp.code, "下载备份"))
                }
                val body = resp.body ?: throw IOException("下载备份失败：响应体为空")
                val declaredLen = body.contentLength()
                if (declaredLen > maxBytes) {
                    throw SecurityException("云端备份体积超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(IO_BUFFER_SIZE)
                var total = 0L
                body.byteStream().use { ins ->
                    while (true) {
                        coroutineContext.ensureActive()
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) {
                            throw SecurityException("云端备份体积超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                        }
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray()
            }
            Result.success(bytes)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** 列出远端目录下的备份文件（PROPFIND Depth: 1，按修改时间倒序） */
    suspend fun listBackups(config: WebDavConfig, proxyUrl: String = ""): Result<List<RemoteBackupItem>> =
        withContext(Dispatchers.IO) {
            try {
                coroutineContext.ensureActive()
                validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
                val targetUrl = buildRemoteUrl(config.url, config.remoteDir).trimEnd('/') + "/"
                val client = buildClient(proxyUrl)
                val req = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .header("Depth", "1")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()
                val list = executeCancellable(client, req) { resp ->
                    if (resp.code == 404) {
                        emptyList()
                    } else if (resp.code !in 200..299) {
                        throw IOException(friendlyHttpError(resp.code, "拉取云端备份列表"))
                    } else {
                        val xml = readResponseUtf8Capped(resp, MAX_PROPFIND_XML_BYTES)
                        parsePropfindResponse(xml, filterBackupsOnly = true)
                    }
                }
                Result.success(list)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            }
        }

    /** 删除远端指定备份文件 */
    suspend fun deleteBackup(
        config: WebDavConfig,
        remoteFileName: String,
        proxyUrl: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            coroutineContext.ensureActive()
            val safeName = validateRemoteFileName(remoteFileName)
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .delete()
                .build()
            executeCancellable(client, req) { resp ->
                if (resp.code !in 200..299 && resp.code != 404) {
                    throw IOException(friendlyHttpError(resp.code, "删除云端备份"))
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    // ============ 纯 JVM PROPFIND XML 解析器 ============

    private val RESPONSE_BLOCK_REGEX = Regex(
        "<(?:[A-Za-z0-9_-]+:)?response\\b[^>]*>([\\s\\S]*?)</(?:[A-Za-z0-9_-]+:)?response>",
        setOf(RegexOption.IGNORE_CASE),
    )
    private val COLLECTION_REGEX = Regex(
        "<(?:[A-Za-z0-9_-]+:)?collection\\b[^>]*/>|<(?:[A-Za-z0-9_-]+:)?collection\\b[^>]*>\\s*</(?:[A-Za-z0-9_-]+:)?collection>",
        setOf(RegexOption.IGNORE_CASE),
    )

    private fun extractTagText(block: String, localName: String): String? {
        val pattern = Regex(
            "<(?:[A-Za-z0-9_-]+:)?$localName\\b[^>]*>([\\s\\S]*?)</(?:[A-Za-z0-9_-]+:)?$localName>",
            setOf(RegexOption.IGNORE_CASE),
        )
        val raw = pattern.find(block)?.groupValues?.get(1)?.trim() ?: return null
        return decodeXmlEntities(raw)
    }

    private fun decodeXmlEntities(text: String): String = text
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")

    private fun decodeUrlSegment(segment: String): String = runCatching {
        // 保护字面 '+' 不被 URLDecoder 误转为空格
        URLDecoder.decode(segment.replace("+", "%2B"), "UTF-8")
    }.getOrDefault(segment)

    internal fun parseHttpDate(raw: String): Long {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return 0L
        val patterns = listOf(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            "EEE, dd MMM yyyy HH:mm:ss 'GMT'",
            "yyyy-MM-dd'T'HH:mm:ss'Z'",
            "yyyy-MM-dd'T'HH:mm:ssXXX",
            "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        )
        for (p in patterns) {
            val parsed = runCatching {
                SimpleDateFormat(p, Locale.US).apply {
                    timeZone = TimeZone.getTimeZone("GMT")
                }.parse(trimmed)?.time
            }.getOrNull()
            if (parsed != null) return parsed
        }
        return 0L
    }

    /**
     * 解析 WebDAV PROPFIND 多状态 XML（支持任意命名空间前缀 D:/d:/lp1:/默认命名空间，无 XXE 风险）。
     */
    fun parsePropfindResponse(xml: String, filterBackupsOnly: Boolean = true): List<RemoteBackupItem> {
        if (xml.isBlank()) return emptyList()
        val items = mutableListOf<RemoteBackupItem>()
        for (match in RESPONSE_BLOCK_REGEX.findAll(xml)) {
            val block = match.groupValues[1]
            if (COLLECTION_REGEX.containsMatchIn(block)) continue

            val rawHref = extractTagText(block, "href")?.trim().orEmpty()
            if (rawHref.isEmpty() || rawHref.endsWith("/")) continue

            val pathOnly = runCatching { URI(rawHref).rawPath?.takeIf { it.isNotEmpty() } }.getOrNull()
                ?: rawHref.substringBefore('#').substringBefore('?')
            val decodedName = pathOnly
                .trimEnd('/')
                .substringAfterLast('/')
                .let(::decodeUrlSegment)
                .ifBlank { extractTagText(block, "displayname").orEmpty().trim() }

            if (decodedName.isBlank()) continue
            val isBackup = decodedName.endsWith(".mlbak", ignoreCase = true) ||
                decodedName.endsWith(".zip", ignoreCase = true)
            if (filterBackupsOnly && !isBackup) continue

            val sizeBytes = extractTagText(block, "getcontentlength")?.trim()?.toLongOrNull() ?: 0L
            val lastModified = extractTagText(block, "getlastmodified")?.trim().orEmpty()
            val lastModifiedMs = parseHttpDate(lastModified)
            items.add(
                RemoteBackupItem(
                    name = decodedName,
                    href = rawHref,
                    sizeBytes = sizeBytes,
                    lastModified = lastModified,
                    lastModifiedMs = lastModifiedMs,
                    encrypted = decodedName.endsWith(".mlbak", ignoreCase = true),
                ),
            )
        }
        return items.sortedWith(
            compareByDescending<RemoteBackupItem> { it.lastModifiedMs }
                .thenByDescending { it.name },
        )
    }
}
