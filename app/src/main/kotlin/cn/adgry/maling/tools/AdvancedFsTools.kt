package cn.adgry.maling.tools

import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.util.JsonArg
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.BufferedInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributes
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.regex.PatternSyntaxException

/**
 * 文件操作进阶工具集：cp/mv/mkdir/rename/grep/find/chmod/tail/head/stat/wc
 * 全部基于纯 JVM File / NIO 实现，彻底消除 shell 命令拼接与命令注入风险。
 */
object AdvancedFsTools {

    private const val MAX_WALK_DEPTH = 20
    internal const val MAX_VISITED_ENTRIES = 10_000
    private const val MAX_SCAN_WALL_MS = 10_000L
    private const val MAX_GREP_FILE_BYTES = 5L * 1024L * 1024L
    private const val MAX_GREP_LINE_CHARS = 8_192
    private const val MAX_GREP_MATCHES = 100
    private const val MAX_GREP_OUTPUT_CHARS = 16_000
    private const val MAX_FIND_RESULTS = 80
    private const val TAIL_CHUNK_BYTES = 64 * 1024
    internal const val MAX_TAIL_TOTAL_BYTES = 512 * 1024
    private const val MAX_HEAD_SCAN_BYTES = 4 * 1024 * 1024
    private const val MAX_WC_SCAN_BYTES = 32L * 1024L * 1024L
    private val MODE_REGEX = Regex("^[0-7]{3,4}$")
    private val STAT_TIME_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

    private class ScanAbortedException(message: String) : RuntimeException(message)

    /** 带截止时间与线程中断检测的 CharSequence，用于立即熔断灾难性回溯（ReDoS）正则 */
    private class DeadlineCharSequence(
        private val delegate: CharSequence,
        private val deadlineMs: Long,
    ) : CharSequence {
        private var ops = 0

        override val length: Int get() = delegate.length

        override fun get(index: Int): Char {
            if ((++ops and 0x3FF) == 0) {
                if (Thread.currentThread().isInterrupted) throw ScanAbortedException("操作已取消")
                if (System.currentTimeMillis() > deadlineMs) throw ScanAbortedException("正则匹配超时")
            }
            return delegate[index]
        }

        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence =
            DeadlineCharSequence(delegate.subSequence(startIndex, endIndex), deadlineMs)

        override fun toString(): String = delegate.toString()
    }

    private fun obj(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject(block)
    private fun req(vararg names: String) = buildJsonArray { names.forEach { add(JsonPrimitive(it)) } }

    private fun appPrivateDataDir(): File? = BuiltinTools.appPrivateDataDir()

    /** 解析并验证路径：相对路径严禁越出工作区，严禁触碰 /proc / /sys 与应用内部私有配置目录 */
    internal fun resolveValidated(
        rawPath: String,
        wsRoot: File,
        allowOutsideWorkspace: Boolean,
        forbiddenPrivateDir: File? = null,
    ): Result<File> {
        if (rawPath.contains('\u0000')) {
            return Result.failure(IllegalArgumentException("路径包含非法空字节"))
        }
        val trimmed = rawPath.trim()
        val rawFile = when {
            trimmed.isEmpty() -> wsRoot
            trimmed.startsWith("/") -> File(trimmed)
            else -> File(wsRoot, trimmed.removePrefix("./"))
        }
        val resolved = runCatching { rawFile.canonicalFile }.getOrElse {
            return Result.failure(IllegalArgumentException("无法规范化路径: $rawPath"))
        }
        val insideWs = BuiltinTools.isPathInside(resolved, wsRoot)
        if (trimmed.isNotEmpty() && !trimmed.startsWith("/") && !insideWs) {
            return Result.failure(IllegalArgumentException("相对路径禁止越出工作区: $rawPath"))
        }
        if (!insideWs) {
            if (BuiltinTools.isBlockedVirtualPath(resolved)) {
                return Result.failure(IllegalArgumentException("禁止访问系统虚拟目录 /proc 或 /sys"))
            }
            if (forbiddenPrivateDir != null && BuiltinTools.isPathInside(resolved, forbiddenPrivateDir)) {
                return Result.failure(IllegalArgumentException("禁止访问应用内部私有目录"))
            }
            if (!allowOutsideWorkspace) {
                return Result.failure(IllegalArgumentException("写操作目标路径必须位于工作区内: $rawPath"))
            }
        }
        return Result.success(resolved)
    }

    /**
     * 严格校验写目标路径及其每一级已存在祖先均位于工作区内且不包含符号链接（NOFOLLOW_LINKS），
     * 防止通过目标侧预置符号链接将文件覆盖到工作区外部或应用私有目录。
     */
    private fun assertSafeWriteDestination(target: Path, wsRoot: File) {
        val wsCanon = wsRoot.canonicalFile.toPath()
        val norm = target.toAbsolutePath().normalize()
        if (norm != wsCanon && !norm.startsWith(wsCanon)) {
            throw SecurityException("目标路径越出工作区: $target")
        }
        val rel = wsCanon.relativize(norm)
        var cursor = wsCanon
        for (i in 0 until rel.nameCount) {
            val part = rel.getName(i)
            if (part.toString().isEmpty()) continue
            cursor = cursor.resolve(part)
            if (Files.exists(cursor, LinkOption.NOFOLLOW_LINKS)) {
                if (Files.isSymbolicLink(cursor)) {
                    throw SecurityException("目标路径包含不安全的符号链接，已拒绝写入: ${rel.subpath(0, i + 1)}")
                }
                if (!BuiltinTools.isPathInside(cursor.toFile(), wsRoot)) {
                    throw SecurityException("目标路径规范化后越出工作区")
                }
            }
        }
    }

    /** 校验符号链接的规范化目标位于工作区内，拒绝将指向外部或应用私有目录的符号链接复制到工作区 */
    private fun assertSourceSymlinkInsideWorkspace(linkPath: Path, wsRoot: File) {
        val resolvedTarget = runCatching { linkPath.toFile().canonicalFile }.getOrNull()
        if (resolvedTarget == null || !BuiltinTools.isPathInside(resolvedTarget, wsRoot)) {
            throw SecurityException("禁止复制指向工作区外部的符号链接: ${linkPath.fileName}")
        }
    }

    private fun copyRecursivelySafe(src: File, dst: File, wsRoot: File) {
        val srcPath = src.toPath()
        val dstPath = dst.toPath()
        assertSafeWriteDestination(dstPath, wsRoot)

        if (Files.isSymbolicLink(srcPath)) {
            assertSourceSymlinkInsideWorkspace(srcPath, wsRoot)
            val linkTarget = Files.readSymbolicLink(srcPath)
            dstPath.parent?.let {
                assertSafeWriteDestination(it, wsRoot)
                Files.createDirectories(it)
            }
            Files.deleteIfExists(dstPath)
            Files.createSymbolicLink(dstPath, linkTarget)
            return
        }
        if (src.isFile) {
            dstPath.parent?.let {
                assertSafeWriteDestination(it, wsRoot)
                Files.createDirectories(it)
            }
            Files.copy(srcPath, dstPath, StandardCopyOption.REPLACE_EXISTING)
            return
        }
        if (src.isDirectory) {
            val deadlineMs = System.currentTimeMillis() + MAX_SCAN_WALL_MS
            var visited = 0
            Files.walkFileTree(
                srcPath,
                emptySet<FileVisitOption>(),
                MAX_WALK_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (Thread.currentThread().isInterrupted) throw ScanAbortedException("复制已取消")
                        if (System.currentTimeMillis() > deadlineMs) throw ScanAbortedException("复制超时")
                        if (++visited > MAX_VISITED_ENTRIES) {
                            throw ScanAbortedException("目录条目数超过单次复制上限（$MAX_VISITED_ENTRIES）")
                        }
                        if (dir != srcPath && Files.isSymbolicLink(dir)) {
                            assertSourceSymlinkInsideWorkspace(dir, wsRoot)
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val rel = srcPath.relativize(dir)
                        val targetDir = dstPath.resolve(rel)
                        assertSafeWriteDestination(targetDir, wsRoot)
                        Files.createDirectories(targetDir)
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (Thread.currentThread().isInterrupted) throw ScanAbortedException("复制已取消")
                        if (System.currentTimeMillis() > deadlineMs) throw ScanAbortedException("复制超时")
                        if (++visited > MAX_VISITED_ENTRIES) {
                            throw ScanAbortedException("目录条目数超过单次复制上限（$MAX_VISITED_ENTRIES）")
                        }
                        val rel = srcPath.relativize(file)
                        val target = dstPath.resolve(rel)
                        assertSafeWriteDestination(target, wsRoot)
                        target.parent?.let {
                            assertSafeWriteDestination(it, wsRoot)
                            Files.createDirectories(it)
                        }
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(file)) {
                            assertSourceSymlinkInsideWorkspace(file, wsRoot)
                            Files.deleteIfExists(target)
                            Files.createSymbolicLink(target, Files.readSymbolicLink(file))
                        } else {
                            Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
                        }
                        return FileVisitResult.CONTINUE
                    }
                },
            )
        }
    }

    /**
     * 将目标路径锚定到规范化工作区根（兼容 macOS `/var -> /private/var` 与 Android `/sdcard -> /storage/emulated/0`），
     * 同时不解析工作区内部路径段上的符号链接，便于后续 `assertSafeWriteDestination` 逐段检查 `NOFOLLOW_LINKS`。
     */
    private fun anchorWritePath(rawPath: String, wsRoot: File): File {
        val trimmed = rawPath.trim()
        val wsCanon = wsRoot.canonicalFile
        if (!trimmed.startsWith("/")) {
            return File(wsCanon, trimmed.removePrefix("./"))
        }
        val wsRawNorm = wsRoot.toPath().toAbsolutePath().normalize()
        val dstAbsNorm = File(trimmed).toPath().toAbsolutePath().normalize()
        return if (dstAbsNorm == wsRawNorm || dstAbsNorm.startsWith(wsRawNorm)) {
            wsCanon.toPath().resolve(wsRawNorm.relativize(dstAbsNorm)).toFile()
        } else {
            dstAbsNorm.toFile()
        }
    }

    internal fun copyPath(srcRaw: String, dstRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val src = resolveValidated(srcRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val rawDstFile = anchorWritePath(dstRaw, wsRoot)
        val dstInput = resolveValidated(dstRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!src.exists() && !Files.isSymbolicLink(src.toPath())) return "ERROR: 源路径不存在: $srcRaw"
        val finalDst = if (dstInput.isDirectory && (src.isFile || src.isDirectory || Files.isSymbolicLink(src.toPath()))) {
            File(rawDstFile, src.name)
        } else {
            rawDstFile
        }
        return runCatching {
            assertSafeWriteDestination(finalDst.toPath(), wsRoot)
            val finalDstCanon = finalDst.canonicalFile
            if (!BuiltinTools.isPathInside(finalDstCanon, wsRoot)) {
                return "ERROR: 目标路径越界"
            }
            if (src.isDirectory && BuiltinTools.isPathInside(finalDstCanon, src)) {
                return "ERROR: 不能将目录复制到其自身内部"
            }
            copyRecursivelySafe(src, finalDst, wsRoot)
            "OK"
        }.getOrElse { "ERROR: 复制失败: ${it.message}" }
    }

    internal fun movePath(srcRaw: String, dstRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val src = resolveValidated(srcRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val rawDstFile = anchorWritePath(dstRaw, wsRoot)
        val dstInput = resolveValidated(dstRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!src.exists()) return "ERROR: 源路径不存在: $srcRaw"
        if (src.canonicalFile == wsRoot.canonicalFile) return "ERROR: 禁止移动工作区目录本身"
        val finalDst = if (dstInput.isDirectory) File(rawDstFile, src.name) else rawDstFile
        return runCatching {
            assertSafeWriteDestination(finalDst.toPath(), wsRoot)
            val finalDstCanon = finalDst.canonicalFile
            if (!BuiltinTools.isPathInside(finalDstCanon, wsRoot)) return "ERROR: 目标路径越界"
            if (src.canonicalFile == finalDstCanon) return "OK"
            if (src.isDirectory && BuiltinTools.isPathInside(finalDstCanon, src)) {
                return "ERROR: 不能将目录移动到其自身内部"
            }
            finalDst.parentFile?.let {
                assertSafeWriteDestination(it.toPath(), wsRoot)
                Files.createDirectories(it.toPath())
            }
            try {
                Files.move(src.toPath(), finalDst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                copyRecursivelySafe(src, finalDst, wsRoot)
                if (!src.deleteRecursively()) error("跨设备移动后清理源文件失败")
            }
            "OK"
        }.getOrElse { "ERROR: 移动失败: ${it.message}" }
    }

    internal fun mkdirPath(pathRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val rawDir = anchorWritePath(pathRaw, wsRoot)
        resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        return runCatching {
            assertSafeWriteDestination(rawDir.toPath(), wsRoot)
            Files.createDirectories(rawDir.toPath())
            "OK"
        }.getOrElse { "ERROR: 创建目录失败: ${it.message}" }
    }

    internal fun renamePath(pathRaw: String, newNameRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val src = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val newName = newNameRaw.trim()
        if (newName.isEmpty() || newName == "." || newName == ".." ||
            newName.contains('/') || newName.contains('\\') || newName.contains('\u0000') || newName.contains("..")
        ) {
            return "ERROR: 无效的新文件名: $newNameRaw"
        }
        if (!src.exists()) return "ERROR: 路径不存在: $pathRaw"
        if (src.canonicalFile == wsRoot.canonicalFile) return "ERROR: 禁止重命名工作区目录本身"
        val parent = src.parentFile ?: return "ERROR: 无法定位父目录"
        val dst = File(parent, newName).canonicalFile
        if (!BuiltinTools.isPathInside(dst, wsRoot)) return "ERROR: 目标路径越界"
        if (dst == src.canonicalFile) return "OK"
        if (dst.exists()) return "ERROR: 目标文件已存在: $newName"
        return runCatching {
            Files.move(src.toPath(), dst.toPath())
            "OK"
        }.getOrElse { "ERROR: 重命名失败: ${it.message}" }
    }

    private fun isLikelyBinary(file: File): Boolean = runCatching {
        file.inputStream().use { ins ->
            val buf = ByteArray(512)
            val n = ins.read(buf)
            if (n <= 0) return@use false
            for (i in 0 until n) {
                if (buf[i] == 0.toByte()) return@use true
            }
            false
        }
    }.getOrDefault(false)

    private fun formatDisplayPath(file: File, wsRoot: File): String {
        val canon = runCatching { file.canonicalFile }.getOrDefault(file.absoluteFile)
        val wsCanon = runCatching { wsRoot.canonicalFile }.getOrDefault(wsRoot.absoluteFile)
        return if (BuiltinTools.isPathInside(canon, wsCanon) && canon != wsCanon) {
            canon.relativeTo(wsCanon).path
        } else {
            canon.path
        }
    }

    internal fun grepPath(
        pattern: String,
        pathRaw: String?,
        wsRoot: File,
        forbiddenDir: File? = null,
        maxWallMs: Long = MAX_SCAN_WALL_MS,
        maxVisitedEntries: Int = MAX_VISITED_ENTRIES,
    ): String {
        if (pattern.isEmpty()) return "ERROR: pattern 不能为空"
        val target = resolveValidated(pathRaw ?: "", wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 路径不存在: ${pathRaw ?: ""}"
        val regex = try {
            Regex(pattern)
        } catch (_: PatternSyntaxException) {
            Regex.fromLiteral(pattern)
        }
        val out = StringBuilder()
        var matches = 0
        var visited = 0
        var stopReason: String? = null
        val deadlineMs = System.currentTimeMillis() + maxWallMs.coerceAtLeast(100L)

        fun checkBudget(): Boolean {
            if (Thread.currentThread().isInterrupted) {
                stopReason = "操作已取消"
                return false
            }
            if (System.currentTimeMillis() > deadlineMs) {
                stopReason = "搜索超时"
                return false
            }
            if (visited >= maxVisitedEntries) {
                stopReason = "已达最大遍历条目数上限（$maxVisitedEntries）"
                return false
            }
            return true
        }

        fun scanFile(f: File) {
            if (matches >= MAX_GREP_MATCHES || out.length >= MAX_GREP_OUTPUT_CHARS) return
            if (!checkBudget()) return
            if (BuiltinTools.isBlockedVirtualPath(f)) return
            if (!f.isFile || !f.canRead() || f.length() > MAX_GREP_FILE_BYTES) return
            if (isLikelyBinary(f)) return
            val label = formatDisplayPath(f, wsRoot)
            try {
                f.bufferedReader(Charsets.UTF_8).use { reader ->
                    var lineNo = 0
                    var charsRead = 0L
                    while (matches < MAX_GREP_MATCHES && out.length < MAX_GREP_OUTPUT_CHARS) {
                        if (!checkBudget()) break
                        val line = reader.readLine() ?: break
                        lineNo++
                        charsRead += line.length.toLong() + 1L
                        if (charsRead > MAX_GREP_FILE_BYTES) break
                        val boundedLine = if (line.length > MAX_GREP_LINE_CHARS) line.substring(0, MAX_GREP_LINE_CHARS) else line
                        val matched = regex.containsMatchIn(DeadlineCharSequence(boundedLine, deadlineMs))
                        if (matched) {
                            out.append(label).append(':').append(lineNo).append(':').append(line.take(300)).append('\n')
                            matches++
                        }
                    }
                }
            } catch (abort: ScanAbortedException) {
                stopReason = abort.message ?: "正则匹配超时"
            } catch (_: Exception) {
                // 跳过不可读或编码异常文件
            }
        }

        if (target.isFile) {
            visited++
            scanFile(target)
        } else {
            runCatching {
                Files.walkFileTree(
                    target.toPath(),
                    emptySet<FileVisitOption>(),
                    MAX_WALK_DEPTH,
                    object : SimpleFileVisitor<Path>() {
                        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                            if (matches >= MAX_GREP_MATCHES || out.length >= MAX_GREP_OUTPUT_CHARS) {
                                return FileVisitResult.TERMINATE
                            }
                            if (!checkBudget()) return FileVisitResult.TERMINATE
                            visited++
                            val dirFile = dir.toFile()
                            if (BuiltinTools.isBlockedVirtualPath(dirFile)) return FileVisitResult.SKIP_SUBTREE
                            if (forbiddenDir != null && !BuiltinTools.isPathInside(dirFile, wsRoot) &&
                                BuiltinTools.isPathInside(dirFile, forbiddenDir)
                            ) {
                                return FileVisitResult.SKIP_SUBTREE
                            }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                            if (matches >= MAX_GREP_MATCHES || out.length >= MAX_GREP_OUTPUT_CHARS) {
                                return FileVisitResult.TERMINATE
                            }
                            if (!checkBudget()) return FileVisitResult.TERMINATE
                            visited++
                            if (attrs.isRegularFile && !attrs.isSymbolicLink) {
                                scanFile(file.toFile())
                                if (stopReason != null) return FileVisitResult.TERMINATE
                            }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult =
                            FileVisitResult.CONTINUE
                    },
                )
            }
        }
        val body = out.toString().trimEnd()
        if (body.isBlank()) {
            return if (stopReason != null) "ERROR: $stopReason（无匹配）" else "(无匹配)"
        }
        val combined = if (stopReason != null) "$body\n（已截断：$stopReason）" else body
        return combined.take(MAX_GREP_OUTPUT_CHARS)
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        for (ch in glob) {
            when (ch) {
                '*' -> sb.append(".*")
                '?' -> sb.append('.')
                '\\', '.', '+', '(', ')', '[', ']', '{', '}', '^', '$', '|' -> sb.append('\\').append(ch)
                else -> sb.append(ch)
            }
        }
        sb.append('$')
        return Regex(sb.toString(), RegexOption.IGNORE_CASE)
    }

    internal fun findPath(
        namePattern: String,
        pathRaw: String?,
        wsRoot: File,
        forbiddenDir: File? = null,
        maxWallMs: Long = MAX_SCAN_WALL_MS,
        maxVisitedEntries: Int = MAX_VISITED_ENTRIES,
    ): String {
        val needle = namePattern.trim()
        if (needle.isEmpty()) return "ERROR: name 不能为空"
        val target = resolveValidated(pathRaw ?: "", wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 路径不存在: ${pathRaw ?: ""}"
        val hasWildcard = needle.contains('*') || needle.contains('?')
        val wildcardRegex = if (hasWildcard) globToRegex(needle) else null
        val matcher: (String) -> Boolean = if (wildcardRegex != null) {
            { fileName -> wildcardRegex.matches(fileName) }
        } else {
            { fileName -> fileName.contains(needle, ignoreCase = true) }
        }
        val found = ArrayList<String>()
        val rootPath = target.toPath()
        val deadlineMs = System.currentTimeMillis() + maxWallMs.coerceAtLeast(100L)
        var visited = 0
        var stopReason: String? = null

        fun checkBudget(): Boolean {
            if (Thread.currentThread().isInterrupted) {
                stopReason = "操作已取消"
                return false
            }
            if (System.currentTimeMillis() > deadlineMs) {
                stopReason = "查找超时"
                return false
            }
            if (visited >= maxVisitedEntries) {
                stopReason = "已达最大遍历条目数上限（$maxVisitedEntries）"
                return false
            }
            return true
        }

        runCatching {
            Files.walkFileTree(
                rootPath,
                emptySet<FileVisitOption>(),
                MAX_WALK_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_FIND_RESULTS || !checkBudget()) return FileVisitResult.TERMINATE
                        visited++
                        val dirFile = dir.toFile()
                        if (BuiltinTools.isBlockedVirtualPath(dirFile)) return FileVisitResult.SKIP_SUBTREE
                        if (forbiddenDir != null && !BuiltinTools.isPathInside(dirFile, wsRoot) &&
                            BuiltinTools.isPathInside(dirFile, forbiddenDir)
                        ) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        if (dir != rootPath && matcher(dir.fileName.toString())) {
                            found.add(formatDisplayPath(dirFile, wsRoot))
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_FIND_RESULTS || !checkBudget()) return FileVisitResult.TERMINATE
                        visited++
                        if (matcher(file.fileName.toString())) {
                            found.add(formatDisplayPath(file.toFile(), wsRoot))
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }
        if (found.isEmpty()) {
            return if (stopReason != null) "ERROR: $stopReason（无匹配）" else "(无匹配)"
        }
        val body = found.joinToString("\n")
        return if (stopReason != null) "$body\n（已截断：$stopReason）" else body
    }

    internal fun parseOctalPosixPermissions(mode: String): Set<PosixFilePermission>? {
        val clean = mode.trim()
        if (!MODE_REGEX.matches(clean)) return null
        val tri = clean.takeLast(3)
        val perms = HashSet<PosixFilePermission>()
        val u = tri[0] - '0'
        val g = tri[1] - '0'
        val o = tri[2] - '0'
        if ((u and 4) != 0) perms.add(PosixFilePermission.OWNER_READ)
        if ((u and 2) != 0) perms.add(PosixFilePermission.OWNER_WRITE)
        if ((u and 1) != 0) perms.add(PosixFilePermission.OWNER_EXECUTE)
        if ((g and 4) != 0) perms.add(PosixFilePermission.GROUP_READ)
        if ((g and 2) != 0) perms.add(PosixFilePermission.GROUP_WRITE)
        if ((g and 1) != 0) perms.add(PosixFilePermission.GROUP_EXECUTE)
        if ((o and 4) != 0) perms.add(PosixFilePermission.OTHERS_READ)
        if ((o and 2) != 0) perms.add(PosixFilePermission.OTHERS_WRITE)
        if ((o and 1) != 0) perms.add(PosixFilePermission.OTHERS_EXECUTE)
        return perms
    }

    internal fun chmodPath(pathRaw: String, modeRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val perms = parseOctalPosixPermissions(modeRaw)
            ?: return "ERROR: 无效权限模式: $modeRaw（须为 3-4 位八进制数，如 644/755）"
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 路径不存在: $pathRaw"
        return runCatching {
            try {
                Files.setPosixFilePermissions(target.toPath(), perms)
            } catch (_: UnsupportedOperationException) {
                val ownerOnlyRead = PosixFilePermission.GROUP_READ !in perms && PosixFilePermission.OTHERS_READ !in perms
                val ownerOnlyWrite = PosixFilePermission.GROUP_WRITE !in perms && PosixFilePermission.OTHERS_WRITE !in perms
                val ownerOnlyExec = PosixFilePermission.GROUP_EXECUTE !in perms && PosixFilePermission.OTHERS_EXECUTE !in perms
                target.setReadable(PosixFilePermission.OWNER_READ in perms, ownerOnlyRead)
                target.setWritable(PosixFilePermission.OWNER_WRITE in perms, ownerOnlyWrite)
                target.setExecutable(PosixFilePermission.OWNER_EXECUTE in perms, ownerOnlyExec)
            }
            "OK"
        }.getOrElse { "ERROR: 修改权限失败: ${it.message}" }
    }

    internal fun tailPath(pathRaw: String, lines: Int, wsRoot: File, forbiddenDir: File? = null): String {
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 文件不存在: $pathRaw"
        if (!target.isFile) return "ERROR: 路径不是普通文件: $pathRaw"
        if (!target.canRead()) return "ERROR: 无权限读取文件: $pathRaw"
        val n = lines.coerceIn(1, 2000)
        val deadlineMs = System.currentTimeMillis() + MAX_SCAN_WALL_MS
        return runCatching {
            RandomAccessFile(target, "r").use { raf ->
                val fileLen = raf.length()
                if (fileLen <= 0L) return@use ""

                val chunks = ArrayList<ByteArray>()
                var pos = fileLen
                var totalRead = 0
                var newlineCount = 0

                while (pos > 0L && totalRead < MAX_TAIL_TOTAL_BYTES && newlineCount <= n + 1) {
                    if (Thread.currentThread().isInterrupted || System.currentTimeMillis() > deadlineMs) break
                    val want = minOf(
                        TAIL_CHUNK_BYTES.toLong(),
                        pos,
                        (MAX_TAIL_TOTAL_BYTES - totalRead).toLong(),
                    ).toInt()
                    val startPos = pos - want
                    raf.seek(startPos)
                    val buf = ByteArray(want)
                    var off = 0
                    while (off < want) {
                        val r = raf.read(buf, off, want - off)
                        if (r <= 0) break
                        off += r
                    }
                    if (off <= 0) {
                        pos = startPos
                        continue
                    }
                    val actual = if (off == want) buf else buf.copyOf(off)
                    for (i in 0 until off) {
                        if (actual[i] == '\n'.code.toByte()) newlineCount++
                    }
                    chunks.add(actual)
                    totalRead += off
                    pos = startPos
                }

                if (totalRead == 0) return@use ""
                val merged = ByteArray(totalRead)
                var cursor = 0
                for (idx in chunks.lastIndex downTo 0) {
                    val part = chunks[idx]
                    System.arraycopy(part, 0, merged, cursor, part.size)
                    cursor += part.size
                }

                val text = String(merged, Charsets.UTF_8)
                val slice = if (pos > 0L) {
                    val firstNl = text.indexOf('\n')
                    if (firstNl >= 0) text.substring(firstNl + 1) else text
                } else {
                    text
                }
                val normalizedSlice = slice.removeSuffix("\n").removeSuffix("\r")
                val dq = ArrayDeque<String>(n)
                normalizedSlice.lineSequence().forEach { line ->
                    if (dq.size == n) dq.removeFirst()
                    dq.addLast(line.take(4000))
                }
                dq.joinToString("\n").take(12000)
            }
        }.getOrElse { "ERROR: 读取末尾失败: ${it.message}" }
    }

    internal fun headPath(pathRaw: String, lines: Int, wsRoot: File, forbiddenDir: File? = null): String {
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 文件不存在: $pathRaw"
        if (!target.isFile) return "ERROR: 路径不是普通文件: $pathRaw"
        if (!target.canRead()) return "ERROR: 无权限读取文件: $pathRaw"
        val n = lines.coerceIn(1, 2000)
        val deadlineMs = System.currentTimeMillis() + MAX_SCAN_WALL_MS
        return runCatching {
            val out = ArrayList<String>(minOf(n, 64))
            var charsRead = 0
            target.bufferedReader(Charsets.UTF_8).use { reader ->
                val sb = StringBuilder(256)
                while (out.size < n && charsRead < MAX_HEAD_SCAN_BYTES) {
                    if (Thread.currentThread().isInterrupted || System.currentTimeMillis() > deadlineMs) break
                    val ch = reader.read()
                    if (ch < 0) {
                        if (sb.isNotEmpty()) out.add(sb.toString())
                        break
                    }
                    charsRead++
                    if (ch == '\n'.code) {
                        if (sb.isNotEmpty() && sb[sb.length - 1] == '\r') sb.setLength(sb.length - 1)
                        out.add(sb.toString())
                        sb.setLength(0)
                    } else if (sb.length < 4000) {
                        sb.append(ch.toChar())
                    }
                }
            }
            out.joinToString("\n").take(12000)
        }.getOrElse { "ERROR: 读取开头失败: ${it.message}" }
    }

    internal fun statPath(pathRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val p = target.toPath()
        if (!Files.exists(p, LinkOption.NOFOLLOW_LINKS)) return "ERROR: 路径不存在: $pathRaw"
        return runCatching {
            val basic = Files.readAttributes(p, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            val typeLabel = when {
                basic.isSymbolicLink -> "符号链接"
                basic.isDirectory -> "目录"
                basic.isRegularFile -> "普通文件"
                else -> "其他"
            }
            val permStr = runCatching {
                val posix = Files.readAttributes(p, PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                PosixFilePermissions.toString(posix.permissions())
            }.getOrElse {
                buildString {
                    append(if (target.canRead()) 'r' else '-')
                    append(if (target.canWrite()) 'w' else '-')
                    append(if (target.canExecute()) 'x' else '-')
                }
            }
            val mtime = STAT_TIME_FMT.format(Instant.ofEpochMilli(basic.lastModifiedTime().toMillis()))
            buildString {
                appendLine("路径: ${target.canonicalPath}")
                appendLine("类型: $typeLabel")
                appendLine("大小: ${basic.size()} 字节")
                appendLine("权限: $permStr")
                append("修改时间: $mtime")
            }
        }.getOrElse { "ERROR: 读取属性失败: ${it.message}" }
    }

    internal fun wcPath(pathRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 文件不存在: $pathRaw"
        if (!target.isFile) return "ERROR: 路径不是普通文件: $pathRaw"
        if (!target.canRead()) return "ERROR: 无权限读取文件: $pathRaw"
        return runCatching {
            val totalBytes = target.length()
            val deadlineMs = System.currentTimeMillis() + MAX_SCAN_WALL_MS
            var lines = 0L
            var words = 0L
            var inWord = false
            var scanned = 0L
            var capped = false
            BufferedInputStream(target.inputStream(), 16 * 1024).use { ins ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted || System.currentTimeMillis() > deadlineMs) {
                        capped = true
                        break
                    }
                    val n = ins.read(buf)
                    if (n < 0) break
                    for (i in 0 until n) {
                        val b = buf[i].toInt() and 0xFF
                        if (b == '\n'.code) lines++
                        val isWs = b == ' '.code || b == '\n'.code || b == '\r'.code || b == '\t'.code || b == 0x0B || b == 0x0C
                        if (isWs) {
                            inWord = false
                        } else if (!inWord) {
                            words++
                            inWord = true
                        }
                    }
                    scanned += n
                    if (scanned >= MAX_WC_SCAN_BYTES) {
                        capped = true
                        break
                    }
                }
            }
            val suffix = if (capped) "（仅统计前 ${MAX_WC_SCAN_BYTES / (1024 * 1024)}MB）" else ""
            "$lines $words $totalBytes ${target.name}$suffix"
        }.getOrElse { "ERROR: 统计失败: ${it.message}" }
    }

    val fsCopy = ToolDef(
        name = "fs_copy",
        description = "复制文件或目录（递归）。相对路径=工作区",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("src", obj { put("type", "string") }); put("dst", obj { put("type", "string") })
            })
            put("required", req("src", "dst"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val src = JsonArg.string(args, "src") ?: return@ToolDef "ERROR: 缺少 src"
        val dst = JsonArg.string(args, "dst") ?: return@ToolDef "ERROR: 缺少 dst"
        copyPath(src, dst, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsMove = ToolDef(
        name = "fs_move",
        description = "移动/剪切文件或目录。相对路径=工作区",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("src", obj { put("type", "string") }); put("dst", obj { put("type", "string") })
            })
            put("required", req("src", "dst"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val src = JsonArg.string(args, "src") ?: return@ToolDef "ERROR: 缺少 src"
        val dst = JsonArg.string(args, "dst") ?: return@ToolDef "ERROR: 缺少 dst"
        movePath(src, dst, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsMkdir = ToolDef(
        name = "fs_mkdir",
        description = "创建目录（递归）。相对路径=工作区",
        parameters = obj {
            put("type", "object"); put("properties", obj { put("path", obj { put("type", "string") }) })
            put("required", req("path"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        mkdirPath(path, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsRename = ToolDef(
        name = "fs_rename",
        description = "重命名文件或目录",
        parameters = obj {
            put("type", "object")
            put("properties", obj { put("path", obj { put("type", "string") }); put("newName", obj { put("type", "string") }) })
            put("required", req("path", "newName"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val name = JsonArg.string(args, "newName") ?: return@ToolDef "ERROR: 缺少 newName"
        renamePath(path, name, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsGrep = ToolDef(
        name = "fs_grep",
        description = "在文件/目录中搜索文本内容（递归，含行号）。find 搜文件名，grep 搜内容",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("pattern", obj { put("type", "string"); put("description", "搜索文本（支持正则）") })
                put("path", obj { put("type", "string"); put("description", "文件或目录，默认工作区") })
            })
            put("required", req("pattern"))
        },
    ) { args ->
        val pattern = JsonArg.string(args, "pattern") ?: return@ToolDef "ERROR: 缺少 pattern"
        val path = JsonArg.string(args, "path")
        grepPath(pattern, path, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsFind = ToolDef(
        name = "fs_find",
        description = "按名称查找文件（递归）。默认工作区，可指定起始目录",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("name", obj { put("type", "string"); put("description", "文件名关键字或通配符如 *.txt") })
                put("path", obj { put("type", "string"); put("description", "起始目录，默认工作区（工作区外路径受 Android 应用沙箱限制）") })
            })
            put("required", req("name"))
        },
    ) { args ->
        val name = JsonArg.string(args, "name") ?: return@ToolDef "ERROR: 缺少 name"
        val path = JsonArg.string(args, "path")
        findPath(name, path, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsChmod = ToolDef(
        name = "fs_chmod",
        description = "修改文件权限（如 644/755）。仅限应用沙箱与可写工作区路径",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string") }); put("mode", obj { put("type", "string"); put("description", "八进制权限，如 755") })
            })
            put("required", req("path", "mode"))
        },
        risk = ToolDef.Risk.MEDIUM,
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val mode = JsonArg.string(args, "mode") ?: "644"
        chmodPath(path, mode, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsTail = ToolDef(
        name = "fs_tail",
        description = "读取文件末尾 N 行（日志常用）",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string") }); put("lines", obj { put("type", "integer"); put("description", "行数，默认 50") })
            })
            put("required", req("path"))
        },
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val n = JsonArg.int(args, "lines") ?: 50
        tailPath(path, n, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsHead = ToolDef(
        name = "fs_head",
        description = "读取文件开头 N 行",
        parameters = obj {
            put("type", "object")
            put("properties", obj {
                put("path", obj { put("type", "string") }); put("lines", obj { put("type", "integer") })
            })
            put("required", req("path"))
        },
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        val n = JsonArg.int(args, "lines") ?: 50
        headPath(path, n, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsStat = ToolDef(
        name = "fs_stat",
        description = "查看文件详细信息（大小/权限/修改时间）",
        parameters = obj {
            put("type", "object"); put("properties", obj { put("path", obj { put("type", "string") }) })
            put("required", req("path"))
        },
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        statPath(path, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val fsWc = ToolDef(
        name = "fs_wc",
        description = "统计文件行数/字数/字节数",
        parameters = obj {
            put("type", "object"); put("properties", obj { put("path", obj { put("type", "string") }) })
            put("required", req("path"))
        },
    ) { args ->
        val path = JsonArg.string(args, "path") ?: return@ToolDef "ERROR: 缺少 path"
        wcPath(path, BuiltinTools.workspaceRoot(), appPrivateDataDir())
    }

    val all = listOf(fsCopy, fsMove, fsMkdir, fsRename, fsGrep, fsFind, fsChmod, fsTail, fsHead, fsStat, fsWc)
}
