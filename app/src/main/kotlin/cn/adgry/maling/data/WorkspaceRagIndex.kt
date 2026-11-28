package cn.adgry.maling.data

import cn.adgry.maling.preview.OfficeXmlUtils
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.w3c.dom.Element
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import java.util.zip.ZipFile
import kotlin.concurrent.withLock
import kotlin.math.ln

/**
 * 工作区离线知识库单条检索命中结果。
 */
data class RagHit(
    val path: String,
    val startLine: Int,
    val endLine: Int,
    val score: Double,
    val snippet: String,
)

/**
 * 工作区离线知识库索引状态统计。
 */
data class RagIndexStats(
    val indexedFileCount: Int,
    val totalChunks: Int,
    val lastUpdatedMs: Long,
)

/**
 * 纯 Kotlin 离线本地工作区 BM25+ 全文知识库索引器（零外部依赖、零网络访问）。
 *
 * 特性：
 * - 严格规范化路径边界校验（不跟随符号链接、拒绝越出 [workspaceRoot] 的文件、跳过隐藏目录与二进制/超大文件）；
 * - 复用 [OfficeXmlUtils] 安全提取 `.docx` / `.pptx` / `.xlsx` 文本（防 XXE、Zip-Slip、Zip 炸弹），
 *   并支持 UTF-8 / GB18030 纯文本与主流源码文件；
 * - 中日韩双字切分（CJK bigrams）+ ASCII 小写字母数字分词；
 * - 带行号的重叠滑窗切块（约 600 字符 / 100 字符重叠）；
 * - BM25+ 排序（`k1 = 1.5, b = 0.75, delta = 0.5`）；
 * - 基于 `mtime + size` 的增量重建与原子 JSON 持久化（`indexFile`）。
 */
class WorkspaceRagIndex(
    private val workspaceRoot: File,
    private val indexFile: File,
) {

    @Serializable
    private data class PersistedRagIndex(
        val version: Int = INDEX_SCHEMA_VERSION,
        val lastUpdatedMs: Long = 0L,
        val files: List<PersistedIndexedFile> = emptyList(),
    )

    @Serializable
    private data class PersistedIndexedFile(
        val path: String,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val chunks: List<PersistedChunk>,
    )

    @Serializable
    private data class PersistedChunk(
        val startLine: Int,
        val endLine: Int,
        val text: String,
    )

    internal data class TextChunk(
        val startLine: Int,
        val endLine: Int,
        val text: String,
    )

    private data class IndexedChunkRuntime(
        val path: String,
        val chunkIndex: Int,
        val startLine: Int,
        val endLine: Int,
        val text: String,
        val tokenCount: Int,
        val termFreqs: Map<String, Int>,
        val pathTokens: Set<String>,
    )

    private data class CandidateFile(
        val relPath: String,
        val file: File,
        val lastModifiedMs: Long,
        val sizeBytes: Long,
        val ext: String,
    )

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private var loadedFromDisk = false
    private var lastUpdatedMs: Long = 0L
    private var indexedFiles: Map<String, PersistedIndexedFile> = emptyMap()
    private var runtimeChunks: List<IndexedChunkRuntime> = emptyList()
    private var docFreqs: Map<String, Int> = emptyMap()
    private var avgDocLength: Double = 1.0

    /**
     * 增量或全量重建工作区索引并原子持久化到 [indexFile]。
     *
     * @param force `true` 时忽略缓存强制重抽全部文件；`false` 时按 `(mtime, size)` 复用未变更文件并自动清理已删除文件。
     */
    fun rebuildIndex(force: Boolean = false): RagIndexStats = lock.withLock {
        rebuildIndexLocked(force = force)
    }

    /**
     * 使用 BM25+ 在工作区知识库中检索与 [query] 最相关的 Top-K 片段。
     */
    fun search(query: String, topK: Int = 6): List<RagHit> {
        val queryTerms = tokenize(query).distinct()
        if (queryTerms.isEmpty()) return emptyList()
        val limit = topK.coerceIn(1, MAX_TOP_K)

        return lock.withLock {
            ensureLoadedLocked()
            if (lastUpdatedMs == 0L && indexedFiles.isEmpty()) {
                rebuildIndexLocked(force = false)
            }
            val chunks = runtimeChunks
            if (chunks.isEmpty()) return@withLock emptyList()

            val n = chunks.size.toDouble()
            val avgDl = avgDocLength.coerceAtLeast(1.0)
            val idfByTerm = HashMap<String, Double>(queryTerms.size)
            for (term in queryTerms) {
                val df = docFreqs[term] ?: 0
                if (df > 0) {
                    idfByTerm[term] = ln((n - df + 0.5) / (df + 0.5) + 1.0)
                }
            }

            val hits = ArrayList<RagHit>()
            for (chunk in chunks) {
                var score = 0.0
                val dl = chunk.tokenCount.toDouble().coerceAtLeast(1.0)
                val lengthNorm = 1.0 - BM25_B + BM25_B * (dl / avgDl)

                for ((term, idf) in idfByTerm) {
                    val tf = chunk.termFreqs[term] ?: 0
                    if (tf > 0) {
                        val tfPart = ((tf * (BM25_K1 + 1.0)) / (tf + BM25_K1 * lengthNorm)) + BM25_DELTA
                        score += idf * tfPart
                    }
                }

                // 若文件名/相对路径本身命中查询词：在内容命中基础上提供轻微决胜权重；
                // 对首块即使正文未重复文件名也允许低权重召回，便于按文件名定位文档。
                var pathMatches = 0
                for (term in queryTerms) {
                    if (term in chunk.pathTokens) pathMatches++
                }
                if (pathMatches > 0) {
                    if (score > 0.0) {
                        score += pathMatches * PATH_TIEBREAK_BONUS
                    } else if (chunk.chunkIndex == 0) {
                        score += pathMatches * PATH_ONLY_FALLBACK_SCORE
                    }
                }

                if (score > 0.0) {
                    hits.add(
                        RagHit(
                            path = chunk.path,
                            startLine = chunk.startLine,
                            endLine = chunk.endLine,
                            score = score,
                            snippet = chunk.text.trim().take(MAX_SNIPPET_CHARS),
                        ),
                    )
                }
            }

            hits.sortWith(
                compareByDescending<RagHit> { it.score }
                    .thenBy { it.path }
                    .thenBy { it.startLine },
            )
            if (hits.size > limit) hits.subList(0, limit).toList() else hits
        }
    }

    /**
     * 获取当前索引状态统计（仅按需从磁盘加载缓存，不触发全量目录扫描）。
     */
    fun getStats(): RagIndexStats = lock.withLock {
        ensureLoadedLocked()
        RagIndexStats(
            indexedFileCount = indexedFiles.size,
            totalChunks = runtimeChunks.size,
            lastUpdatedMs = lastUpdatedMs,
        )
    }

    /**
     * 将检索命中格式化为带 `[来源: path#Lstart-Lend]` 引用的提示词注入块，并严格遵守 [maxChars] 预算。
     */
    fun formatPromptContext(hits: List<RagHit>, maxChars: Int = 12_000): String {
        if (hits.isEmpty() || maxChars <= 0) return ""
        val sb = StringBuilder(minOf(maxChars, hits.size * 512))
        for (hit in hits) {
            val header = "[来源: ${hit.path}#L${hit.startLine}-L${hit.endLine}] " +
                "(相关度 ${String.format(Locale.US, "%.2f", hit.score)})"
            val body = hit.snippet.trim()
            val entry = if (body.isEmpty()) header else "$header\n$body"
            val separator = if (sb.isEmpty()) "" else "\n\n"

            if (sb.length + separator.length + entry.length <= maxChars) {
                sb.append(separator).append(entry)
                continue
            }

            // 首条就超出预算时做温和截断，确保至少保留引用头与部分内容
            if (sb.isEmpty()) {
                if (header.length >= maxChars) {
                    return header.take(maxChars)
                }
                val remaining = maxChars - header.length - 1
                if (remaining <= 3) return header
                sb.append(header).append('\n').append(body.take(remaining - 1)).append('…')
            }
            break
        }
        return sb.toString()
    }

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        loadedFromDisk = true
        if (!indexFile.isFile) return
        val persisted = runCatching {
            val raw = indexFile.readText(Charsets.UTF_8)
            json.decodeFromString(PersistedRagIndex.serializer(), raw)
        }.getOrNull() ?: return
        if (persisted.version != INDEX_SCHEMA_VERSION) return

        val map = LinkedHashMap<String, PersistedIndexedFile>(persisted.files.size)
        for (f in persisted.files) {
            if (f.path.isNotBlank() && f.chunks.isNotEmpty()) {
                map[f.path] = f
            }
        }
        indexedFiles = map
        lastUpdatedMs = persisted.lastUpdatedMs
        rebuildRuntimeStructuresLocked()
    }

    private fun rebuildIndexLocked(force: Boolean): RagIndexStats {
        if (!force) {
            ensureLoadedLocked()
        } else {
            loadedFromDisk = true
        }

        val previous = if (force) emptyMap() else indexedFiles
        val candidates = scanCandidates()
        val updated = LinkedHashMap<String, PersistedIndexedFile>(candidates.size)
        var totalChunks = 0

        for (cand in candidates) {
            if (totalChunks >= MAX_CHUNKS) break
            val prev = previous[cand.relPath]
            val chunks: List<PersistedChunk> = if (
                prev != null &&
                prev.lastModifiedMs == cand.lastModifiedMs &&
                prev.sizeBytes == cand.sizeBytes
            ) {
                prev.chunks
            } else {
                val extracted = extractTextForCandidate(cand) ?: continue
                if (extracted.isBlank()) continue
                chunkText(extracted).map { c ->
                    PersistedChunk(startLine = c.startLine, endLine = c.endLine, text = c.text)
                }
            }
            if (chunks.isEmpty()) continue

            val remaining = MAX_CHUNKS - totalChunks
            val clipped = if (chunks.size > remaining) chunks.take(remaining) else chunks
            updated[cand.relPath] = PersistedIndexedFile(
                path = cand.relPath,
                lastModifiedMs = cand.lastModifiedMs,
                sizeBytes = cand.sizeBytes,
                chunks = clipped,
            )
            totalChunks += clipped.size
        }

        val now = System.currentTimeMillis()
        indexedFiles = updated
        lastUpdatedMs = now
        rebuildRuntimeStructuresLocked()
        persistAtomicallyLocked(
            PersistedRagIndex(
                version = INDEX_SCHEMA_VERSION,
                lastUpdatedMs = now,
                files = updated.values.toList(),
            ),
        )
        return RagIndexStats(
            indexedFileCount = indexedFiles.size,
            totalChunks = runtimeChunks.size,
            lastUpdatedMs = lastUpdatedMs,
        )
    }

    private fun rebuildRuntimeStructuresLocked() {
        val chunks = ArrayList<IndexedChunkRuntime>()
        val df = HashMap<String, Int>()
        var totalTokens = 0L

        for (fileEntry in indexedFiles.values) {
            val pathTokens = tokenize(fileEntry.path).toSet()
            fileEntry.chunks.forEachIndexed { idx, persistedChunk ->
                val tokens = tokenize(persistedChunk.text)
                val tf = HashMap<String, Int>()
                for (tok in tokens) {
                    tf[tok] = (tf[tok] ?: 0) + 1
                }
                for (term in tf.keys) {
                    df[term] = (df[term] ?: 0) + 1
                }
                totalTokens += tokens.size.toLong()
                chunks.add(
                    IndexedChunkRuntime(
                        path = fileEntry.path,
                        chunkIndex = idx,
                        startLine = persistedChunk.startLine,
                        endLine = persistedChunk.endLine,
                        text = persistedChunk.text,
                        tokenCount = tokens.size,
                        termFreqs = tf,
                        pathTokens = pathTokens,
                    ),
                )
            }
        }

        runtimeChunks = chunks
        docFreqs = df
        avgDocLength = if (chunks.isEmpty()) 1.0 else (totalTokens.toDouble() / chunks.size.toDouble()).coerceAtLeast(1.0)
    }

    private fun persistAtomicallyLocked(payload: PersistedRagIndex) {
        runCatching {
            val parent = indexFile.parentFile
            if (parent != null && !parent.exists()) {
                parent.mkdirs()
            }
            val encoded = json.encodeToString(PersistedRagIndex.serializer(), payload)
            val tmpFile = File(parent ?: File("."), "${indexFile.name}.${System.nanoTime()}.tmp")
            try {
                FileOutputStream(tmpFile).use { fos ->
                    fos.write(encoded.toByteArray(Charsets.UTF_8))
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
                if (!tmpFile.renameTo(indexFile)) {
                    if (indexFile.exists()) indexFile.delete()
                    if (!tmpFile.renameTo(indexFile)) {
                        indexFile.writeText(encoded, Charsets.UTF_8)
                    }
                }
            } finally {
                if (tmpFile.exists()) tmpFile.delete()
            }
        }
    }

    private fun scanCandidates(): List<CandidateFile> {
        val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return emptyList()
        if (!rootCanon.isDirectory) return emptyList()
        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) {
            rootCanon.path
        } else {
            rootCanon.path + File.separator
        }
        val rootPath = rootCanon.toPath()
        val found = ArrayList<CandidateFile>()

        runCatching {
            Files.walkFileTree(
                rootPath,
                emptySet<FileVisitOption>(),
                MAX_SCAN_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_DISCOVERED_CANDIDATES) return FileVisitResult.TERMINATE
                        if (dir == rootPath) return FileVisitResult.CONTINUE
                        val name = dir.fileName?.toString().orEmpty()
                        if (shouldSkipDirName(name) || Files.isSymbolicLink(dir)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirCanon = runCatching { dir.toFile().canonicalPath }.getOrNull()
                            ?: return FileVisitResult.SKIP_SUBTREE
                        if (!dirCanon.startsWith(rootPrefix)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        if (found.size >= MAX_DISCOVERED_CANDIDATES) {
                            return FileVisitResult.TERMINATE
                        }
                        if (Files.isSymbolicLink(file) || !attrs.isRegularFile) {
                            return FileVisitResult.CONTINUE
                        }
                        val name = file.fileName?.toString().orEmpty()
                        if (name.isEmpty() || name.startsWith(".")) {
                            return FileVisitResult.CONTINUE
                        }
                        val size = attrs.size()
                        if (size <= 0L || size > MAX_FILE_BYTES) {
                            return FileVisitResult.CONTINUE
                        }
                        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
                        val lowerName = name.lowercase(Locale.ROOT)
                        val supported = ext in OOXML_EXTENSIONS ||
                            ext in TEXT_EXTENSIONS ||
                            (ext.isEmpty() && lowerName in EXTENSIONLESS_TEXT_NAMES)
                        if (!supported) {
                            return FileVisitResult.CONTINUE
                        }

                        val rawFile = file.toFile()
                        val fileCanon = runCatching { rawFile.canonicalPath }.getOrNull()
                            ?: return FileVisitResult.CONTINUE
                        if (!fileCanon.startsWith(rootPrefix)) {
                            return FileVisitResult.CONTINUE
                        }

                        val relPath = runCatching {
                            rootPath.relativize(file).toString().replace('\\', '/')
                        }.getOrNull()?.takeIf { it.isNotBlank() } ?: return FileVisitResult.CONTINUE

                        found.add(
                            CandidateFile(
                                relPath = relPath,
                                file = rawFile,
                                lastModifiedMs = rawFile.lastModified(),
                                sizeBytes = size,
                                ext = ext,
                            ),
                        )
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: java.io.IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        }

        found.sortBy { it.relPath }
        return if (found.size > MAX_FILES) found.subList(0, MAX_FILES).toList() else found
    }

    private fun extractTextForCandidate(cand: CandidateFile): String? = when (cand.ext) {
        "docx" -> extractDocxText(cand.file)
        "pptx" -> extractPptxText(cand.file)
        "xlsx" -> extractXlsxText(cand.file)
        else -> readPlainTextFile(cand.file)
    }

    companion object {
        const val INDEX_SCHEMA_VERSION = 1
        const val MAX_FILES = 300
        const val MAX_CHUNKS = 6_000
        const val MAX_FILE_BYTES = 2L * 1024L * 1024L
        const val MAX_SCAN_DEPTH = 10
        const val CHUNK_TARGET_CHARS = 600
        const val CHUNK_OVERLAP_CHARS = 100
        const val BM25_K1 = 1.5
        const val BM25_B = 0.75
        const val BM25_DELTA = 0.5

        private const val MAX_TOP_K = 50
        private const val MAX_DISCOVERED_CANDIDATES = MAX_FILES * 4
        private const val MAX_SNIPPET_CHARS = 800
        private const val MAX_OOXML_XML_BYTES = 8 * 1024 * 1024
        private const val MAX_XLSX_ROWS = 2_000
        private const val BINARY_PROBE_BYTES = 4_096
        private const val PATH_TIEBREAK_BONUS = 0.05
        private const val PATH_ONLY_FALLBACK_SCORE = 0.05

        private val SLIDE_ENTRY_REGEX = Regex("^ppt/slides/slide(\\d+)\\.xml$", RegexOption.IGNORE_CASE)
        private val SHEET_ENTRY_REGEX = Regex("^xl/worksheets/sheet(\\d+)\\.xml$", RegexOption.IGNORE_CASE)
        private val GB18030_CHARSET: Charset = runCatching { Charset.forName("GB18030") }
            .getOrDefault(Charsets.UTF_8)

        private val OOXML_EXTENSIONS = setOf("docx", "pptx", "xlsx")

        private val TEXT_EXTENSIONS = setOf(
            "md", "markdown", "txt", "kt", "kts", "java", "py",
            "js", "jsx", "ts", "tsx", "mjs", "cjs",
            "c", "cc", "cpp", "cxx", "h", "hpp",
            "go", "rs", "rb", "php", "swift", "dart", "scala", "groovy", "gradle",
            "csv", "tsv", "json", "jsonl", "xml", "html", "htm", "css", "scss", "less",
            "yaml", "yml", "toml", "ini", "cfg", "conf", "properties",
            "sql", "sh", "bash", "zsh", "ps1", "bat", "lua", "r",
            "tex", "rst", "adoc", "org", "log",
        )

        private val EXTENSIONLESS_TEXT_NAMES = setOf(
            "readme", "makefile", "dockerfile", "license", "changelog", "procfile",
        )

        private fun shouldSkipDirName(name: String): Boolean =
            name.isEmpty() || name.startsWith(".") || name == "node_modules" || name == "__pycache__"

        /**
         * 中日韩字符双字切分（CJK bigrams）+ ASCII 小写字母数字分词。
         * - 连续 ASCII 字母/数字切分为小写词元（如 `BM25` → `"bm25"`，`workspace_rag` → `["workspace", "rag"]`）；
         * - 连续 CJK 字符段：长度 >= 2 输出全部相邻 2-gram，单字保留 unigram。
         */
        fun tokenize(text: String): List<String> {
            if (text.isEmpty()) return emptyList()
            val out = ArrayList<String>(text.length / 2 + 4)
            var i = 0
            val len = text.length
            while (i < len) {
                val ch = text[i]
                when {
                    isAsciiAlphaNum(ch) -> {
                        val start = i
                        i++
                        while (i < len && isAsciiAlphaNum(text[i])) i++
                        out.add(text.substring(start, i).lowercase(Locale.ROOT))
                    }
                    isCjkChar(ch) -> {
                        val start = i
                        i++
                        while (i < len && isCjkChar(text[i])) i++
                        val runLen = i - start
                        if (runLen == 1) {
                            out.add(text.substring(start, i))
                        } else {
                            for (j in start until i - 1) {
                                out.add(text.substring(j, j + 2))
                            }
                        }
                    }
                    else -> i++
                }
            }
            return out
        }

        private fun isAsciiAlphaNum(ch: Char): Boolean =
            (ch in 'a'..'z') || (ch in 'A'..'Z') || (ch in '0'..'9')

        private fun isCjkChar(ch: Char): Boolean {
            val code = ch.code
            return (code in 0x4E00..0x9FFF) ||
                (code in 0x3400..0x4DBF) ||
                (code in 0xF900..0xFAFF) ||
                (code in 0x3040..0x30FF) ||
                (code in 0xAC00..0xD7AF)
        }

        /**
         * 将文本按行切分为带精确 `1-based` 起止行号的重叠文本块（约 600 字符 / 100 字符重叠）。
         */
        internal fun chunkText(
            text: String,
            targetChars: Int = CHUNK_TARGET_CHARS,
            overlapChars: Int = CHUNK_OVERLAP_CHARS,
        ): List<TextChunk> {
            if (text.isBlank()) return emptyList()
            val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            return chunkLines(lines, targetChars, overlapChars)
        }

        internal fun chunkLines(
            lines: List<String>,
            targetChars: Int = CHUNK_TARGET_CHARS,
            overlapChars: Int = CHUNK_OVERLAP_CHARS,
        ): List<TextChunk> {
            if (lines.isEmpty()) return emptyList()
            val target = targetChars.coerceAtLeast(80)
            val overlap = overlapChars.coerceIn(0, target / 2)
            val out = ArrayList<TextChunk>()
            var idx = 0

            while (idx < lines.size) {
                val firstLine = lines[idx]
                // 超长单行（如压缩 JSON/长段落）单独滑窗切分，保持精确行号
                if (firstLine.length > target) {
                    val step = (target - overlap).coerceAtLeast(1)
                    var pos = 0
                    while (pos < firstLine.length) {
                        val end = minOf(pos + target, firstLine.length)
                        val slice = firstLine.substring(pos, end)
                        if (slice.isNotBlank()) {
                            out.add(TextChunk(startLine = idx + 1, endLine = idx + 1, text = slice))
                        }
                        if (end >= firstLine.length) break
                        pos += step
                    }
                    idx++
                    continue
                }

                val sb = StringBuilder(target + 64)
                var endIdx = idx
                while (endIdx < lines.size) {
                    val candidate = lines[endIdx]
                    if (endIdx > idx && candidate.length > target) break
                    val addLen = candidate.length + if (endIdx > idx) 1 else 0
                    if (endIdx > idx && sb.length + addLen > target) break
                    if (endIdx > idx) sb.append('\n')
                    sb.append(candidate)
                    endIdx++
                }
                val chunkEndIdx = (endIdx - 1).coerceAtLeast(idx)
                val chunkContent = sb.toString()
                if (chunkContent.isNotBlank()) {
                    out.add(
                        TextChunk(
                            startLine = idx + 1,
                            endLine = chunkEndIdx + 1,
                            text = chunkContent,
                        ),
                    )
                }

                if (chunkEndIdx >= lines.lastIndex) break

                // 计算重叠起点：从块尾向前回溯最多 overlap 字符，且严格保证向前推进
                var nextStart = chunkEndIdx + 1
                if (overlap > 0) {
                    var acc = 0
                    var back = chunkEndIdx
                    while (back > idx) {
                        val lineCost = lines[back].length + 1
                        if (acc > 0 && acc + lineCost > overlap) break
                        acc += lineCost
                        nextStart = back
                        if (acc >= overlap) break
                        back--
                    }
                }
                idx = nextStart.coerceAtLeast(idx + 1)
            }
            return out
        }

        internal fun readPlainTextFile(file: File): String? = runCatching {
            val bytes = file.readBytes()
            if (bytes.isEmpty() || bytes.size.toLong() > MAX_FILE_BYTES) return null
            if (looksBinary(bytes)) return null
            decodeTextBytes(bytes)
        }.getOrNull()

        private fun looksBinary(bytes: ByteArray): Boolean {
            val probeLen = minOf(bytes.size, BINARY_PROBE_BYTES)
            for (i in 0 until probeLen) {
                if (bytes[i] == 0.toByte()) return true
            }
            return false
        }

        internal fun decodeTextBytes(bytes: ByteArray): String {
            val offset = if (
                bytes.size >= 3 &&
                bytes[0] == 0xEF.toByte() &&
                bytes[1] == 0xBB.toByte() &&
                bytes[2] == 0xBF.toByte()
            ) {
                3
            } else {
                0
            }
            val length = bytes.size - offset
            if (length <= 0) return ""
            return try {
                val decoder = Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
            } catch (_: CharacterCodingException) {
                val fallback = GB18030_CHARSET.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPLACE)
                    .onUnmappableCharacter(CodingErrorAction.REPLACE)
                fallback.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
            }
        }

        internal fun extractDocxText(file: File): String? = runCatching {
            ZipFile(file).use { zip ->
                val docBytes = OfficeXmlUtils.safeReadEntryBytes(zip, "word/document.xml", MAX_OOXML_XML_BYTES)
                    ?: return@use null
                val doc = OfficeXmlUtils.parseXml(docBytes)
                val lines = ArrayList<String>()
                val body = OfficeXmlUtils.firstChildByLocalName(doc.documentElement, "body") ?: doc.documentElement
                collectDocxContainerLines(body, lines)

                val footnoteBytes = OfficeXmlUtils.safeReadEntryBytes(zip, "word/footnotes.xml", MAX_OOXML_XML_BYTES)
                if (footnoteBytes != null) {
                    runCatching {
                        val fnDoc = OfficeXmlUtils.parseXml(footnoteBytes)
                        for (fn in OfficeXmlUtils.childElementsByLocalName(fnDoc.documentElement, "footnote")) {
                            val fnType = OfficeXmlUtils.attr(fn, "type")
                            if (fnType == "separator" || fnType == "continuationSeparator") continue
                            collectDocxContainerLines(fn, lines)
                        }
                    }
                }
                lines.joinToString("\n").takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        private fun collectDocxContainerLines(container: Element, out: MutableList<String>) {
            for (child in OfficeXmlUtils.effectiveChildElements(container)) {
                when (OfficeXmlUtils.localNameOf(child)) {
                    "p" -> {
                        val nestedBoxes = ArrayList<Element>()
                        val text = extractDocxParagraphText(child, nestedBoxes).trim()
                        if (text.isNotEmpty()) out.add(text)
                        for (box in nestedBoxes) {
                            collectDocxContainerLines(box, out)
                        }
                    }
                    "tbl" -> {
                        for (row in OfficeXmlUtils.effectiveChildElements(child)) {
                            if (OfficeXmlUtils.localNameOf(row) != "tr") continue
                            val cellTexts = ArrayList<String>()
                            for (cell in OfficeXmlUtils.childElementsByLocalName(row, "tc")) {
                                val cellLines = ArrayList<String>()
                                collectDocxContainerLines(cell, cellLines)
                                val joined = cellLines.joinToString(" ").trim()
                                if (joined.isNotEmpty()) cellTexts.add(joined)
                            }
                            if (cellTexts.isNotEmpty()) {
                                out.add(cellTexts.joinToString(" | "))
                            }
                        }
                    }
                    "sdt" -> {
                        OfficeXmlUtils.firstChildByLocalName(child, "sdtContent")
                            ?.let { collectDocxContainerLines(it, out) }
                    }
                    "txbxContent", "body", "tc" -> collectDocxContainerLines(child, out)
                }
            }
        }

        private fun extractDocxParagraphText(el: Element, nestedBoxes: MutableList<Element>): String {
            val sb = StringBuilder()
            fun walk(node: Element) {
                for (child in OfficeXmlUtils.effectiveChildElements(node)) {
                    when (OfficeXmlUtils.localNameOf(child)) {
                        "t" -> sb.append(child.textContent.orEmpty())
                        "tab" -> sb.append('\t')
                        "br", "cr" -> sb.append(' ')
                        "txbxContent" -> nestedBoxes.add(child)
                        "del", "instrText", "pPr", "rPr" -> Unit
                        else -> walk(child)
                    }
                }
            }
            walk(el)
            return sb.toString()
        }

        internal fun extractPptxText(file: File): String? = runCatching {
            ZipFile(file).use { zip ->
                val slidePaths = resolvePptxSlidePaths(zip).take(OfficeXmlUtils.MAX_PPTX_SLIDES)
                if (slidePaths.isEmpty()) return@use null
                val lines = ArrayList<String>()
                slidePaths.forEachIndexed { idx, slidePath ->
                    val slideBytes = OfficeXmlUtils.safeReadEntryBytes(zip, slidePath, MAX_OOXML_XML_BYTES)
                        ?: return@forEachIndexed
                    val slideDoc = runCatching { OfficeXmlUtils.parseXml(slideBytes) }.getOrNull()
                        ?: return@forEachIndexed
                    val slideLines = ArrayList<String>()
                    for (p in OfficeXmlUtils.descendantsByLocalName(slideDoc.documentElement, "p")) {
                        val sb = StringBuilder()
                        for (child in OfficeXmlUtils.descendantsByLocalName(p, "t")) {
                            sb.append(child.textContent.orEmpty())
                        }
                        val trimmed = sb.toString().trim()
                        if (trimmed.isNotEmpty()) slideLines.add(trimmed)
                    }
                    if (slideLines.isNotEmpty()) {
                        lines.add("[幻灯片 ${idx + 1}]")
                        lines.addAll(slideLines)
                    }
                }
                lines.joinToString("\n").takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        private fun resolvePptxSlidePaths(zip: ZipFile): List<String> {
            val presBytes = OfficeXmlUtils.safeReadEntryBytes(zip, "ppt/presentation.xml", MAX_OOXML_XML_BYTES)
            if (presBytes != null) {
                val ordered = runCatching {
                    val presDoc = OfficeXmlUtils.parseXml(presBytes)
                    val rels = OfficeXmlUtils.parseRelationships(zip, "ppt/_rels/presentation.xml.rels", "ppt")
                    val list = ArrayList<String>()
                    for (sldId in OfficeXmlUtils.descendantsByLocalName(presDoc.documentElement, "sldId")) {
                        val rId = OfficeXmlUtils.attr(sldId, "id", "r") ?: continue
                        val target = rels[rId]?.takeIf { !it.isExternal }?.resolvedZipPath ?: continue
                        list.add(target)
                    }
                    list
                }.getOrNull().orEmpty()
                if (ordered.isNotEmpty()) return ordered
            }

            val fallback = ArrayList<Pair<Int, String>>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val clean = entry.name.replace('\\', '/').trimStart('/')
                val match = SLIDE_ENTRY_REGEX.matchEntire(clean) ?: continue
                val num = match.groupValues[1].toIntOrNull() ?: continue
                fallback.add(num to clean)
            }
            return fallback.sortedBy { it.first }.map { it.second }
        }

        internal fun extractXlsxText(file: File): String? = runCatching {
            ZipFile(file).use { zip ->
                val sharedStrings = parseXlsxSharedStrings(zip)
                val sheets = resolveXlsxSheetMetas(zip).take(OfficeXmlUtils.MAX_SPREADSHEET_SHEETS)
                if (sheets.isEmpty()) return@use null

                val lines = ArrayList<String>()
                for ((sheetName, sheetPath) in sheets) {
                    val sheetBytes = OfficeXmlUtils.safeReadEntryBytes(zip, sheetPath, MAX_OOXML_XML_BYTES)
                        ?: continue
                    val sheetDoc = runCatching { OfficeXmlUtils.parseXml(sheetBytes) }.getOrNull()
                        ?: continue
                    val sheetData = OfficeXmlUtils.firstChildByLocalName(sheetDoc.documentElement, "sheetData")
                        ?: sheetDoc.documentElement
                    val rowElements = OfficeXmlUtils.childElementsByLocalName(sheetData, "row")
                    val sheetLines = ArrayList<String>()
                    var rowCount = 0
                    for (rowEl in rowElements) {
                        if (rowCount >= MAX_XLSX_ROWS) break
                        val cells = ArrayList<String>()
                        for (cellEl in OfficeXmlUtils.childElementsByLocalName(rowEl, "c")) {
                            val cellVal = extractXlsxCellValue(cellEl, sharedStrings).trim()
                            if (cellVal.isNotEmpty()) cells.add(cellVal)
                        }
                        if (cells.isNotEmpty()) {
                            sheetLines.add(cells.joinToString(" | "))
                            rowCount++
                        }
                    }
                    if (sheetLines.isNotEmpty()) {
                        lines.add("[工作表: $sheetName]")
                        lines.addAll(sheetLines)
                    }
                }
                lines.joinToString("\n").takeIf { it.isNotBlank() }
            }
        }.getOrNull()

        private fun parseXlsxSharedStrings(zip: ZipFile): List<String> {
            val bytes = OfficeXmlUtils.safeReadEntryBytes(zip, "xl/sharedStrings.xml", MAX_OOXML_XML_BYTES)
                ?: return emptyList()
            return runCatching {
                val doc = OfficeXmlUtils.parseXml(bytes)
                OfficeXmlUtils.childElementsByLocalName(doc.documentElement, "si").map { si ->
                    OfficeXmlUtils.descendantsByLocalName(si, "t")
                        .joinToString("") { it.textContent.orEmpty() }
                }
            }.getOrDefault(emptyList())
        }

        private fun resolveXlsxSheetMetas(zip: ZipFile): List<Pair<String, String>> {
            val wbBytes = OfficeXmlUtils.safeReadEntryBytes(zip, "xl/workbook.xml", MAX_OOXML_XML_BYTES)
            if (wbBytes != null) {
                val metas = runCatching {
                    val wbDoc = OfficeXmlUtils.parseXml(wbBytes)
                    val rels = OfficeXmlUtils.parseRelationships(zip, "xl/_rels/workbook.xml.rels", "xl")
                    val list = ArrayList<Pair<String, String>>()
                    for (sheetEl in OfficeXmlUtils.descendantsByLocalName(wbDoc.documentElement, "sheet")) {
                        val name = OfficeXmlUtils.attr(sheetEl, "name")?.takeIf { it.isNotBlank() } ?: "Sheet"
                        val rId = OfficeXmlUtils.attr(sheetEl, "id", "r") ?: continue
                        val target = rels[rId]?.takeIf { !it.isExternal }?.resolvedZipPath ?: continue
                        list.add(name to target)
                    }
                    list
                }.getOrNull().orEmpty()
                if (metas.isNotEmpty()) return metas
            }

            val fallback = ArrayList<Pair<Int, String>>()
            val entries = zip.entries()
            while (entries.hasMoreElements()) {
                val entry = entries.nextElement()
                if (entry.isDirectory) continue
                val clean = entry.name.replace('\\', '/').trimStart('/')
                val match = SHEET_ENTRY_REGEX.matchEntire(clean) ?: continue
                val num = match.groupValues[1].toIntOrNull() ?: continue
                fallback.add(num to clean)
            }
            return fallback.sortedBy { it.first }.map { (num, path) -> "Sheet$num" to path }
        }

        private fun extractXlsxCellValue(cellEl: Element, sharedStrings: List<String>): String {
            val type = OfficeXmlUtils.attr(cellEl, "t")
            return when (type) {
                "s" -> {
                    val idx = OfficeXmlUtils.firstChildByLocalName(cellEl, "v")
                        ?.textContent?.trim()?.toIntOrNull()
                    if (idx != null && idx in sharedStrings.indices) sharedStrings[idx] else ""
                }
                "inlineStr" -> {
                    val isEl = OfficeXmlUtils.firstChildByLocalName(cellEl, "is") ?: return ""
                    OfficeXmlUtils.descendantsByLocalName(isEl, "t")
                        .joinToString("") { it.textContent.orEmpty() }
                }
                "b" -> {
                    val raw = OfficeXmlUtils.firstChildByLocalName(cellEl, "v")?.textContent?.trim()
                    if (raw == "1") "TRUE" else "FALSE"
                }
                else -> OfficeXmlUtils.firstChildByLocalName(cellEl, "v")?.textContent.orEmpty()
            }
        }
    }
}
