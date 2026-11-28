package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

@Serializable
data class FileCheckpoint(
    val id: String,
    val relPath: String,
    val toolName: String,
    val existedBefore: Boolean,
    val sizeBefore: Long,
    val timestamp: Long,
    val sessionId: String = "",
    val snapshotFileName: String = "",
    val note: String = "",
) {
    /** 原文件存在但因二进制或体积超限而跳过内容快照 */
    val snapshotSkipped: Boolean
        get() = existedBefore && snapshotFileName.isBlank()
}

data class DiffLine(
    val kind: Kind,
    val oldLineNo: Int?,
    val newLineNo: Int?,
    val text: String,
) {
    enum class Kind { CONTEXT, ADD, REMOVE }
}

data class DiffSummary(
    val added: Int,
    val removed: Int,
    val lines: List<DiffLine>,
    val truncated: Boolean = false,
)

/**
 * A5 Agent 文件变更检查点、纯 Kotlin 统一 Diff 与一键回滚仓库。
 *
 * - 快照目录：`File(filesDir, "checkpoints")`，索引文件 `index.json` 采用临时文件 + fsync + rename 原子落盘；
 * - 有界 LRU 保留：默认最多 60 条检查点、快照总占用不超过 12 MB；单文件 > 2 MB 或二进制文件仅记录元数据并附 `note`；
 * - 所有捕获与回滚路径均严格校验落在规范化 `workspaceRoot + File.separator` 之内，阻断路径穿越、同前缀绕过与符号链接逃逸。
 */
class FileCheckpointRepo(
    private val checkpointsDir: File,
    private val maxCheckpoints: Int = DEFAULT_MAX_CHECKPOINTS,
    private val maxTotalBytes: Long = DEFAULT_MAX_TOTAL_BYTES,
    private val maxSingleFileBytes: Long = DEFAULT_MAX_SINGLE_FILE_BYTES,
) {
    constructor(context: Context) : this(File(context.filesDir, CHECKPOINTS_DIR_NAME))

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private fun ensureDir(): File = checkpointsDir.apply { mkdirs() }

    private fun indexFile(): File = File(ensureDir(), INDEX_FILE_NAME)

    /**
     * 在 Agent 工具修改或新建工作区文件前捕获快照。
     *
     * 若 `relPath` 越出 `workspaceRoot`、为空或指向目录，则返回 `null`。
     * 若目标为二进制文件或大小超过 `maxSingleFileBytes`（默认 2 MB），仍记录检查点元数据并在 `note` 中注明跳过原因。
     */
    fun captureBeforeChange(
        workspaceRoot: File,
        relPath: String,
        toolName: String,
        sessionId: String = "",
    ): FileCheckpoint? = lock.withLock {
        val (targetCanon, normalizedRel) = resolveInsideWorkspace(workspaceRoot, relPath) ?: return null
        if (targetCanon.isDirectory) return null

        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val existed = targetCanon.exists() && targetCanon.isFile
        val sizeBefore = if (existed) targetCanon.length() else 0L

        var snapshotFileName = ""
        var note = ""

        if (existed) {
            when {
                sizeBefore > maxSingleFileBytes -> {
                    note = "文件超过 ${maxSingleFileBytes / (1024L * 1024L)}MB（${sizeBefore}B），已跳过内容快照"
                }
                isBinaryFile(targetCanon) -> {
                    note = "检测到二进制文件，已跳过内容快照"
                }
                else -> {
                    val bytes = runCatching { targetCanon.readBytes() }.getOrNull()
                    if (bytes == null) {
                        note = "读取原文件失败，已跳过内容快照"
                    } else if (bytes.size.toLong() > maxSingleFileBytes) {
                        note = "文件超过 ${maxSingleFileBytes / (1024L * 1024L)}MB，已跳过内容快照"
                    } else {
                        val candidateName = "$id.snap"
                        val snapFile = safeSnapshotFile(candidateName)
                            ?: return null
                        runCatching {
                            atomicWriteBytes(snapFile, bytes)
                            snapshotFileName = candidateName
                        }.onFailure {
                            note = "保存快照失败：${it.message ?: "IO 错误"}"
                        }
                    }
                }
            }
        }

        val checkpoint = FileCheckpoint(
            id = id,
            relPath = normalizedRel,
            toolName = toolName.ifBlank { "unknown" },
            existedBefore = existed,
            sizeBefore = sizeBefore,
            timestamp = now,
            sessionId = sessionId,
            snapshotFileName = snapshotFileName,
            note = note,
        )

        val entries = loadIndexLocked().toMutableList()
        entries.add(0, checkpoint)
        enforceRetentionLocked(entries)
        saveIndexLocked(entries)
        checkpoint
    }

    /** 列出检查点（按最新在前；传入 `sessionId` 时仅返回该会话的检查点）。 */
    fun list(sessionId: String? = null): List<FileCheckpoint> = lock.withLock {
        val all = loadIndexLocked()
        val filtered = if (sessionId == null) all else all.filter { it.sessionId == sessionId }
        filtered.withIndex()
            .sortedWith(compareByDescending<IndexedValue<FileCheckpoint>> { it.value.timestamp }.thenBy { it.index })
            .map { it.value }
    }

    /** 按 ID 查询单个检查点元数据。 */
    fun get(checkpointId: String): FileCheckpoint? = lock.withLock {
        loadIndexLocked().firstOrNull { it.id == checkpointId }
    }

    /**
     * 读取检查点保存的变更前文本内容。
     *
     * 若检查点不存在、变更前文件本不存在（`existedBefore == false`）或因二进制/超大文件跳过了快照，则返回 `null`。
     */
    fun readBeforeContent(checkpointId: String): String? = lock.withLock {
        val entries = loadIndexLocked()
        val idx = entries.indexOfFirst { it.id == checkpointId }
        if (idx < 0) return null
        val cp = entries[idx]
        if (!cp.existedBefore || cp.snapshotFileName.isBlank()) return null
        val snapFile = safeSnapshotFile(cp.snapshotFileName) ?: return null
        if (!snapFile.isFile) return null
        // 命中即刷新 LRU 访问位置（保留时间戳不变，仅将条目提升至队头）
        if (idx > 0) {
            val reordered = entries.toMutableList()
            reordered.removeAt(idx)
            reordered.add(0, cp)
            runCatching { saveIndexLocked(reordered) }
        }
        runCatching { snapFile.readText(Charsets.UTF_8) }.getOrNull()
    }

    /**
     * 计算指定检查点与当前工作区文件的统一 Diff。
     *
     * 若检查点不存在、路径越界或原文件跳过了快照，则返回 `null`。
     */
    fun diffAgainstCurrent(
        workspaceRoot: File,
        checkpointId: String,
        contextLines: Int = 3,
        maxLines: Int = 400,
    ): DiffSummary? {
        val cp = get(checkpointId) ?: return null
        val (targetCanon, _) = resolveInsideWorkspace(workspaceRoot, cp.relPath) ?: return null
        if (cp.snapshotSkipped) return null

        val beforeText = if (cp.existedBefore) {
            readBeforeContent(checkpointId) ?: return null
        } else {
            ""
        }

        val afterText = when {
            !targetCanon.exists() -> ""
            !targetCanon.isFile -> return null
            targetCanon.length() > maxSingleFileBytes -> return null
            isBinaryFile(targetCanon) -> return null
            else -> runCatching { targetCanon.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        }

        return computeUnifiedDiff(beforeText, afterText, contextLines = contextLines, maxLines = maxLines)
    }

    /** 纯 Kotlin 行级 Diff 计算（委托给伴生对象）。 */
    fun computeUnifiedDiff(
        before: String,
        after: String,
        contextLines: Int = 3,
        maxLines: Int = 400,
    ): DiffSummary = Companion.computeUnifiedDiff(before, after, contextLines, maxLines)

    /**
     * 将工作区文件回滚到检查点记录的变更前状态：
     * - `existedBefore == true`：将快照精确字节原子写回工作区路径；
     * - `existedBefore == false`：安全删除该新建文件；
     * - 严格校验目标路径在 `workspaceRoot + File.separator` 内，阻断任何越界与符号链接逃逸。
     */
    fun rollback(workspaceRoot: File, checkpointId: String): Result<String> = lock.withLock {
        runCatching {
            val cp = loadIndexLocked().firstOrNull { it.id == checkpointId }
                ?: throw IllegalArgumentException("未找到检查点：$checkpointId")

            val wsCanon = runCatching { workspaceRoot.canonicalFile }.getOrElse {
                throw SecurityException("无法解析工作区根目录")
            }
            val (targetCanon, _) = resolveInsideWorkspace(wsCanon, cp.relPath)
                ?: throw SecurityException("拒绝回滚越界路径：${cp.relPath}")

            if (cp.existedBefore) {
                if (cp.snapshotFileName.isBlank()) {
                    val reason = cp.note.ifBlank { "文件过大或为二进制文件" }
                    throw IllegalStateException("该检查点未保存内容快照（$reason），无法自动回滚")
                }
                val snapFile = safeSnapshotFile(cp.snapshotFileName)
                    ?: throw SecurityException("非法快照文件名：${cp.snapshotFileName}")
                if (!snapFile.isFile) {
                    throw IllegalStateException("快照文件已丢失或已被清理：${cp.relPath}")
                }
                if (targetCanon.exists() && targetCanon.isDirectory) {
                    throw IllegalStateException("目标路径当前是目录，无法恢复为文件：${cp.relPath}")
                }
                val parent = targetCanon.parentFile
                    ?: throw SecurityException("无法确定目标父目录：${cp.relPath}")
                val parentCanon = parent.canonicalFile
                val wsPrefix = dirPrefix(wsCanon)
                if (parentCanon != wsCanon && !parentCanon.path.startsWith(wsPrefix)) {
                    throw SecurityException("目标父目录越界：${cp.relPath}")
                }
                parent.mkdirs()

                val bytes = snapFile.readBytes()
                atomicWriteBytes(targetCanon, bytes)
                "已恢复文件：${cp.relPath}"
            } else {
                if (!targetCanon.exists() && !Files.isSymbolicLink(targetCanon.toPath())) {
                    return@runCatching "文件已不存在，无需删除：${cp.relPath}"
                }
                if (targetCanon.isDirectory) {
                    throw IllegalStateException("目标路径是目录，拒绝删除：${cp.relPath}")
                }
                val deleted = runCatching { Files.deleteIfExists(targetCanon.toPath()) }.getOrDefault(false) ||
                    targetCanon.delete()
                if (!deleted && targetCanon.exists()) {
                    throw IllegalStateException("删除新建文件失败：${cp.relPath}")
                }
                "已删除新建文件：${cp.relPath}"
            }
        }
    }

    /** 删除单条检查点及其快照文件。 */
    fun delete(checkpointId: String): Boolean = lock.withLock {
        val entries = loadIndexLocked().toMutableList()
        val idx = entries.indexOfFirst { it.id == checkpointId }
        if (idx < 0) return false
        val removed = entries.removeAt(idx)
        deleteSnapshotFileLocked(removed.snapshotFileName)
        saveIndexLocked(entries)
        true
    }

    /** 清空全部检查点索引与快照文件。 */
    fun clearAll() = lock.withLock {
        val dir = ensureDir()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && (f.name.endsWith(".snap") || f.name == INDEX_FILE_NAME || f.name.endsWith(".bak") || f.name.endsWith(".tmp"))) {
                runCatching { f.delete() }
            }
        }
        saveIndexLocked(emptyList())
    }

    private fun loadIndexLocked(): List<FileCheckpoint> {
        val idxFile = indexFile()
        if (!idxFile.isFile) return emptyList()
        return runCatching {
            val raw = idxFile.readText(Charsets.UTF_8)
            if (raw.isBlank()) emptyList()
            else json.decodeFromString(ListSerializer(FileCheckpoint.serializer()), raw)
        }.getOrElse { emptyList() }
    }

    private fun saveIndexLocked(entries: List<FileCheckpoint>) {
        val payload = json.encodeToString(ListSerializer(FileCheckpoint.serializer()), entries)
        atomicWriteBytes(indexFile(), payload.toByteArray(Charsets.UTF_8))
    }

    private fun enforceRetentionLocked(entries: MutableList<FileCheckpoint>) {
        val safeMaxCount = maxCheckpoints.coerceAtLeast(1)
        val safeMaxBytes = maxTotalBytes.coerceAtLeast(1024L)

        while (entries.size > safeMaxCount) {
            val evicted = entries.removeAt(entries.lastIndex)
            deleteSnapshotFileLocked(evicted.snapshotFileName)
        }

        fun snapshotSizeOf(cp: FileCheckpoint): Long {
            if (cp.snapshotFileName.isBlank()) return 0L
            val f = safeSnapshotFile(cp.snapshotFileName) ?: return 0L
            return if (f.isFile) f.length() else 0L
        }

        var totalBytes = entries.sumOf { snapshotSizeOf(it) }
        while (totalBytes > safeMaxBytes && entries.size > 1) {
            // 从最旧（队尾）开始淘汰占空间的条目
            val victimIdx = entries.indexOfLast { it.snapshotFileName.isNotBlank() }
                .takeIf { it > 0 } ?: entries.lastIndex
            val evicted = entries.removeAt(victimIdx)
            totalBytes -= snapshotSizeOf(evicted)
            deleteSnapshotFileLocked(evicted.snapshotFileName)
        }

        // 清理未被索引引用的孤儿 .snap 文件
        val activeNames = entries.mapNotNull { it.snapshotFileName.takeIf { n -> n.isNotBlank() } }.toSet()
        ensureDir().listFiles()?.forEach { file ->
            if (file.isFile && file.name.endsWith(".snap") && file.name !in activeNames) {
                runCatching { file.delete() }
            }
        }
    }

    private fun safeSnapshotFile(fileName: String): File? {
        if (fileName.isBlank() || !SAFE_SNAPSHOT_NAME_REGEX.matches(fileName)) return null
        val base = ensureDir().canonicalFile
        val target = runCatching { File(base, fileName).canonicalFile }.getOrNull() ?: return null
        if (!target.path.startsWith(dirPrefix(base))) return null
        return target
    }

    private fun deleteSnapshotFileLocked(fileName: String) {
        if (fileName.isBlank()) return
        safeSnapshotFile(fileName)?.let { runCatching { it.delete() } }
    }

    private fun atomicWriteBytes(target: File, data: ByteArray) {
        val parent = target.parentFile?.apply { mkdirs() } ?: ensureDir()
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(data)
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
                            target.writeBytes(data)
                        }
                    } else {
                        target.writeBytes(data)
                    }
                } else {
                    target.writeBytes(data)
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    companion object {
        const val CHECKPOINTS_DIR_NAME = "checkpoints"
        const val INDEX_FILE_NAME = "index.json"
        const val DEFAULT_MAX_CHECKPOINTS = 60
        const val DEFAULT_MAX_TOTAL_BYTES = 12L * 1024L * 1024L
        const val DEFAULT_MAX_SINGLE_FILE_BYTES = 2L * 1024L * 1024L

        private const val BINARY_SAMPLE_BYTES = 8192
        private const val MAX_MYERS_EDIT_DISTANCE = 2000
        private val SAFE_SNAPSHOT_NAME_REGEX = Regex("^[a-zA-Z0-9._-]{1,128}\\.snap$")

        private fun dirPrefix(dirCanon: File): String =
            if (dirCanon.path.endsWith(File.separator)) dirCanon.path else dirCanon.path + File.separator

        /**
         * 严格解析并校验 `relPath` 必须位于 `workspaceRoot.canonicalFile + File.separator` 之内。
         * 阻断 `..` 穿越、工作区根本身、同前缀兄弟目录、越界绝对路径及符号链接逃逸。
         */
        internal fun resolveInsideWorkspace(workspaceRoot: File, relPath: String): Pair<File, String>? {
            val trimmed = relPath.trim()
            if (trimmed.isEmpty() || trimmed.any { it.code < 0x20 || it.code == 0x7F }) return null
            val wsCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return null
            val wsPrefix = dirPrefix(wsCanon)

            val normalized = trimmed.replace('\\', '/')
            val candidate = if (normalized.startsWith("/") || File(normalized).isAbsolute) {
                File(normalized)
            } else {
                val stripped = normalized.removePrefix("./")
                if (stripped.isEmpty() || stripped == ".") return null
                File(wsCanon, stripped)
            }

            // 若目标本身是符号链接且指向工作区外，canonicalFile 会解析到链接目标并在此处拦截
            val candCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
            if (candCanon == wsCanon) return null
            if (!candCanon.path.startsWith(wsPrefix)) return null

            // 若候选路径（未展开符号链接前）带有指向工作区外的符号链接父目录，同样被 candCanon 拦截
            val rel = runCatching { candCanon.relativeTo(wsCanon).invariantSeparatorsPath }.getOrNull()
                ?: return null
            if (rel.isEmpty() || rel.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
            return candCanon to rel
        }

        /** 基于头部 8KB 采样检测二进制文件（NUL 字节、高频控制字符或非法 UTF-8 序列）。 */
        internal fun isBinaryFile(file: File): Boolean = runCatching {
            val len = file.length()
            if (len <= 0L) return@runCatching false
            val sampleLen = minOf(len, BINARY_SAMPLE_BYTES.toLong()).toInt()
            val buf = ByteArray(sampleLen)
            val read = file.inputStream().use { it.read(buf, 0, sampleLen) }
            if (read <= 0) return@runCatching false
            isBinarySample(buf, read, isFullFile = read.toLong() == len)
        }.getOrDefault(true)

        internal fun isBinarySample(buf: ByteArray, length: Int, isFullFile: Boolean = false): Boolean {
            if (length <= 0) return false
            var controlCount = 0
            for (i in 0 until length) {
                val u = buf[i].toInt() and 0xFF
                if (u == 0) return true
                if (u in 1..8 || u == 11 || u == 12 || u in 14..31 || u == 127) {
                    controlCount++
                }
            }
            if (controlCount * 10 > length) return true

            // 截断采样时跳过末尾最多 3 字节未完整的多字节 UTF-8 序列，避免误判中文/Emoji 文本
            var checkLen = length
            if (!isFullFile && checkLen > 4) {
                var tailCont = 0
                while (tailCont < 3 && checkLen > 0 && ((buf[checkLen - 1].toInt() and 0xC0) == 0x80)) {
                    checkLen--
                    tailCont++
                }
                if (checkLen > 0 && ((buf[checkLen - 1].toInt() and 0x80) != 0)) {
                    // 末尾可能是被截断的 UTF-8 首字节
                    checkLen--
                }
            }
            if (checkLen <= 0) return false

            return runCatching {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(buf, 0, checkLen))
                false
            }.getOrDefault(true)
        }

        /**
         * 纯 Kotlin 统一行级 Diff（前后缀裁剪 + Myers O((N+M)D) 最短编辑脚本 + 上下文窗口裁剪）。
         */
        fun computeUnifiedDiff(
            before: String,
            after: String,
            contextLines: Int = 3,
            maxLines: Int = 400,
        ): DiffSummary {
            val oldLines = splitLines(before)
            val newLines = splitLines(after)

            // 裁剪公共前缀与公共后缀，大幅降低实际比对规模
            var prefix = 0
            val minLen = minOf(oldLines.size, newLines.size)
            while (prefix < minLen && oldLines[prefix] == newLines[prefix]) {
                prefix++
            }
            var suffix = 0
            while (
                suffix < (minLen - prefix) &&
                oldLines[oldLines.size - 1 - suffix] == newLines[newLines.size - 1 - suffix]
            ) {
                suffix++
            }

            if (prefix + suffix == oldLines.size && prefix + suffix == newLines.size) {
                return DiffSummary(added = 0, removed = 0, lines = emptyList(), truncated = false)
            }

            val midOld = oldLines.subList(prefix, oldLines.size - suffix)
            val midNew = newLines.subList(prefix, newLines.size - suffix)

            val fullScript = ArrayList<DiffLine>(oldLines.size + newLines.size)
            for (i in 0 until prefix) {
                fullScript.add(DiffLine(DiffLine.Kind.CONTEXT, i + 1, i + 1, oldLines[i]))
            }

            val midOps = computeMyersDiff(midOld, midNew, oldOffset = prefix, newOffset = prefix)
            fullScript.addAll(midOps)

            val oldSuffixStart = oldLines.size - suffix
            val newSuffixStart = newLines.size - suffix
            for (i in 0 until suffix) {
                fullScript.add(
                    DiffLine(
                        DiffLine.Kind.CONTEXT,
                        oldSuffixStart + i + 1,
                        newSuffixStart + i + 1,
                        oldLines[oldSuffixStart + i],
                    ),
                )
            }

            var added = 0
            var removed = 0
            for (line in fullScript) {
                when (line.kind) {
                    DiffLine.Kind.ADD -> added++
                    DiffLine.Kind.REMOVE -> removed++
                    DiffLine.Kind.CONTEXT -> Unit
                }
            }

            if (added == 0 && removed == 0) {
                return DiffSummary(added = 0, removed = 0, lines = emptyList(), truncated = false)
            }

            val ctx = contextLines.coerceAtLeast(0)
            val keep = BooleanArray(fullScript.size)
            for (i in fullScript.indices) {
                if (fullScript[i].kind != DiffLine.Kind.CONTEXT) {
                    val start = (i - ctx).coerceAtLeast(0)
                    val end = (i + ctx).coerceAtMost(fullScript.lastIndex)
                    for (j in start..end) keep[j] = true
                }
            }

            val safeMax = maxLines.coerceAtLeast(1)
            val resultLines = ArrayList<DiffLine>(minOf(fullScript.size, safeMax))
            var truncated = false
            for (i in fullScript.indices) {
                if (!keep[i]) continue
                if (resultLines.size >= safeMax) {
                    truncated = true
                    break
                }
                resultLines.add(fullScript[i])
            }

            return DiffSummary(
                added = added,
                removed = removed,
                lines = resultLines,
                truncated = truncated,
            )
        }

        private fun splitLines(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
            val raw = normalized.split('\n')
            return if (raw.isNotEmpty() && raw.last().isEmpty() && normalized.endsWith('\n')) {
                raw.dropLast(1)
            } else {
                raw
            }
        }

        private fun computeMyersDiff(
            a: List<String>,
            b: List<String>,
            oldOffset: Int,
            newOffset: Int,
        ): List<DiffLine> {
            val n = a.size
            val m = b.size
            if (n == 0) {
                return b.mapIndexed { idx, line -> DiffLine(DiffLine.Kind.ADD, null, newOffset + idx + 1, line) }
            }
            if (m == 0) {
                return a.mapIndexed { idx, line -> DiffLine(DiffLine.Kind.REMOVE, oldOffset + idx + 1, null, line) }
            }

            val maxD = minOf(n + m, MAX_MYERS_EDIT_DISTANCE)
            val offset = maxD
            val v = IntArray(2 * maxD + 1)
            val trace = ArrayList<IntArray>(minOf(maxD + 1, 256))
            var foundD = -1

            outer@ for (d in 0..maxD) {
                trace.add(v.copyOf())
                var k = -d
                while (k <= d) {
                    val idx = k + offset
                    var x = if (k == -d || (k != d && v[idx - 1] < v[idx + 1])) {
                        v[idx + 1]
                    } else {
                        v[idx - 1] + 1
                    }
                    var y = x - k
                    while (x < n && y < m && a[x] == b[y]) {
                        x++
                        y++
                    }
                    v[idx] = x
                    if (x == n && y == m) {
                        foundD = d
                        break@outer
                    }
                    k += 2
                }
            }

            // 超大重写超过步数上限时安全退化为整段替换，确保有界内存与时间
            if (foundD < 0) {
                return buildList(n + m) {
                    a.forEachIndexed { idx, line ->
                        add(DiffLine(DiffLine.Kind.REMOVE, oldOffset + idx + 1, null, line))
                    }
                    b.forEachIndexed { idx, line ->
                        add(DiffLine(DiffLine.Kind.ADD, null, newOffset + idx + 1, line))
                    }
                }
            }

            val reversed = ArrayList<DiffLine>(n + m)
            var x = n
            var y = m
            for (d in foundD downTo 1) {
                val prevV = trace[d]
                val k = x - y
                val prevK = if (k == -d || (k != d && prevV[k - 1 + offset] < prevV[k + 1 + offset])) {
                    k + 1
                } else {
                    k - 1
                }
                val prevX = prevV[prevK + offset]
                val prevY = prevX - prevK

                while (x > prevX && y > prevY) {
                    reversed.add(DiffLine(DiffLine.Kind.CONTEXT, oldOffset + x, newOffset + y, a[x - 1]))
                    x--
                    y--
                }
                if (x == prevX) {
                    reversed.add(DiffLine(DiffLine.Kind.ADD, null, newOffset + y, b[y - 1]))
                    y--
                } else {
                    reversed.add(DiffLine(DiffLine.Kind.REMOVE, oldOffset + x, null, a[x - 1]))
                    x--
                }
            }
            while (x > 0 && y > 0) {
                reversed.add(DiffLine(DiffLine.Kind.CONTEXT, oldOffset + x, newOffset + y, a[x - 1]))
                x--
                y--
            }
            reversed.reverse()
            return reversed
        }
    }
}
