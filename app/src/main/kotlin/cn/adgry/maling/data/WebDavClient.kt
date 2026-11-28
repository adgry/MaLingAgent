package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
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
 * - 统一复用 ProxySupport 全局代理（适配鸿蒙卓易通网络环境）
 * - 强制 `followSslRedirects(false)` 拦截 HTTPS → HTTP 降级重定向
 * - 纯 JVM XML 解析，零第三方 SDK，支持完整单元测试
 */
object WebDavClient {

    private const val CONFIG_FILE_NAME = "webdav_config.json"
    private val XML_MEDIA_TYPE = "application/xml; charset=utf-8".toMediaType()
    private val OCTET_MEDIA_TYPE = "application/octet-stream".toMediaType()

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

    fun loadConfig(filesDir: File): WebDavConfig {
        val file = File(filesDir, CONFIG_FILE_NAME)
        if (!file.isFile) return WebDavConfig()
        return runCatching {
            json.decodeFromString(WebDavConfig.serializer(), file.readText(Charsets.UTF_8))
        }.getOrDefault(WebDavConfig())
    }

    fun saveConfig(context: Context, config: WebDavConfig): Result<Unit> = saveConfig(context.filesDir, config)

    fun saveConfig(filesDir: File, config: WebDavConfig): Result<Unit> = runCatching {
        filesDir.mkdirs()
        val target = File(filesDir, CONFIG_FILE_NAME)
        val payload = json.encodeToString(WebDavConfig.serializer(), config)
        val tmp = File(filesDir, ".$CONFIG_FILE_NAME.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.writeText(payload, Charsets.UTF_8)
            runCatching {
                tmp.setReadable(false, false)
                tmp.setReadable(true, true)
                tmp.setWritable(false, false)
                tmp.setWritable(true, true)
            }
            if (!tmp.renameTo(target)) {
                target.writeText(payload, Charsets.UTF_8)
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

    fun clearConfig(context: Context): Boolean = clearConfig(context.filesDir)

    fun clearConfig(filesDir: File): Boolean = runCatching {
        val f = File(filesDir, CONFIG_FILE_NAME)
        !f.exists() || f.delete()
    }.getOrDefault(false)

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

    // ============ OkHttp 客户端构建 ============

    internal fun buildClient(proxyUrl: String? = null): OkHttpClient {
        val builder = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(false)
        ProxySupport.applyProxy(builder, proxyUrl)
        return builder.build()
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

    // ============ WebDAV 协议操作 ============

    /** 测试 WebDAV 服务器连通性与凭证有效性 */
    suspend fun testConnection(config: WebDavConfig, proxyUrl: String = ""): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
                val targetUrl = normalizeBaseUrl(config.url) + "/"
                val client = buildClient(proxyUrl)
                val propReq = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .header("Depth", "0")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()

                client.newCall(propReq).execute().use { resp ->
                    checkSslDowngrade(targetUrl, resp)
                    if (resp.code in 200..299) {
                        val hint = if (isInsecureHttp(config.url)) "（当前为明文 HTTP，建议改用 HTTPS）" else ""
                        return@runCatching "连接成功（HTTP ${resp.code}）$hint"
                    }
                    if (resp.code != 405) {
                        throw IOException(friendlyHttpError(resp.code, "连接测试"))
                    }
                }

                // 部分 WebDAV 根路径禁止 PROPFIND，降级用 OPTIONS 探测
                val optReq = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .method("OPTIONS", null)
                    .build()
                client.newCall(optReq).execute().use { resp ->
                    checkSslDowngrade(targetUrl, resp)
                    if (resp.code in 200..299) {
                        val hint = if (isInsecureHttp(config.url)) "（当前为明文 HTTP，建议改用 HTTPS）" else ""
                        "连接成功（HTTP ${resp.code}）$hint"
                    } else {
                        throw IOException(friendlyHttpError(resp.code, "连接测试"))
                    }
                }
            }
        }

    /** 逐级确保远端目录存在（MKCOL，已存在返回 405 视为成功） */
    suspend fun ensureDirectory(
        config: WebDavConfig,
        remotePath: String = config.remoteDir,
        proxyUrl: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
            val normDir = normalizeRemoteDir(remotePath)
            if (normDir.isEmpty()) return@runCatching
            val client = buildClient(proxyUrl)
            val segments = normDir.removePrefix("/").split('/')
            val currentPath = StringBuilder()
            for (seg in segments) {
                currentPath.append('/').append(seg)
                val dirUrl = buildRemoteUrl(config.url, currentPath.toString()).trimEnd('/') + "/"
                val req = Request.Builder()
                    .url(dirUrl)
                    .withAuth(config)
                    .method("MKCOL", null)
                    .build()
                client.newCall(req).execute().use { resp ->
                    checkSslDowngrade(dirUrl, resp)
                    // 201 Created / 200 / 204 / 405(已存在) / 301(目录已存在规范化重定向) 均视为就绪
                    if (resp.code !in 200..299 && resp.code != 405 && resp.code != 301) {
                        throw IOException(friendlyHttpError(resp.code, "创建远端目录 $currentPath"))
                    }
                }
            }
        }
    }

    /** 上传备份字节流至 WebDAV 远端目录（自动建目录后 PUT） */
    suspend fun uploadBytes(
        config: WebDavConfig,
        remoteFileName: String,
        bytes: ByteArray,
        proxyUrl: String = "",
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = validateRemoteFileName(remoteFileName)
            ensureDirectory(config, config.remoteDir, proxyUrl).getOrThrow()
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .put(bytes.toRequestBody(OCTET_MEDIA_TYPE))
                .build()
            client.newCall(req).execute().use { resp ->
                checkSslDowngrade(targetUrl, resp)
                if (resp.code !in 200..299) {
                    throw IOException(friendlyHttpError(resp.code, "上传备份"))
                }
            }
            safeName
        }
    }

    /** 从 WebDAV 下载备份字节流（严格流式读取并限额防 OOM） */
    suspend fun downloadBytes(
        config: WebDavConfig,
        remoteFileName: String,
        proxyUrl: String = "",
        maxBytes: Long = BackupManager.MAX_ENCRYPTED_BYTES,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = validateRemoteFileName(remoteFileName)
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                checkSslDowngrade(targetUrl, resp)
                if (!resp.isSuccessful) {
                    throw IOException(friendlyHttpError(resp.code, "下载备份"))
                }
                val body = resp.body ?: throw IOException("下载备份失败：响应体为空")
                val declaredLen = body.contentLength()
                if (declaredLen > maxBytes) {
                    throw SecurityException("云端备份体积超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                }
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                var total = 0L
                body.byteStream().use { ins ->
                    while (true) {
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
        }
    }

    /** 列出远端目录下的备份文件（PROPFIND Depth: 1，按修改时间倒序） */
    suspend fun listBackups(config: WebDavConfig, proxyUrl: String = ""): Result<List<RemoteBackupItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                validateUrl(config.url)?.let { throw IllegalArgumentException(it) }
                val targetUrl = buildRemoteUrl(config.url, config.remoteDir).trimEnd('/') + "/"
                val client = buildClient(proxyUrl)
                val req = Request.Builder()
                    .url(targetUrl)
                    .withAuth(config)
                    .header("Depth", "1")
                    .method("PROPFIND", PROPFIND_BODY.toRequestBody(XML_MEDIA_TYPE))
                    .build()
                client.newCall(req).execute().use { resp ->
                    checkSslDowngrade(targetUrl, resp)
                    if (resp.code == 404) {
                        return@runCatching emptyList()
                    }
                    if (resp.code !in 200..299) {
                        throw IOException(friendlyHttpError(resp.code, "拉取云端备份列表"))
                    }
                    val xml = resp.body?.string().orEmpty()
                    parsePropfindResponse(xml, filterBackupsOnly = true)
                }
            }
        }

    /** 删除远端指定备份文件 */
    suspend fun deleteBackup(
        config: WebDavConfig,
        remoteFileName: String,
        proxyUrl: String = "",
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val safeName = validateRemoteFileName(remoteFileName)
            val targetUrl = buildRemoteUrl(config.url, config.remoteDir, safeName)
            val client = buildClient(proxyUrl)
            val req = Request.Builder()
                .url(targetUrl)
                .withAuth(config)
                .delete()
                .build()
            client.newCall(req).execute().use { resp ->
                checkSslDowngrade(targetUrl, resp)
                if (resp.code !in 200..299 && resp.code != 404) {
                    throw IOException(friendlyHttpError(resp.code, "删除云端备份"))
                }
            }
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

            val pathOnly = runCatching { URI(rawHref).rawPath ?: rawHref }.getOrDefault(rawHref)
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
