package cn.adgry.maling.util

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import cn.adgry.maling.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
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
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** 应用内 GitHub Releases 更新器：版本比对、Release 解析、流式下载、SHA-256 校验与 FileProvider 安装 */
object AppUpdate {
    private val json = Json { ignoreUnknownKeys = true }
    private val sha256LineRegex = Regex("^([0-9a-fA-F]{64})(?:\\s+.*)?$")

    private val metadataClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    // 大包下载仅限制连接与单次读取空闲超时，避免慢网速触发整包 callTimeout 中断
    private val downloadClient = metadataClient.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS)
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

    sealed interface CheckResult {
        data object UpToDate : CheckResult
        data class Available(val info: ReleaseInfo) : CheckResult
        data class Error(val message: String) : CheckResult
    }

    private data class ParsedVersion(val core: List<Int>, val pre: List<String>?)

    private data class ReleaseAsset(val name: String, val url: String, val size: Long)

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

    /** 检查 GitHub 最新 Release */
    suspend fun checkLatest(currentVersion: String = BuildConfig.VERSION_NAME): CheckResult =
        checkLatestFromUrl(AppConfig.RELEASE_API_URL, currentVersion)

    internal suspend fun checkLatestFromUrl(
        apiUrl: String,
        currentVersion: String,
        client: OkHttpClient = metadataClient,
    ): CheckResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder()
                .url(apiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$currentVersion")
                .get()
                .build()
            executeCancellable(client, req) { resp ->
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

    /** 流式下载 APK 到 cacheDir/updates/，强制 HTTPS 并校验 SHA-256 */
    suspend fun downloadApk(
        context: Context,
        info: ReleaseInfo,
        onProgress: suspend (Int) -> Unit,
    ): Result<File> {
        val apkUrl = info.apkUrl?.trim().takeIf { !it.isNullOrEmpty() }
            ?: return Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        if (!apkUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(SecurityException("仅支持通过 HTTPS 下载安装包"))
        }
        val shaUrl = info.sha256Url?.trim().orEmpty()
        if (shaUrl.isNotEmpty() && !shaUrl.startsWith("https://", ignoreCase = true)) {
            return Result.failure(SecurityException("仅支持通过 HTTPS 下载安装包"))
        }
        val sanitizedInfo = info.copy(apkUrl = apkUrl, sha256Url = shaUrl.ifEmpty { null })
        return downloadApkToDir(File(context.cacheDir, "updates"), sanitizedInfo, onProgress = onProgress)
    }

    internal suspend fun downloadApkToDir(
        updatesDir: File,
        info: ReleaseInfo,
        client: OkHttpClient = downloadClient,
        userAgentVersion: String = BuildConfig.VERSION_NAME,
        onProgress: suspend (Int) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        val apkUrl = info.apkUrl?.takeIf { it.isNotBlank() }
            ?: return@withContext Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        if (!updatesDir.exists() && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
            return@withContext Result.failure(IOException("无法创建更新缓存目录"))
        }

        val safeName = sanitizeApkFileName(info.apkName, info.tagName)
        val updatesCanonical = updatesDir.canonicalFile
        val destFile = File(updatesDir, safeName)
        if (!destFile.canonicalPath.startsWith(updatesCanonical.path + File.separator)) {
            return@withContext Result.failure(SecurityException("非法更新文件名"))
        }
        val tempFile = File.createTempFile("$safeName.", ".part", updatesDir)

        var completed = false
        var wroteDest = false
        try {
            val staleCutoffMs = System.currentTimeMillis() - 10 * 60_000L
            updatesDir.listFiles()?.forEach { old ->
                if (!old.isFile || old == tempFile) return@forEach
                val isStaleApk = old.name.endsWith(".apk", ignoreCase = true)
                val isStalePart = old.name.endsWith(".part", ignoreCase = true) && old.lastModified() < staleCutoffMs
                if (isStaleApk || isStalePart) {
                    old.delete()
                }
            }

            val apkCandidates = downloadCandidates(apkUrl)
            var lastApkError: Throwable? = null
            var apkDownloaded = false
            for ((index, candidate) in apkCandidates.withIndex()) {
                try {
                    if (index > 0) {
                        cn.adgry.maling.util.DebugLog.i("Update", "APK 主源失败，切换镜像 ${candidate.take(90)}")
                    }
                    downloadToFile(client, candidate, tempFile, info.apkSizeBytes, userAgentVersion, onProgress)
                    apkDownloaded = true
                    break
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    lastApkError = e
                    tempFile.delete()
                }
            }
            if (!apkDownloaded) {
                throw lastApkError ?: IOException("安装包下载失败")
            }

            val shaUrl = info.sha256Url?.takeIf { it.isNotBlank() }
            if (shaUrl != null) {
                var shaText: String? = null
                var lastShaError: Throwable? = null
                for (candidate in downloadCandidates(shaUrl)) {
                    try {
                        shaText = executeCancellable(client, Request.Builder()
                            .url(candidate)
                            .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
                            .get()
                            .build()) { shaResp ->
                            if (!shaResp.isSuccessful) {
                                throw IOException("校验文件下载失败（HTTP ${shaResp.code}）")
                            }
                            shaResp.body?.string().orEmpty()
                        }
                        break
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        lastShaError = e
                    }
                }
                if (shaText == null) {
                    throw lastShaError ?: IOException("校验文件下载失败")
                }
                val expectedHex = parseSha256Text(shaText)
                    ?: throw IllegalStateException("SHA-256 校验文件格式无效")
                if (!verifySha256(tempFile, expectedHex)) {
                    throw SecurityException("安装包 SHA-256 校验失败，已删除损坏文件")
                }
            }

            if (destFile.exists()) destFile.delete()
            if (!tempFile.renameTo(destFile)) {
                wroteDest = true
                tempFile.copyTo(destFile, overwrite = true)
                tempFile.delete()
            }
            completed = true
            onProgress(100)
            Result.success(destFile)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedIOException) {
            coroutineContext.ensureActive()
            Result.failure(IOException("安装包下载超时，请重试或使用浏览器下载", e))
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            Result.failure(e)
        } finally {
            tempFile.delete()
            if (!completed && wroteDest) {
                destFile.delete()
            }
        }
    }

    private suspend fun downloadToFile(
        client: OkHttpClient,
        url: String,
        target: File,
        fallbackSize: Long,
        userAgentVersion: String,
        onProgress: suspend (Int) -> Unit,
    ) {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
            .get()
            .build()
        onProgress(0)
        var lastReported = 0
        executeCancellable(client, req) { resp ->
            if (!resp.isSuccessful) {
                throw IOException("安装包下载失败（HTTP ${resp.code}）")
            }
            val body = resp.body ?: throw IOException("安装包响应为空")
            val totalBytes = body.contentLength().takeIf { it > 0L } ?: fallbackSize
            body.byteStream().use { input ->
                target.outputStream().buffered().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var downloaded = 0L
                    while (true) {
                        coroutineContext.ensureActive()
                        val read = input.read(buf)
                        if (read < 0) break
                        output.write(buf, 0, read)
                        downloaded += read
                        if (totalBytes > 0L) {
                            val pct = ((downloaded * 99L) / totalBytes).toInt().coerceIn(0, 99)
                            if (pct != lastReported) {
                                lastReported = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
            }
        }
    }

    /** GitHub release 直链 + 镜像候选（镜像只接受 https 的 github.com 直链）。 */
    internal fun downloadCandidates(originalUrl: String): List<String> {
        val url = originalUrl.trim()
        if (url.isEmpty()) return emptyList()
        val list = mutableListOf(url)
        if (url.startsWith("https://github.com/", ignoreCase = true)) {
            AppConfig.UPDATE_MIRROR_PREFIXES.forEach { prefix ->
                val candidate = prefix.trimEnd('/') + "/" + url
                if (candidate.startsWith("https://", ignoreCase = true) && candidate !in list) list.add(candidate)
            }
        }
        return list
    }

    private suspend fun <T> executeCancellable(
        client: OkHttpClient,
        req: Request,
        block: suspend (okhttp3.Response) -> T,
    ): T {
        val call = client.newCall(req)
        val finished = AtomicBoolean(false)
        return coroutineScope {
            // 1-arg Job.invokeOnCompletion only fires after final completion (when blocked I/O has already returned);
            // awaiting cancellation on Unconfined fires call.cancel() immediately when the coroutine is cancelled.
            val cancelWatcher = launch(Dispatchers.Unconfined) {
                try {
                    awaitCancellation()
                } finally {
                    if (!finished.get()) {
                        runCatching { call.cancel() }
                    }
                }
            }
            try {
                coroutineContext.ensureActive()
                call.execute().use { resp -> block(resp) }
            } finally {
                finished.set(true)
                cancelWatcher.cancel()
            }
        }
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
