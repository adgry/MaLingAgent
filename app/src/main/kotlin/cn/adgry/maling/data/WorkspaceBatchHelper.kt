package cn.adgry.maling.data

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class BatchDeleteResult(
    val deletedPaths: List<String>,
    val failedPaths: List<String>,
)

data class WorkspacePackResult(
    val zipFile: File,
    val fileCount: Int,
    val totalUncompressedBytes: Long,
)

/**
 * Wave 8A 工作区批量操作助手（安全批量删除 + 原子 ZIP 打包分享）。
 *
 * - 批量删除严禁删除工作区根目录或任何越界路径；
 * - 批量打包严格跳过符号链接，校验每条文件落在 `repo.root.canonicalFile + File.separator` 之内，
 *   限制总量 `<= 100 MB` 与文件数 `<= 2000`，并在 `zos.use` 内完成 `fsync` 后原子重命名落盘。
 */
object WorkspaceBatchHelper {

    const val MAX_PACK_TOTAL_BYTES: Long = 100L * 1024L * 1024L
    const val MAX_PACK_FILES: Int = 2_000
    private const val MAX_WALK_DEPTH = 16

    /**
     * 安全批量删除工作区内选中的相对路径集合（绝不删除工作区根目录或任何越界路径）。
     */
    fun batchDelete(
        repo: WorkspaceRepo,
        relPaths: Set<String>,
    ): BatchDeleteResult {
        if (relPaths.isEmpty()) return BatchDeleteResult(emptyList(), emptyList())
        val deleted = ArrayList<String>()
        val failed = ArrayList<String>()
        // 先删深层子路径再删父目录，避免先删父目录导致选中的子路径误报失败
        val ordered = relPaths.sortedByDescending { it.length }
        for (raw in ordered) {
            val trimmed = raw.trim()
            if (isForbiddenRootOrTraversal(trimmed)) {
                failed.add(raw)
                continue
            }
            if (repo.delete(trimmed)) {
                deleted.add(trimmed)
            } else {
                failed.add(raw)
            }
        }
        return BatchDeleteResult(deletedPaths = deleted, failedPaths = failed)
    }

    /**
     * 将工作区内选中的文件与子目录安全打包为 ZIP（通常输出到 `cacheDir/preview_share/`）。
     */
    fun packSelectionToZip(
        repo: WorkspaceRepo,
        relPaths: Set<String>,
        outDir: File,
        archiveName: String? = null,
        maxTotalBytes: Long = MAX_PACK_TOTAL_BYTES,
        maxFiles: Int = MAX_PACK_FILES,
    ): Result<WorkspacePackResult> = runCatching {
        require(relPaths.isNotEmpty()) { "未选择任何要打包的文件" }
        val rootCanon = repo.root.canonicalFile
        val rootPrefix = dirPrefix(rootCanon)
        val byteLimit = maxTotalBytes.coerceAtLeast(1024L)
        val fileLimit = maxFiles.coerceAtLeast(1)

        if (!outDir.exists() && !outDir.mkdirs()) {
            throw IllegalStateException("无法创建打包输出目录：${outDir.absolutePath}")
        }
        val outDirCanon = outDir.canonicalFile
        val outDirPrefix = dirPrefix(outDirCanon)

        val safeZipName = sanitizeZipFileName(archiveName)
        val destZip = File(outDirCanon, safeZipName).canonicalFile
        if (!destZip.path.startsWith(outDirPrefix)) {
            throw SecurityException("打包目标文件名非法：$safeZipName")
        }

        // 收集所有待打包的合法文件（跳过符号链接，去重，严格 containment）
        val collected = LinkedHashMap<String, File>()
        var totalExpectedBytes = 0L

        fun collectFile(file: File) {
            if (Files.isSymbolicLink(file.toPath())) return
            if (!file.isFile) return
            val canon = runCatching { file.canonicalFile }.getOrNull() ?: return
            if (canon == rootCanon || !canon.path.startsWith(rootPrefix)) return
            val rel = runCatching { canon.relativeTo(rootCanon).invariantSeparatorsPath }.getOrNull() ?: return
            if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return
            val key = rel.lowercase(Locale.ROOT)
            if (key in collected) return
            if (collected.size >= fileLimit) {
                throw SecurityException("选中打包文件数超过上限（$fileLimit 个）")
            }
            val len = canon.length().coerceAtLeast(0L)
            if (totalExpectedBytes + len > byteLimit) {
                throw SecurityException("选中文件总大小超过 ${formatLimitLabel(byteLimit)} 打包上限")
            }
            totalExpectedBytes += len
            collected[key] = canon
        }

        for (raw in relPaths) {
            val trimmed = raw.trim()
            if (isForbiddenRootOrTraversal(trimmed)) continue
            val normalized = trimmed.replace('\\', '/').removePrefix("./").trimStart('/')
            if (normalized.isEmpty()) continue
            val candidate = File(rootCanon, normalized)
            if (Files.isSymbolicLink(candidate.toPath())) continue
            val candCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: continue
            if (candCanon == rootCanon || !candCanon.path.startsWith(rootPrefix)) continue
            if (!candCanon.exists()) continue

            if (candCanon.isFile) {
                collectFile(candCanon)
            } else if (candCanon.isDirectory) {
                val startPath = candCanon.toPath()
                Files.walkFileTree(
                    startPath,
                    emptySet<FileVisitOption>(),
                    MAX_WALK_DEPTH,
                    object : SimpleFileVisitor<Path>() {
                        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                            if (Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE
                            val dc = runCatching { dir.toFile().canonicalPath }.getOrNull()
                                ?: return FileVisitResult.SKIP_SUBTREE
                            if (!dc.startsWith(rootPrefix)) return FileVisitResult.SKIP_SUBTREE
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                            if (!Files.isSymbolicLink(file) && attrs.isRegularFile) {
                                collectFile(file.toFile())
                            }
                            return FileVisitResult.CONTINUE
                        }

                        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                            FileVisitResult.CONTINUE
                    },
                )
            }
        }

        require(collected.isNotEmpty()) { "所选路径中未包含可打包的普通文件" }

        val tmp = File(outDirCanon, ".${destZip.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        var totalWritten = 0L
        val usedEntriesLower = HashSet<String>()
        val buf = ByteArray(8192)

        try {
            tmp.outputStream().use { fos ->
                ZipOutputStream(fos.buffered()).use { zos ->
                    for (file in collected.values) {
                        val rel = file.canonicalFile.relativeTo(rootCanon).invariantSeparatorsPath
                        val safeEntry = allocateUniqueEntryName(rel, usedEntriesLower)
                        zos.putNextEntry(ZipEntry(safeEntry))
                        file.inputStream().buffered().use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n < 0) break
                                totalWritten += n
                                if (totalWritten > byteLimit) {
                                    throw SecurityException("打包总大小超过安全上限（${formatLimitLabel(byteLimit)}）")
                                }
                                zos.write(buf, 0, n)
                            }
                        }
                        zos.closeEntry()
                    }
                    zos.finish()
                    zos.flush()
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }

            if (!tmp.renameTo(destZip)) {
                if (destZip.exists()) {
                    val bak = File(outDirCanon, ".${destZip.name}.bak")
                    bak.delete()
                    if (destZip.renameTo(bak)) {
                        if (tmp.renameTo(destZip)) {
                            bak.delete()
                        } else {
                            bak.renameTo(destZip)
                            throw IllegalStateException("原子替换打包文件失败：${destZip.name}")
                        }
                    } else {
                        throw IllegalStateException("无法覆盖已存在的打包文件：${destZip.name}")
                    }
                } else {
                    tmp.inputStream().use { input ->
                        destZip.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }

            WorkspacePackResult(
                zipFile = destZip,
                fileCount = collected.size,
                totalUncompressedBytes = totalWritten,
            )
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    private fun isForbiddenRootOrTraversal(path: String): Boolean {
        if (path.isEmpty() || path == "." || path == "./" || path == "/" || path.contains('\u0000')) return true
        val norm = path.replace('\\', '/')
        return norm.startsWith("/") || norm.split('/').any { it == ".." }
    }

    private fun sanitizeZipFileName(raw: String?): String {
        val base = raw?.trim()?.takeIf { it.isNotEmpty() }
            ?: "workspace_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.zip"
        val leaf = base.replace('\\', '/').substringAfterLast('/')
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .replace(Regex("[:*?\"<>|]"), "_")
            .replace("..", "_")
            .trim('.', '_', ' ')
            .ifBlank { "workspace_pack.zip" }
        return if (leaf.lowercase(Locale.ROOT).endsWith(".zip")) leaf else "$leaf.zip"
    }

    private fun allocateUniqueEntryName(relPath: String, usedLower: MutableSet<String>): String {
        val clean = relPath.replace('\\', '/').trimStart('/')
        require(!clean.contains("..") && clean.isNotEmpty()) { "非法 ZIP 路径：$relPath" }
        if (usedLower.add(clean.lowercase(Locale.ROOT))) return clean
        val dot = clean.lastIndexOf('.')
        val slash = clean.lastIndexOf('/')
        val hasExt = dot > slash && dot > 0
        val stem = if (hasExt) clean.substring(0, dot) else clean
        val ext = if (hasExt) clean.substring(dot) else ""
        var idx = 2
        while (true) {
            val candidate = "${stem}_$idx$ext"
            if (usedLower.add(candidate.lowercase(Locale.ROOT))) return candidate
            idx++
        }
    }

    private fun dirPrefix(dirCanon: File): String =
        if (dirCanon.path.endsWith(File.separator)) dirCanon.path else dirCanon.path + File.separator

    private fun formatLimitLabel(bytes: Long): String = when {
        bytes >= 1024L * 1024L -> "${bytes / (1024L * 1024L)} MB"
        bytes >= 1024L -> "${bytes / 1024L} KB"
        else -> "$bytes B"
    }
}
