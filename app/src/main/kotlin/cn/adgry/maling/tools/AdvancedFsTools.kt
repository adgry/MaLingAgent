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
    private const val MAX_GREP_FILE_BYTES = 5L * 1024L * 1024L
    private const val MAX_GREP_MATCHES = 100
    private const val MAX_GREP_OUTPUT_CHARS = 16_000
    private const val MAX_FIND_RESULTS = 80
    private const val MAX_TAIL_WINDOW_BYTES = 4L * 1024L * 1024L
    private const val MAX_WC_SCAN_BYTES = 32L * 1024L * 1024L
    private val MODE_REGEX = Regex("^[0-7]{3,4}$")
    private val STAT_TIME_FMT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

    private fun obj(block: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = buildJsonObject(block)
    private fun req(vararg names: String) = buildJsonArray { names.forEach { add(JsonPrimitive(it)) } }

    private fun appPrivateDataDir(): File? = BuiltinTools.appPrivateDataDir()

    /** 解析并验证路径：相对路径严禁越出工作区，写操作严禁触碰应用内部私有配置目录 */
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
        val resolved = if (trimmed.isEmpty()) {
            wsRoot.canonicalFile
        } else {
            File(BuiltinTools.resolvePath(trimmed, wsRoot))
        }
        val insideWs = BuiltinTools.isPathInside(resolved, wsRoot)
        if (trimmed.isNotEmpty() && !trimmed.startsWith("/") && !insideWs) {
            return Result.failure(IllegalArgumentException("相对路径禁止越出工作区: $rawPath"))
        }
        if (!insideWs) {
            if (forbiddenPrivateDir != null && BuiltinTools.isPathInside(resolved, forbiddenPrivateDir)) {
                return Result.failure(IllegalArgumentException("禁止访问应用内部私有目录"))
            }
            if (!allowOutsideWorkspace) {
                return Result.failure(IllegalArgumentException("写操作目标路径必须位于工作区内: $rawPath"))
            }
        }
        return Result.success(resolved)
    }

    private fun copyRecursivelySafe(src: File, dst: File) {
        if (Files.isSymbolicLink(src.toPath())) {
            val target = Files.readSymbolicLink(src.toPath())
            dst.parentFile?.mkdirs()
            Files.deleteIfExists(dst.toPath())
            Files.createSymbolicLink(dst.toPath(), target)
            return
        }
        if (src.isFile) {
            dst.parentFile?.mkdirs()
            Files.copy(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            return
        }
        if (src.isDirectory) {
            val srcRoot = src.toPath()
            val dstRoot = dst.toPath()
            Files.walkFileTree(
                srcRoot,
                emptySet<FileVisitOption>(),
                MAX_WALK_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val rel = srcRoot.relativize(dir)
                        Files.createDirectories(dstRoot.resolve(rel))
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        val rel = srcRoot.relativize(file)
                        val target = dstRoot.resolve(rel)
                        target.parent?.let { Files.createDirectories(it) }
                        if (attrs.isSymbolicLink) {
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

    internal fun copyPath(srcRaw: String, dstRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val src = resolveValidated(srcRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val dstInput = resolveValidated(dstRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!src.exists()) return "ERROR: 源路径不存在: $srcRaw"
        val finalDst = if (dstInput.isDirectory && (src.isFile || src.isDirectory)) {
            File(dstInput, src.name).canonicalFile
        } else {
            dstInput
        }
        if (!BuiltinTools.isPathInside(finalDst, wsRoot)) {
            return "ERROR: 目标路径越界"
        }
        if (src.isDirectory && BuiltinTools.isPathInside(finalDst, src)) {
            return "ERROR: 不能将目录复制到其自身内部"
        }
        return runCatching {
            copyRecursivelySafe(src, finalDst)
            "OK"
        }.getOrElse { "ERROR: 复制失败: ${it.message}" }
    }

    internal fun movePath(srcRaw: String, dstRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val src = resolveValidated(srcRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        val dstInput = resolveValidated(dstRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!src.exists()) return "ERROR: 源路径不存在: $srcRaw"
        if (src.canonicalFile == wsRoot.canonicalFile) return "ERROR: 禁止移动工作区目录本身"
        val finalDst = if (dstInput.isDirectory) File(dstInput, src.name).canonicalFile else dstInput
        if (!BuiltinTools.isPathInside(finalDst, wsRoot)) return "ERROR: 目标路径越界"
        if (src.canonicalFile == finalDst.canonicalFile) return "OK"
        if (src.isDirectory && BuiltinTools.isPathInside(finalDst, src)) {
            return "ERROR: 不能将目录移动到其自身内部"
        }
        return runCatching {
            finalDst.parentFile?.mkdirs()
            try {
                Files.move(src.toPath(), finalDst.toPath(), StandardCopyOption.REPLACE_EXISTING)
            } catch (_: Exception) {
                copyRecursivelySafe(src, finalDst)
                if (!src.deleteRecursively()) error("跨设备移动后清理源文件失败")
            }
            "OK"
        }.getOrElse { "ERROR: 移动失败: ${it.message}" }
    }

    internal fun mkdirPath(pathRaw: String, wsRoot: File, forbiddenDir: File? = null): String {
        val dir = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = false, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        return runCatching {
            Files.createDirectories(dir.toPath())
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

    internal fun grepPath(pattern: String, pathRaw: String?, wsRoot: File, forbiddenDir: File? = null): String {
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

        fun scanFile(f: File) {
            if (matches >= MAX_GREP_MATCHES || out.length >= MAX_GREP_OUTPUT_CHARS) return
            if (!f.isFile || !f.canRead() || f.length() > MAX_GREP_FILE_BYTES) return
            if (isLikelyBinary(f)) return
            val label = formatDisplayPath(f, wsRoot)
            runCatching {
                f.bufferedReader(Charsets.UTF_8).use { reader ->
                    var lineNo = 0
                    while (matches < MAX_GREP_MATCHES && out.length < MAX_GREP_OUTPUT_CHARS) {
                        val line = reader.readLine() ?: break
                        lineNo++
                        if (regex.containsMatchIn(line)) {
                            out.append(label).append(':').append(lineNo).append(':').append(line.take(300)).append('\n')
                            matches++
                        }
                    }
                }
            }
        }

        if (target.isFile) {
            scanFile(target)
        } else {
            runCatching {
                Files.walkFileTree(
                    target.toPath(),
                    emptySet<FileVisitOption>(),
                    MAX_WALK_DEPTH,
                    object : SimpleFileVisitor<Path>() {
                        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                            if (matches >= MAX_GREP_MATCHES || out.length >= MAX_GREP_OUTPUT_CHARS) {
                                return FileVisitResult.TERMINATE
                            }
                            if (attrs.isRegularFile && !attrs.isSymbolicLink) {
                                scanFile(file.toFile())
                            }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult =
                            FileVisitResult.CONTINUE
                    },
                )
            }
        }
        return out.toString().trimEnd().ifBlank { "(无匹配)" }.take(MAX_GREP_OUTPUT_CHARS)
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

    internal fun findPath(namePattern: String, pathRaw: String?, wsRoot: File, forbiddenDir: File? = null): String {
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
        runCatching {
            Files.walkFileTree(
                rootPath,
                emptySet<FileVisitOption>(),
                MAX_WALK_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_FIND_RESULTS) return FileVisitResult.TERMINATE
                        if (dir != rootPath && matcher(dir.fileName.toString())) {
                            found.add(formatDisplayPath(dir.toFile(), wsRoot))
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_FIND_RESULTS) return FileVisitResult.TERMINATE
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
        return if (found.isEmpty()) "(无匹配)" else found.joinToString("\n")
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
        return runCatching {
            val dq = ArrayDeque<String>(n)
            val len = target.length()
            if (len > MAX_TAIL_WINDOW_BYTES) {
                RandomAccessFile(target, "r").use { raf ->
                    raf.seek(len - MAX_TAIL_WINDOW_BYTES)
                    val remaining = ByteArray(MAX_TAIL_WINDOW_BYTES.toInt())
                    raf.readFully(remaining)
                    val text = String(remaining, Charsets.UTF_8)
                    val firstNl = text.indexOf('\n')
                    val slice = if (firstNl >= 0) text.substring(firstNl + 1) else text
                    slice.lineSequence().forEach { line ->
                        if (dq.size == n) dq.removeFirst()
                        dq.addLast(line.take(4000))
                    }
                }
            } else {
                target.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (dq.size == n) dq.removeFirst()
                        dq.addLast(line.take(4000))
                    }
                }
            }
            dq.joinToString("\n").take(12000)
        }.getOrElse { "ERROR: 读取末尾失败: ${it.message}" }
    }

    internal fun headPath(pathRaw: String, lines: Int, wsRoot: File, forbiddenDir: File? = null): String {
        val target = resolveValidated(pathRaw, wsRoot, allowOutsideWorkspace = true, forbiddenPrivateDir = forbiddenDir)
            .getOrElse { return "ERROR: ${it.message}" }
        if (!target.exists()) return "ERROR: 文件不存在: $pathRaw"
        if (!target.isFile) return "ERROR: 路径不是普通文件: $pathRaw"
        if (!target.canRead()) return "ERROR: 无权限读取文件: $pathRaw"
        val n = lines.coerceIn(1, 2000)
        return runCatching {
            val out = ArrayList<String>(minOf(n, 64))
            target.bufferedReader(Charsets.UTF_8).use { reader ->
                while (out.size < n) {
                    val line = reader.readLine() ?: break
                    out.add(line.take(4000))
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
            var lines = 0L
            var words = 0L
            var inWord = false
            var scanned = 0L
            var capped = false
            BufferedInputStream(target.inputStream(), 16 * 1024).use { ins ->
                val buf = ByteArray(16 * 1024)
                while (true) {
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
