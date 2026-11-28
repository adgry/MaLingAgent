package cn.adgry.maling.util

import cn.adgry.maling.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.URI
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.coroutineContext
import kotlin.math.ceil

/**
 * 多源并发探速竞速 + 4 路 HTTP Range 分片并发 + 持久化断点续传 + 低速自动熔断切源引擎。
 */
internal object AppUpdateDownloader {

    internal const val DEFAULT_CHUNK_SIZE = 4L * 1024L * 1024L          // 4 MiB
    internal const val DEFAULT_CONCURRENCY = 4
    internal const val DEFAULT_BUFFER_SIZE = 128 * 1024                  // 128 KiB
    internal const val DEFAULT_LOW_SPEED_WINDOW_MS = 10_000L             // 10 s
    internal const val DEFAULT_MIN_SPEED_BYTES_PER_SEC = 100L * 1024L    // 100 KB/s
    internal const val DEFAULT_MAX_CONSECUTIVE_CHUNK_FAILURES = 3
    internal const val DEFAULT_PROBE_TIMEOUT_MS = 5_000L
    internal const val DEFAULT_PROBE_GRACE_WINDOW_MS = 450L              // 首个有效探速后最多等待 450ms
    internal const val DEFAULT_PROBE_RANGE_BYTES = 64L * 1024L           // 64 KiB
    internal const val MAX_APK_BYTES = 512L * 1024L * 1024L              // 512 MiB 硬上限
    internal const val MIN_UNKNOWN_APK_BYTES = 1024L                     // 未知总大小时的最小合理 APK 字节数
    private const val DEFAULT_PROGRESS_INTERVAL_MS = 250L
    private const val STALE_CACHE_TTL_MS = 24L * 60L * 60_000L           // 24 hours

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val contentRangeRegex = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)
    private val chunkedTargetMutexes = ConcurrentHashMap<String, Mutex>()

    private fun targetMutexFor(destFile: File): Mutex =
        chunkedTargetMutexes.computeIfAbsent(destFile.canonicalPath) { Mutex() }

    internal data class ContentRangeInfo(
        val start: Long,
        val end: Long,
        val total: Long?,
    )

    internal data class DownloadSource(
        val id: String,
        val label: String,
        val apkUrl: String,
        val sha256Url: String? = null,
    )

    internal data class RankedSource(
        val source: DownloadSource,
        val supportsRange: Boolean,
        val totalBytes: Long,
        val ttfbMs: Long,
        val throughputBytesPerSec: Long,
        val probeSucceeded: Boolean,
        val unprobed: Boolean = false,
    ) {
        fun toProbeStat(): SourceProbeStat = SourceProbeStat(
            sourceId = source.id,
            label = source.label,
            ttfbMs = if (probeSucceeded) ttfbMs else -1L,
            bytesPerSec = if (probeSucceeded) throughputBytesPerSec else 0L,
            ok = probeSucceeded,
        )
    }

    /** 校验探速响应 Content-Type：无条件拦截镜像/CDN 返回的 HTML/纯文本/JSON/XML 错误页 */
    internal fun isRejectedProbeContentType(contentType: String?, expectedSizeBytes: Long = 0L): Boolean {
        val media = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (media.isEmpty()) return false
        return media.startsWith("text/html") ||
            media == "application/xhtml+xml" ||
            media.startsWith("text/plain") ||
            media.startsWith("application/json") ||
            media.startsWith("application/xml") ||
            media.startsWith("text/xml")
    }

    /** 校验探速得到的总字节数：不得超过 MAX_APK_BYTES；已知 apkSizeBytes 时严格一致，未知时拒绝 < 1024B 错误页 */
    internal fun validateProbeTotalBytes(probedTotal: Long, expectedSizeBytes: Long): Boolean {
        if (probedTotal > MAX_APK_BYTES) return false
        if (expectedSizeBytes > 0L) {
            if (probedTotal > 0L && probedTotal != expectedSizeBytes) return false
        } else {
            if (probedTotal in 1L until MIN_UNKNOWN_APK_BYTES) return false
        }
        return true
    }

    /** 使用 EMA 平滑速率并估算剩余下载秒数（无法计算时返回 -1L，最高钳位 24h） */
    internal fun computeSmoothedSpeedAndEta(
        previousEmaBytesPerSec: Double,
        instantBytesPerSec: Long,
        downloadedBytes: Long,
        totalBytes: Long,
        alpha: Double = 0.3,
    ): Pair<Double, Long> {
        val instant = instantBytesPerSec.coerceAtLeast(0L).toDouble()
        val nextEma = when {
            previousEmaBytesPerSec <= 0.0 -> instant
            instant <= 0.0 -> previousEmaBytesPerSec * (1.0 - alpha)
            else -> alpha * instant + (1.0 - alpha) * previousEmaBytesPerSec
        }
        if (totalBytes <= 0L) return nextEma to -1L
        val remaining = (totalBytes - downloadedBytes).coerceAtLeast(0L)
        if (remaining == 0L) return nextEma to 0L
        if (nextEma < 1.0) return nextEma to -1L
        val eta = ceil(remaining / nextEma).toLong().coerceIn(1L, 86_400L)
        return nextEma to eta
    }

    @Serializable
    internal data class ChunkMeta(
        val tagName: String,
        val apkName: String,
        val totalBytes: Long,
        val chunkSize: Long,
        val completedChunks: Set<Int> = emptySet(),
        val updatedAtMs: Long = 0L,
    )

    private class SourceFailoverException(message: String, cause: Throwable? = null) : IOException(message, cause)
    private class RangeNotSupportedException : IOException("服务端不支持 Range 分片响应")

    /** 构建候选下载源列表：受 sourceMode / customMirrorUrl 与 GitHub 镜像白名单控制 */
    internal fun buildCandidateSources(
        apkUrl: String,
        sha256Url: String?,
        config: AppUpdate.UpdateConfig,
    ): Result<List<DownloadSource>> {
        val trimmedApk = apkUrl.trim()
        if (trimmedApk.isEmpty()) {
            return Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        }
        val trimmedSha = sha256Url?.trim()?.takeIf { it.isNotEmpty() }

        val customPrefix = AppUpdate.validateMirrorPrefix(config.customMirrorUrl).getOrElse {
            return Result.failure(it)
        }

        val directSource = DownloadSource(
            id = "direct",
            label = "GitHub 直连",
            apkUrl = trimmedApk,
            sha256Url = trimmedSha,
        )

        if (!trimmedApk.startsWith("https://github.com/", ignoreCase = true)) {
            return Result.success(listOf(directSource))
        }

        fun mirrorSource(prefix: String, isCustom: Boolean): DownloadSource {
            val norm = prefix.trimEnd('/') + "/"
            val host = runCatching { URI(norm).host }.getOrNull().orEmpty().ifBlank { norm }
            val label = if (isCustom) "自定义 · $host" else host
            return DownloadSource(
                id = norm,
                label = label,
                apkUrl = norm + trimmedApk,
                sha256Url = trimmedSha?.let { sha ->
                    if (sha.startsWith("https://github.com/", ignoreCase = true)) norm + sha else sha
                },
            )
        }

        val mode = config.sourceMode.trim()
        if (mode.equals("direct", ignoreCase = true)) {
            return Result.success(listOf(directSource))
        }
        if (mode.isNotEmpty() && !mode.equals("auto", ignoreCase = true)) {
            val normMode = AppUpdate.validateMirrorPrefix(mode).getOrElse {
                return Result.failure(it)
            }
            if (normMode != null) {
                val isCustom = normMode == customPrefix
                return Result.success(listOf(mirrorSource(normMode, isCustom)))
            }
        }

        val list = mutableListOf(directSource)
        if (customPrefix != null) {
            list.add(mirrorSource(customPrefix, isCustom = true))
        }
        AppConfig.UPDATE_MIRROR_PREFIXES.forEach { prefix ->
            val norm = prefix.trimEnd('/') + "/"
            if (norm != customPrefix) {
                list.add(mirrorSource(norm, isCustom = false))
            }
        }
        return Result.success(list.distinctBy { it.apkUrl })
    }

    /** 并发探速竞速：首个有效源完成后最多等待 graceWindowMs 给其余高速镜像，随即取消挂起黑洞探测并保留未完成源作尾备 */
    internal suspend fun probeAndRankSources(
        sources: List<DownloadSource>,
        client: OkHttpClient,
        userAgentVersion: String = BuildConfig.VERSION_NAME,
        fallbackTotalBytes: Long = 0L,
        probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
        probeRangeBytes: Long = DEFAULT_PROBE_RANGE_BYTES,
        graceWindowMs: Long = DEFAULT_PROBE_GRACE_WINDOW_MS,
    ): List<RankedSource> = withContext(Dispatchers.IO) {
        if (sources.isEmpty()) return@withContext emptyList()

        val effectiveConnect = if (client.connectTimeoutMillis > 0) {
            minOf(client.connectTimeoutMillis.toLong(), probeTimeoutMs)
        } else {
            probeTimeoutMs
        }
        val effectiveRead = if (client.readTimeoutMillis > 0) {
            minOf(client.readTimeoutMillis.toLong(), probeTimeoutMs)
        } else {
            probeTimeoutMs
        }
        val baseCall = maxOf(probeTimeoutMs + 3_000L, effectiveRead + 1_000L)
        val effectiveCall = if (client.callTimeoutMillis > 0) {
            minOf(client.callTimeoutMillis.toLong(), baseCall)
        } else {
            baseCall
        }

        val probeClient = client.newBuilder()
            .connectTimeout(effectiveConnect.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .readTimeout(effectiveRead.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .writeTimeout(effectiveConnect.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .callTimeout(effectiveCall.coerceAtLeast(1L), TimeUnit.MILLISECONDS)
            .followSslRedirects(false)
            .build()

        val rangeEnd = (probeRangeBytes - 1L).coerceAtLeast(0L)
        val completedMap = ConcurrentHashMap<Int, RankedSource>()
        val finishedCount = AtomicInteger(0)
        val firstSuccess = CompletableDeferred<Unit>()
        val allDone = CompletableDeferred<Unit>()

        coroutineScope {
            val jobs = sources.mapIndexed { idx, source ->
                launch {
                    val probed = probeSingleSource(
                        source = source,
                        probeClient = probeClient,
                        userAgentVersion = userAgentVersion,
                        fallbackTotalBytes = fallbackTotalBytes,
                        rangeEnd = rangeEnd,
                        maxSampleBytes = probeRangeBytes,
                    )
                    completedMap[idx] = probed
                    if (probed.probeSucceeded) {
                        firstSuccess.complete(Unit)
                    }
                    if (finishedCount.incrementAndGet() >= sources.size) {
                        allDone.complete(Unit)
                    }
                }
            }

            select<Unit> {
                allDone.onAwait {}
                firstSuccess.onAwait {}
            }

            if (!allDone.isCompleted && graceWindowMs > 0L) {
                withTimeoutOrNull(graceWindowMs) {
                    allDone.await()
                }
            }

            jobs.forEach { if (it.isActive) it.cancel() }
        }

        val results = sources.mapIndexed { idx, source ->
            idx to (completedMap[idx] ?: unprobedRankedSource(source, fallbackTotalBytes))
        }

        if (results.none { it.second.probeSucceeded }) {
            return@withContext results.sortedBy { it.first }.map { it.second }
        }

        results.sortedWith(
            compareByDescending<Pair<Int, RankedSource>> { it.second.probeSucceeded }
                .thenByDescending { it.second.unprobed }
                .thenByDescending { it.second.throughputBytesPerSec }
                .thenBy { it.second.ttfbMs }
                .thenBy { it.first },
        ).map { it.second }
    }

    private suspend fun probeSingleSource(
        source: DownloadSource,
        probeClient: OkHttpClient,
        userAgentVersion: String,
        fallbackTotalBytes: Long,
        rangeEnd: Long,
        maxSampleBytes: Long,
    ): RankedSource {
        val req = Request.Builder()
            .url(source.apkUrl)
            .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
            .header("Range", "bytes=0-$rangeEnd")
            .header("Accept-Encoding", "identity")
            .get()
            .build()
        val startNs = System.nanoTime()
        return try {
            executeCancellable(probeClient, req) { resp ->
                val ttfbMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                if (isRejectedProbeContentType(resp.header("Content-Type"), fallbackTotalBytes)) {
                    return@executeCancellable failedRankedSource(source, fallbackTotalBytes)
                }
                when (resp.code) {
                    206 -> {
                        val cr = parseContentRange(resp.header("Content-Range"))
                        if (cr == null || cr.start != 0L) {
                            failedRankedSource(source, fallbackTotalBytes)
                        } else {
                            val parsedTotal = cr.total ?: fallbackTotalBytes
                            if (!validateProbeTotalBytes(parsedTotal, fallbackTotalBytes)) {
                                return@executeCancellable failedRankedSource(source, fallbackTotalBytes)
                            }
                            val bytesRead = readUpTo(resp, maxSampleBytes)
                            if (bytesRead <= 0L || (fallbackTotalBytes == 0L && parsedTotal <= 0L && bytesRead < MIN_UNKNOWN_APK_BYTES)) {
                                failedRankedSource(source, fallbackTotalBytes)
                            } else {
                                val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1L)
                                val throughput = ((bytesRead * 1_000_000_000.0) / elapsedNs).toLong().coerceAtLeast(1L)
                                RankedSource(
                                    source = source,
                                    supportsRange = true,
                                    totalBytes = parsedTotal,
                                    ttfbMs = ttfbMs,
                                    throughputBytesPerSec = throughput,
                                    probeSucceeded = true,
                                )
                            }
                        }
                    }

                    200 -> {
                        val bodyLen = resp.body?.contentLength()?.takeIf { it > 0L } ?: fallbackTotalBytes
                        if (!validateProbeTotalBytes(bodyLen, fallbackTotalBytes)) {
                            return@executeCancellable failedRankedSource(source, fallbackTotalBytes)
                        }
                        val bytesRead = readUpTo(resp, maxSampleBytes)
                        if (bytesRead <= 0L || (fallbackTotalBytes == 0L && bodyLen <= 0L && bytesRead < MIN_UNKNOWN_APK_BYTES)) {
                            failedRankedSource(source, fallbackTotalBytes)
                        } else {
                            val elapsedNs = (System.nanoTime() - startNs).coerceAtLeast(1L)
                            val throughput = ((bytesRead * 1_000_000_000.0) / elapsedNs).toLong().coerceAtLeast(1L)
                            RankedSource(
                                source = source,
                                supportsRange = false,
                                totalBytes = bodyLen,
                                ttfbMs = ttfbMs,
                                throughputBytesPerSec = throughput,
                                probeSucceeded = true,
                            )
                        }
                    }

                    else -> failedRankedSource(source, fallbackTotalBytes)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            coroutineContext.ensureActive()
            failedRankedSource(source, fallbackTotalBytes)
        }
    }

    private fun failedRankedSource(source: DownloadSource, fallbackTotalBytes: Long) = RankedSource(
        source = source,
        supportsRange = false,
        totalBytes = fallbackTotalBytes,
        ttfbMs = Long.MAX_VALUE,
        throughputBytesPerSec = 0L,
        probeSucceeded = false,
        unprobed = false,
    )

    private fun unprobedRankedSource(source: DownloadSource, fallbackTotalBytes: Long) = RankedSource(
        source = source,
        supportsRange = false,
        totalBytes = fallbackTotalBytes,
        ttfbMs = Long.MAX_VALUE,
        throughputBytesPerSec = 0L,
        probeSucceeded = false,
        unprobed = true,
    )

    private fun readUpTo(resp: Response, maxBytes: Long): Long {
        val stream = resp.body?.byteStream() ?: return 0L
        val buf = ByteArray(16 * 1024)
        var total = 0L
        stream.use { input ->
            while (total < maxBytes) {
                val limit = minOf(buf.size.toLong(), maxBytes - total).toInt()
                val n = input.read(buf, 0, limit)
                if (n < 0) break
                total += n
            }
        }
        return total
    }

    /** 主下载入口：多源探速竞速 -> 4 路分片断点续传（或单流平滑降级） -> SHA-256 与签名校验 -> 原子重命名 */
    internal suspend fun downloadApkWithSources(
        updatesDir: File,
        info: AppUpdate.ReleaseInfo,
        candidateSources: List<DownloadSource>,
        client: OkHttpClient,
        userAgentVersion: String = BuildConfig.VERSION_NAME,
        chunkSize: Long = DEFAULT_CHUNK_SIZE,
        concurrency: Int = DEFAULT_CONCURRENCY,
        bufferSize: Int = DEFAULT_BUFFER_SIZE,
        lowSpeedWindowMs: Long = DEFAULT_LOW_SPEED_WINDOW_MS,
        minSpeedBytesPerSec: Long = DEFAULT_MIN_SPEED_BYTES_PER_SEC,
        maxConsecutiveChunkFailures: Int = DEFAULT_MAX_CONSECUTIVE_CHUNK_FAILURES,
        probeTimeoutMs: Long = DEFAULT_PROBE_TIMEOUT_MS,
        progressIntervalMs: Long = DEFAULT_PROGRESS_INTERVAL_MS,
        nowMs: Long = System.currentTimeMillis(),
        apkSignatureVerifier: ((File) -> Result<Unit>)? = null,
        onProgress: suspend (AppUpdate.DownloadProgress) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        if (candidateSources.isEmpty()) {
            return@withContext Result.failure(IllegalStateException("当前版本未提供安装包，请使用浏览器查看 Release"))
        }
        val safeClient = AppUpdate.secureClient(client)
        if (!updatesDir.exists() && !updatesDir.mkdirs() && !updatesDir.isDirectory) {
            return@withContext Result.failure(IOException("无法创建更新缓存目录"))
        }

        val safeName = AppUpdate.sanitizeApkFileName(info.apkName, info.tagName)
        val updatesCanonical = updatesDir.canonicalFile
        val destFile = File(updatesDir, safeName)
        if (!destFile.canonicalPath.startsWith(updatesCanonical.path + File.separator)) {
            return@withContext Result.failure(SecurityException("非法更新文件名"))
        }

        val partFile = File(updatesDir, "$safeName.part")
        val metaFile = File(updatesDir, "$safeName.meta.json")
        val metaTmpFile = File(updatesDir, "$safeName.meta.json.tmp")
        val targetMutex = targetMutexFor(destFile)

        var singleTempFile: File? = null
        var completed = false
        var wroteDest = false

        try {
            cleanupStaleFiles(
                updatesDir = updatesDir,
                safeName = safeName,
                activePartName = partFile.name,
                activeMetaName = metaFile.name,
                activeMetaTmpName = metaTmpFile.name,
                nowMs = nowMs,
            )

            // 单源且已知体积小于分片阈值时跳过额外探测请求，直接进入单流下载
            val skipProbeForSmallSingleSource = candidateSources.size == 1 &&
                info.apkSizeBytes in 1L until chunkSize

            val rankedSources = if (skipProbeForSmallSingleSource) {
                listOf(
                    RankedSource(
                        source = candidateSources.first(),
                        supportsRange = false,
                        totalBytes = info.apkSizeBytes,
                        ttfbMs = 0L,
                        throughputBytesPerSec = 0L,
                        probeSucceeded = false,
                    ),
                )
            } else {
                onProgress(
                    AppUpdate.DownloadProgress(
                        percent = 0,
                        downloadedBytes = 0L,
                        totalBytes = info.apkSizeBytes,
                        speedBytesPerSec = 0L,
                        sourceLabel = candidateSources.first().label,
                        concurrency = 1,
                        phase = "测速选源中…",
                    ),
                )
                probeAndRankSources(
                    sources = candidateSources,
                    client = safeClient,
                    userAgentVersion = userAgentVersion,
                    fallbackTotalBytes = info.apkSizeBytes,
                    probeTimeoutMs = probeTimeoutMs,
                )
            }

            val probeStats = rankedSources.map { it.toProbeStat() }
            val effectiveTotalBytes = rankedSources.firstOrNull { it.supportsRange && it.totalBytes > 0L }?.totalBytes
                ?: rankedSources.firstOrNull { it.totalBytes > 0L }?.totalBytes
                ?: info.apkSizeBytes
            if (effectiveTotalBytes > MAX_APK_BYTES) {
                return@withContext Result.failure(
                    SecurityException("安装包体积异常（超过 ${MAX_APK_BYTES / (1024L * 1024L)}MB 安全上限），已拒绝下载"),
                )
            }
            val hasRangeSource = rankedSources.any { it.supportsRange }
            val useChunked = hasRangeSource && chunkSize > 0L && effectiveTotalBytes >= chunkSize

            suspend fun verifyAndCommit(
                readyPartFile: File,
                activeSourceId: String?,
                activeLabel: String,
                activeConcurrency: Int,
                usedChunkedMode: Boolean,
                holdsTargetMutex: Boolean,
            ): File {
                fun cleanupRejectedArtifact() {
                    runCatching { readyPartFile.delete() }
                    runCatching { singleTempFile?.delete() }
                    if (holdsTargetMutex && readyPartFile == partFile) {
                        runCatching { partFile.delete() }
                        runCatching { metaFile.delete() }
                        runCatching { metaTmpFile.delete() }
                    }
                }

                val shaCandidates = buildSha256Candidates(
                    officialShaUrl = info.sha256Url,
                    rankedSources = rankedSources,
                    apkSourceId = activeSourceId,
                )
                if (shaCandidates.isNotEmpty()) {
                    val finalSize = readyPartFile.length().takeIf { it > 0L } ?: effectiveTotalBytes
                    onProgress(
                        AppUpdate.DownloadProgress(
                            percent = 99,
                            downloadedBytes = finalSize,
                            totalBytes = finalSize,
                            speedBytesPerSec = 0L,
                            sourceLabel = activeLabel,
                            concurrency = activeConcurrency,
                            phase = "校验 SHA-256…",
                            etaSeconds = 0L,
                            probeStats = probeStats,
                        ),
                    )
                    val shaText = fetchSha256Text(shaCandidates, safeClient, userAgentVersion)
                    val expectedHex = AppUpdate.parseSha256Text(shaText)
                        ?: throw IllegalStateException("SHA-256 校验文件格式无效")
                    if (!AppUpdate.verifySha256(readyPartFile, expectedHex)) {
                        // 校验失败必须清理损坏文件与对应分片断点元数据（纯单流失败不动无关分片缓存）
                        cleanupRejectedArtifact()
                        throw SecurityException("安装包 SHA-256 校验失败，已删除损坏文件")
                    }
                }

                // 强制校验 APK 包名与签名证书 SHA-256（即使缺少 .sha256 或镜像篡改也能拦截）
                if (apkSignatureVerifier != null) {
                    val finalSize = readyPartFile.length().takeIf { it > 0L } ?: effectiveTotalBytes
                    onProgress(
                        AppUpdate.DownloadProgress(
                            percent = 99,
                            downloadedBytes = finalSize,
                            totalBytes = finalSize,
                            speedBytesPerSec = 0L,
                            sourceLabel = activeLabel,
                            concurrency = activeConcurrency,
                            phase = "校验安装包签名…",
                            etaSeconds = 0L,
                            probeStats = probeStats,
                        ),
                    )
                    apkSignatureVerifier.invoke(readyPartFile).getOrElse { sigErr ->
                        cleanupRejectedArtifact()
                        throw if (sigErr is SecurityException) sigErr else SecurityException(
                            sigErr.message ?: "安装包签名校验失败，已拦截并删除",
                            sigErr,
                        )
                    }
                }

                // 优先直接原子重命名（POSIX rename 原子覆盖已有目标），仅在跨文件系统或平台不支持覆盖时回退删除/复制
                if (!readyPartFile.renameTo(destFile)) {
                    if (destFile.exists()) destFile.delete()
                    if (!readyPartFile.renameTo(destFile)) {
                        wroteDest = true
                        readyPartFile.copyTo(destFile, overwrite = true)
                        readyPartFile.delete()
                    }
                }
                if (usedChunkedMode) {
                    metaFile.delete()
                    metaTmpFile.delete()
                } else if (holdsTargetMutex) {
                    partFile.delete()
                    metaFile.delete()
                    metaTmpFile.delete()
                } else if (targetMutex.tryLock()) {
                    // 若此前存在残余分片缓存但本次走单流完成了，在不干扰在途分片任务的前提下顺带清理
                    try {
                        partFile.delete()
                        metaFile.delete()
                        metaTmpFile.delete()
                    } finally {
                        targetMutex.unlock()
                    }
                }
                completed = true
                val finalBytes = destFile.length().takeIf { it > 0L } ?: effectiveTotalBytes
                onProgress(
                    AppUpdate.DownloadProgress(
                        percent = 100,
                        downloadedBytes = finalBytes,
                        totalBytes = finalBytes,
                        speedBytesPerSec = 0L,
                        sourceLabel = activeLabel,
                        concurrency = activeConcurrency,
                        phase = "下载完成",
                        etaSeconds = 0L,
                        probeStats = probeStats,
                    ),
                )
                return destFile
            }

            val committed = if (useChunked) {
                // 串行化同一目标文件的分片读写与清理，防止快速取消后立即切源重启时竞态破坏 .part / .meta.json
                targetMutex.withLock {
                    val chunkedOutcome = downloadChunkedWithFailover(
                        rankedSources = rankedSources,
                        probeStats = probeStats,
                        info = info,
                        safeName = safeName,
                        partFile = partFile,
                        metaFile = metaFile,
                        metaTmpFile = metaTmpFile,
                        totalBytes = effectiveTotalBytes,
                        client = safeClient,
                        userAgentVersion = userAgentVersion,
                        chunkSize = chunkSize,
                        concurrency = concurrency.coerceAtLeast(1),
                        bufferSize = bufferSize.coerceAtLeast(16 * 1024),
                        lowSpeedWindowMs = lowSpeedWindowMs,
                        minSpeedBytesPerSec = minSpeedBytesPerSec,
                        maxConsecutiveChunkFailures = maxConsecutiveChunkFailures.coerceAtLeast(1),
                        progressIntervalMs = progressIntervalMs,
                        nowMs = nowMs,
                        onProgress = onProgress,
                    )
                    if (chunkedOutcome.fallbackSingleSources != null) {
                        val temp = File.createTempFile("$safeName.", ".part", updatesDir)
                        singleTempFile = temp
                        val singleRes = downloadSingleStreamWithFailover(
                            rankedSources = chunkedOutcome.fallbackSingleSources,
                            probeStats = probeStats,
                            targetFile = temp,
                            fallbackSize = effectiveTotalBytes,
                            client = safeClient,
                            userAgentVersion = userAgentVersion,
                            bufferSize = bufferSize.coerceAtLeast(16 * 1024),
                            lowSpeedWindowMs = lowSpeedWindowMs,
                            minSpeedBytesPerSec = minSpeedBytesPerSec,
                            progressIntervalMs = progressIntervalMs,
                            onProgress = onProgress,
                        )
                        verifyAndCommit(
                            readyPartFile = temp,
                            activeSourceId = singleRes.id,
                            activeLabel = singleRes.label,
                            activeConcurrency = 1,
                            usedChunkedMode = false,
                            holdsTargetMutex = true,
                        )
                    } else {
                        verifyAndCommit(
                            readyPartFile = partFile,
                            activeSourceId = chunkedOutcome.sourceId,
                            activeLabel = chunkedOutcome.sourceLabel,
                            activeConcurrency = chunkedOutcome.concurrency,
                            usedChunkedMode = true,
                            holdsTargetMutex = true,
                        )
                    }
                }
            } else {
                val temp = File.createTempFile("$safeName.", ".part", updatesDir)
                singleTempFile = temp
                val singleRes = downloadSingleStreamWithFailover(
                    rankedSources = rankedSources,
                    probeStats = probeStats,
                    targetFile = temp,
                    fallbackSize = effectiveTotalBytes,
                    client = safeClient,
                    userAgentVersion = userAgentVersion,
                    bufferSize = bufferSize.coerceAtLeast(16 * 1024),
                    lowSpeedWindowMs = lowSpeedWindowMs,
                    minSpeedBytesPerSec = minSpeedBytesPerSec,
                    progressIntervalMs = progressIntervalMs,
                    onProgress = onProgress,
                )
                // 单流提交同样在 targetMutex 保护下执行，防止与前一次在途分片清理发生竞态
                targetMutex.withLock {
                    verifyAndCommit(
                        readyPartFile = temp,
                        activeSourceId = singleRes.id,
                        activeLabel = singleRes.label,
                        activeConcurrency = 1,
                        usedChunkedMode = false,
                        holdsTargetMutex = true,
                    )
                }
            }
            Result.success(committed)
        } catch (e: CancellationException) {
            throw e
        } catch (e: InterruptedIOException) {
            coroutineContext.ensureActive()
            Result.failure(IOException("安装包下载超时，请重试或使用浏览器下载", e))
        } catch (e: Exception) {
            coroutineContext.ensureActive()
            if (e.cause is InterruptedIOException) {
                Result.failure(IOException("安装包下载超时，请重试或使用浏览器下载", e))
            } else {
                Result.failure(e)
            }
        } finally {
            // 仅删除单流临时文件；分片断点文件 (<safeName>.part + .meta.json) 在取消/网络中断时保留！
            singleTempFile?.delete()
            if (!completed && wroteDest) {
                destFile.delete()
            }
        }
    }

    private data class ChunkedResult(
        val sourceId: String = "",
        val sourceLabel: String = "",
        val concurrency: Int = 1,
        val fallbackSingleSources: List<RankedSource>? = null,
    )

    private suspend fun downloadChunkedWithFailover(
        rankedSources: List<RankedSource>,
        probeStats: List<SourceProbeStat>,
        info: AppUpdate.ReleaseInfo,
        safeName: String,
        partFile: File,
        metaFile: File,
        metaTmpFile: File,
        totalBytes: Long,
        client: OkHttpClient,
        userAgentVersion: String,
        chunkSize: Long,
        concurrency: Int,
        bufferSize: Int,
        lowSpeedWindowMs: Long,
        minSpeedBytesPerSec: Long,
        maxConsecutiveChunkFailures: Int,
        progressIntervalMs: Long,
        nowMs: Long,
        onProgress: suspend (AppUpdate.DownloadProgress) -> Unit,
    ): ChunkedResult {
        if (totalBytes <= 0L || totalBytes > MAX_APK_BYTES) {
            throw SecurityException("安装包体积超出安全上限（最大 ${MAX_APK_BYTES / (1024L * 1024L)}MB），已拒绝分配空间")
        }
        val totalChunks = ((totalBytes + chunkSize - 1L) / chunkSize).toInt()
        val metaLock = Any()

        var currentMeta: ChunkMeta = loadValidMetaOrNull(
            metaFile = metaFile,
            partFile = partFile,
            tagName = info.tagName,
            safeName = safeName,
            totalBytes = totalBytes,
            chunkSize = chunkSize,
            totalChunks = totalChunks,
            nowMs = nowMs,
        ) ?: run {
            partFile.delete()
            metaFile.delete()
            metaTmpFile.delete()
            RandomAccessFile(partFile, "rw").use { it.setLength(totalBytes) }
            ChunkMeta(
                tagName = info.tagName,
                apkName = safeName,
                totalBytes = totalBytes,
                chunkSize = chunkSize,
                completedChunks = emptySet(),
                updatedAtMs = nowMs,
            ).also { persistMetaAtomic(metaFile, metaTmpFile, it) }
        }

        val completedSet = currentMeta.completedChunks.toMutableSet()
        val completedBytes = AtomicLong(completedSet.sumOf { chunkLength(it, totalBytes, chunkSize) })
        // 将宽限期提前取消而未测完的候选源追加到 Range 队尾，分片中途熔断切源时保留已完成 .part 分片进度
        val rangeSources = rankedSources.filter { it.supportsRange } +
            rankedSources.filter { !it.supportsRange && it.unprobed }
        val nonRangeSources = rankedSources.filter { !it.supportsRange && !it.unprobed }
        val singleFallbackFromRange = mutableListOf<RankedSource>()

        var lastSourceError: Throwable? = null
        var lastUsedSourceId = (rangeSources.firstOrNull() ?: rankedSources.first()).source.id
        var lastUsedLabel = (rangeSources.firstOrNull() ?: rankedSources.first()).source.label
        var lastUsedConcurrency = minOf(concurrency, totalChunks.coerceAtLeast(1))

        for ((sourceIndex, ranked) in rangeSources.withIndex()) {
            coroutineContext.ensureActive()
            val pending = synchronized(metaLock) {
                (0 until totalChunks).filter { it !in completedSet }
            }
            if (pending.isEmpty()) {
                return ChunkedResult(
                    sourceId = lastUsedSourceId,
                    sourceLabel = lastUsedLabel,
                    concurrency = lastUsedConcurrency,
                )
            }

            if (sourceIndex > 0) {
                logInfo("切换至备用下载源 ${ranked.source.label}，剩余 ${pending.size}/$totalChunks 个分片")
            }

            val hasNextFallback = sourceIndex < rangeSources.lastIndex || nonRangeSources.isNotEmpty() || singleFallbackFromRange.isNotEmpty()
            val effectiveConcurrency = minOf(concurrency, pending.size).coerceAtLeast(1)
            lastUsedSourceId = ranked.source.id
            lastUsedLabel = ranked.source.label
            lastUsedConcurrency = effectiveConcurrency

            val initDownloaded = completedBytes.get().coerceIn(0L, totalBytes)
            val initPct = ((initDownloaded * 99L) / totalBytes).toInt().coerceIn(0, 99)
            onProgress(
                AppUpdate.DownloadProgress(
                    percent = initPct,
                    downloadedBytes = initDownloaded,
                    totalBytes = totalBytes,
                    speedBytesPerSec = 0L,
                    sourceLabel = ranked.source.label,
                    concurrency = effectiveConcurrency,
                    phase = "下载中",
                    etaSeconds = -1L,
                    probeStats = probeStats,
                ),
            )

            val queueLock = Any()
            val pendingQueue = ArrayDeque(pending)
            val inFlightMap = ConcurrentHashMap<Int, AtomicLong>()
            val speedBytesCounter = AtomicLong(0L)
            val consecutiveErrors = AtomicInteger(0)
            val lastChunkError = AtomicReference<Throwable?>(null)
            val failoverReason = AtomicReference<Throwable?>(null)

            try {
                coroutineScope {
                    val scopeJob = coroutineContext.job
                    val watchdogJob = launch {
                        runSpeedWatchdogAndProgress(
                            totalBytes = totalBytes,
                            sourceLabel = ranked.source.label,
                            concurrency = effectiveConcurrency,
                            probeStats = probeStats,
                            hasNextFallback = hasNextFallback,
                            lowSpeedWindowMs = lowSpeedWindowMs,
                            minSpeedBytesPerSec = minSpeedBytesPerSec,
                            progressIntervalMs = progressIntervalMs,
                            speedBytesCounter = speedBytesCounter,
                            downloadedBytesProvider = {
                                (completedBytes.get() + inFlightMap.values.sumOf { it.get() })
                                    .coerceIn(0L, totalBytes)
                            },
                            onLowSpeed = { msg ->
                                logInfo(msg)
                                if (failoverReason.compareAndSet(null, SourceFailoverException(msg))) {
                                    scopeJob.cancel(CancellationException("source-failover"))
                                }
                            },
                            onProgress = onProgress,
                        )
                    }

                    val workerJobs = (0 until effectiveConcurrency).map {
                        launch {
                            val buf = ByteArray(bufferSize)
                            while (isActive) {
                                val chunkIdx = synchronized(queueLock) {
                                    if (pendingQueue.isEmpty()) null else pendingQueue.removeFirst()
                                } ?: break

                                val chunkStart = chunkIdx.toLong() * chunkSize
                                val chunkEnd = minOf((chunkIdx.toLong() + 1L) * chunkSize - 1L, totalBytes - 1L)
                                val expectedLen = chunkEnd - chunkStart + 1L
                                val inFlightCounter = AtomicLong(0L)
                                inFlightMap[chunkIdx] = inFlightCounter

                                try {
                                    val req = Request.Builder()
                                        .url(ranked.source.apkUrl)
                                        .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
                                        .header("Range", "bytes=$chunkStart-$chunkEnd")
                                        .header("Accept-Encoding", "identity")
                                        .get()
                                        .build()

                                    executeCancellable(client, req) { resp ->
                                        if (resp.code == 200) {
                                            throw RangeNotSupportedException()
                                        }
                                        if (resp.code != 206) {
                                            throw IOException("分片 $chunkIdx 下载失败（HTTP ${resp.code}）")
                                        }
                                        val crHeader = resp.header("Content-Range")
                                        val cr = parseContentRange(crHeader)
                                            ?: throw IOException("分片 $chunkIdx 缺少或无效的 Content-Range：$crHeader")
                                        if (cr.start != chunkStart) {
                                            throw IOException("服务端 Content-Range 起始偏移不匹配：${cr.start} != $chunkStart")
                                        }
                                        if (cr.total != null && cr.total != totalBytes) {
                                            throw IOException("服务端 Content-Range 总大小不匹配：${cr.total} != $totalBytes")
                                        }
                                        val body = resp.body ?: throw IOException("分片 $chunkIdx 响应体为空")
                                        RandomAccessFile(partFile, "rw").use { raf ->
                                            raf.seek(chunkStart)
                                            var written = 0L
                                            body.byteStream().use { input ->
                                                while (written < expectedLen) {
                                                    coroutineContext.ensureActive()
                                                    val maxRead = minOf(buf.size.toLong(), expectedLen - written).toInt()
                                                    val n = input.read(buf, 0, maxRead)
                                                    if (n < 0) break
                                                    raf.write(buf, 0, n)
                                                    written += n
                                                    inFlightCounter.addAndGet(n.toLong())
                                                    speedBytesCounter.addAndGet(n.toLong())
                                                }
                                            }
                                            if (written != expectedLen) {
                                                throw IOException("分片 $chunkIdx 数据不完整 ($written/$expectedLen)")
                                            }
                                        }
                                    }

                                    coroutineContext.ensureActive()
                                    synchronized(metaLock) {
                                        if (chunkIdx !in completedSet) {
                                            val updated = currentMeta.copy(
                                                completedChunks = completedSet + chunkIdx,
                                                updatedAtMs = System.currentTimeMillis(),
                                            )
                                            persistMetaAtomic(metaFile, metaTmpFile, updated)
                                            currentMeta = updated
                                            inFlightCounter.set(0L)
                                            inFlightMap.remove(chunkIdx)
                                            completedSet.add(chunkIdx)
                                            completedBytes.addAndGet(expectedLen)
                                        } else {
                                            inFlightCounter.set(0L)
                                            inFlightMap.remove(chunkIdx)
                                        }
                                    }
                                    consecutiveErrors.set(0)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: RangeNotSupportedException) {
                                    throw e
                                } catch (e: Exception) {
                                    coroutineContext.ensureActive()
                                    lastChunkError.set(e)
                                    synchronized(queueLock) {
                                        pendingQueue.addLast(chunkIdx)
                                    }
                                    val errs = consecutiveErrors.incrementAndGet()
                                    if (errs >= maxConsecutiveChunkFailures) {
                                        if (hasNextFallback) {
                                            val msg = "线路 ${ranked.source.label} 连续 $errs 次分片失败，切换备用源"
                                            logInfo(msg)
                                            if (failoverReason.compareAndSet(null, SourceFailoverException(msg, e))) {
                                                scopeJob.cancel(CancellationException("source-failover"))
                                            }
                                            break
                                        } else {
                                            throw e
                                        }
                                    }
                                } finally {
                                    inFlightMap.remove(chunkIdx)
                                }
                            }
                        }
                    }

                    workerJobs.joinAll()
                    watchdogJob.cancel()
                }

                val allDone = synchronized(metaLock) { completedSet.size == totalChunks }
                if (allDone) {
                    return ChunkedResult(
                        sourceId = ranked.source.id,
                        sourceLabel = ranked.source.label,
                        concurrency = effectiveConcurrency,
                    )
                }
            } catch (ce: CancellationException) {
                coroutineContext.ensureActive()
                val reason = failoverReason.get()
                if (reason != null) {
                    lastSourceError = reason
                    continue
                }
                throw ce
            } catch (rns: RangeNotSupportedException) {
                logInfo("源 ${ranked.source.label} 返回 200 非分片响应，保留已完成分片并尝试下一支持 Range 的源")
                singleFallbackFromRange.add(ranked)
                lastSourceError = rns
                continue
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                val err = lastChunkError.get() ?: e
                lastSourceError = err
                if (hasNextFallback) {
                    continue
                }
                throw err
            }
        }

        val fallbackSingle = (nonRangeSources + singleFallbackFromRange).distinctBy { it.source.apkUrl }
        if (fallbackSingle.isNotEmpty()) {
            logInfo("可用分片源已耗尽，平滑降级为单流下载（候选 ${fallbackSingle.size} 个）")
            return ChunkedResult(fallbackSingleSources = fallbackSingle)
        }

        throw lastSourceError ?: IOException("安装包分片下载失败")
    }

    private suspend fun downloadSingleStreamWithFailover(
        rankedSources: List<RankedSource>,
        probeStats: List<SourceProbeStat>,
        targetFile: File,
        fallbackSize: Long,
        client: OkHttpClient,
        userAgentVersion: String,
        bufferSize: Int,
        lowSpeedWindowMs: Long,
        minSpeedBytesPerSec: Long,
        progressIntervalMs: Long,
        onProgress: suspend (AppUpdate.DownloadProgress) -> Unit,
    ): DownloadSource {
        var lastError: Throwable? = null
        for ((index, ranked) in rankedSources.withIndex()) {
            coroutineContext.ensureActive()
            if (index > 0) {
                logInfo("单流下载切换备用源 ${ranked.source.label}")
            }
            val hasNextFallback = index < rankedSources.lastIndex
            val totalExpected = ranked.totalBytes.takeIf { it > 0L } ?: fallbackSize
            val speedBytesCounter = AtomicLong(0L)
            val downloadedBytes = AtomicLong(0L)
            val knownTotal = AtomicLong(totalExpected)
            val failoverReason = AtomicReference<Throwable?>(null)

            onProgress(
                AppUpdate.DownloadProgress(
                    percent = 0,
                    downloadedBytes = 0L,
                    totalBytes = totalExpected,
                    speedBytesPerSec = 0L,
                    sourceLabel = ranked.source.label,
                    concurrency = 1,
                    phase = "下载中",
                    etaSeconds = -1L,
                    probeStats = probeStats,
                ),
            )

            try {
                coroutineScope {
                    val scopeJob = coroutineContext.job
                    val watchdogJob = launch {
                        runSpeedWatchdogAndProgress(
                            totalBytes = knownTotal.get(),
                            totalBytesProvider = { knownTotal.get() },
                            sourceLabel = ranked.source.label,
                            concurrency = 1,
                            probeStats = probeStats,
                            hasNextFallback = hasNextFallback,
                            lowSpeedWindowMs = lowSpeedWindowMs,
                            minSpeedBytesPerSec = minSpeedBytesPerSec,
                            progressIntervalMs = progressIntervalMs,
                            speedBytesCounter = speedBytesCounter,
                            downloadedBytesProvider = { downloadedBytes.get() },
                            onLowSpeed = { msg ->
                                logInfo(msg)
                                if (failoverReason.compareAndSet(null, SourceFailoverException(msg))) {
                                    scopeJob.cancel(CancellationException("source-failover"))
                                }
                            },
                            onProgress = onProgress,
                        )
                    }

                    try {
                        val req = Request.Builder()
                            .url(ranked.source.apkUrl)
                            .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
                            .header("Accept-Encoding", "identity")
                            .get()
                            .build()
                        executeCancellable(client, req) { resp ->
                            if (!resp.isSuccessful) {
                                throw IOException("安装包下载失败（HTTP ${resp.code}）")
                            }
                            if (isRejectedProbeContentType(resp.header("Content-Type"), totalExpected)) {
                                throw IOException("下载源返回了异常网页而非安装包，尝试备用源")
                            }
                            val body = resp.body ?: throw IOException("安装包响应为空")
                            val contentLen = body.contentLength().takeIf { it > 0L } ?: totalExpected
                            if (contentLen > MAX_APK_BYTES) {
                                throw SecurityException("安装包体积超过 ${MAX_APK_BYTES / (1024L * 1024L)}MB 安全上限，已中止下载")
                            }
                            if (contentLen > 0L) knownTotal.set(contentLen)
                            body.byteStream().use { input ->
                                targetFile.outputStream().buffered(bufferSize).use { output ->
                                    val buf = ByteArray(bufferSize)
                                    while (true) {
                                        coroutineContext.ensureActive()
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        val nextTotal = downloadedBytes.addAndGet(n.toLong())
                                        if (nextTotal > MAX_APK_BYTES) {
                                            throw SecurityException("安装包体积超过 ${MAX_APK_BYTES / (1024L * 1024L)}MB 安全上限，已中止下载")
                                        }
                                        output.write(buf, 0, n)
                                        speedBytesCounter.addAndGet(n.toLong())
                                    }
                                }
                            }
                        }
                    } finally {
                        watchdogJob.cancel()
                    }
                }
                return ranked.source
            } catch (ce: CancellationException) {
                coroutineContext.ensureActive()
                val reason = failoverReason.get()
                if (reason != null) {
                    lastError = reason
                    targetFile.delete()
                    continue
                }
                throw ce
            } catch (se: SecurityException) {
                targetFile.delete()
                throw se
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                lastError = e
                targetFile.delete()
                if (!hasNextFallback) {
                    throw e
                }
            }
        }
        throw lastError ?: IOException("安装包下载失败")
    }

    private suspend fun runSpeedWatchdogAndProgress(
        totalBytes: Long,
        totalBytesProvider: () -> Long = { totalBytes },
        sourceLabel: String,
        concurrency: Int,
        probeStats: List<SourceProbeStat> = emptyList(),
        hasNextFallback: Boolean,
        lowSpeedWindowMs: Long,
        minSpeedBytesPerSec: Long,
        progressIntervalMs: Long,
        speedBytesCounter: AtomicLong,
        downloadedBytesProvider: () -> Long,
        onLowSpeed: (String) -> Unit,
        onProgress: suspend (AppUpdate.DownloadProgress) -> Unit,
    ) {
        val startMs = monotonicMs()
        val samples = ArrayDeque<Pair<Long, Long>>().apply { addLast(startMs to 0L) }
        val uiWindowMs = minOf(2_000L, lowSpeedWindowMs).coerceAtLeast(300L)
        val maxKeepWindowMs = maxOf(lowSpeedWindowMs, uiWindowMs)
        val tickMs = (lowSpeedWindowMs / 6L).coerceIn(50L, progressIntervalMs.coerceAtLeast(50L))
        var lastReportMs = startMs
        var lastReportedPct = -1
        var maxDownloadedBytes = 0L
        var emaSpeed = 0.0

        while (coroutineContext.isActive) {
            delay(tickMs)
            val now = monotonicMs()
            val bytes = speedBytesCounter.get()
            samples.addLast(now to bytes)
            while (samples.size >= 2 && samples.elementAt(1).first <= now - maxKeepWindowMs) {
                samples.removeFirst()
            }

            fun speedOver(windowMs: Long): Long {
                val cutoff = now - windowMs
                var ref = samples.first()
                for (s in samples) {
                    if (s.first <= cutoff) {
                        ref = s
                    } else {
                        break
                    }
                }
                val dt = (now - ref.first).coerceAtLeast(1L)
                val db = (bytes - ref.second).coerceAtLeast(0L)
                return (db * 1000L) / dt
            }

            if (hasNextFallback && (now - startMs) >= lowSpeedWindowMs) {
                val breakerSpeed = speedOver(lowSpeedWindowMs)
                if (breakerSpeed < minSpeedBytesPerSec) {
                    onLowSpeed(
                        "线路 $sourceLabel 速度过慢（${breakerSpeed / 1024} KB/s < ${minSpeedBytesPerSec / 1024} KB/s），切换备用源",
                    )
                    break
                }
            }

            val currentTotal = totalBytesProvider()
            val rawDl = downloadedBytesProvider().let { if (currentTotal > 0L) it.coerceIn(0L, currentTotal) else it }
            val dl = maxOf(maxDownloadedBytes, rawDl).also { maxDownloadedBytes = it }
            val pct = if (currentTotal > 0L) ((dl * 99L) / currentTotal).toInt().coerceIn(0, 99) else 0
            if ((now - lastReportMs) >= progressIntervalMs || pct != lastReportedPct) {
                lastReportMs = now
                lastReportedPct = pct
                val instantSpeed = speedOver(uiWindowMs)
                val (nextEma, etaSec) = computeSmoothedSpeedAndEta(
                    previousEmaBytesPerSec = emaSpeed,
                    instantBytesPerSec = instantSpeed,
                    downloadedBytes = dl,
                    totalBytes = currentTotal,
                )
                emaSpeed = nextEma
                onProgress(
                    AppUpdate.DownloadProgress(
                        percent = pct,
                        downloadedBytes = dl,
                        totalBytes = currentTotal,
                        speedBytesPerSec = emaSpeed.toLong().coerceAtLeast(0L),
                        sourceLabel = sourceLabel,
                        concurrency = concurrency,
                        phase = "下载中",
                        etaSeconds = etaSec,
                        probeStats = probeStats,
                    ),
                )
            }
        }
    }

    /**
     * P0-10：构建独立于 APK 下载镜像的 SHA-256 校验候选顺序：
     * 1) 优先官方 GitHub 直链（独立权威源）
     * 2) 其次尝试与 APK 下载源不同的其他镜像
     * 3) 最后才回退到当前 APK 下载源自身提供的 .sha256
     */
    internal fun buildSha256Candidates(
        officialShaUrl: String?,
        rankedSources: List<RankedSource>,
        apkSourceId: String? = null,
    ): List<String> {
        val ordered = LinkedHashSet<String>()
        val official = officialShaUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (official != null) {
            ordered.add(official)
        }
        rankedSources
            .filter { apkSourceId == null || it.source.id != apkSourceId }
            .mapNotNull { it.source.sha256Url?.trim()?.takeIf(String::isNotEmpty) }
            .forEach { ordered.add(it) }
        if (apkSourceId != null) {
            rankedSources
                .filter { it.source.id == apkSourceId }
                .mapNotNull { it.source.sha256Url?.trim()?.takeIf(String::isNotEmpty) }
                .forEach { ordered.add(it) }
        }
        return ordered.toList()
    }

    private suspend fun fetchSha256Text(
        candidates: List<String>,
        client: OkHttpClient,
        userAgentVersion: String,
    ): String {
        var lastError: Throwable? = null
        for (url in candidates) {
            try {
                return executeCancellable(
                    client,
                    Request.Builder()
                        .url(url)
                        .header("User-Agent", "${AppConfig.USER_AGENT_PREFIX}/$userAgentVersion")
                        .get()
                        .build(),
                ) { resp ->
                    if (!resp.isSuccessful) {
                        throw IOException("校验文件下载失败（HTTP ${resp.code}）")
                    }
                    resp.body?.string().orEmpty()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                coroutineContext.ensureActive()
                lastError = e
            }
        }
        throw lastError ?: IOException("校验文件下载失败")
    }

    private fun loadValidMetaOrNull(
        metaFile: File,
        partFile: File,
        tagName: String,
        safeName: String,
        totalBytes: Long,
        chunkSize: Long,
        totalChunks: Int,
        nowMs: Long,
    ): ChunkMeta? {
        if (!partFile.isFile || !metaFile.isFile) return null
        if (partFile.length() != totalBytes) return null
        val parsed = runCatching {
            json.decodeFromString(ChunkMeta.serializer(), metaFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return null

        if (parsed.tagName != tagName ||
            parsed.apkName != safeName ||
            parsed.totalBytes != totalBytes ||
            parsed.chunkSize != chunkSize
        ) {
            return null
        }
        val effectiveUpdatedAtMs = if (parsed.updatedAtMs > 0L) parsed.updatedAtMs else metaFile.lastModified()
        if (effectiveUpdatedAtMs <= 0L || (nowMs - effectiveUpdatedAtMs) > STALE_CACHE_TTL_MS) {
            return null
        }
        val validCompleted = parsed.completedChunks.filter { it in 0 until totalChunks }.toSet()
        return parsed.copy(completedChunks = validCompleted)
    }

    private fun persistMetaAtomic(
        metaFile: File,
        metaTmpFile: File,
        meta: ChunkMeta,
    ) {
        val payload = json.encodeToString(ChunkMeta.serializer(), meta)
        metaTmpFile.writeText(payload, Charsets.UTF_8)
        if (!metaTmpFile.renameTo(metaFile)) {
            metaFile.writeText(payload, Charsets.UTF_8)
            metaTmpFile.delete()
        }
    }

    private fun cleanupStaleFiles(
        updatesDir: File,
        safeName: String,
        activePartName: String,
        activeMetaName: String,
        activeMetaTmpName: String,
        nowMs: Long,
    ) {
        val staleCutoffMs = nowMs - STALE_CACHE_TTL_MS
        updatesDir.listFiles()?.forEach { old ->
            if (!old.isFile) return@forEach
            val name = old.name
            if (name == safeName || name == activePartName || name == activeMetaName || name == activeMetaTmpName) {
                return@forEach
            }
            val isOtherApk = name.endsWith(".apk", ignoreCase = true)
            val isOtherStalePartOrMeta = (
                name.endsWith(".part", ignoreCase = true) ||
                    name.endsWith(".meta.json", ignoreCase = true) ||
                    name.endsWith(".meta.json.tmp", ignoreCase = true)
                ) && old.lastModified() < staleCutoffMs
            if (isOtherApk || isOtherStalePartOrMeta) {
                old.delete()
            }
        }
    }

    private fun chunkLength(chunkIdx: Int, totalBytes: Long, chunkSize: Long): Long {
        val start = chunkIdx.toLong() * chunkSize
        val end = minOf((chunkIdx.toLong() + 1L) * chunkSize - 1L, totalBytes - 1L)
        return (end - start + 1L).coerceAtLeast(0L)
    }

    internal fun parseContentRange(header: String?): ContentRangeInfo? {
        if (header.isNullOrBlank()) return null
        val match = contentRangeRegex.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        if (start > end) return null
        val rawTotal = match.groupValues[3]
        val total = if (rawTotal == "*") {
            null
        } else {
            rawTotal.toLongOrNull()?.takeIf { it > 0L } ?: return null
        }
        if (total != null && end >= total) return null
        return ContentRangeInfo(start = start, end = end, total = total)
    }

    private fun monotonicMs(): Long = System.nanoTime() / 1_000_000L

    private fun logInfo(msg: String) {
        runCatching { DebugLog.i("Update", msg) }
    }

    /** 绑定协程取消到 OkHttp Call.cancel()，确保阻塞读取即时中断 */
    internal suspend fun <T> executeCancellable(
        client: OkHttpClient,
        req: Request,
        block: suspend (Response) -> T,
    ): T {
        val call = client.newCall(req)
        val finished = AtomicBoolean(false)
        return coroutineScope {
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
                call.execute().use { resp ->
                    if (resp.isRedirect && resp.request.isHttps) {
                        val loc = resp.header("Location")?.trim().orEmpty()
                        if (loc.startsWith("http://", ignoreCase = true)) {
                            throw SecurityException("已拦截不安全的 HTTPS→HTTP 降级重定向")
                        }
                    }
                    block(resp)
                }
            } finally {
                finished.set(true)
                cancelWatcher.cancel()
            }
        }
    }
}
