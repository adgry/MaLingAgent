package cn.adgry.maling.util

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import cn.adgry.maling.BuildConfig
import cn.adgry.maling.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext

/** 单条下载线路的实测探速指标（供 UI 线路选择器展示延迟与吞吐徽章） */
data class SourceProbeStat(
    val sourceId: String,
    val label: String,
    val ttfbMs: Long,
    val bytesPerSec: Long,
    val ok: Boolean,
)

/** 应用内 GitHub Releases 更新器：版本比对、Release 解析、镜像容灾检查、多源竞速分片下载、SHA-256 与签名校验、FileProvider 安装 */
object AppUpdate {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256LineRegex = Regex("^([0-9a-fA-F]{64})(?:\\s+.*)?$")
    private val releaseTagPathRegex = Regex("""/releases/tag/([^/?#"'<>]+)""", RegexOption.IGNORE_CASE)
    private val releaseDownloadHrefRegex = Regex(
        """href\s*=\s*["']([^"']*?/releases/download/([^/"']+)/([^"'?#]+))["']""",
        RegexOption.IGNORE_CASE,
    )
    private val atomEntryRegex = Regex("""<entry\b[^>]*>(.*?)</entry>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val atomLinkTagRegex = Regex("""href\s*=\s*["'][^"']*?/releases/tag/([^"'/?#]+)["']""", RegexOption.IGNORE_CASE)
    private val atomContentRegex = Regex("""<content\b[^>]*>(.*?)</content>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val htmlTagRegex = Regex("""<[^>]+>""")

    private val metadataClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    // 大包下载仅限制连接与单次读取空闲超时，避免慢网速触发整包 callTimeout 中断；禁用跨协议降级重定向
    private val downloadClient = metadataClient.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .build()

    data class ReleaseInfo(
        val tagName: String,
        val apkUrl: String?,
        val apkName: String?,
        val apkSizeBytes: Long,
        val sha256Url: String?,
        val htmlUrl: String,
        val notes: String,
    )

    data class UpdateConfig(
        val proxyUrl: String = "",
        val customMirrorUrl: String = "",
        val sourceMode: String = "auto",
        val globalProxyUrl: String = "",
    )

    data class DownloadProgress(
        val percent: Int,
        val downloadedBytes: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val sourceLabel: String,
        val concurrency: Int,
        val phase: String,
        val etaSeconds: Long = -1L,
        val probeStats: List<SourceProbeStat> = emptyList(),
    )

    data class SourceOption(
        val modeKey: String,
        val label: String,
    )

    sealed interface CheckResult {
        data object UpToDate : CheckResult
        data class Available(val info: ReleaseInfo) : CheckResult
        data class Error(val message: String) : CheckResult
    }

    private data class ParsedVersion(val core: List<Int>, val pre: List<String>?)

    private data class ReleaseAsset(val name: String, val url: String, val size: Long)

    /** 从 AppSettings 构建 UpdateConfig（updateProxyUrl 优先，未设时回退 globalProxyUrl） */
    fun configFromSettings(settings: AppSettings): UpdateConfig = UpdateConfig(
        proxyUrl = ProxySupport.resolveProxyUrl(settings.updateProxyUrl, settings.globalProxyUrl),
        customMirrorUrl = settings.updateMirrorUrl,
        sourceMode = settings.updateSourceMode,
        globalProxyUrl = settings.globalProxyUrl,
    )

    /** 确保更新请求客户端始终关闭跨协议重定向（拦截 HTTPS→HTTP 降级） */
    internal fun secureClient(client: OkHttpClient): OkHttpClient =
        if (client.followSslRedirects) client.newBuilder().followSslRedirects(false).build() else client

    /** 校验并解析代理配置：支持空值（走系统默认）、http://host:port 或 socks5://host:port */
    fun validateProxyUrl(raw: String): Result<Proxy?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(null)
        val err = ProxySupport.validateProxyUrl(trimmed)
        if (err != null) {
            return Result.failure(IllegalArgumentException(err))
        }
        val proxy = ProxySupport.parseProxy(trimmed)
            ?: return Result.failure(IllegalArgumentException("代理格式无效，请使用 http://host:port 或 socks5://host:port"))
        return Result.success(proxy)
    }

    /** 校验并规范化自定义镜像前缀：仅允许 https://，空串表示未启用 */
    fun validateMirrorPrefix(raw: String): Result<String?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(null)
        if (!trimmed.startsWith("https://", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("自定义镜像必须以 https:// 开头"))
        }
        val uri = runCatching { URI(trimmed) }.getOrNull()
            ?: return Result.failure(IllegalArgumentException("自定义镜像格式无效，请输入如 https://mirror.example/"))
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty() || host.any { it.isWhitespace() } || uri.rawUserInfo != null || uri.query != null || uri.fragment != null) {
            return Result.failure(IllegalArgumentException("自定义镜像格式无效，请输入如 https://mirror.example/"))
        }
        val normalized = ("https://" + trimmed.substring("https://".length)).trimEnd('/') + "/"
        return Result.success(normalized)
    }

    /** 返回可供 UI 选择的更新下载线路列表 */
    fun availableSourceOptions(customMirrorUrl: String = ""): List<SourceOption> {
        val options = mutableListOf(
            SourceOption("auto", "自动测速竞速"),
            SourceOption("direct", "GitHub 直连"),
        )
        val customNorm = validateMirrorPrefix(customMirrorUrl).getOrNull()
        if (customNorm != null) {
            val host = runCatching { URI(customNorm).host }.getOrNull().orEmpty().ifBlank { customNorm }
            options.add(SourceOption(customNorm, "自定义镜像 ($host)"))
        }
        AppConfig.UPDATE_MIRROR_PREFIXES.forEach { prefix ->
            val norm = prefix.trimEnd('/') + "/"
            if (norm != customNorm) {
                val host = runCatching { URI(norm).host }.getOrNull().orEmpty().ifBlank { norm }
                options.add(SourceOption(norm, host))
            }
        }
        return options
    }

    internal fun buildClientForConfig(baseClient: OkHttpClient, config: UpdateConfig): Result<OkHttpClient> {
        val effectiveProxyUrl = ProxySupport.resolveProxyUrl(config.proxyUrl, config.globalProxyUrl)
        val proxy = validateProxyUrl(effectiveProxyUrl).getOrElse { return Result.failure(it) }
        val builder = baseClient.newBuilder().followSslRedirects(false)
        if (proxy != null) {
            builder.proxy(proxy)
        }
        return Result.success(builder.build())
    }

    private suspend fun resolveGlobalProxySafely(): String = runCatching {
        cn.adgry.maling.MaLingApp.instance.settingsRepo.settings.first().globalProxyUrl
    }.getOrDefault("")

    private suspend fun withGlobalProxyFallback(config: UpdateConfig): UpdateConfig {
        if (config.proxyUrl.isNotBlank() || config.globalProxyUrl.isNotBlank()) return config
        val globalProxy = resolveGlobalProxySafely()
        return if (globalProxy.isNotBlank()) config.copy(globalProxyUrl = globalProxy) else config
    }

    /** 比较远端 tag 与当前版本号（支持 v 前缀、多位数段与 SemVer 预发布段） */
    fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remote = parseVersion(remoteTag) ?: return false
        val current = parseVersion(currentVersion) ?: return false
        val maxLen = maxOf(remote.core.size, current.core.size)
        for (i in 0 until maxLen) {
            val r = remote.core.getOrElse(i) { 0 }
            val c = current.core.getOrElse(i) { 0 }
            if (r != c) return r > c
        }
        val rPre = remote.pre
        val cPre = current.pre
        if (rPre == null && cPre == null) return false
        if (rPre == null) return true
        if (cPre == null) return false
        val preLen = minOf(rPre.size, cPre.size)
        for (i in 0 until preLen) {
            val a = rPre[i]
            val b = cPre[i]
            if (a == b) continue
            val aNum = a.toLongOrNull()?.takeIf { a.all(Char::isDigit) }
            val bNum = b.toLongOrNull()?.takeIf { b.all(Char::isDigit) }
            return when {
                aNum != null && bNum != null -> aNum > bNum
                aNum != null -> false
                bNum != null -> true
                else -> a > b
            }
        }
        return rPre.size > cPre.size
    }

    /** 解析 GitHub Release JSON：优先匹配 arm64 APK 及对应 .sha256 资产，无 APK 时安全降级 */
    fun parseReleaseJson(body: String): ReleaseInfo {
        val obj = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
            ?: return ReleaseInfo("", null, null, 0L, null, "", "")
        val tagName = obj.str("tag_name").orEmpty()
        val htmlUrl = obj.str("html_url").orEmpty()
        val notes = obj.str("body").orEmpty()

        val assets = (obj["assets"] as? JsonArray)
            .orEmpty()
            .mapNotNull { el ->
                val a = el as? JsonObject ?: return@mapNotNull null
                val name = a.str("name")?.trim().orEmpty()
                val url = a.str("browser_download_url")?.trim().orEmpty()
                if (name.isEmpty() || url.isEmpty()) return@mapNotNull null
                ReleaseAsset(name = name, url = url, size = a.longVal("size").coerceAtLeast(0L))
            }

        val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val selectedApk = apkAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: apkAssets.firstOrNull()

        val shaAssets = assets.filter { it.name.endsWith(".sha256", ignoreCase = true) }
        val selectedSha = if (selectedApk != null) {
            val apkLower = selectedApk.name.lowercase(Locale.US)
            val apkBaseLower = apkLower.removeSuffix(".apk")
            shaAssets.firstOrNull { it.name.lowercase(Locale.US) == "$apkLower.sha256" }
                ?: shaAssets.firstOrNull { it.name.lowercase(Locale.US).removeSuffix(".sha256") == apkBaseLower }
        } else {
            shaAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
                ?: shaAssets.firstOrNull()
        }

        return ReleaseInfo(
            tagName = tagName,
            apkUrl = selectedApk?.url,
            apkName = selectedApk?.name,
            apkSizeBytes = selectedApk?.size ?: 0L,
            sha256Url = selectedSha?.url,
            htmlUrl = htmlUrl,
            notes = notes,
        )
    }

    /** 解析 sha256sum 输出或纯 64 位十六进制文本，返回小写摘要；非法输入返回 null */
    fun parseSha256Text(text: String): String? {
        val firstLine = text.lineSequence().map { it.trim() }.firstOrNull { it.isNotEmpty() } ?: return null
        val match = sha256LineRegex.matchEntire(firstLine) ?: return null
        return match.groupValues[1].lowercase(Locale.US)
    }

    /** 计算文件 SHA-256 并与期望十六进制摘要比对（忽略大小写） */
    fun verifySha256(file: File, expectedHex: String): Boolean {
        val expected = expectedHex.trim()
        if (!file.isFile || expected.isEmpty()) return false
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            val buf = ByteArray(1 shl 16)
            file.inputStream().use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    md.update(buf, 0, n)
                }
            }
            val actual = md.digest().joinToString("") { "%02x".format(it) }
            actual.equals(expected, ignoreCase = true)
        }.getOrDefault(false)
    }

    /** 计算字节数组 SHA-256 十六进制小写摘要 */
    internal fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    /** 校验解析出的 APK 包名与签名证书 SHA-256 集合是否与当前运行应用匹配（纯 JVM 可测） */
    internal fun verifyApkIdentity(
        archivePackageName: String?,
        archiveCertSha256s: Set<String>,
        expectedPackageName: String,
        expectedCertSha256s: Set<String>,
    ): Result<Unit> {
        if (expectedPackageName.isBlank() || expectedCertSha256s.isEmpty()) {
            return Result.failure(SecurityException("无法读取当前应用签名信息，已中止安装校验"))
        }
        val pkg = archivePackageName?.trim().orEmpty()
        if (pkg.isEmpty()) {
            return Result.failure(SecurityException("安装包已损坏或无法解析应用包信息，已删除"))
        }
        if (pkg != expectedPackageName) {
            return Result.failure(
                SecurityException("安装包应用包名不匹配（期望 $expectedPackageName，实际 $pkg），已拦截并删除"),
            )
        }
        val normArchive = archiveCertSha256s.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        val normExpected = expectedCertSha256s.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }.toSet()
        if (normArchive.isEmpty()) {
            return Result.failure(SecurityException("安装包缺少有效签名证书，已拦截并删除"))
        }
        if (normArchive.none { it in normExpected }) {
            return Result.failure(SecurityException("安装包签名证书与当前应用不一致，疑似被篡改，已拦截并删除"))
        }
        return Result.success(Unit)
    }

    /** 强制校验待安装 APK 的包名与签名证书 SHA-256 与当前运行应用一致（防缺失 .sha256 或恶意镜像替换包名/签名） */
    fun verifyApkSignature(context: Context, apkFile: File): Result<Unit> {
        if (!apkFile.isFile || apkFile.length() <= 0L) {
            return Result.failure(SecurityException("安装包文件不存在或为空，已中止安装"))
        }
        return try {
            val pm = context.packageManager
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                PackageManager.GET_SIGNING_CERTIFICATES
            } else {
                @Suppress("DEPRECATION")
                PackageManager.GET_SIGNATURES
            }
            val currentPkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, flags)
            }
            val archivePkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageArchiveInfo(apkFile.absolutePath, PackageManager.PackageInfoFlags.of(flags.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageArchiveInfo(apkFile.absolutePath, flags)
            }
            val currentCerts = extractSigningCertSha256s(currentPkgInfo)
            val archiveCerts = extractSigningCertSha256s(archivePkgInfo)
            verifyApkIdentity(
                archivePackageName = archivePkgInfo?.packageName,
                archiveCertSha256s = archiveCerts,
                expectedPackageName = context.packageName,
                expectedCertSha256s = currentCerts,
            )
        } catch (e: SecurityException) {
            Result.failure(e)
        } catch (e: Exception) {
            Result.failure(SecurityException("安装包签名校验异常：${e.message ?: "无法解析 APK 签名"}", e))
        }
    }

    private fun extractSigningCertSha256s(info: PackageInfo?): Set<String> {
        if (info == null) return emptySet()
        val certs = linkedSetOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val si = info.signingInfo
            if (si != null) {
                val list = if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
                list?.forEach { sig ->
                    runCatching { sha256Hex(sig.toByteArray()) }.getOrNull()?.let { certs.add(it) }
                }
            }
        }
        if (certs.isEmpty()) {
            @Suppress("DEPRECATION")
            info.signatures?.forEach { sig ->
                runCatching { sha256Hex(sig.toByteArray()) }.getOrNull()?.let { certs.add(it) }
            }
        }
        return certs
    }

    /** 检查 GitHub 最新 Release：优先直连 api.github.com；超时/网络错误/限流（403/429）时自动并发竞速 HTTPS 镜像容灾 */
    suspend fun checkLatest(
        currentVersion: String = BuildConfig.VERSION_NAME,
        config: UpdateConfig = UpdateConfig(),
    ): CheckResult {
        val effectiveConfig = withGlobalProxyFallback(config)
        val client = buildClientForConfig(metadataClient, effectiveConfig).getOrElse { err ->
            return CheckResult.Error(err.message ?: "代理配置无效")
        }
        val directResult = checkLatestFromUrl(AppConfig.RELEASE_API_URL, currentVersion, client)
        if (directResult !is CheckResult.Error) return directResult
        if (directResult.message.contains("暂未发布可用版本")) return directResult
        if (effectiveConfig.sourceMode.equals("direct", ignoreCase = true)) return directResult

        val mirrors = buildMetadataMirrorPrefixes(effectiveConfig)
        if (mirrors.isEmpty()) return directResult

        val fallback = checkLatestViaMirrors(
            mirrorPrefixes = mirrors,
            owner = AppConfig.GITHUB_OWNER,
            repo = AppConfig.GITHUB_REPO,
            currentVersion = currentVersion,
            client = client,
        )
        return fallback ?: directResult
    }

    internal fun buildMetadataMirrorPrefixes(config: UpdateConfig): List<String> {
        val mode = config.sourceMode.trim()
        if (mode.equals("direct", ignoreCase = true)) return emptyList()
        val ordered = LinkedHashSet<String>()
        if (mode.isNotEmpty() && !mode.equals("auto", ignoreCase = true)) {
            validateMirrorPrefix(mode).getOrNull()?.let { ordered.add(it) }
        }
        validateMirrorPrefix(config.customMirrorUrl).getOrNull()?.let { ordered.add(it) }
        AppConfig.UPDATE_MIRROR_PREFIXES.forEach { prefix ->
            validateMirrorPrefix(prefix).getOrNull()?.let { ordered.add(it) }
        }
        return ordered.toList()
    }

    /** 从 releases/latest 的最终跳转 URL、Location 头或页面 HTML 提取最新 tag */
    internal fun parseReleaseTagFromUrlOrHtml(
        finalUrl: String?,
        locationHeader: String?,
        htmlBody: String?,
    ): String? {
        fun extractFrom(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val m = releaseTagPathRegex.find(raw) ?: return null
            val decoded = runCatching { URLDecoder.decode(m.groupValues[1].trim(), "UTF-8") }.getOrDefault(m.groupValues[1].trim())
            return decoded.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains("..") }
        }
        return extractFrom(locationHeader) ?: extractFrom(finalUrl) ?: extractFrom(htmlBody)
    }

    /** 从 GitHub releases.atom XML 提取最新 Release 的 (tagName, notes) */
    internal fun parseReleasesAtomLatest(atomXml: String): Pair<String, String>? {
        val entry = atomEntryRegex.find(atomXml)?.groupValues?.get(1) ?: return null
        val tagRaw = atomLinkTagRegex.find(entry)?.groupValues?.get(1)?.trim() ?: return null
        val tag = runCatching { URLDecoder.decode(tagRaw, "UTF-8") }.getOrDefault(tagRaw)
            .takeIf { it.isNotBlank() && !it.contains('/') && !it.contains("..") }
            ?: return null
        val rawContent = atomContentRegex.find(entry)?.groupValues?.get(1).orEmpty()
        val notes = decodeHtmlEntities(rawContent).replace(htmlTagRegex, " ").replace(Regex("\\s+"), " ").trim().take(1500)
        return tag to notes
    }

    /** 从 GitHub `releases/expanded_assets/<tag>` HTML 片段解析 ARM64 APK 与对应 .sha256 标准直链 */
    internal fun parseExpandedAssetsRelease(
        html: String,
        owner: String,
        repo: String,
        tagName: String,
        notes: String = "",
    ): ReleaseInfo {
        val seenNames = LinkedHashSet<String>()
        val assets = mutableListOf<ReleaseAsset>()
        releaseDownloadHrefRegex.findAll(html).forEach { m ->
            val rawName = m.groupValues[3].trim()
            val decodedName = runCatching { URLDecoder.decode(rawName, "UTF-8") }.getOrDefault(rawName)
            if (decodedName.isNotEmpty() && !decodedName.contains('/') && seenNames.add(decodedName)) {
                val canonicalUrl = "https://github.com/$owner/$repo/releases/download/$tagName/$rawName"
                assets.add(ReleaseAsset(name = decodedName, url = canonicalUrl, size = 0L))
            }
        }
        val apkAssets = assets.filter { it.name.endsWith(".apk", ignoreCase = true) }
        val selectedApk = apkAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) }
            ?: apkAssets.firstOrNull()
        val shaAssets = assets.filter { it.name.endsWith(".sha256", ignoreCase = true) }
        val selectedSha = if (selectedApk != null) {
            val apkLower = selectedApk.name.lowercase(Locale.US)
            val apkBaseLower = apkLower.removeSuffix(".apk")
            shaAssets.firstOrNull { it.name.lowercase(Locale.US) == "$apkLower.sha256" }
                ?: shaAssets.firstOrNull { it.name.lowercase(Locale.US).removeSuffix(".sha256") == apkBaseLower }
        } else {
            shaAssets.firstOrNull { it.name.contains("arm64", ignoreCase = true) } ?: shaAssets.firstOrNull()
        }
        return ReleaseInfo(
            tagName = tagName,
            apkUrl = selectedApk?.url,
            apkName = selectedApk?.name,
            apkSizeBytes = selectedApk?.size ?: 0L,
            sha256Url = selectedSha?.url,
            htmlUrl = "https://github.com/$owner/$repo/releases/tag/$tagName",
            notes = notes,
        )
    }

    private fun decodeHtmlEntities(raw: String): String = raw
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&apos;", "'")

    internal suspend fun checkLatestViaMirrors(
        mirrorPrefixes: List<String>,
        owner: String,
        repo: String,
        currentVersion: String,
        client: OkHttpClient,
        mirrorFetcher: (suspend (mirrorPrefix: String) -> ReleaseInfo?)? = null,
    ): CheckResult? = withContext(Dispatchers.IO) {
        if (mirrorPrefixes.isEmpty()) return@withContext null
        val mirrorClient = secureClient(client).newBuilder()
            .connectTimeout(minOf(client.connectTimeoutMillis.coerceAtLeast(1000), 8_000).toLong(), TimeUnit.MILLISECONDS)
            .readTimeout(minOf(client.readTimeoutMillis.coerceAtLeast(1000), 10_000).toLong(), TimeUnit.MILLISECONDS)
            .callTimeout(15_000L, TimeUnit.MILLISECONDS)
            .followSslRedirects(false)
            .build()

        val winner = CompletableDeferred<ReleaseInfo?>()
        val tagOnlyFallback = AtomicReference<ReleaseInfo?>(null)
        val remaining = AtomicInteger(mirrorPrefixes.size)
        val info = coroutineScope {
            val jobs = mirrorPrefixes.map { rawPrefix ->
                launch {
                    val normPrefix = rawPrefix.trimEnd('/') + "/"
                    val found = if (mirrorFetcher != null) {
                        mirrorFetcher(normPrefix)
                    } else {
                        fetchReleaseViaSingleMirror(
                            mirrorPrefix = normPrefix,
                            owner = owner,
                            repo = repo,
                            currentVersion = currentVersion,
                            client = mirrorClient,
                        )
                    }
                    if (found != null && !found.apkUrl.isNullOrBlank()) {
                        winner.complete(found)
                    } else {
                        if (found != null) {
                            tagOnlyFallback.compareAndSet(null, found)
                        }
                        if (remaining.decrementAndGet() <= 0) {
                            winner.complete(tagOnlyFallback.get())
                        }
                    }
                }
            }
            val result = winner.await()
            jobs.forEach { if (it.isActive) it.cancel() }
            result
        } ?: return@withContext null

        if (isNewerVersion(info.tagName, currentVersion)) {
            CheckResult.Available(info)
        } else {
            CheckResult.UpToDate
        }
    }

    private suspend fun fetchReleaseViaSingleMirror(
        mirrorPrefix: String,
        owner: String,
        repo: String,
        currentVersion: String,
        client: OkHttpClient,
    ): ReleaseInfo? {
        if (!mirrorPrefix.startsWith("https://", ignoreCase = true)) return null
        val ua = "${AppConfig.USER_AGENT_PREFIX}/$currentVersion"
        var tag: String? = null
        var notes = ""

        // 1) 首选 releases.atom（体积小、含 tag 与发布说明、不触发 GitHub REST 限流）
        val atomUrl = "${mirrorPrefix}https://github.com/$owner/$repo/releases.atom"
        val atomParsed = try {
            AppUpdateDownloader.executeCancellable(
                client,
                Request.Builder().url(atomUrl).header("User-Agent", ua).get().build(),
            ) { resp ->
                if (!resp.isSuccessful) null
                else parseReleasesAtomLatest(resp.body?.string().orEmpty())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (atomParsed != null) {
            tag = atomParsed.first
            notes = atomParsed.second
        }

        // 2) 若 atom 不可用，回退探测 releases/latest 重定向或页面中的 /releases/tag/<tag>
        if (tag == null) {
            val latestUrl = "${mirrorPrefix}https://github.com/$owner/$repo/releases/latest"
            tag = try {
                AppUpdateDownloader.executeCancellable(
                    client,
                    Request.Builder().url(latestUrl).header("User-Agent", ua).get().build(),
                ) { resp ->
                    val bodySnippet = if (resp.isSuccessful) resp.body?.string()?.take(32_768) else null
                    parseReleaseTagFromUrlOrHtml(
                        finalUrl = resp.request.url.toString(),
                        locationHeader = resp.header("Location"),
                        htmlBody = bodySnippet,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }
        val resolvedTag = tag ?: return null

        // 3) 拉取 expanded_assets/<tag> 提取 ARM64 APK 与 .sha256 资产链接
        val assetsUrl = "${mirrorPrefix}https://github.com/$owner/$repo/releases/expanded_assets/$resolvedTag"
        val expandedHtml = try {
            AppUpdateDownloader.executeCancellable(
                client,
                Request.Builder().url(assetsUrl).header("User-Agent", ua).get().build(),
            ) { resp ->
                if (!resp.isSuccessful) "" else resp.body?.string()?.take(131_072).orEmpty()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            ""
        }
        return parseExpandedAssetsRelease(
            html = expandedHtml,
            owner = owner,
            repo = repo,
            tagName = resolvedTag,
            notes = notes,
        )
    }

    internal suspend fun checkLatestFromUrl(
        apiUrl: String,
        currentVersion: String,
        client: OkHttpClient = metadataClient,
    ): CheckResult = withContext(Dispatchers.IO) {
        try {
            val safeClient = secureClient(client)
            val req = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$currentVersion")
                .get()
                .build()
            AppUpdateDownloader.executeCancellable(safeClient, req) { resp ->
                when {
                    resp.code == 404 -> CheckResult.Error("暂未发布可用版本")
                    resp.code == 403 || resp.code == 429 ->
                        CheckResult.Error("GitHub 请求频率受限，请稍后再试或使用浏览器查看")
                    !resp.isSuccessful ->
                        CheckResult.Error("检查更新失败（HTTP ${resp.code}）")
                    else -> {
                        val body = resp.body?.string().orEmpty()
                        if (body.isBlank()) {
                            CheckResult.Error("版本信息响应为空")
                        } else {
                            val info = parseReleaseJson(body)
                            when {
                                info.tagName.isBlank() -> CheckResult.Error("解析版本信息失败")
                                isNewerVersion(info.tagName, currentVersion) -> CheckResult.Available(info)
                                else -> CheckResult.UpToDate
                            }
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: InterruptedIOException) {
            coroutineContext.ensureActive()
            CheckResult.Error("连接超时，请检查网络或使用浏览器查看")
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            CheckResult.Error("网络请求失败：${e.message ?: "请检查网络连接"}")
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            CheckResult.Error("检查更新失败：${e.message ?: "未知错误"}")
        }
    }

    /** 多源竞速 + 4 路分片断点续传下载 APK 到 cacheDir/updates/，强制 HTTPS 并校验 SHA-256 */
    suspend fun downloadApk(
        context: Context,
        info: ReleaseInfo,
        config: UpdateConfig,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): Result<File> {
        val effectiveConfig = withGlobalProxyFallback(config)
        val configuredClient = buildClientForConfig(downloadClient, effectiveConfig).getOrElse {
            return Result.failure(it)
        }
        val apkUrl = info.apkUrl?.trim().takeIf { !it.isNullOrEmpty() }
            ?: return Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        if (!apkUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(SecurityException("仅支持通过 HTTPS 下载安装包"))
        }
        val shaUrl = info.sha256Url?.trim().orEmpty()
        if (shaUrl.isNotEmpty() && !shaUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(SecurityException("仅支持通过 HTTPS 下载安装包"))
        }
        AppUpdateDownloader.buildCandidateSources(apkUrl, shaUrl.ifEmpty { null }, effectiveConfig).getOrElse {
            return Result.failure(it)
        }
        val sanitizedInfo = info.copy(apkUrl = apkUrl, sha256Url = shaUrl.ifEmpty { null })
        return downloadApkToDir(
            updatesDir = File(context.cacheDir, "updates"),
            info = sanitizedInfo,
            client = configuredClient,
            config = effectiveConfig,
            applyProxy = false,
            apkSignatureVerifier = { apkFile -> verifyApkSignature(context, apkFile) },
            onProgress = onProgress,
        )
    }

    /** 兼容旧版只订阅百分比的调用方 */
    suspend fun downloadApk(
        context: Context,
        info: ReleaseInfo,
        onProgress: suspend (Int) -> Unit,
    ): Result<File> = downloadApk(context, info, UpdateConfig()) { progress ->
        onProgress(progress.percent)
    }

    internal suspend fun downloadApkToDir(
        updatesDir: File,
        info: ReleaseInfo,
        client: OkHttpClient = downloadClient,
        userAgentVersion: String = BuildConfig.VERSION_NAME,
        config: UpdateConfig,
        applyProxy: Boolean = true,
        apkSignatureVerifier: ((File) -> Result<Unit>)? = null,
        onProgress: suspend (DownloadProgress) -> Unit,
    ): Result<File> {
        val apkUrl = info.apkUrl?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        val effectiveProxyUrl = ProxySupport.resolveProxyUrl(config.proxyUrl, config.globalProxyUrl)
        val effectiveClient = if (applyProxy && effectiveProxyUrl.isNotBlank()) {
            buildClientForConfig(client, config).getOrElse { return Result.failure(it) }
        } else {
            secureClient(client)
        }
        val candidates = AppUpdateDownloader.buildCandidateSources(apkUrl, info.sha256Url, config).getOrElse {
            return Result.failure(it)
        }
        return AppUpdateDownloader.downloadApkWithSources(
            updatesDir = updatesDir,
            info = info,
            candidateSources = candidates,
            client = effectiveClient,
            userAgentVersion = userAgentVersion,
            apkSignatureVerifier = apkSignatureVerifier,
            onProgress = onProgress,
        )
    }

    internal suspend fun downloadApkToDir(
        updatesDir: File,
        info: ReleaseInfo,
        client: OkHttpClient = downloadClient,
        userAgentVersion: String = BuildConfig.VERSION_NAME,
        onProgress: suspend (Int) -> Unit,
    ): Result<File> = downloadApkToDir(
        updatesDir = updatesDir,
        info = info,
        client = client,
        userAgentVersion = userAgentVersion,
        config = UpdateConfig(),
    ) { progress ->
        onProgress(progress.percent)
    }

    /** GitHub release 直链 + 镜像候选（镜像只接受 https 的 github.com 直链）。 */
    internal fun downloadCandidates(originalUrl: String, config: UpdateConfig = UpdateConfig()): List<String> {
        val url = originalUrl.trim()
        if (url.isEmpty()) return emptyList()
        return AppUpdateDownloader.buildCandidateSources(url, null, config)
            .getOrNull()
            ?.map { it.apkUrl }
            ?: listOf(url)
    }

    /** 通过 FileProvider 构建安全的 APK 安装 Intent */
    fun createInstallIntent(context: Context, apkFile: File): Intent {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    internal fun sanitizeApkFileName(rawName: String?, tagName: String): String {
        val rawLeaf = rawName?.trim()
            ?.substringAfterLast('/')
            ?.substringAfterLast('\\')
            .orEmpty()
        val cleaned = rawLeaf
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace("..", "_")
            .trimStart('.')
        if (cleaned.isNotBlank() && cleaned.endsWith(".apk", ignoreCase = true) && cleaned.length > 4) {
            return cleaned
        }
        val safeTag = tagName.trim()
            .replace(Regex("[^A-Za-z0-9._-]"), "_")
            .replace("..", "_")
            .trimStart('.')
            .ifBlank { "update" }
        return "MaLingAgent-$safeTag.apk"
    }

    private fun parseVersion(raw: String): ParsedVersion? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val withoutV = if (trimmed.startsWith("v", ignoreCase = true)) trimmed.substring(1) else trimmed
        val withoutBuild = withoutV.substringBefore('+')
        if (withoutBuild.isEmpty()) return null
        val dashIdx = withoutBuild.indexOf('-')
        val coreStr: String
        val preList: List<String>?
        if (dashIdx >= 0) {
            coreStr = withoutBuild.substring(0, dashIdx)
            val preStr = withoutBuild.substring(dashIdx + 1)
            if (preStr.isEmpty()) return null
            val parts = preStr.split('.')
            if (parts.any { it.isEmpty() }) return null
            preList = parts
        } else {
            coreStr = withoutBuild
            preList = null
        }
        val coreParts = coreStr.split('.')
        if (coreParts.size < 2) return null
        val nums = coreParts.map { part ->
            if (part.isEmpty() || !part.all { it.isDigit() }) return null
            part.toIntOrNull() ?: return null
        }
        return ParsedVersion(nums, preList)
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.longVal(key: String): Long =
        (this[key] as? JsonPrimitive)?.longOrNull ?: 0L
}
