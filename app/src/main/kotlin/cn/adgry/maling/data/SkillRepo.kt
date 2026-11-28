package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.provider.await
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream
import kotlin.coroutines.coroutineContext

/**
 * 技能库：agentskills.io 标准（SKILL.md = frontmatter(name/description) + markdown 正文）
 * 安装来源：本地文件 / URL / 内置示例
 * 注入方式：description 常驻系统提示词，正文按需由 AI 调 skill_read 读取（渐进披露）
 */
class SkillRepo private constructor(
    private val rootProvider: () -> File,
) {
    constructor(context: Context) : this({ File(context.filesDir, "skills").apply { mkdirs() } })

    internal constructor(rootDir: File) : this({ rootDir.apply { mkdirs() } })

    data class Skill(
        val name: String,
        val description: String,
        val content: String,
        val enabled: Boolean = true,
        val dir: File,
    )

    val root: File get() = rootProvider()

    fun list(): List<Skill> =
        root.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.mapNotNull { dir ->
            val f = File(dir, "SKILL.md")
            if (!f.isFile || f.length() > MAX_SKILL_MD_BYTES) return@mapNotNull null
            runCatching {
                val text = readBoundedUtf8(f, MAX_SKILL_MD_BYTES) ?: return@mapNotNull null
                parse(text, dir)
            }.getOrNull()
        }?.sortedBy { it.name } ?: emptyList()

    private fun parse(text: String, dir: File): Skill? {
        val parsed = parseFrontmatter(text, fallbackName = dir.name) ?: return null
        val flag = File(dir, ".disabled")
        return Skill(parsed.name, parsed.description, parsed.body, !flag.exists(), dir)
    }

    /** 从 SKILL.md 全文安装（name 冲突覆盖，限制大小并原子落盘） */
    fun install(text: String): Result<Skill> = runCatching {
        val trimmed = text.trim()
        val payloadBytes = trimmed.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size.toLong() > MAX_SKILL_MD_BYTES) {
            throw SecurityException("SKILL.md 文件体积过大（最大 ${MAX_SKILL_MD_BYTES / (1024 * 1024)}MB）")
        }
        val parsed = parseFrontmatter(trimmed)
            ?: throw IllegalArgumentException("缺少有效的 frontmatter（需要 --- name/description --- 开头）")
        val dirName = sanitizeDirName(parsed.name)
        val rootCanon = root.canonicalFile
        val dir = File(rootCanon, dirName)
        require(dir.canonicalPath.startsWith(rootCanon.path + File.separator)) { "非法技能目录名称" }
        dir.mkdirs()
        atomicWriteBytes(File(dir, "SKILL.md"), payloadBytes)
        parse(trimmed, dir) ?: throw IllegalStateException("解析失败")
    }

    private data class GithubZipTarget(
        val zipUrl: String,
        val stripPrefix: String,
        val cleanSubPath: String,
    )

    private fun parseGithubTarget(url: String): GithubZipTarget {
        val clean = url.trim().removePrefix("https://").removePrefix("http://")
            .removePrefix("github.com/").removeSuffix("/")
        val parts = clean.split("/").filter { it.isNotEmpty() }
        if (parts.size < 2) throw IllegalArgumentException("URL 需为 owner/repo 格式")
        val owner = parts[0]
        val repo = parts[1].removeSuffix(".git")
        require(GITHUB_IDENT_REGEX.matches(owner) && GITHUB_IDENT_REGEX.matches(repo)) {
            "GitHub 仓库名称格式非法"
        }
        val (branch, subPath) = if (parts.size >= 4 && parts[2] == "tree")
            (parts.getOrNull(3) ?: "main") to parts.drop(4).joinToString("/")
        else "main" to ""
        require(branch.isNotBlank() && !branch.contains("..") && !branch.any { it.isWhitespace() || it in "?#@\\" }) {
            "分支名称格式非法"
        }
        val cleanSubPath = subPath.replace('\\', '/').trim('/')
        if (cleanSubPath.isNotEmpty()) {
            require(cleanSubPath.split('/').none { it.isEmpty() || it == "." || it == ".." }) {
                "仓库子路径非法"
            }
        }
        return GithubZipTarget(
            zipUrl = "https://codeload.github.com/$owner/$repo/zip/refs/heads/$branch",
            stripPrefix = "$repo-$branch/",
            cleanSubPath = cleanSubPath,
        )
    }

    private fun buildGithubClient(proxyUrl: String?): OkHttpClient {
        val effectiveProxy = proxyUrl?.trim().orEmpty()
        return if (effectiveProxy.isNotEmpty() && ProxySupport.parseProxy(effectiveProxy) != null) {
            ProxySupport.applyProxy(githubBaseClient.newBuilder(), effectiveProxy).build()
        } else {
            githubBaseClient
        }
    }

    private fun streamResponseToZip(
        call: Call,
        resp: Response,
        tmpZip: File,
        checkActive: () -> Unit = {},
    ) {
        if (!resp.isSuccessful) {
            throw IOException("下载 GitHub 技能包失败（HTTP ${resp.code}）")
        }
        val body = resp.body ?: throw IOException("GitHub 技能包响应为空")
        body.byteStream().use { input ->
            tmpZip.outputStream().buffered().use { output ->
                val buf = ByteArray(16 * 1024)
                var downloaded = 0L
                while (true) {
                    checkActive()
                    if (Thread.currentThread().isInterrupted) {
                        runCatching { call.cancel() }
                        runCatching { resp.close() }
                        throw InterruptedException("GitHub 技能包下载已取消")
                    }
                    val n = input.read(buf)
                    if (n < 0) break
                    checkActive()
                    downloaded += n
                    if (downloaded > MAX_ZIP_BYTES) {
                        runCatching { call.cancel() }
                        runCatching { resp.close() }
                        throw SecurityException("仓库压缩包体积超过限制（最大 ${MAX_ZIP_BYTES / (1024 * 1024)}MB）")
                    }
                    output.write(buf, 0, n)
                }
            }
        }
    }

    /**
     * 从 GitHub 仓库导入（同步兼容入口）：支持 /owner/repo、/owner/repo/tree/branch/subdir。
     * 调用方应显式传入 `proxyUrl = settings.globalProxyUrl`（内部不再调用 `runBlocking`）。
     */
    fun installFromGithub(url: String, proxyUrl: String? = null): Result<Skill> = runCatching {
        val target = parseGithubTarget(url)
        val client = buildGithubClient(proxyUrl)
        val req = Request.Builder()
            .url(target.zipUrl)
            .header("User-Agent", AppConfig.USER_AGENT_PREFIX)
            .get()
            .build()
        val tmpZip = File(root, ".gh_dl_${UUID.randomUUID().toString().take(12)}.zip")
        val call = client.newCall(req)
        try {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedException("GitHub 技能包下载已取消")
            }
            call.execute().use { resp ->
                streamResponseToZip(call, resp, tmpZip)
            }
            tmpZip.inputStream().buffered().use { stream ->
                installFromZipStream(
                    input = stream,
                    stripPrefix = target.stripPrefix,
                    subPath = target.cleanSubPath,
                    allowDotFiles = false,
                ).getOrThrow()
            }
        } finally {
            runCatching { if (!call.isCanceled()) call.cancel() }
            tmpZip.delete()
        }
    }

    /**
     * 从 GitHub 仓库导入（可取消挂起入口）：协程取消时立即取消 OkHttp Call 并关闭响应体，无 `runBlocking`。
     */
    suspend fun installFromGithubCancellable(url: String, proxyUrl: String? = null): Result<Skill> =
        withContext(Dispatchers.IO) {
            coroutineContext.ensureActive()
            val tmpZip = File(root, ".gh_dl_${UUID.randomUUID().toString().take(12)}.zip")
            try {
                val target = parseGithubTarget(url)
                val client = buildGithubClient(proxyUrl)
                val req = Request.Builder()
                    .url(target.zipUrl)
                    .header("User-Agent", AppConfig.USER_AGENT_PREFIX)
                    .get()
                    .build()
                val call = client.newCall(req)
                call.await().use { resp ->
                    val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
                        if (cause != null) {
                            runCatching { call.cancel() }
                            runCatching { resp.close() }
                        }
                    }
                    try {
                        streamResponseToZip(call, resp, tmpZip) { coroutineContext.ensureActive() }
                    } catch (e: Exception) {
                        coroutineContext.ensureActive()
                        throw e
                    } finally {
                        cancelHandle?.dispose()
                    }
                }
                coroutineContext.ensureActive()
                val installed = tmpZip.inputStream().buffered().use { stream ->
                    installFromZipStream(
                        input = stream,
                        stripPrefix = target.stripPrefix,
                        subPath = target.cleanSubPath,
                        allowDotFiles = false,
                    ).getOrThrow()
                }
                Result.success(installed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Result.failure(e)
            } finally {
                tmpZip.delete()
            }
        }

    /** 从 .skill 压缩包导入（zip：根含 SKILL.md + 附属文件） */
    fun installFromZipFile(zipFile: File): Result<Skill> = runCatching {
        zipFile.inputStream().buffered().use { stream ->
            installFromZipStream(
                input = stream,
                stripPrefix = null,
                subPath = "",
                allowDotFiles = true,
            ).getOrThrow()
        }
    }

    internal fun installFromZipStream(
        input: InputStream,
        stripPrefix: String? = null,
        subPath: String = "",
        allowDotFiles: Boolean = true,
        maxEntries: Int = MAX_ZIP_ENTRIES,
        maxBytes: Long = MAX_ZIP_BYTES,
    ): Result<Skill> = runCatching {
        val cleanSub = subPath.replace('\\', '/').trim('/')
        val targetPrefix = when {
            stripPrefix != null && cleanSub.isNotEmpty() -> "$stripPrefix$cleanSub/"
            stripPrefix != null -> stripPrefix
            cleanSub.isNotEmpty() -> "$cleanSub/"
            else -> ""
        }
        val rootCanon = root.canonicalFile
        val stagingDir = File(rootCanon, ".stage_${UUID.randomUUID().toString().take(12)}")
        stagingDir.mkdirs()
        val stagingCanon = stagingDir.canonicalFile
        try {
            var entryCount = 0
            var totalExtracted = 0L
            val buf = ByteArray(16 * 1024)

            fun checkNotInterrupted() {
                if (Thread.currentThread().isInterrupted) {
                    throw InterruptedException("技能包导入已取消")
                }
            }

            fun drainSkippedEntry(zin: ZipInputStream) {
                while (true) {
                    checkNotInterrupted()
                    val n = zin.read(buf)
                    if (n < 0) break
                    totalExtracted += n
                    if (totalExtracted > maxBytes) {
                        throw SecurityException("压缩包解压大小超过限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                    }
                }
            }

            ZipInputStream(input).use { zin ->
                while (true) {
                    checkNotInterrupted()
                    val entry = zin.nextEntry ?: break
                    try {
                        entryCount++
                        if (entryCount > maxEntries) {
                            throw SecurityException("压缩包文件数量超过限制（最多 $maxEntries 个）")
                        }
                        val safeNormalized = normalizeSafeZipEntryPath(entry.name, entry.isDirectory)
                        if (safeNormalized == null || entry.isDirectory) {
                            drainSkippedEntry(zin)
                            continue
                        }
                        val rel = if (targetPrefix.isNotEmpty()) {
                            if (!safeNormalized.startsWith(targetPrefix)) {
                                drainSkippedEntry(zin)
                                continue
                            }
                            safeNormalized.removePrefix(targetPrefix)
                        } else {
                            safeNormalized
                        }
                        if (rel.isEmpty() || (!allowDotFiles && rel.startsWith(".") && rel != ".disabled")) {
                            drainSkippedEntry(zin)
                            continue
                        }
                        // 二次校验相对路径（防止 prefix 剥离后出现异常段）
                        val cleanRel = normalizeSafeZipEntryPath(rel, isDirectory = false)
                        if (cleanRel == null) {
                            drainSkippedEntry(zin)
                            continue
                        }
                        val out = File(stagingDir, cleanRel)
                        val outCanon = out.canonicalFile
                        if (!outCanon.path.startsWith(stagingCanon.path + File.separator)) {
                            throw SecurityException("检测到非法压缩包路径（Zip-Slip）：${entry.name}")
                        }
                        out.parentFile?.mkdirs()
                        out.outputStream().buffered().use { os ->
                            while (true) {
                                checkNotInterrupted()
                                val n = zin.read(buf)
                                if (n < 0) break
                                totalExtracted += n
                                if (totalExtracted > maxBytes) {
                                    throw SecurityException("压缩包解压大小超过限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                                }
                                os.write(buf, 0, n)
                            }
                        }
                    } finally {
                        runCatching { zin.closeEntry() }
                    }
                }
            }

            val skillMdFile = stagingDir.listFiles()?.firstOrNull {
                it.isFile && it.name.equals("SKILL.md", ignoreCase = true)
            } ?: throw IllegalArgumentException(
                if (cleanSub.isEmpty()) "压缩包根目录缺少 SKILL.md" else "仓库路径 $cleanSub 未找到 SKILL.md",
            )
            if (skillMdFile.length() > MAX_SKILL_MD_BYTES) {
                throw SecurityException("SKILL.md 文件体积过大")
            }
            val rawText = readBoundedUtf8(skillMdFile, MAX_SKILL_MD_BYTES)
                ?: throw SecurityException("SKILL.md 文件体积过大")
            val trimmedText = rawText.trim()
            val parsed = parseFrontmatter(trimmedText)
                ?: throw IllegalArgumentException("缺少有效的 frontmatter（需要 --- name/description --- 开头）")
            val dirName = sanitizeDirName(parsed.name)
            val targetDir = File(rootCanon, dirName)
            require(targetDir.canonicalPath.startsWith(rootCanon.path + File.separator)) { "非法技能目录名称" }

            // 规范化暂存目录中的 SKILL.md 文件名与正文（兼容大小写不同的 skill.md）
            val canonicalSkillMd = File(stagingDir, "SKILL.md")
            if (skillMdFile.name != "SKILL.md") {
                skillMdFile.delete()
            }
            atomicWriteBytes(canonicalSkillMd, trimmedText.toByteArray(Charsets.UTF_8))

            // 原子目录替换 + 失败自动回滚，避免覆盖已有技能时半写入损毁旧版本
            swapDirectoryAtomically(
                stagingDir = stagingDir,
                targetDir = targetDir,
                rootCanon = rootCanon,
                dirName = dirName,
            )

            val installedText = readBoundedUtf8(File(targetDir, "SKILL.md"), MAX_SKILL_MD_BYTES)
                ?: throw IllegalStateException("安装后读取 SKILL.md 失败")
            parse(installedText, targetDir) ?: throw IllegalStateException("解析失败")
        } finally {
            if (stagingDir.exists()) stagingDir.deleteRecursively()
        }
    }

    private fun swapDirectoryAtomically(
        stagingDir: File,
        targetDir: File,
        rootCanon: File,
        dirName: String,
    ) {
        var backupDir: File? = null
        var swapped = false
        try {
            if (targetDir.exists()) {
                val bak = File(rootCanon, ".bak_${dirName}_${UUID.randomUUID().toString().take(8)}")
                if (!targetDir.renameTo(bak)) {
                    throw IOException("无法备份已有技能目录：$dirName")
                }
                backupDir = bak
            }
            if (!stagingDir.renameTo(targetDir)) {
                throw IOException("无法原子替换技能目录：$dirName")
            }
            swapped = true
            backupDir?.deleteRecursively()
        } catch (e: Throwable) {
            if (swapped) {
                runCatching { targetDir.deleteRecursively() }
                backupDir?.let { bak -> runCatching { bak.renameTo(targetDir) } }
            } else {
                backupDir?.let { bak ->
                    if (!targetDir.exists()) runCatching { bak.renameTo(targetDir) }
                }
            }
            throw e
        }
    }

    private fun atomicWriteBytes(target: File, payload: ByteArray) {
        val parent = target.parentFile?.apply { mkdirs() } ?: root
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(target)) {
                if (target.exists()) {
                    val bak = File(parent, ".${target.name}.bak")
                    bak.delete()
                    if (target.renameTo(bak)) {
                        if (tmp.renameTo(target)) {
                            bak.delete()
                        } else {
                            bak.renameTo(target)
                            target.writeBytes(payload)
                        }
                    } else {
                        target.writeBytes(payload)
                    }
                } else {
                    target.writeBytes(payload)
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    fun toggle(name: String) {
        list().find { it.name == name }?.let { sk ->
            val flag = File(sk.dir, ".disabled")
            if (sk.enabled) flag.writeText("off") else flag.delete()
        }
    }

    fun delete(name: String) {
        list().find { it.name == name }?.dir?.deleteRecursively()
    }

    companion object {
        internal const val MAX_ZIP_ENTRIES = 500
        internal const val MAX_ZIP_BYTES = 50L * 1024L * 1024L
        internal const val MAX_SKILL_MD_BYTES = 2L * 1024L * 1024L

        private val GITHUB_IDENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

        internal val githubBaseClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(90, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()

        internal fun readBoundedUtf8(file: File, maxBytes: Long): String? {
            if (!file.isFile || file.length() > maxBytes) return null
            val out = ByteArrayOutputStream(minOf(file.length().coerceAtLeast(256L), 65_536L).toInt())
            val buf = ByteArray(16 * 1024)
            var total = 0L
            file.inputStream().buffered().use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    out.write(buf, 0, n)
                }
            }
            return out.toString("UTF-8")
        }

        internal data class ParsedSkill(
            val name: String,
            val description: String,
            val body: String,
        )

        /** 校验并规范化压缩包条目路径，遇到任何路径穿越/绝对路径/控制字符立即抛 SecurityException */
        internal fun normalizeSafeZipEntryPath(rawName: String, isDirectory: Boolean): String? {
            if (rawName.contains('\u0000')) {
                throw SecurityException("压缩包路径包含非法空字节")
            }
            var normalized = rawName.replace('\\', '/')
            if (normalized.startsWith("/") || (normalized.length >= 2 && normalized[1] == ':')) {
                throw SecurityException("检测到绝对路径 Zip-Slip：$rawName")
            }
            while (normalized.startsWith("./")) {
                normalized = normalized.removePrefix("./")
            }
            if (isDirectory) {
                normalized = normalized.trimEnd('/')
            }
            if (normalized.isEmpty() || normalized == ".") {
                return if (isDirectory) null else throw SecurityException("压缩包条目路径为空：$rawName")
            }
            val segments = normalized.split('/')
            for (seg in segments) {
                if (seg.isEmpty() || seg == "." || seg == "..") {
                    throw SecurityException("检测到路径穿越 Zip-Slip：$rawName")
                }
            }
            return normalized
        }

        internal fun parseFrontmatter(text: String, fallbackName: String? = null): ParsedSkill? {
            val normalized = text.replace("\r\n", "\n").replace("\uFEFF", "").trim()
            val m = Regex("^---\\s*\\n(.*?)\\n---(?:[ \\t]*\\n(.*)|[ \\t]*)$", RegexOption.DOT_MATCHES_ALL)
                .find(normalized) ?: return null
            val fm = m.groupValues[1]
            val name = Regex("^name:\\s*(.+)$", RegexOption.MULTILINE).find(fm)?.groupValues?.get(1)?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: fallbackName
                ?: return null
            val desc = Regex("^description:\\s*(.+)$", RegexOption.MULTILINE).find(fm)?.groupValues?.get(1)?.trim() ?: ""
            return ParsedSkill(name = name, description = desc, body = m.groupValues[2])
        }

        internal fun sanitizeDirName(name: String): String {
            val trimmed = name.trim()
            require(
                trimmed.isNotEmpty() &&
                    trimmed != "." &&
                    trimmed != ".." &&
                    !trimmed.contains("..") &&
                    !trimmed.contains('/') &&
                    !trimmed.contains('\\'),
            ) { "技能名称非法" }
            val cleaned = trimmed
                .replace(Regex("[^\\w\\u4e00-\\u9fa5.-]"), "_")
                .replace("..", "_")
                .trimStart('.')
            require(cleaned.isNotBlank()) { "技能名称非法" }
            return cleaned
        }
    }
}
