package cn.adgry.maling.preview

import cn.adgry.maling.data.FileCheckpointRepo
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

enum class ArchiveKind(val badgeLabel: String) {
    ZIP("ZIP"),
    TAR("TAR"),
    TAR_GZ("TAR.GZ"),
}

data class ArchiveEntryInfo(
    val name: String,
    val sizeBytes: Long,
    val compressedBytes: Long,
    val isDir: Boolean,
    val modifiedMs: Long = 0L,
    val isSymlink: Boolean = false,
)

data class ArchiveListing(
    val kind: ArchiveKind,
    val entries: List<ArchiveEntryInfo>,
    val totalUncompressedBytes: Long,
    val archiveFileBytes: Long,
    val truncated: Boolean = false,
) {
    /** 估算压缩节省百分比（0..99），无法计算时返回 null */
    val savedPercent: Int?
        get() {
            if (totalUncompressedBytes <= 0L || archiveFileBytes <= 0L) return null
            if (archiveFileBytes >= totalUncompressedBytes) return 0
            return (((totalUncompressedBytes - archiveFileBytes) * 100L) / totalUncompressedBytes)
                .toInt()
                .coerceIn(0, 99)
        }
}

data class ArchivePeekResult(
    val entryName: String,
    val text: String,
    val truncated: Boolean,
    val isBinary: Boolean,
)

data class ArchiveExtractResult(
    val outputDir: File,
    val relativeDirName: String,
    val extractedFiles: Int,
    val extractedBytes: Long,
    val skippedCount: Int = 0,
)

/**
 * Wave 8A 纯 JVM 离线压缩包检查与安全解压引擎（0 第三方依赖）。
 *
 * - 支持 `.zip` / `.jar` / `.apk` / `.aar` / `.tar` / `.tar.gz` / `.tgz`；
 * - POSIX ustar + GNU LongName (`'L'`) + PAX (`'x'`) TAR 流式解析；
 * - 全链路安全防护：规范化路径 containment（阻断 Zip-Slip / Tar-Slip 相对与绝对越界）、
 *   拒绝符号链接/硬链接（TAR `'1'`/`'2'`）、1000 条目上限、100 MB 解压总量上限与压缩比炸弹上限。
 */
object ArchiveInspector {

    const val MAX_ENTRIES = 1_000
    const val MAX_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L
    const val MAX_SINGLE_ENTRY_BYTES = 50L * 1024L * 1024L
    const val MAX_PEEK_BYTES = 128 * 1024
    const val MAX_COMPRESSION_RATIO = 100.0
    private const val RATIO_CHECK_MIN_BYTES = 256L * 1024L
    private const val TAR_BLOCK_SIZE = 512

    private val ZIP_EXTS = setOf("zip", "jar", "apk", "aar", "war", "aab")
    private val TAR_GZ_EXTS = setOf("tgz")
    private val UNSAFE_DIR_CHARS_REGEX = Regex("[^\\p{L}\\p{N}._-]+")

    fun detectKind(file: File): ArchiveKind? {
        val lowerName = file.name.lowercase(Locale.ROOT)
        val ext = file.extension.lowercase(Locale.ROOT)
        return when {
            lowerName.endsWith(".tar.gz") || ext in TAR_GZ_EXTS -> ArchiveKind.TAR_GZ
            ext == "tar" -> ArchiveKind.TAR
            ext in ZIP_EXTS -> ArchiveKind.ZIP
            file.isFile -> detectByMagic(file)
            else -> null
        }
    }

    fun isSupportedArchive(file: File): Boolean = detectKind(file) != null

    private fun detectByMagic(file: File): ArchiveKind? = runCatching {
        val head = ByteArray(4)
        val n = file.inputStream().use { it.read(head) }
        if (n >= 4 && head[0] == 0x50.toByte() && head[1] == 0x4B.toByte() &&
            (head[2] == 0x03.toByte() || head[2] == 0x05.toByte())
        ) {
            ArchiveKind.ZIP
        } else if (n >= 2 && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()) {
            ArchiveKind.TAR_GZ
        } else {
            null
        }
    }.getOrNull()

    /**
     * 列出压缩包条目（安全上限内流式读取，不解包到磁盘）。
     */
    fun listEntries(
        archiveFile: File,
        maxEntries: Int = MAX_ENTRIES,
    ): Result<ArchiveListing> = runCatching {
        require(archiveFile.isFile) { "压缩包文件不存在：${archiveFile.name}" }
        val kind = detectKind(archiveFile)
            ?: throw IllegalArgumentException("不支持的压缩包格式：${archiveFile.name}")
        val limit = maxEntries.coerceAtLeast(1)
        val entries = ArrayList<ArchiveEntryInfo>()
        var totalUncompressed = 0L
        var truncated = false

        when (kind) {
            ArchiveKind.ZIP -> {
                ZipFile(archiveFile).use { zf ->
                    val iter = zf.entries()
                    while (iter.hasMoreElements()) {
                        val ze = iter.nextElement()
                        if (entries.size >= limit) {
                            truncated = true
                            break
                        }
                        val size = ze.size.coerceAtLeast(0L)
                        val comp = ze.compressedSize.coerceAtLeast(0L)
                        entries.add(
                            ArchiveEntryInfo(
                                name = ze.name,
                                sizeBytes = size,
                                compressedBytes = comp,
                                isDir = ze.isDirectory,
                                modifiedMs = ze.time.coerceAtLeast(0L),
                            ),
                        )
                        if (!ze.isDirectory) totalUncompressed += size
                    }
                }
            }
            ArchiveKind.TAR, ArchiveKind.TAR_GZ -> {
                openTarStream(archiveFile, kind).use { tarIn ->
                    forEachTarEntry(tarIn) { header, dataStream ->
                        if (entries.size >= limit) {
                            truncated = true
                            return@forEachTarEntry false
                        }
                        entries.add(
                            ArchiveEntryInfo(
                                name = header.name,
                                sizeBytes = header.size,
                                compressedBytes = 0L,
                                isDir = header.isDir,
                                modifiedMs = header.modifiedMs,
                                isSymlink = header.isLink,
                            ),
                        )
                        if (!header.isDir && !header.isLink) {
                            totalUncompressed += header.size
                        }
                        skipFully(dataStream, header.size)
                        true
                    }
                }
            }
        }

        val sorted = entries.sortedWith(
            compareByDescending<ArchiveEntryInfo> { it.isDir }.thenBy { it.name.lowercase(Locale.ROOT) },
        )
        ArchiveListing(
            kind = kind,
            entries = sorted,
            totalUncompressedBytes = totalUncompressed,
            archiveFileBytes = archiveFile.length(),
            truncated = truncated,
        )
    }

    /**
     * 安全偷看压缩包内单个文本条目（严格限制读取至多 [maxBytes]，自动检测二进制并拒绝符号链接）。
     */
    fun peekTextEntry(
        archiveFile: File,
        entryName: String,
        maxBytes: Int = MAX_PEEK_BYTES,
    ): Result<ArchivePeekResult> = runCatching {
        require(archiveFile.isFile) { "压缩包文件不存在：${archiveFile.name}" }
        val kind = detectKind(archiveFile)
            ?: throw IllegalArgumentException("不支持的压缩包格式：${archiveFile.name}")
        val targetNorm = entryName.trim().replace('\\', '/').trimStart('/')
        require(targetNorm.isNotEmpty()) { "条目路径不能为空" }
        val limit = maxBytes.coerceIn(256, 2 * 1024 * 1024)

        when (kind) {
            ArchiveKind.ZIP -> {
                ZipFile(archiveFile).use { zf ->
                    val direct = zf.getEntry(entryName) ?: zf.getEntry(targetNorm)
                    val matched = direct ?: run {
                        var found: java.util.zip.ZipEntry? = null
                        val iter = zf.entries()
                        var scanned = 0
                        while (iter.hasMoreElements() && scanned < MAX_ENTRIES * 10) {
                            val ze = iter.nextElement()
                            scanned++
                            val curNorm = ze.name.replace('\\', '/').trimStart('/')
                            if (curNorm == targetNorm || ze.name == entryName) {
                                found = ze
                                break
                            }
                        }
                        found
                    }
                    if (matched != null) {
                        if (matched.isDirectory) {
                            throw IllegalArgumentException("无法预览目录条目：$entryName")
                        }
                        return@runCatching zf.getInputStream(matched).use { stream ->
                            readBoundedPeek(matched.name, stream, limit, declaredSize = matched.size)
                        }
                    }
                }
            }
            ArchiveKind.TAR, ArchiveKind.TAR_GZ -> {
                var found: ArchivePeekResult? = null
                openTarStream(archiveFile, kind).use { tarIn ->
                    forEachTarEntry(tarIn) { header, dataStream ->
                        val curNorm = header.name.replace('\\', '/').trimStart('/')
                        if (curNorm == targetNorm || header.name == entryName) {
                            if (header.isLink) {
                                throw SecurityException("拒绝预览压缩包内的符号链接条目：${header.name}")
                            }
                            if (header.isDir) {
                                throw IllegalArgumentException("无法预览目录条目：${header.name}")
                            }
                            found = readBoundedPeek(header.name, dataStream, limit, declaredSize = header.size)
                            return@forEachTarEntry false
                        }
                        skipFully(dataStream, header.size)
                        true
                    }
                }
                found?.let { return@runCatching it }
            }
        }
        throw IllegalArgumentException("未在压缩包中找到条目：$entryName")
    }

    /**
     * 将压缩包安全解压到目标目录 [targetDir]：
     * - 校验每条路径均落在 `targetDir.canonicalFile + File.separator` 之内；
     * - 拒绝绝对路径、`..` 穿越、反斜杠绕过及 TAR 符号链接/硬链接；
     * - 强制条目上限、解压总字节上限与压缩比炸弹上限，失败时自动清理本次创建的全部残留文件。
     */
    fun extractToDirectory(
        archiveFile: File,
        targetDir: File,
        maxEntries: Int = MAX_ENTRIES,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxCompressionRatio: Double = MAX_COMPRESSION_RATIO,
    ): Result<ArchiveExtractResult> = runCatching {
        require(archiveFile.isFile) { "压缩包文件不存在：${archiveFile.name}" }
        val kind = detectKind(archiveFile)
            ?: throw IllegalArgumentException("不支持的压缩包格式：${archiveFile.name}")
        val dirExistedBefore = targetDir.exists()
        if (!targetDir.exists() && !targetDir.mkdirs()) {
            throw IllegalStateException("无法创建解压目标目录：${targetDir.absolutePath}")
        }
        val rootCanon = targetDir.canonicalFile
        val rootPrefix = dirPrefix(rootCanon)
        val archiveBytes = archiveFile.length().coerceAtLeast(1L)
        val entryLimit = maxEntries.coerceAtLeast(1)
        val totalByteLimit = maxUncompressedBytes.coerceAtLeast(1024L)
        val ratioMinThreshold = minOf(RATIO_CHECK_MIN_BYTES, totalByteLimit / 4L).coerceAtLeast(1024L)

        var entryCount = 0
        var extractedFiles = 0
        var totalBytes = 0L
        var skippedCount = 0
        val createdFiles = ArrayList<File>()
        val createdDirs = ArrayList<File>()

        fun checkRatioBomb(uncompressedSoFar: Long) {
            if (maxCompressionRatio > 0.0 && uncompressedSoFar >= ratioMinThreshold) {
                val ratio = uncompressedSoFar.toDouble() / archiveBytes.toDouble()
                if (ratio > maxCompressionRatio) {
                    throw SecurityException(
                        "压缩比异常（${String.format(Locale.US, "%.1f", ratio)}x > ${maxCompressionRatio.toInt()}x），疑似压缩炸弹已中止解压",
                    )
                }
            }
        }

        fun resolveSafeOutput(rawEntryName: String): File {
            val safeRel = validateArchiveEntryPath(rawEntryName).getOrThrow()
            val candidate = File(rootCanon, safeRel)
            val candCanon = candidate.canonicalFile
            if (candCanon == rootCanon || !candCanon.path.startsWith(rootPrefix)) {
                throw SecurityException("检测到路径穿越越界条目：$rawEntryName")
            }
            return candCanon
        }

        fun ensureParentsSafe(file: File) {
            var parent = file.parentFile
            val toCreate = ArrayList<File>()
            while (parent != null && parent.canonicalFile != rootCanon) {
                val pc = parent.canonicalFile
                if (!pc.path.startsWith(rootPrefix)) {
                    throw SecurityException("解压父目录越界：${file.name}")
                }
                if (!pc.exists()) toCreate.add(pc)
                parent = pc.parentFile
            }
            for (d in toCreate.asReversed()) {
                if (d.mkdir()) createdDirs.add(d)
            }
        }

        fun copyBounded(input: InputStream, dest: File, declaredSize: Long) {
            if (declaredSize > MAX_SINGLE_ENTRY_BYTES) {
                throw SecurityException("单文件体积超过 50 MB 安全上限：${dest.name}")
            }
            ensureParentsSafe(dest)
            val existedBefore = dest.exists()
            if (!existedBefore) createdFiles.add(dest)
            val buf = ByteArray(8192)
            var fileWritten = 0L
            dest.outputStream().buffered().use { out ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    if (n == 0) continue
                    fileWritten += n
                    totalBytes += n
                    if (fileWritten > MAX_SINGLE_ENTRY_BYTES) {
                        throw SecurityException("单文件解压体积超过 50 MB 安全上限：${dest.name}")
                    }
                    if (totalBytes > totalByteLimit) {
                        throw SecurityException("解压总大小超过安全上限（${formatLimitLabel(totalByteLimit)}），已中止")
                    }
                    checkRatioBomb(totalBytes)
                    out.write(buf, 0, n)
                }
                out.flush()
            }
            extractedFiles++
        }

        try {
            when (kind) {
                ArchiveKind.ZIP -> {
                    ZipInputStream(BufferedInputStream(archiveFile.inputStream())).use { zis ->
                        while (true) {
                            val ze = zis.nextEntry ?: break
                            val rawName = ze.name
                            if (isIgnorableRootDot(rawName)) {
                                skippedCount++
                                zis.closeEntry()
                                continue
                            }
                            entryCount++
                            if (entryCount > entryLimit) {
                                throw SecurityException("压缩包条目数超过安全上限（$entryLimit），已中止解压")
                            }
                            val outTarget = resolveSafeOutput(rawName)
                            if (ze.isDirectory) {
                                if (!outTarget.exists() && outTarget.mkdirs()) {
                                    createdDirs.add(outTarget)
                                }
                            } else {
                                copyBounded(zis, outTarget, ze.size)
                            }
                            zis.closeEntry()
                        }
                    }
                }
                ArchiveKind.TAR, ArchiveKind.TAR_GZ -> {
                    openTarStream(archiveFile, kind).use { tarIn ->
                        forEachTarEntry(tarIn) { header, dataStream ->
                            val rawName = header.name
                            if (header.isLink) {
                                throw SecurityException("拒绝解压不安全的符号链接或硬链接：$rawName")
                            }
                            if (isIgnorableRootDot(rawName)) {
                                skippedCount++
                                skipFully(dataStream, header.size)
                                return@forEachTarEntry true
                            }
                            entryCount++
                            if (entryCount > entryLimit) {
                                throw SecurityException("压缩包条目数超过安全上限（$entryLimit），已中止解压")
                            }
                            val outTarget = resolveSafeOutput(rawName)
                            if (header.isDir) {
                                if (!outTarget.exists() && outTarget.mkdirs()) {
                                    createdDirs.add(outTarget)
                                }
                                skipFully(dataStream, header.size)
                            } else {
                                copyBounded(dataStream, outTarget, header.size)
                            }
                            true
                        }
                    }
                }
            }

            ArchiveExtractResult(
                outputDir = rootCanon,
                relativeDirName = rootCanon.name,
                extractedFiles = extractedFiles,
                extractedBytes = totalBytes,
                skippedCount = skippedCount,
            )
        } catch (err: Throwable) {
            // 解压失败或触发安全拦截时回滚本次写入的所有文件与目录
            createdFiles.asReversed().forEach { runCatching { it.delete() } }
            createdDirs.asReversed().forEach { runCatching { it.delete() } }
            if (!dirExistedBefore) {
                runCatching { targetDir.deleteRecursively() }
            }
            throw err
        }
    }

    /**
     * 在工作区内自动分配唯一安全子目录 `<stem>_extracted` 并执行安全解压。
     */
    fun extractToWorkspaceSubdir(
        archiveFile: File,
        workspaceRoot: File,
    ): Result<ArchiveExtractResult> = runCatching {
        val wsCanon = workspaceRoot.canonicalFile
        if (!wsCanon.exists()) wsCanon.mkdirs()
        val wsPrefix = dirPrefix(wsCanon)
        val stem = sanitizeExtractDirStem(archiveFile.name)
        var candidate = File(wsCanon, "${stem}_extracted")
        var idx = 1
        while (candidate.exists()) {
            candidate = File(wsCanon, "${stem}_extracted($idx)")
            idx++
        }
        val candCanon = candidate.canonicalFile
        if (candCanon == wsCanon || !candCanon.path.startsWith(wsPrefix)) {
            throw SecurityException("无法在工作区内创建安全解压目录")
        }
        val res = extractToDirectory(archiveFile, candCanon).getOrThrow()
        val rel = candCanon.relativeTo(wsCanon).invariantSeparatorsPath
        res.copy(relativeDirName = rel)
    }

    internal fun validateArchiveEntryPath(rawName: String): Result<String> = runCatching {
        if (rawName.contains('\u0000') || rawName.any { it.code < 0x20 || it.code == 0x7F }) {
            throw SecurityException("压缩包路径含非法控制字符：$rawName")
        }
        val normalized = rawName.replace('\\', '/')
        if (normalized.startsWith("/")) {
            throw SecurityException("压缩包路径禁止使用绝对路径：$rawName")
        }
        if (normalized.length >= 2 && normalized[0].isLetter() && normalized[1] == ':') {
            throw SecurityException("压缩包路径禁止包含盘符：$rawName")
        }
        val cleanSegments = ArrayList<String>()
        for (seg in normalized.split('/')) {
            if (seg.isEmpty() || seg == ".") continue
            if (seg == "..") {
                throw SecurityException("检测到路径穿越（..）：$rawName")
            }
            cleanSegments.add(seg)
        }
        if (cleanSegments.isEmpty()) {
            throw SecurityException("压缩包条目路径无效：$rawName")
        }
        cleanSegments.joinToString("/")
    }

    private fun isIgnorableRootDot(rawName: String): Boolean {
        val n = rawName.replace('\\', '/').trim()
        return n.isEmpty() || n == "." || n == "./"
    }

    private fun sanitizeExtractDirStem(fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        val stripped = when {
            lower.endsWith(".tar.gz") -> fileName.dropLast(7)
            else -> fileName.substringBeforeLast('.', fileName)
        }
        return UNSAFE_DIR_CHARS_REGEX.replace(stripped, "_")
            .trim('.', '_', '-')
            .take(40)
            .ifBlank { "archive" }
    }

    private fun readBoundedPeek(
        entryName: String,
        input: InputStream,
        maxBytes: Int,
        declaredSize: Long,
    ): ArchivePeekResult {
        val baos = ByteArrayOutputStream(minOf(maxBytes, 16_384))
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            val want = minOf(buf.size, (maxBytes - total) + 1)
            val n = input.read(buf, 0, want)
            if (n < 0) break
            if (total + n > maxBytes) {
                val remain = maxBytes - total
                if (remain > 0) baos.write(buf, 0, remain)
                truncated = true
                break
            }
            baos.write(buf, 0, n)
            total += n
        }
        val bytes = baos.toByteArray()
        val isFull = !truncated && (declaredSize < 0L || bytes.size.toLong() == declaredSize)
        val binary = FileCheckpointRepo.isBinarySample(bytes, bytes.size, isFullFile = isFull)
        if (binary) {
            return ArchivePeekResult(
                entryName = entryName,
                text = "",
                truncated = truncated,
                isBinary = true,
            )
        }
        val text = String(bytes, StandardCharsets.UTF_8)
        return ArchivePeekResult(
            entryName = entryName,
            text = text,
            truncated = truncated,
            isBinary = false,
        )
    }

    private fun dirPrefix(dirCanon: File): String =
        if (dirCanon.path.endsWith(File.separator)) dirCanon.path else dirCanon.path + File.separator

    private fun formatLimitLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }

    // ============ 轻量 POSIX ustar / GNU / PAX TAR 解析器 ============

    private data class TarHeader(
        val name: String,
        val size: Long,
        val isDir: Boolean,
        val isLink: Boolean,
        val modifiedMs: Long,
    )

    private fun openTarStream(file: File, kind: ArchiveKind): InputStream {
        val buffered = BufferedInputStream(file.inputStream())
        return if (kind == ArchiveKind.TAR_GZ) BufferedInputStream(GZIPInputStream(buffered)) else buffered
    }

    private fun forEachTarEntry(
        tarIn: InputStream,
        onEntry: (header: TarHeader, entryStream: InputStream) -> Boolean,
    ) {
        val block = ByteArray(TAR_BLOCK_SIZE)
        var nextLongName: String? = null
        var nextPaxPath: String? = null
        var nextPaxSize: Long? = null

        while (true) {
            val read = readFully(tarIn, block)
            if (read == 0) break
            if (read < TAR_BLOCK_SIZE) break
            if (isAllZero(block)) break

            val typeFlag = block[156].toInt().toChar()
            val rawName = readTarString(block, 0, 100)
            val prefix = readTarString(block, 345, 155)
            val baseName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            val rawSize = parseTarOctalOrBase256(block, 124, 12)
            val mtimeSec = parseTarOctalOrBase256(block, 136, 12)
            val entrySize = (nextPaxSize ?: rawSize).coerceAtLeast(0L)
            val padding = ((TAR_BLOCK_SIZE - (entrySize % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE).toInt()

            when (typeFlag) {
                'L' -> {
                    // GNU long filename
                    if (entrySize > 256 * 1024L) throw SecurityException("TAR 长文件名扩展头过大")
                    val bytes = readExactBounded(tarIn, entrySize, 64 * 1024)
                    nextLongName = String(bytes, StandardCharsets.UTF_8).trimEnd('\u0000')
                    if (padding > 0) skipFully(tarIn, padding.toLong())
                    continue
                }
                'K' -> {
                    // GNU long linkname: skip payload
                    if (entrySize > 256 * 1024L) throw SecurityException("TAR 长链接名扩展头过大")
                    skipFully(tarIn, entrySize + padding)
                    continue
                }
                'x', 'g' -> {
                    // PAX extended header
                    if (entrySize > 256 * 1024L) throw SecurityException("TAR PAX 扩展头过大")
                    val bytes = readExactBounded(tarIn, entrySize, 64 * 1024)
                    if (typeFlag == 'x') {
                        val pax = parsePaxAttributes(String(bytes, StandardCharsets.UTF_8))
                        pax["path"]?.let { nextPaxPath = it }
                        pax["size"]?.toLongOrNull()?.let { nextPaxSize = it }
                    }
                    if (padding > 0) skipFully(tarIn, padding.toLong())
                    continue
                }
            }

            val resolvedName = nextPaxPath ?: nextLongName ?: baseName
            nextLongName = null
            nextPaxPath = null
            nextPaxSize = null

            val isLink = typeFlag == '1' || typeFlag == '2'
            val isDir = typeFlag == '5' || (!isLink && resolvedName.endsWith("/"))
            val header = TarHeader(
                name = resolvedName,
                size = entrySize,
                isDir = isDir,
                isLink = isLink,
                modifiedMs = mtimeSec * 1000L,
            )

            val boundedStream = LimitedInputStream(tarIn, entrySize)
            val keepGoing = onEntry(header, boundedStream)
            if (!keepGoing) break
            // 确保当前条目数据与 512 字节对齐填充被完整消费
            val unread = boundedStream.remaining
            if (unread > 0L) skipFully(tarIn, unread)
            if (padding > 0) skipFully(tarIn, padding.toLong())
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readExactBounded(input: InputStream, size: Long, maxAllow: Int): ByteArray {
        val toRead = minOf(size, maxAllow.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(toRead)
        var off = 0
        while (off < toRead) {
            val n = input.read(buf, off, toRead - off)
            if (n < 0) break
            off += n
        }
        if (size > toRead) skipFully(input, size - toRead)
        return if (off == toRead) buf else buf.copyOf(off)
    }

    private fun skipFully(input: InputStream, bytes: Long) {
        var rem = bytes
        val scratch = ByteArray(4096)
        while (rem > 0L) {
            val skipped = input.skip(rem)
            if (skipped > 0L) {
                rem -= skipped
            } else {
                val n = input.read(scratch, 0, minOf(scratch.size.toLong(), rem).toInt())
                if (n < 0) break
                rem -= n
            }
        }
    }

    private fun isAllZero(buf: ByteArray): Boolean {
        for (b in buf) if (b.toInt() != 0) return false
        return true
    }

    private fun readTarString(buf: ByteArray, offset: Int, length: Int): String {
        var end = offset
        val max = (offset + length).coerceAtMost(buf.size)
        while (end < max && buf[end].toInt() != 0) end++
        return String(buf, offset, end - offset, StandardCharsets.UTF_8)
    }

    private fun parseTarOctalOrBase256(buf: ByteArray, offset: Int, length: Int): Long {
        val first = buf[offset].toInt() and 0xFF
        if ((first and 0x80) != 0) {
            var value = (first and 0x7F).toLong()
            for (i in 1 until length) {
                value = (value shl 8) or (buf[offset + i].toInt() and 0xFF).toLong()
            }
            return value
        }
        var value = 0L
        val end = offset + length
        var i = offset
        while (i < end && (buf[i].toInt() == ' '.code || buf[i].toInt() == 0)) i++
        while (i < end) {
            val b = buf[i].toInt()
            if (b == 0 || b == ' '.code) break
            if (b in '0'.code..'7'.code) {
                value = (value shl 3) + (b - '0'.code)
            }
            i++
        }
        return value
    }

    private fun parsePaxAttributes(raw: String): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var idx = 0
        while (idx < raw.length) {
            val sp = raw.indexOf(' ', idx)
            if (sp <= idx) break
            val recLen = raw.substring(idx, sp).toIntOrNull() ?: break
            if (recLen <= 0) break
            val end = (idx + recLen).coerceAtMost(raw.length)
            val body = raw.substring(sp + 1, end).trimEnd('\n')
            val eq = body.indexOf('=')
            if (eq > 0) {
                map[body.substring(0, eq)] = body.substring(eq + 1)
            }
            idx = end
        }
        return map
    }

    private class LimitedInputStream(
        private val delegate: InputStream,
        limit: Long,
    ) : InputStream() {
        var remaining: Long = limit.coerceAtLeast(0L)
            private set

        override fun read(): Int {
            if (remaining <= 0L) return -1
            val b = delegate.read()
            if (b >= 0) remaining--
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (remaining <= 0L) return -1
            val want = minOf(len.toLong(), remaining).toInt()
            val n = delegate.read(b, off, want)
            if (n > 0) remaining -= n
            return n
        }
    }
}
