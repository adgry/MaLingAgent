package cn.adgry.maling.data

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 工作区：应用专属目录 filesDir/workspace（或自定义目录）
 * - 用户上传的文件都存这里，Agent 工具可直接读写
 * - fs_read/fs_write/fs_list 的相对路径自动解析到此处
 */
class WorkspaceRepo private constructor(
    private val context: Context?,
    private val overrideRoot: File?,
) {
    constructor(context: Context) : this(context, null)

    internal constructor(rootDir: File) : this(null, rootDir)

    val root: File
        get() = when {
            overrideRoot != null -> overrideRoot.apply { mkdirs() }
            cn.adgry.maling.data.WorkspaceConfig.dir.isNotBlank() ->
                File(cn.adgry.maling.data.WorkspaceConfig.dir).apply { mkdirs() }
            else -> File(requireNotNull(context).filesDir, "workspace").apply { mkdirs() }
        }

    private fun isInsideRoot(target: File, rootCanon: File = root.canonicalFile): Boolean {
        val canon = runCatching { target.canonicalPath }.getOrNull() ?: return false
        val rootPath = rootCanon.path
        return canon == rootPath || canon.startsWith(rootPath + File.separator)
    }

    /** 严格解析工作区子路径（禁止空路径、根目录本身及任何目录穿越） */
    private fun resolveStrictChild(relPath: String): File? {
        val trimmed = relPath.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        val normalized = trimmed.replace('\\', '/')
        val rootCanon = root.canonicalFile
        val stripped = normalized.removePrefix("./").trimStart('/')
        if (stripped.isEmpty()) return null
        val candidate = File(rootCanon, stripped)
        val candCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        if (candCanon == rootCanon) return null
        if (!candCanon.path.startsWith(rootCanon.path + File.separator)) return null
        return candCanon
    }

    /** 相对路径 → 工作区绝对路径（防同前缀目录穿越） */
    fun resolve(path: String): File {
        val rootCanon = root.canonicalFile
        val normalized = path.replace('\\', '/').removePrefix("./").trimStart('/')
        if (normalized.isEmpty()) return rootCanon
        val f = File(rootCanon, normalized)
        return if (isInsideRoot(f, rootCanon)) f.canonicalFile else rootCanon
    }

    fun isWorkspacePath(path: String): Boolean {
        if (path.isBlank()) return false
        return runCatching { isInsideRoot(File(path)) }.getOrDefault(false)
    }

    data class Entry(
        val file: File,
        val name: String,
        val size: Long,
        val modified: Long,
        val isDir: Boolean,
        val relativePath: String,
    )

    private fun toEntry(f: File, rootCanon: File = root.canonicalFile): Entry {
        val canon = runCatching { f.canonicalFile }.getOrDefault(f)
        val rel = runCatching { canon.relativeTo(rootCanon).path.replace('\\', '/') }.getOrDefault(f.name)
        return Entry(
            file = canon,
            name = canon.name,
            size = canon.length(),
            modified = canon.lastModified(),
            isDir = canon.isDirectory,
            relativePath = rel,
        )
    }

    fun list(relPath: String = ""): List<Entry> {
        val rootCanon = root.canonicalFile
        val dir = resolve(relPath)
        return dir.listFiles()?.map { f -> toEntry(f, rootCanon) }
            ?.sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.name.lowercase() })
            ?: emptyList()
    }

    /** 从 SAF URI 导入文件（清洗原始文件名防穿越，重名自动加后缀） */
    fun import(uri: Uri): Result<Entry> = runCatching {
        val ctx = requireNotNull(context) { "WorkspaceRepo 缺少 Context" }
        val resolver = ctx.contentResolver
        val rawName = queryName(uri)
        resolver.openInputStream(uri)?.use { input ->
            importStream(rawName, input).getOrThrow()
        } ?: throw IllegalStateException("无法读取所选文件")
    }

    internal fun importStream(rawName: String?, input: InputStream): Result<Entry> = runCatching {
        val rootCanon = root.canonicalFile
        val name = sanitizeImportFileName(rawName)
        var target = File(rootCanon, name)
        var n = 1
        while (target.exists()) {
            val dot = name.lastIndexOf('.')
            val stem = if (dot > 0) name.substring(0, dot) else name
            val ext = if (dot > 0) name.substring(dot) else ""
            target = File(rootCanon, "$stem($n)$ext")
            n++
        }
        val targetCanon = target.canonicalFile
        if (!targetCanon.path.startsWith(rootCanon.path + File.separator)) {
            throw SecurityException("非法导入文件名：$rawName")
        }
        val tmp = File(rootCanon, ".${targetCanon.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        var committed = false
        try {
            tmp.outputStream().use { output ->
                input.copyTo(output)
                output.flush()
                runCatching { output.fd.sync() }
            }
            if (!tmp.renameTo(targetCanon)) {
                tmp.copyTo(targetCanon, overwrite = true)
                tmp.delete()
            }
            committed = true
        } finally {
            if (!committed) {
                runCatching { tmp.delete() }
                runCatching { if (targetCanon.exists()) targetCanon.delete() }
            } else if (tmp.exists()) {
                runCatching { tmp.delete() }
            }
        }
        toEntry(targetCanon, rootCanon)
    }

    private fun queryName(uri: Uri): String? {
        val ctx = context ?: return uri.lastPathSegment
        return runCatching {
            ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    /** 新建文件（自动跳过已存在，防越界） */
    fun createFile(relativePath: String): Boolean = runCatching {
        val f = resolveStrictChild(relativePath) ?: return false
        f.parentFile?.mkdirs()
        f.createNewFile()
    }.getOrDefault(false)

    /** 新建文件夹（防越界） */
    fun createDir(relativePath: String): Boolean = runCatching {
        val f = resolveStrictChild(relativePath) ?: return false
        f.mkdirs()
    }.getOrDefault(false)

    fun readText(e: Entry): String = e.file.readText()

    fun readImage(e: Entry): android.graphics.Bitmap? =
        android.graphics.BitmapFactory.decodeFile(e.file.absolutePath)

    /**
     * 解析工作区子路径但不解引用末尾符号链接（且拒绝穿过任何中间目录符号链接与穿越段），
     * 专供安全删除使用，避免误删软链指向的工作区内/外真实目标。
     */
    private fun resolveStrictChildNoFollowLeaf(relPath: String): Path? {
        val trimmed = relPath.trim()
        if (trimmed.isEmpty() || trimmed.contains('\u0000')) return null
        var stripped = trimmed.replace('\\', '/')
        while (stripped.startsWith("./")) {
            stripped = stripped.removePrefix("./")
        }
        stripped = stripped.trimStart('/').trimEnd('/')
        if (stripped.isEmpty()) return null

        val segments = stripped.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) {
            return null
        }

        val rootCanon = root.canonicalFile
        val rootPath = rootCanon.toPath()
        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else rootCanon.path + File.separator

        var current = rootCanon
        for (i in 0 until segments.size - 1) {
            val next = File(current, segments[i])
            if (Files.isSymbolicLink(next.toPath())) {
                return null
            }
            val nextCanon = runCatching { next.canonicalFile }.getOrNull() ?: return null
            if (!nextCanon.path.startsWith(rootPrefix)) {
                return null
            }
            current = nextCanon
        }

        val parentCanon = runCatching { current.canonicalFile }.getOrNull() ?: return null
        if (parentCanon != rootCanon && !parentCanon.path.startsWith(rootPrefix)) {
            return null
        }

        val leafPath = parentCanon.toPath().resolve(segments.last()).normalize()
        if (leafPath == rootPath || !leafPath.startsWith(rootPath)) {
            return null
        }
        return leafPath
    }

    /**
     * 安全删除工作区子文件/子目录/符号链接：
     * - 禁止删除空路径、"."、"../" 或工作区根目录本身
     * - 末尾是符号链接时仅移除链接本身，绝不删除其指向的目标
     * - 目录递归删除使用 Files.walkFileTree(emptySet())，绝不跟随内部符号链接删除外部目录
     */
    fun delete(relPath: String): Boolean {
        val leafPath = resolveStrictChildNoFollowLeaf(relPath) ?: return false
        val rootCanon = root.canonicalFile
        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) rootCanon.path else rootCanon.path + File.separator

        if (Files.isSymbolicLink(leafPath)) {
            return runCatching { Files.deleteIfExists(leafPath) }.getOrDefault(false)
        }
        if (!Files.exists(leafPath, LinkOption.NOFOLLOW_LINKS)) {
            return false
        }
        val leafCanon = runCatching { leafPath.toFile().canonicalFile }.getOrNull() ?: return false
        if (leafCanon == rootCanon || !leafCanon.path.startsWith(rootPrefix)) {
            return false
        }

        if (!Files.isDirectory(leafPath, LinkOption.NOFOLLOW_LINKS)) {
            return runCatching { Files.deleteIfExists(leafPath) }.getOrDefault(false)
        }

        var allDeleted = true
        val walkOk = runCatching {
            Files.walkFileTree(
                leafPath,
                emptySet<FileVisitOption>(),
                Int.MAX_VALUE,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(dir)) {
                            if (!runCatching { Files.deleteIfExists(dir) }.getOrDefault(false)) {
                                allDeleted = false
                            }
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirCanon = runCatching { dir.toFile().canonicalFile }.getOrNull()
                        if (dirCanon == null || !dirCanon.path.startsWith(rootPrefix)) {
                            allDeleted = false
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (!runCatching { Files.deleteIfExists(file) }.getOrDefault(false)) {
                            allDeleted = false
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                        if (exc != null) allDeleted = false
                        if (!runCatching { Files.deleteIfExists(dir) }.getOrDefault(false)) {
                            allDeleted = false
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult {
                        allDeleted = false
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }.isSuccess
        return walkOk && allDeleted && !Files.exists(leafPath, LinkOption.NOFOLLOW_LINKS)
    }

    fun read(relPath: String): String {
        val target = resolveStrictChild(relPath) ?: throw SecurityException("非法工作区路径：$relPath")
        return target.readText(Charsets.UTF_8)
    }

    fun write(relPath: String, content: String) {
        writeTextFile(relPath, content).getOrThrow()
    }

    /** 安全写入工作区文本文件（供内置文本编辑器保存使用，原子替换，严格校验路径在工作区内） */
    fun writeTextFile(relPath: String, content: String): Result<Entry> = runCatching {
        val rootCanon = root.canonicalFile
        val target = resolveStrictChild(relPath)
            ?: throw SecurityException("非法工作区路径：$relPath")
        if (target.isDirectory) {
            throw IllegalArgumentException("目标路径是目录，无法写入文本：$relPath")
        }
        target.parentFile?.let { parent ->
            if (!isInsideRoot(parent, rootCanon)) {
                throw SecurityException("目标父目录越界：$relPath")
            }
            parent.mkdirs()
        }
        val tmp = File(target.parentFile, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.writeText(content, Charsets.UTF_8)
            if (!tmp.renameTo(target)) {
                target.writeText(content, Charsets.UTF_8)
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
        toEntry(target, rootCanon)
    }

    /** 重命名工作区内的文件或目录（严格校验源路径与新文件名，防穿越与覆盖已有项） */
    fun rename(relPath: String, newName: String): Result<Entry> = runCatching {
        val rootCanon = root.canonicalFile
        val src = resolveStrictChild(relPath)
            ?: throw SecurityException("非法工作区路径：$relPath")
        if (!src.exists()) {
            throw IllegalArgumentException("文件不存在：$relPath")
        }
        val cleanName = newName.trim()
        if (cleanName.isEmpty() ||
            cleanName == "." ||
            cleanName == ".." ||
            cleanName.contains('/') ||
            cleanName.contains('\\') ||
            cleanName.any { it.code < 0x20 || it.code == 0x7F }
        ) {
            throw IllegalArgumentException("新名称非法：$newName")
        }
        val parent = src.parentFile ?: throw SecurityException("无法确定父目录")
        val dest = File(parent, cleanName).canonicalFile
        if (!dest.path.startsWith(rootCanon.path + File.separator)) {
            throw SecurityException("重命名目标越界：$newName")
        }
        if (dest == src) {
            return@runCatching toEntry(src, rootCanon)
        }
        if (dest.exists()) {
            throw IllegalStateException("目标名称已存在：$cleanName")
        }
        if (!src.renameTo(dest)) {
            throw IllegalStateException("重命名失败")
        }
        toEntry(dest, rootCanon)
    }

    /** 移动工作区内的文件或目录到目标子目录（targetDirRelPath 为空表示工作区根目录） */
    fun move(relPath: String, targetDirRelPath: String): Result<Entry> = runCatching {
        val rootCanon = root.canonicalFile
        val src = resolveStrictChild(relPath)
            ?: throw SecurityException("非法源路径：$relPath")
        if (!src.exists()) {
            throw IllegalArgumentException("源文件不存在：$relPath")
        }
        val destDir = if (targetDirRelPath.trim().isEmpty() || targetDirRelPath.trim() == ".") {
            rootCanon
        } else {
            resolveStrictChild(targetDirRelPath)
                ?: throw SecurityException("非法目标目录：$targetDirRelPath")
        }
        if (!destDir.exists() || !destDir.isDirectory) {
            throw IllegalArgumentException("目标目录不存在：$targetDirRelPath")
        }
        if (src.isDirectory && (destDir == src || destDir.path.startsWith(src.path + File.separator))) {
            throw IllegalArgumentException("不能将目录移动到其自身子目录下")
        }
        val dest = File(destDir, src.name).canonicalFile
        if (!dest.path.startsWith(rootCanon.path + File.separator)) {
            throw SecurityException("移动目标越界")
        }
        if (dest == src) return@runCatching toEntry(src, rootCanon)
        if (dest.exists()) {
            throw IllegalStateException("目标目录已存在同名项：${src.name}")
        }
        if (!src.renameTo(dest)) {
            throw IllegalStateException("移动失败")
        }
        toEntry(dest, rootCanon)
    }

    /** 递归搜索工作区文件（按名称或相对路径模糊匹配；不跟随符号链接，防工作区逃逸与目录环） */
    fun search(query: String, maxResults: Int = 200): List<Entry> {
        val q = query.trim()
        if (q.isEmpty()) return list()
        val rootCanon = root.canonicalFile
        val rootPath = rootCanon.toPath()
        val cap = maxResults.coerceAtLeast(1)
        val visitedDirs = HashSet<String>()
        val matches = ArrayList<Entry>()
        runCatching {
            Files.walkFileTree(
                rootPath,
                emptySet<FileVisitOption>(),
                8,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(dir)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirFile = dir.toFile()
                        if (!isInsideRoot(dirFile, rootCanon)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirCanon = runCatching { dirFile.canonicalPath }.getOrNull()
                            ?: return FileVisitResult.SKIP_SUBTREE
                        if (!visitedDirs.add(dirCanon)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        if (dir != rootPath) {
                            val entry = toEntry(dirFile, rootCanon)
                            if (entry.name.contains(q, ignoreCase = true) || entry.relativePath.contains(q, ignoreCase = true)) {
                                matches.add(entry)
                            }
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(file)) {
                            return FileVisitResult.CONTINUE
                        }
                        val f = file.toFile()
                        if (!isInsideRoot(f, rootCanon)) {
                            return FileVisitResult.CONTINUE
                        }
                        val entry = toEntry(f, rootCanon)
                        if (entry.name.contains(q, ignoreCase = true) || entry.relativePath.contains(q, ignoreCase = true)) {
                            matches.add(entry)
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }
        return matches
            .sortedWith(compareByDescending<Entry> { it.isDir }.thenBy { it.relativePath.lowercase() })
            .take(cap)
    }

    fun isTextFile(entry: Entry): Boolean {
        if (entry.isDir) return false
        val ext = entry.file.extension.lowercase()
        if (ext in TEXT_EXTENSIONS) return true
        val len = entry.file.length()
        if (len <= 0L || len > MAX_EXTENSIONLESS_TEXT_BYTES) return false
        return runCatching {
            val probeCap = minOf(len, MAX_TEXT_PROBE_BYTES.toLong()).toInt()
            val buf = ByteArray(probeCap)
            var readTotal = 0
            entry.file.inputStream().use { ins ->
                while (readTotal < probeCap) {
                    val n = ins.read(buf, readTotal, probeCap - readTotal)
                    if (n < 0) break
                    readTotal += n
                }
            }
            if (readTotal <= 0) return@runCatching false
            for (i in 0 until readTotal) {
                if (buf[i] == 0.toByte()) return@runCatching false
            }
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            val inBuf = ByteBuffer.wrap(buf, 0, readTotal)
            val outBuf = CharBuffer.allocate(readTotal)
            val endOfInput = len <= MAX_TEXT_PROBE_BYTES.toLong()
            val cr = decoder.decode(inBuf, outBuf, endOfInput)
            if (cr.isError) return@runCatching false
            if (endOfInput && decoder.flush(outBuf).isError) return@runCatching false
            outBuf.flip()
            for (i in 0 until outBuf.length) {
                val ch = outBuf[i]
                if (ch != '\t' && ch != '\n' && ch != '\r' && Character.isISOControl(ch)) {
                    return@runCatching false
                }
            }
            true
        }.getOrDefault(false)
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "${bytes}B"
        bytes < 1024 * 1024 -> "%.1fKB".format(bytes / 1024.0)
        else -> "%.1fMB".format(bytes / 1024.0 / 1024.0)
    }

    fun formatDate(ts: Long): String =
        SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ts))

    private class BoundedInputStream(
        input: InputStream,
        private val maxBytes: Long,
    ) : FilterInputStream(input) {
        var bytesRead: Long = 0L
            private set
        var hitLimit: Boolean = false
            private set

        override fun read(): Int {
            if (bytesRead >= maxBytes) {
                hitLimit = true
                return -1
            }
            val b = super.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val remaining = maxBytes - bytesRead
            if (remaining <= 0L) {
                hitLimit = true
                return -1
            }
            val toRead = minOf(len.toLong(), remaining).toInt()
            val n = super.read(b, off, toRead)
            if (n > 0) bytesRead += n
            return n
        }
    }

    companion object {
        const val DEFAULT_MAX_PREVIEW_BYTES = 256 * 1024
        internal const val MAX_TEXT_PROBE_BYTES = 4096
        internal const val MAX_EXTENSIONLESS_TEXT_BYTES = 2L * 1024L * 1024L

        private val TEXT_EXTENSIONS = setOf(
            "txt", "md", "json", "xml", "kt", "java", "py", "js", "ts", "csv", "log",
            "yml", "yaml", "toml", "html", "css", "sh", "gradle", "kts", "properties",
            "c", "cpp", "h", "go", "rs", "sql", "ini", "conf",
        )

        /** 清洗 SAF 导入文件名：取末段 basename、去除控制字符与非法符号、拒绝空白/./.. */
        internal fun sanitizeImportFileName(rawName: String?, fallbackTs: Long = System.currentTimeMillis()): String {
            val noCtrl = rawName.orEmpty().filter { it.code >= 0x20 && it.code != 0x7F }
            val leaf = noCtrl.replace('\\', '/')
                .substringAfterLast('/')
                .let { File(it).name }
                .trim()
            if (leaf.isEmpty() || leaf == "." || leaf == ".." || leaf.all { it == '.' }) {
                return "file_$fallbackTs"
            }
            val cleaned = leaf
                .replace(Regex("[:*?\"<>|]"), "_")
                .replace("..", "_")
                .trim()
            return if (cleaned.isEmpty() || cleaned == "." || cleaned == ".." || cleaned.all { it == '.' }) {
                "file_$fallbackTs"
            } else {
                cleaned.take(200)
            }
        }

        /** 有界流式文本预览：最多读取 256KB 原始字节与 maxChars 字符，避免大文件 OOM */
        fun textPreview(file: File, maxChars: Int = 200_000, maxBytes: Int = DEFAULT_MAX_PREVIEW_BYTES): String = runCatching {
            val safeMaxChars = maxChars.coerceAtLeast(1)
            val safeMaxBytes = maxBytes.coerceAtLeast(1)
            val fileLen = file.length()
            val sb = StringBuilder(minOf(safeMaxChars, 16_384))
            var truncated = false
            file.inputStream().buffered().use { raw ->
                val bounded = BoundedInputStream(raw, safeMaxBytes.toLong())
                bounded.reader(Charsets.UTF_8).buffered().use { reader ->
                    val buf = CharArray(8192)
                    while (sb.length < safeMaxChars) {
                        val toRead = minOf(buf.size, safeMaxChars - sb.length)
                        val n = reader.read(buf, 0, toRead)
                        if (n < 0) break
                        sb.append(buf, 0, n)
                    }
                    if (reader.read() >= 0 || bounded.hitLimit || fileLen > safeMaxBytes) {
                        truncated = true
                    }
                }
            }
            if (truncated) {
                sb.append("\n…(文件较大，仅预览前 ${sb.length} 字符)")
            }
            sb.toString()
        }.getOrElse { "（无法预览：${it.message}）" }
    }
}
