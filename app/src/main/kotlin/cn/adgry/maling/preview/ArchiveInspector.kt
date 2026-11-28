package cn.adgry.maling.preview

import cn.adgry.maling.data.FileCheckpointRepo
import kotlinx.coroutines.CancellationException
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
 * Wave 8A / Wave 9 纯 JVM 离线压缩包检查与安全解压引擎（0 第三方依赖）。
 *
 * - 支持 `.zip` / `.jar` / `.apk` / `.aar` / `.tar` / `.tar.gz` / `.tgz`；
 * - POSIX ustar + GNU LongName (`'L'`) + PAX (`'x'`, 严格按 UTF-8 字节长度解析) TAR 流式解析；
 * - 全链路安全防护：规范化路径 containment（阻断 Zip-Slip / Tar-Slip 相对与绝对越界）、
 *   拒绝符号链接/硬链接（TAR `'1'`/`'2'`）及设备/FIFO/稀疏等特殊条目、
 *   全操作（列表/偷看/解压）强制 1000 条目上限、100 MB 解压总量上限、压缩比炸弹上限与取消感知。
 */
object ArchiveInspector {

    const val MAX_ENTRIES = 1_000
    const val MAX_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L
    const val MAX_SINGLE_ENTRY_BYTES = 50L * 1024L * 1024L
    const val MAX_PEEK_BYTES = 128 * 1024
    const val MAX_COMPRESSION_RATIO = 100.0
    private const val RATIO_CHECK_MIN_BYTES = 256L * 1024L
    private const val TAR_BLOCK_SIZE = 512
    private const val MAX_TAR_META_BYTES = 256L * 1024L

    private val ZIP_EXTS = setOf("zip", "jar", "apk", "aar", "war", "aab")
    private val TAR_GZ_EXTS = setOf("tgz")
    private val UNSAFE_DIR_CHARS_REGEX = Regex("[^\\p{L}\\p{N}._-]+")

    private inline fun <T> runCatchingSafe(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun checkCancelled(isCancelled: () -> Boolean) {
        if (isCancelled() || Thread.currentThread().isInterrupted) {
            throw CancellationException("压缩包读取已取消")
        }
    }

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
     * 列出压缩包条目（安全上限内流式读取，不解包到磁盘；对 TAR/TAR.GZ 强制解压字节/压缩比/取消防护）。
     */
    fun listEntries(
        archiveFile: File,
        maxEntries: Int = MAX_ENTRIES,
        maxScanBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxCompressionRatio: Double = MAX_COMPRESSION_RATIO,
        isCancelled: () -> Boolean = { false },
    ): Result<ArchiveListing> = runCatchingSafe {
        require(archiveFile.isFile) { "压缩包文件不存在：${archiveFile.name}" }
        val kind = detectKind(archiveFile)
            ?: throw IllegalArgumentException("不支持的压缩包格式：${archiveFile.name}")
        val limit = maxEntries.coerceAtLeast(1)
        val scanByteLimit = maxScanBytes.coerceAtLeast(1024L)
        val entries = ArrayList<ArchiveEntryInfo>()
        var totalUncompressed = 0L
        var truncated = false

        when (kind) {
            ArchiveKind.ZIP -> {
                ZipFile(archiveFile).use { zf ->
                    val iter = zf.entries()
                    while (iter.hasMoreElements()) {
                        checkCancelled(isCancelled)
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
                openTarStream(
                    file = archiveFile,
                    kind = kind,
                    maxDecompressedBytes = scanByteLimit,
                    maxCompressionRatio = maxCompressionRatio,
                    isCancelled = isCancelled,
                ).use { tarIn ->
                    forEachTarEntry(tarIn, isCancelled) { header, dataStream ->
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
                        if (!header.isDir && !header.isLink && !header.isSpecial) {
                            totalUncompressed += header.size
                        }
                        skipFully(dataStream, header.size, isCancelled)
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
     * 安全偷看压缩包内单个文本条目（严格限制读取至多 [maxBytes]，自动检测二进制、拒绝符号链接/特殊条目，并受炸弹与取消保护）。
     */
    fun peekTextEntry(
        archiveFile: File,
        entryName: String,
        maxBytes: Int = MAX_PEEK_BYTES,
        maxEntries: Int = MAX_ENTRIES,
        maxScanBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxCompressionRatio: Double = MAX_COMPRESSION_RATIO,
        isCancelled: () -> Boolean = { false },
    ): Result<ArchivePeekResult> = runCatchingSafe {
        require(archiveFile.isFile) { "压缩包文件不存在：${archiveFile.name}" }
        val kind = detectKind(archiveFile)
            ?: throw IllegalArgumentException("不支持的压缩包格式：${archiveFile.name}")
        val targetNorm = entryName.trim().replace('\\', '/').trimStart('/')
        require(targetNorm.isNotEmpty()) { "条目路径不能为空" }
        val limit = maxBytes.coerceIn(256, 2 * 1024 * 1024)
        val entryLimit = maxEntries.coerceAtLeast(1)
        val scanByteLimit = maxScanBytes.coerceAtLeast(1024L)

        when (kind) {
            ArchiveKind.ZIP -> {
                ZipFile(archiveFile).use { zf ->
                    checkCancelled(isCancelled)
                    val direct = zf.getEntry(entryName) ?: zf.getEntry(targetNorm)
                    val matched = direct ?: run {
                        var found: java.util.zip.ZipEntry? = null
                        val iter = zf.entries()
                        var scanned = 0
                        val scanCap = maxOf(entryLimit, MAX_ENTRIES)
                        while (iter.hasMoreElements() && scanned < scanCap) {
                            checkCancelled(isCancelled)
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
                        return@runCatchingSafe zf.getInputStream(matched).use { stream ->
                            readBoundedPeek(matched.name, stream, limit, declaredSize = matched.size, isCancelled = isCancelled)
                        }
                    }
                }
            }
            ArchiveKind.TAR, ArchiveKind.TAR_GZ -> {
                var found: ArchivePeekResult? = null
                var scannedEntries = 0
                openTarStream(
                    file = archiveFile,
                    kind = kind,
                    maxDecompressedBytes = scanByteLimit,
                    maxCompressionRatio = maxCompressionRatio,
                    isCancelled = isCancelled,
                ).use { tarIn ->
                    forEachTarEntry(tarIn, isCancelled) { header, dataStream ->
                        scannedEntries++
                        if (scannedEntries > entryLimit) {
                            throw SecurityException("压缩包条目数超过安全上限（$entryLimit），已中止读取")
                        }
                        val curNorm = header.name.replace('\\', '/').trimStart('/')
                        if (curNorm == targetNorm || header.name == entryName) {
                            if (header.isLink) {
                                throw SecurityException("拒绝预览压缩包内的符号链接条目：${header.name}")
                            }
                            if (header.isSpecial) {
                                throw SecurityException("拒绝预览不支持的特殊 TAR 条目类型（'${header.typeFlag}'）：${header.name}")
                            }
                            if (header.isDir) {
                                throw IllegalArgumentException("无法预览目录条目：${header.name}")
                            }
                            found = readBoundedPeek(header.name, dataStream, limit, declaredSize = header.size, isCancelled = isCancelled)
                            return@forEachTarEntry false
                        }
                        skipFully(dataStream, header.size, isCancelled)
                        true
                    }
                }
                found?.let { return@runCatchingSafe it }
            }
        }
        throw IllegalArgumentException("未在压缩包中找到条目：$entryName")
    }

    /**
     * 将压缩包安全解压到目标目录 [targetDir]：
     * - 校验每条路径均落在 `targetDir.canonicalFile + File.separator` 之内；
     * - 拒绝绝对路径、`..` 穿越、反斜杠绕过、TAR 符号链接/硬链接及设备/FIFO/稀疏等特殊条目；
     * - 强制条目上限、解压总字节上限与压缩比炸弹上限，失败或取消时自动清理本次创建的全部残留文件与中间目录。
     */
    fun extractToDirectory(
        archiveFile: File,
        targetDir: File,
        maxEntries: Int = MAX_ENTRIES,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
        maxCompressionRatio: Double = MAX_COMPRESSION_RATIO,
        isCancelled: () -> Boolean = { false },
    ): Result<ArchiveExtractResult> = runCatchingSafe {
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
                    checkCancelled(isCancelled)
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
                            checkCancelled(isCancelled)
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
                                ensureParentsSafe(outTarget)
                                if (!outTarget.exists() && outTarget.mkdir()) {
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
                    // TAR 流本身含 512B 头部与对齐填充，放宽流级上限避免合法小文件误报，同时仍严控解压载荷总量与压缩比炸弹
                    val tarHeaderOverhead = maxOf(64L * 1024L, (entryLimit.toLong() + 4L) * 1024L)
                    val tarStreamCap = minOf(Long.MAX_VALUE / 2, totalByteLimit + tarHeaderOverhead)
                    openTarStream(
                        file = archiveFile,
                        kind = kind,
                        maxDecompressedBytes = tarStreamCap,
                        maxCompressionRatio = maxCompressionRatio,
                        isCancelled = isCancelled,
                    ).use { tarIn ->
                        forEachTarEntry(tarIn, isCancelled) { header, dataStream ->
                            val rawName = header.name
                            if (header.isLink) {
                                throw SecurityException("拒绝解压不安全的符号链接或硬链接：$rawName")
                            }
                            if (header.isSpecial) {
                                throw SecurityException("拒绝解压不支持的特殊 TAR 条目类型（'${header.typeFlag}'）：$rawName")
                            }
                            if (isIgnorableRootDot(rawName)) {
                                skippedCount++
                                skipFully(dataStream, header.size, isCancelled)
                                return@forEachTarEntry true
                            }
                            entryCount++
                            if (entryCount > entryLimit) {
                                throw SecurityException("压缩包条目数超过安全上限（$entryLimit），已中止解压")
                            }
                            val outTarget = resolveSafeOutput(rawName)
                            if (header.isDir) {
                                ensureParentsSafe(outTarget)
                                if (!outTarget.exists() && outTarget.mkdir()) {
                                    createdDirs.add(outTarget)
                                }
                                skipFully(dataStream, header.size, isCancelled)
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
            // 解压失败、取消或触发安全拦截时回滚本次写入的所有文件与目录（含中间父目录）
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
        isCancelled: () -> Boolean = { false },
    ): Result<ArchiveExtractResult> = runCatchingSafe {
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
        val res = extractToDirectory(archiveFile, candCanon, isCancelled = isCancelled).getOrThrow()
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
        isCancelled: () -> Boolean,
    ): ArchivePeekResult {
        val baos = ByteArrayOutputStream(minOf(maxBytes, 16_384))
        val buf = ByteArray(8192)
        var total = 0
        var truncated = false
        while (true) {
            checkCancelled(isCancelled)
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
        val typeFlag: Char,
        val isDir: Boolean,
        val isLink: Boolean,
        val isSpecial: Boolean,
        val modifiedMs: Long,
    )

    private fun openTarStream(
        file: File,
        kind: ArchiveKind,
        maxDecompressedBytes: Long,
        maxCompressionRatio: Double,
        isCancelled: () -> Boolean,
    ): InputStream {
        val buffered = BufferedInputStream(file.inputStream())
        val rawStream: InputStream = if (kind == ArchiveKind.TAR_GZ) {
            BufferedInputStream(GZIPInputStream(buffered))
        } else {
            buffered
        }
        val archiveBytes = file.length().coerceAtLeast(1L)
        val byteLimit = maxDecompressedBytes.coerceAtLeast(1024L)
        val ratioMinThreshold = minOf(RATIO_CHECK_MIN_BYTES, byteLimit / 4L).coerceAtLeast(1024L)
        return BoundedDecompressStream(
            delegate = rawStream,
            archiveBytes = archiveBytes,
            maxBytes = byteLimit,
            maxRatio = maxCompressionRatio,
            ratioMinThreshold = ratioMinThreshold,
            isCancelled = isCancelled,
        )
    }

    private fun forEachTarEntry(
        tarIn: InputStream,
        isCancelled: () -> Boolean,
        onEntry: (header: TarHeader, entryStream: InputStream) -> Boolean,
    ) {
        val block = ByteArray(TAR_BLOCK_SIZE)
        var nextLongName: String? = null
        var nextPaxPath: String? = null
        var nextPaxSize: Long? = null

        while (true) {
            checkCancelled(isCancelled)
            val read = readFully(tarIn, block, isCancelled)
            if (read == 0) break
            if (read < TAR_BLOCK_SIZE) break
            if (isAllZero(block)) break

            val typeFlag = (block[156].toInt() and 0xFF).toChar()
            val rawName = readTarString(block, 0, 100)
            val prefix = readTarString(block, 345, 155)
            val baseName = if (prefix.isNotEmpty()) "$prefix/$rawName" else rawName
            val rawSize = parseTarOctalOrBase256(block, 124, 12)
            val mtimeSec = runCatching { parseTarOctalOrBase256(block, 136, 12) }.getOrDefault(0L)

            // 元数据扩展头必须使用其自身的 rawSize，不能受前一条 PAX size 污染
            if (typeFlag == 'L' || typeFlag == 'K' || typeFlag == 'x' || typeFlag == 'g') {
                if (rawSize > MAX_TAR_META_BYTES) {
                    throw SecurityException("TAR 扩展头过大（$rawSize B），已中止解析")
                }
                val metaPadding = ((TAR_BLOCK_SIZE - (rawSize % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE).toInt()
                when (typeFlag) {
                    'L' -> {
                        val bytes = readExactBounded(tarIn, rawSize, 64 * 1024, isCancelled)
                        nextLongName = String(bytes, StandardCharsets.UTF_8).trimEnd('\u0000')
                        if (metaPadding > 0) skipFully(tarIn, metaPadding.toLong(), isCancelled)
                    }
                    'K' -> {
                        skipFully(tarIn, rawSize + metaPadding, isCancelled)
                    }
                    'x', 'g' -> {
                        val bytes = readExactBounded(tarIn, rawSize, 64 * 1024, isCancelled)
                        if (typeFlag == 'x') {
                            val pax = parsePaxAttributes(bytes)
                            pax["path"]?.let { nextPaxPath = it }
                            pax["size"]?.toLongOrNull()?.let { parsed ->
                                if (parsed < 0L) throw SecurityException("TAR PAX size 非法：$parsed")
                                nextPaxSize = parsed
                            }
                        }
                        if (metaPadding > 0) skipFully(tarIn, metaPadding.toLong(), isCancelled)
                    }
                }
                continue
            }

            val entrySize = (nextPaxSize ?: rawSize).coerceAtLeast(0L)
            val padding = ((TAR_BLOCK_SIZE - (entrySize % TAR_BLOCK_SIZE)) % TAR_BLOCK_SIZE).toInt()
            val resolvedName = nextPaxPath ?: nextLongName ?: baseName
            nextLongName = null
            nextPaxPath = null
            nextPaxSize = null

            val isLink = typeFlag == '1' || typeFlag == '2'
            val isRegular = typeFlag == '0' || typeFlag == '\u0000' || typeFlag == '7'
            val isDir = typeFlag == '5' || (isRegular && resolvedName.endsWith("/"))
            val isSpecial = !isLink && !isRegular && !isDir
            val header = TarHeader(
                name = resolvedName,
                size = entrySize,
                typeFlag = typeFlag,
                isDir = isDir,
                isLink = isLink,
                isSpecial = isSpecial,
                modifiedMs = mtimeSec * 1000L,
            )

            val boundedStream = LimitedInputStream(tarIn, entrySize)
            val keepGoing = onEntry(header, boundedStream)
            if (!keepGoing) break
            // 确保当前条目数据与 512 字节对齐填充被完整消费
            val unread = boundedStream.remaining
            if (unread > 0L) skipFully(tarIn, unread, isCancelled)
            if (padding > 0) skipFully(tarIn, padding.toLong(), isCancelled)
        }
    }

    private fun readFully(input: InputStream, buf: ByteArray, isCancelled: () -> Boolean): Int {
        var total = 0
        while (total < buf.size) {
            checkCancelled(isCancelled)
            val n = input.read(buf, total, buf.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private fun readExactBounded(
        input: InputStream,
        size: Long,
        maxAllow: Int,
        isCancelled: () -> Boolean,
    ): ByteArray {
        val toRead = minOf(size, maxAllow.toLong()).toInt().coerceAtLeast(0)
        val buf = ByteArray(toRead)
        var off = 0
        while (off < toRead) {
            checkCancelled(isCancelled)
            val n = input.read(buf, off, toRead - off)
            if (n < 0) break
            off += n
        }
        if (size > toRead) skipFully(input, size - toRead, isCancelled)
        return if (off == toRead) buf else buf.copyOf(off)
    }

    private fun skipFully(input: InputStream, bytes: Long, isCancelled: () -> Boolean) {
        var rem = bytes
        val scratch = ByteArray(8192)
        while (rem > 0L) {
            checkCancelled(isCancelled)
            val step = minOf(rem, 32_768L)
            val skipped = input.skip(step)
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

    /**
     * 解析 TAR 数值字段（标准八进制或 GNU 正数 base-256）：
     * 严禁负数（`0xFF...`）及超过 63-bit 非负 `Long` 范围的静默溢出。
     */
    internal fun parseTarOctalOrBase256(buf: ByteArray, offset: Int, length: Int): Long {
        if (length <= 0 || offset < 0 || offset + length > buf.size) {
            throw SecurityException("TAR 头部数值字段越界")
        }
        val first = buf[offset].toInt() and 0xFF
        if ((first and 0x80) != 0) {
            if ((first and 0x40) != 0) {
                throw SecurityException("TAR 数值字段非法（不支持负数 base-256）")
            }
            var value = (first and 0x7F).toLong()
            for (i in 1 until length) {
                if (value > (Long.MAX_VALUE ushr 8)) {
                    throw SecurityException("TAR base-256 数值超出 63-bit 安全范围")
                }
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
                if (value > (Long.MAX_VALUE ushr 3)) {
                    throw SecurityException("TAR 八进制数值超出安全范围")
                }
                value = (value shl 3) + (b - '0'.code)
            }
            i++
        }
        return value
    }

    /**
     * 按 POSIX.1-2001 规范直接基于 UTF-8 原始字节偏移解析 PAX 扩展头（`<byteLen> <key>=<value>\n`），
     * 彻底避免中文/Emoji 等多字节 UTF-8 路径在 UTF-16 `String` 索引下越界串行。
     */
    internal fun parsePaxAttributes(bytes: ByteArray): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        var idx = 0
        val n = bytes.size
        while (idx < n) {
            var sp = idx
            while (sp < n && bytes[sp] != 0x20.toByte()) sp++
            if (sp <= idx || sp >= n) break
            val lenStr = String(bytes, idx, sp - idx, StandardCharsets.US_ASCII)
            val recLen = lenStr.toIntOrNull() ?: break
            val headerPrefixLen = (sp - idx) + 1
            if (recLen <= headerPrefixLen || idx + recLen > n) break
            val recEnd = idx + recLen
            val contentEnd = if (recEnd > sp + 1 && bytes[recEnd - 1] == 0x0A.toByte()) recEnd - 1 else recEnd
            var eq = sp + 1
            while (eq < contentEnd && bytes[eq] != 0x3D.toByte()) eq++
            if (eq > sp + 1 && eq < contentEnd) {
                val key = String(bytes, sp + 1, eq - (sp + 1), StandardCharsets.UTF_8)
                val value = String(bytes, eq + 1, contentEnd - (eq + 1), StandardCharsets.UTF_8)
                map[key] = value
            }
            idx = recEnd
        }
        return map
    }

    /**
     * 带总解压字节上限、压缩比炸弹防护与取消检查的流包装器（同时拦截 `read` 与 `skip`，防止 GZIP 炸弹挂死 IO 线程）。
     */
    private class BoundedDecompressStream(
        private val delegate: InputStream,
        private val archiveBytes: Long,
        private val maxBytes: Long,
        private val maxRatio: Double,
        private val ratioMinThreshold: Long,
        private val isCancelled: () -> Boolean,
    ) : InputStream() {
        private var totalRead: Long = 0L

        private fun account(delta: Long) {
            if (delta <= 0L) return
            totalRead += delta
            if (totalRead > maxBytes) {
                throw SecurityException("压缩包解压读取总量超过安全上限（${formatLimitLabel(maxBytes)}），已中止")
            }
            if (maxRatio > 0.0 && totalRead >= ratioMinThreshold) {
                val ratio = totalRead.toDouble() / archiveBytes.toDouble()
                if (ratio > maxRatio) {
                    throw SecurityException(
                        "压缩比异常（${String.format(Locale.US, "%.1f", ratio)}x > ${maxRatio.toInt()}x），疑似压缩炸弹已中止读取",
                    )
                }
            }
        }

        override fun read(): Int {
            checkCancelled(isCancelled)
            val b = delegate.read()
            if (b >= 0) account(1L)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkCancelled(isCancelled)
            val n = delegate.read(b, off, len)
            if (n > 0) account(n.toLong())
            return n
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            checkCancelled(isCancelled)
            val chunk = ByteArray(minOf(n, 32_768L).toInt())
            var skippedTotal = 0L
            var remaining = n
            while (remaining > 0L) {
                checkCancelled(isCancelled)
                val want = minOf(remaining, chunk.size.toLong()).toInt()
                val r = read(chunk, 0, want)
                if (r < 0) break
                skippedTotal += r
                remaining -= r
            }
            return skippedTotal
        }

        override fun close() {
            delegate.close()
        }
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

        override fun skip(n: Long): Long {
            if (remaining <= 0L || n <= 0L) return 0L
            val want = minOf(n, remaining)
            val skipped = delegate.skip(want)
            if (skipped > 0L) remaining -= skipped
            return skipped
        }
    }
}
