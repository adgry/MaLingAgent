package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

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
            if (!f.exists()) return@mapNotNull null
            runCatching { parse(f.readText(), dir) }.getOrNull()
        }?.sortedBy { it.name } ?: emptyList()

    private fun parse(text: String, dir: File): Skill? {
        val parsed = parseFrontmatter(text, fallbackName = dir.name) ?: return null
        val flag = File(dir, ".disabled")
        return Skill(parsed.name, parsed.description, parsed.body, !flag.exists(), dir)
    }

    /** 从 SKILL.md 全文安装（name 冲突覆盖） */
    fun install(text: String): Result<Skill> = runCatching {
        val parsed = parseFrontmatter(text)
            ?: throw IllegalArgumentException("缺少有效的 frontmatter（需要 --- name/description --- 开头）")
        val dirName = sanitizeDirName(parsed.name)
        val rootCanon = root.canonicalFile
        val dir = File(root, dirName)
        require(dir.canonicalPath.startsWith(rootCanon.path + File.separator)) { "非法技能目录名称" }
        dir.mkdirs()
        File(dir, "SKILL.md").writeText(text.trim(), Charsets.UTF_8)
        parse(File(dir, "SKILL.md").readText(Charsets.UTF_8), dir) ?: throw IllegalStateException("解析失败")
    }

    /** 从 GitHub 仓库导入：支持 /owner/repo、/owner/repo/tree/branch/subdir
     *  下载仓库 zip（codeload）→ 找根目录或指定子目录的 SKILL.md + 附属文件 */
    fun installFromGithub(url: String): Result<Skill> = runCatching {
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
        val zipUrl = "https://codeload.github.com/$owner/$repo/zip/refs/heads/$branch"
        val proxyUrl = resolveGlobalProxyUrl()
        val client = if (proxyUrl.isNotEmpty() && ProxySupport.parseProxy(proxyUrl) != null) {
            ProxySupport.applyProxy(githubBaseClient.newBuilder(), proxyUrl).build()
        } else {
            githubBaseClient
        }
        val req = Request.Builder()
            .url(zipUrl)
            .header("User-Agent", AppConfig.USER_AGENT_PREFIX)
            .get()
            .build()
        val tmpZip = File(root, ".gh_dl_${UUID.randomUUID().toString().take(12)}.zip")
        try {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("下载 GitHub 技能包失败（HTTP ${resp.code}）")
                }
                val body = resp.body ?: throw IOException("GitHub 技能包响应为空")
                body.byteStream().use { input ->
                    tmpZip.outputStream().buffered().use { output ->
                        val buf = ByteArray(16 * 1024)
                        var downloaded = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            downloaded += n
                            if (downloaded > MAX_ZIP_BYTES) {
                                throw SecurityException("仓库压缩包体积超过限制（最大 ${MAX_ZIP_BYTES / (1024 * 1024)}MB）")
                            }
                            output.write(buf, 0, n)
                        }
                    }
                }
            }
            val prefix = "$repo-$branch/"
            tmpZip.inputStream().buffered().use { stream ->
                installFromZipStream(
                    input = stream,
                    stripPrefix = prefix,
                    subPath = cleanSubPath,
                    allowDotFiles = false,
                ).getOrThrow()
            }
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
        val stagingDir = File(root, ".stage_${UUID.randomUUID().toString().take(12)}")
        stagingDir.mkdirs()
        val stagingCanon = stagingDir.canonicalFile
        try {
            var entryCount = 0
            var totalExtracted = 0L
            val buf = ByteArray(16 * 1024)
            ZipInputStream(input).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    try {
                        entryCount++
                        if (entryCount > maxEntries) {
                            throw SecurityException("压缩包文件数量超过限制（最多 $maxEntries 个）")
                        }
                        val safeNormalized = normalizeSafeZipEntryPath(entry.name, entry.isDirectory)
                            ?: continue
                        if (entry.isDirectory) continue
                        val rel = if (targetPrefix.isNotEmpty()) {
                            if (!safeNormalized.startsWith(targetPrefix)) continue
                            safeNormalized.removePrefix(targetPrefix)
                        } else {
                            safeNormalized
                        }
                        if (rel.isEmpty()) continue
                        if (!allowDotFiles && rel.startsWith(".") && rel != ".disabled") continue
                        // 二次校验相对路径（防止 prefix 剥离后出现异常段）
                        val cleanRel = normalizeSafeZipEntryPath(rel, isDirectory = false) ?: continue
                        val out = File(stagingDir, cleanRel)
                        val outCanon = out.canonicalFile
                        if (!outCanon.path.startsWith(stagingCanon.path + File.separator)) {
                            throw SecurityException("检测到非法压缩包路径（Zip-Slip）：${entry.name}")
                        }
                        out.parentFile?.mkdirs()
                        out.outputStream().buffered().use { os ->
                            while (true) {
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
                        zin.closeEntry()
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
            val text = skillMdFile.readText(Charsets.UTF_8)
            val sk = install(text).getOrThrow()
            val skDirCanon = sk.dir.canonicalFile
            stagingDir.walkTopDown().forEach { staged ->
                if (!staged.isFile) return@forEach
                val relPath = staged.relativeTo(stagingDir).path.replace('\\', '/')
                if (relPath.equals("SKILL.md", ignoreCase = true)) return@forEach
                val dest = File(sk.dir, relPath)
                if (!dest.canonicalPath.startsWith(skDirCanon.path + File.separator)) {
                    throw SecurityException("检测到非法技能附属文件路径：$relPath")
                }
                dest.parentFile?.mkdirs()
                staged.copyTo(dest, overwrite = true)
            }
            parse(File(sk.dir, "SKILL.md").readText(Charsets.UTF_8), sk.dir) ?: sk
        } finally {
            stagingDir.deleteRecursively()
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

    private fun resolveGlobalProxyUrl(): String = runCatching {
        runBlocking {
            withTimeoutOrNull(1_000L) {
                cn.adgry.maling.MaLingApp.instance.settingsRepo.settings.first().globalProxyUrl
            }
        }
    }.getOrNull().orEmpty()

    companion object {
        internal const val MAX_ZIP_ENTRIES = 500
        internal const val MAX_ZIP_BYTES = 50L * 1024L * 1024L
        internal const val MAX_SKILL_MD_BYTES = 2L * 1024L * 1024L

        private val GITHUB_IDENT_REGEX = Regex("^[A-Za-z0-9._-]+$")

        private val githubBaseClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .followSslRedirects(false)
            .build()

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
