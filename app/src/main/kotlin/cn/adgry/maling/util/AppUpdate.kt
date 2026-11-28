package cn.adgry.maling.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import cn.adgry.maling.BuildConfig
import cn.adgry.maling.data.AppSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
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
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 应用内 GitHub Releases 更新器：版本比对、Release 解析、多源竞速分片下载、SHA-256 校验与 FileProvider 安装 */
object AppUpdate {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256LineRegex = Regex("^([0-9a-fA-F]{64})(?:\\s+.*)?$")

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

    /** 检查 GitHub 最新 Release（支持更新专属代理并自动回退全局代理） */
    suspend fun checkLatest(
        currentVersion: String = BuildConfig.VERSION_NAME,
        config: UpdateConfig = UpdateConfig(),
    ): CheckResult {
        val effectiveConfig = withGlobalProxyFallback(config)
        val client = buildClientForConfig(metadataClient, effectiveConfig).getOrElse { err ->
            return CheckResult.Error(err.message ?: "代理配置无效")
        }
        return checkLatestFromUrl(AppConfig.RELEASE_API_URL, currentVersion, client)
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
