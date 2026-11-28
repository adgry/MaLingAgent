package cn.adgry.maling.tools

import cn.adgry.maling.MaLingApp
import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.provider.MediaClient
import cn.adgry.maling.provider.VideoStatus
import cn.adgry.maling.util.JsonArg
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** 生图与视频工具：结果保存到工作区 generated 目录，工具结果以 FILE: 行携带相对路径 */
object MediaTools {
    private const val VIDEO_TIMEOUT_MS = 10 * 60 * 1000L
    private const val POLL_WINDOW_MS = 120_000L
    internal const val MAX_TRACKED_VIDEO_TASKS = 64
    internal const val VIDEO_TASK_TTL_MS = 60L * 60L * 1000L
    internal const val MAX_REF_IMAGE_BYTES = 10L * 1024L * 1024L

    private data class FinishedVideoEntry(val paths: List<String>, val finishedAtMs: Long)

    private val submitted = ConcurrentHashMap<String, Long>()
    private val finished = ConcurrentHashMap<String, FinishedVideoEntry>()
    private val videoSeq = AtomicInteger(0)

    internal fun pruneTaskCaches(nowMs: Long = System.currentTimeMillis()) {
        val cutoff = nowMs - VIDEO_TASK_TTL_MS
        submitted.entries.removeIf { it.value < cutoff }
        finished.entries.removeIf { it.value.finishedAtMs < cutoff }

        val excessSubmitted = submitted.size - MAX_TRACKED_VIDEO_TASKS
        if (excessSubmitted > 0) {
            submitted.entries
                .sortedBy { it.value }
                .take(excessSubmitted)
                .forEach { submitted.remove(it.key, it.value) }
        }
        val excessFinished = finished.size - MAX_TRACKED_VIDEO_TASKS
        if (excessFinished > 0) {
            finished.entries
                .sortedBy { it.value.finishedAtMs }
                .take(excessFinished)
                .forEach { finished.remove(it.key, it.value) }
        }
    }

    internal fun recordSubmittedTask(id: String, nowMs: Long = System.currentTimeMillis()) {
        submitted[id] = nowMs
        pruneTaskCaches(nowMs)
    }

    internal fun recordFinishedTask(id: String, paths: List<String>, nowMs: Long = System.currentTimeMillis()) {
        finished[id] = FinishedVideoEntry(paths, nowMs)
        pruneTaskCaches(nowMs)
    }

    internal fun trackedCacheSizes(): Pair<Int, Int> = submitted.size to finished.size

    internal fun clearTaskCachesForTest() {
        submitted.clear()
        finished.clear()
    }

    /** 校验并有界读取图生视频参考图片（防路径穿越、防私有目录访问、防大文件 TOCTOU OOM） */
    internal fun readReferenceImageBase64(
        rawPath: String,
        wsRoot: File,
        appDataDir: File?,
        maxBytes: Long = MAX_REF_IMAGE_BYTES,
    ): Result<String> = runCatching {
        val resolved = BuiltinTools.validateAccessPath(rawPath, wsRoot, appDataDir, allowEmptyAsWorkspace = false)
            .getOrElse { throw IllegalArgumentException(it.message ?: "image_path 无效") }
        if (!BuiltinTools.isPathInside(resolved, wsRoot) || !resolved.isFile) {
            throw IllegalArgumentException("image_path 必须是工作区内的图片文件")
        }
        val limitLabel = if (maxBytes >= 1024L * 1024L) "${maxBytes / (1024L * 1024L)}MB" else "${maxBytes}B"
        if (resolved.length() > maxBytes) {
            throw IllegalArgumentException("参考图片超过 $limitLabel")
        }
        val out = ByteArrayOutputStream(minOf(resolved.length().coerceAtLeast(256L), 65_536L).toInt())
        val buf = ByteArray(16 * 1024)
        var total = 0L
        resolved.inputStream().use { ins ->
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n.toLong()
                if (total > maxBytes) {
                    throw IllegalArgumentException("参考图片超过 $limitLabel")
                }
                out.write(buf, 0, n)
            }
        }
        java.util.Base64.getEncoder().encodeToString(out.toByteArray())
    }

    private fun prop(type: String, desc: String): JsonObject = buildJsonObject { put("type", type); put("description", desc) }

    private fun schema(required: List<String>, props: Map<String, JsonObject>): JsonObject = buildJsonObject {
        put("type", "object")
        put("properties", buildJsonObject { props.forEach { (k, v) -> put(k, v) } })
        put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
    }

    private suspend fun pickProviderAndProxy(video: Boolean): Pair<ProviderConfig?, String> {
        val s = MaLingApp.instance.settingsRepo.settings.first()
        val c = s.providers.filter { it.enabled && (if (video) it.videoModel else it.imageModel).isNotBlank() }
        val p = c.firstOrNull { it.isDefault } ?: c.firstOrNull()
        return p to s.globalProxyUrl
    }

    private fun fileLines(paths: List<String>): String = paths.joinToString("\n") { "FILE:$it" }

    internal fun sanitizeUrlForDisplay(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = trimmed.toHttpUrlOrNull()
        if (parsed != null) {
            return parsed.newBuilder()
                .username("")
                .password("")
                .query(null)
                .fragment(null)
                .build()
                .toString()
        }
        return trimmed.substringBefore('?').substringBefore('#')
    }

    internal fun fail(p: ProviderConfig?, e: Throwable): String {
        var m = e.message ?: e.toString()
        if (p != null) {
            if (p.apiKey.isNotBlank()) m = m.replace(p.apiKey, "***")
            p.apiKeys.forEach { entry ->
                if (entry.key.isNotBlank()) m = m.replace(entry.key, "***")
            }
        }
        return "ERROR: $m"
    }

    internal fun formatVideoDownloadFailure(p: ProviderConfig?, videoUrl: String, e: Throwable): String {
        val redactedReason = fail(p, e).removePrefix("ERROR: ")
        val safeUrl = sanitizeUrlForDisplay(videoUrl)
        return "ERROR: 视频下载失败：$redactedReason；远程地址：$safeUrl"
    }

    private fun nextVideoFile(): File {
        val d = MediaStore.dir()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        var f: File
        do {
            f = File(d, "$stamp-v${videoSeq.incrementAndGet()}.mp4")
        } while (f.exists())
        check(BuiltinTools.isPathInside(f, d)) { "路径越界" }
        return f
    }

    val imageGenerate = ToolDef(
        name = "image_generate",
        description = "调用提供商配置的生图模型，根据文字描述生成图片，保存到工作区 generated 目录并返回路径。会产生 API 费用",
        parameters = schema(
            listOf("prompt"),
            mapOf(
                "prompt" to prop("string", "图片描述"),
                "size" to prop("string", "尺寸，如 1024x1024，默认 1024x1024"),
                "n" to prop("integer", "张数，1 到 4，默认 1"),
            ),
        ),
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val prompt = JsonArg.string(args, "prompt")?.takeIf { it.isNotBlank() } ?: return@ToolDef "ERROR: 缺少 prompt"
        val (p, globalProxy) = pickProviderAndProxy(false)
        if (p == null) return@ToolDef "ERROR: 当前提供商未配置生图模型，请到提供商设置中填写"
        val size = JsonArg.string(args, "size")?.takeIf { Regex("\\d{3,4}x\\d{3,4}").matches(it) } ?: "1024x1024"
        val n = (JsonArg.int(args, "n") ?: 1).coerceIn(1, 4)
        try {
            MediaClient.generateImages(p, prompt, size, n, globalProxyUrl = globalProxy).fold(
                onSuccess = { list ->
                    val paths = withContext(Dispatchers.IO) { list.map { MediaStore.rel(MediaStore.save(it, "png")) } }
                    "已生成 ${paths.size} 张图片，保存在工作区 generated 目录：\n" + fileLines(paths)
                },
                onFailure = {
                    if (it is CancellationException) throw it
                    fail(p, it)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(p, e)
        }
    }

    val videoGenerate = ToolDef(
        name = "video_generate",
        description = "提交视频生成任务并返回 task_id。生成需要数分钟，随后用 video_status 查询并取回视频。会产生 API 费用",
        parameters = schema(
            listOf("prompt"),
            mapOf(
                "prompt" to prop("string", "视频描述"),
                "image_path" to prop("string", "可选，工作区内的参考图片路径（图生视频）"),
                "duration" to prop("integer", "可选，时长（秒）"),
            ),
        ),
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val prompt = JsonArg.string(args, "prompt")?.takeIf { it.isNotBlank() } ?: return@ToolDef "ERROR: 缺少 prompt"
        val (p, globalProxy) = pickProviderAndProxy(true)
        if (p == null) return@ToolDef "ERROR: 当前提供商未配置视频模型，请到提供商设置中填写"
        val imgPath = JsonArg.string(args, "image_path")?.takeIf { it.isNotBlank() }
        try {
            val imgB64 = if (imgPath != null) {
                withContext(Dispatchers.IO) {
                    readReferenceImageBase64(imgPath, BuiltinTools.workspaceRoot(), BuiltinTools.appPrivateDataDir())
                }.getOrElse { return@ToolDef "ERROR: ${it.message}" }
            } else null
            MediaClient.submitVideo(p, prompt, imgB64, JsonArg.int(args, "duration"), globalProxyUrl = globalProxy).fold(
                onSuccess = { id ->
                    recordSubmittedTask(id)
                    "视频任务已提交，task_id=$id。请调用 video_status 查询进度，成功后会自动保存视频"
                },
                onFailure = {
                    if (it is CancellationException) throw it
                    fail(p, it)
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(p, e)
        }
    }

    val videoStatus = ToolDef(
        name = "video_status",
        description = "查询视频任务状态；任务成功时流式下载视频保存到工作区 generated 目录并返回路径。单次调用最多等待 2 分钟，未完成可稍后再调用",
        parameters = schema(listOf("task_id"), mapOf("task_id" to prop("string", "video_generate 返回的任务 ID"))),
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val id = JsonArg.string(args, "task_id")?.takeIf { it.isNotBlank() } ?: return@ToolDef "ERROR: 缺少 task_id"
        pruneTaskCaches()
        finished[id]?.let { return@ToolDef "视频已保存（task_id=$id）：\n" + fileLines(it.paths) }
        val (p, globalProxy) = pickProviderAndProxy(true)
        if (p == null) return@ToolDef "ERROR: 当前提供商未配置视频模型，请到提供商设置中填写"
        val start = submitted.getOrPut(id) { System.currentTimeMillis() }
        pruneTaskCaches()
        try {
            val deadline = System.currentTimeMillis() + POLL_WINDOW_MS
            var last = VideoStatus.PENDING
            while (true) {
                if (System.currentTimeMillis() - start > VIDEO_TIMEOUT_MS) return@ToolDef "ERROR: 视频任务超过 10 分钟仍未完成，已超时。task_id=$id，可稍后再次调用 video_status"
                val t = MediaClient.queryVideo(p, id, globalProxyUrl = globalProxy).getOrElse {
                    if (it is CancellationException) throw it
                    return@ToolDef fail(p, it)
                }
                last = t.status
                when (t.status) {
                    VideoStatus.SUCCEEDED -> {
                        val videoUrl = t.videoUrl?.takeIf { it.isNotBlank() }
                            ?: return@ToolDef "ERROR: 视频任务已完成但未返回下载地址（task_id=$id）"
                        val resolvedProxy = ProxySupport.resolveProxyUrl(p.proxyUrl, globalProxy)
                        val dest = withContext(Dispatchers.IO) { nextVideoFile() }
                        val saved = MediaClient.downloadToFile(videoUrl, dest, proxyUrl = resolvedProxy).getOrElse {
                            if (it is CancellationException) throw it
                            return@ToolDef formatVideoDownloadFailure(p, videoUrl, it)
                        }
                        val path = MediaStore.rel(saved)
                        recordFinishedTask(id, listOf(path))
                        return@ToolDef "视频已保存：\n" + fileLines(listOf(path))
                    }
                    VideoStatus.FAILED -> return@ToolDef "ERROR: 视频任务失败（task_id=$id）：${t.error ?: "未知原因"}"
                    else -> {}
                }
                if (System.currentTimeMillis() + 5000 > deadline) break
                delay(5000)
            }
            "任务仍在处理中（状态 $last，task_id=$id），请稍后再次调用 video_status"
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(p, e)
        }
    }

    val all = listOf(imageGenerate, videoGenerate, videoStatus)
}
