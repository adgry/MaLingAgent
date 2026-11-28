package cn.adgry.maling.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.FileVisitOption
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** 全局搜索过滤范围 */
enum class SearchScope { ALL, MESSAGES, MEMORIES, WORKSPACE }

/** 对话会话 / 消息命中条目 */
data class MessageSearchHit(
    val sessionId: String,
    val messageId: String?,
    val sessionTitle: String,
    val role: String,
    val snippet: String,
    val timestamp: Long,
    val score: Int = 0,
)

/** 长期记忆命中条目 */
data class MemorySearchHit(
    val key: String,
    val snippet: String,
    val sizeBytes: Long,
    val updatedAt: Long,
    val score: Int = 0,
)

/** 工作区文件命中条目 */
data class WorkspaceSearchHit(
    val relativePath: String,
    val name: String,
    val isDir: Boolean,
    val sizeBytes: Long,
    val modifiedAt: Long,
    val snippet: String,
    val matchedByContent: Boolean,
    val score: Int = 0,
)

/** 全局搜索汇总结果 */
data class UniversalSearchResult(
    val query: String,
    val messageHits: List<MessageSearchHit> = emptyList(),
    val memoryHits: List<MemorySearchHit> = emptyList(),
    val fileHits: List<WorkspaceSearchHit> = emptyList(),
) {
    val totalCount: Int get() = messageHits.size + memoryHits.size + fileHits.size
    val isEmpty: Boolean get() = totalCount == 0
}

/**
 * W6-2 纯 JVM 协作可取消全局搜索引擎：
 * - 统一扫描全部会话（标题 + 逐条可见消息 content / thinking / toolName，跳过不可见 `system` 消息，
 *   并将 `tool` 命中解析到父级 `assistant` 消息 ID 以确保点击直达可见卡片）、长期记忆与工作区文件；
 * - 严格防护：跳过 `.git` / `node_modules` / `.gradle` / `build` / `.venv` 与隐藏目录、不跟随符号链接、
 *   canonical 路径防工作区逃逸、有界流式读取防 TOCTOU OOM、跳过二进制与 >256KB 大文件内容扫描、
 *   全程 `ensureActive()` 协作取消并显式重抛 `CancellationException`；
 * - 相关性排序并默认按 `30 / 20 / 30` 上限截断，确保千条历史与复杂工作区毫秒级响应。
 */
object UniversalSearchEngine {

    const val DEFAULT_MAX_MESSAGE_HITS = 30
    const val DEFAULT_MAX_MEMORY_HITS = 20
    const val DEFAULT_MAX_FILE_HITS = 30
    const val MAX_CONTENT_GREP_BYTES = 256L * 1024L
    const val MAX_WALK_DEPTH = 8
    const val MAX_FILES_SCANNED = 2_000

    private val WHITESPACE_RX = Regex("\\s+")

    private val SKIPPED_DIR_NAMES = setOf(
        ".git", "node_modules", ".gradle", "build", ".venv", "__pycache__", ".idea", ".cache",
    )

    private val BINARY_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "heic", "heif", "avif",
        "pdf", "zip", "gz", "tgz", "tar", "7z", "rar", "xz", "bz2",
        "apk", "aab", "jar", "war", "class", "dex", "so", "o", "a", "dll", "exe", "bin",
        "mp3", "mp4", "m4a", "mov", "avi", "mkv", "webm", "wav", "ogg", "flac",
        "ttf", "otf", "woff", "woff2", "db", "sqlite", "sqlite3",
        "doc", "docx", "xls", "xlsx", "ppt", "pptx",
    )

    private val KNOWN_TEXT_EXTENSIONS = setOf(
        "txt", "md", "markdown", "json", "jsonl", "xml", "kt", "kts", "java", "py",
        "js", "jsx", "ts", "tsx", "mjs", "cjs", "csv", "tsv", "log", "yml", "yaml",
        "toml", "html", "htm", "css", "scss", "less", "svg", "sh", "bash", "zsh",
        "gradle", "properties", "c", "cpp", "cc", "h", "hpp", "go", "rs", "sql",
        "ini", "conf", "cfg", "env", "gitignore", "dockerfile", "makefile", "tex",
        "rb", "php", "swift", "dart", "lua", "r", "vue", "svelte",
    )

    /** 拆分搜索词项（去空白、去重、保留原序） */
    fun tokenizeQuery(query: String): List<String> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val seen = LinkedHashSet<String>()
        val result = ArrayList<String>()
        trimmed.split(WHITESPACE_RX).forEach { part ->
            if (part.isNotEmpty() && seen.add(part.lowercase())) {
                result.add(part)
            }
        }
        return result
    }

    /**
     * 围绕首个命中词提取单行可读预览窗口（保留原始大小写与 snake_case，中英通用）。
     * 先在原文上定位命中索引并截取有界局部窗口，再对局部窗口做空白归一化，避免大文本全量正则拷贝。
     */
    fun extractSnippet(text: String, query: String, radiusChars: Int = 44): String {
        if (text.isBlank()) return ""
        val safeRadius = radiusChars.coerceAtLeast(12)
        val q = query.trim()
        if (q.isEmpty()) {
            val headLimit = (safeRadius * 4).coerceAtMost(text.length)
            val cleanedHead = text.substring(0, headLimit).replace(WHITESPACE_RX, " ").trim()
            val maxLen = safeRadius * 2
            return if (cleanedHead.length > maxLen) {
                cleanedHead.take(maxLen) + "…"
            } else if (headLimit < text.length) {
                "$cleanedHead…"
            } else {
                cleanedHead
            }
        }

        val terms = tokenizeQuery(q)
        var rawMatchIdx = text.indexOf(q, ignoreCase = true)
        var rawMatchLen = q.length
        if (rawMatchIdx < 0) {
            for (term in terms) {
                val idx = text.indexOf(term, ignoreCase = true)
                if (idx >= 0 && (rawMatchIdx < 0 || idx < rawMatchIdx)) {
                    rawMatchIdx = idx
                    rawMatchLen = term.length
                }
            }
        }
        if (rawMatchIdx < 0) {
            val headLimit = (safeRadius * 4).coerceAtMost(text.length)
            val cleanedHead = text.substring(0, headLimit).replace(WHITESPACE_RX, " ").trim()
            val maxLen = safeRadius * 2
            return if (cleanedHead.length > maxLen) {
                cleanedHead.take(maxLen) + "…"
            } else if (headLimit < text.length) {
                "$cleanedHead…"
            } else {
                cleanedHead
            }
        }

        val localMargin = safeRadius * 3
        val rawStart = (rawMatchIdx - localMargin).coerceAtLeast(0)
        val rawEnd = (rawMatchIdx + rawMatchLen + localMargin).coerceAtMost(text.length)
        val cleanedWindow = text.substring(rawStart, rawEnd).replace(WHITESPACE_RX, " ").trim()
        if (cleanedWindow.isEmpty()) return ""

        var matchIdx = cleanedWindow.indexOf(q, ignoreCase = true)
        var matchLen = q.length
        if (matchIdx < 0) {
            for (term in terms) {
                val idx = cleanedWindow.indexOf(term, ignoreCase = true)
                if (idx >= 0 && (matchIdx < 0 || idx < matchIdx)) {
                    matchIdx = idx
                    matchLen = term.length
                }
            }
        }
        if (matchIdx < 0) matchIdx = 0

        val start = (matchIdx - safeRadius).coerceAtLeast(0)
        val end = (matchIdx + matchLen + safeRadius).coerceAtMost(cleanedWindow.length)
        return buildString {
            if (rawStart > 0 || start > 0) append("…")
            append(cleanedWindow, start, end)
            if (rawEnd < text.length || end < cleanedWindow.length) append("…")
        }
    }

    /**
     * 执行跨对话、记忆库与工作区的统一检索。
     * 所有磁盘扫描均在 `Dispatchers.IO` 执行，并全程支持协程取消。
     */
    suspend fun search(
        query: String,
        sessions: List<ChatSession>,
        memories: List<MemoryEntry>,
        workspaceRoot: File?,
        scope: SearchScope = SearchScope.ALL,
        includeFileContent: Boolean = true,
        maxMessageHits: Int = DEFAULT_MAX_MESSAGE_HITS,
        maxMemoryHits: Int = DEFAULT_MAX_MEMORY_HITS,
        maxFileHits: Int = DEFAULT_MAX_FILE_HITS,
        projectFolder: String? = null,
        bookmarkedMsgIds: Set<String>? = null,
    ): UniversalSearchResult {
        val q = query.trim()
        val terms = tokenizeQuery(q)
        if (q.isEmpty() || terms.isEmpty()) {
            return UniversalSearchResult(query = "")
        }

        val ctx = currentCoroutineContext()
        ctx.ensureActive()

        val msgHits = if (scope == SearchScope.ALL || scope == SearchScope.MESSAGES) {
            searchMessages(
                query = q,
                terms = terms,
                sessions = sessions,
                cap = maxMessageHits.coerceAtLeast(1),
                projectFolder = projectFolder,
                bookmarkedMsgIds = bookmarkedMsgIds,
            )
        } else {
            emptyList()
        }

        ctx.ensureActive()

        // 当显式启用“仅收藏”过滤时，仅返回已收藏消息，避免混入未收藏的记忆或工作区文件
        val memHits = if (bookmarkedMsgIds == null && (scope == SearchScope.ALL || scope == SearchScope.MEMORIES)) {
            searchMemories(q, terms, memories, maxMemoryHits.coerceAtLeast(1))
        } else {
            emptyList()
        }

        ctx.ensureActive()

        val fileHits = if (bookmarkedMsgIds == null && (scope == SearchScope.ALL || scope == SearchScope.WORKSPACE) && workspaceRoot != null) {
            withContext(Dispatchers.IO) {
                searchWorkspace(q, terms, workspaceRoot, includeFileContent, maxFileHits.coerceAtLeast(1))
            }
        } else {
            emptyList()
        }

        return UniversalSearchResult(
            query = q,
            messageHits = msgHits,
            memoryHits = memHits,
            fileHits = fileHits,
        )
    }

    private suspend fun searchMessages(
        query: String,
        terms: List<String>,
        sessions: List<ChatSession>,
        cap: Int,
        projectFolder: String? = null,
        bookmarkedMsgIds: Set<String>? = null,
    ): List<MessageSearchHit> {
        val ctx = currentCoroutineContext()
        val hits = ArrayList<MessageSearchHit>()
        val folderFilter = projectFolder?.trim().orEmpty()

        for (session in sessions) {
            ctx.ensureActive()
            if (folderFilter.isNotEmpty() && !session.folder.trim().equals(folderFilter, ignoreCase = true)) {
                continue
            }
            val title = session.title.ifBlank { "未命名会话" }
            val titleScore = scoreField(title, query, terms, exactBonus = 135, phraseBonus = 100, termsBonus = 65)
            var matchedAnyMsgInSession = false

            // 预建 toolCallId -> 父级 assistant 消息 ID 映射，确保点击 tool 命中项可滚动到可见卡片
            val toolCallParentAssistantId = HashMap<String, String>()
            for (m in session.messages) {
                if (m.role == "assistant" && m.toolCalls.isNotEmpty()) {
                    for (tc in m.toolCalls) {
                        toolCallParentAssistantId.putIfAbsent(tc.id, m.id)
                    }
                }
            }

            var lastAssistantId: String? = null
            for (msg in session.messages) {
                ctx.ensureActive()
                // ChatScreen 不渲染 system 消息，跳过以防出现无法定位的幽灵命中项
                if (msg.role == "system") continue
                if (msg.role == "assistant") lastAssistantId = msg.id
                if (bookmarkedMsgIds != null && msg.id !in bookmarkedMsgIds) continue

                val contentScore = scoreField(msg.content, query, terms, exactBonus = 95, phraseBonus = 75, termsBonus = 45)
                val thinkingScore = if (!msg.thinking.isNullOrBlank()) {
                    scoreField(msg.thinking, query, terms, exactBonus = 65, phraseBonus = 50, termsBonus = 30)
                } else {
                    0
                }
                val toolText = buildToolMatchText(msg)
                val toolScore = if (toolText.isNotEmpty()) {
                    scoreField(toolText, query, terms, exactBonus = 80, phraseBonus = 60, termsBonus = 35)
                } else {
                    0
                }

                val bestScore = maxOf(contentScore, thinkingScore, toolScore)
                if (bestScore > 0) {
                    matchedAnyMsgInSession = true
                    val snippetSource = when {
                        contentScore >= thinkingScore && contentScore >= toolScore -> msg.content
                        toolScore >= thinkingScore -> toolText
                        else -> msg.thinking.orEmpty()
                    }
                    val snippetPrefix = when {
                        contentScore >= thinkingScore && contentScore >= toolScore -> ""
                        toolScore >= thinkingScore -> "[工具] "
                        else -> "[思考] "
                    }
                    val resolvedMessageId = if (msg.role == "tool") {
                        msg.toolCallId?.let { toolCallParentAssistantId[it] } ?: lastAssistantId
                    } else {
                        msg.id
                    }
                    hits.add(
                        MessageSearchHit(
                            sessionId = session.id,
                            messageId = resolvedMessageId,
                            sessionTitle = title,
                            role = msg.role,
                            snippet = snippetPrefix + extractSnippet(snippetSource, query),
                            timestamp = if (msg.timestamp > 0L) msg.timestamp else session.updatedAt,
                            score = bestScore + (if (titleScore > 0) 15 else 0) + (if (session.pinned) 5 else 0),
                        ),
                    )
                }
            }

            if (bookmarkedMsgIds == null && titleScore > 0 && !matchedAnyMsgInSession) {
                val lastVisible = session.messages.lastOrNull { it.role != "system" && it.role != "tool" }
                val fallbackPreview = session.messages
                    .lastOrNull { it.role != "system" && it.role != "tool" && it.content.isNotBlank() }
                    ?.content
                    ?.let { extractSnippet(it, query) }
                    ?.takeIf { it.isNotBlank() }
                    ?: "匹配会话标题"
                hits.add(
                    MessageSearchHit(
                        sessionId = session.id,
                        messageId = lastVisible?.id,
                        sessionTitle = title,
                        role = "session",
                        snippet = fallbackPreview,
                        timestamp = session.updatedAt,
                        score = titleScore + (if (session.pinned) 5 else 0),
                    ),
                )
            }
        }

        return hits
            .sortedWith(
                compareByDescending<MessageSearchHit> { it.score }
                    .thenByDescending { it.timestamp }
                    .thenBy { it.sessionTitle.lowercase() },
            )
            .take(cap)
    }

    private suspend fun searchMemories(
        query: String,
        terms: List<String>,
        memories: List<MemoryEntry>,
        cap: Int,
    ): List<MemorySearchHit> {
        val ctx = currentCoroutineContext()
        val hits = ArrayList<MemorySearchHit>()
        for (entry in memories) {
            ctx.ensureActive()
            val keyScore = scoreField(entry.key, query, terms, exactBonus = 140, phraseBonus = 105, termsBonus = 70)
            val bodyScore = scoreField(entry.content, query, terms, exactBonus = 85, phraseBonus = 65, termsBonus = 40)
            val totalScore = when {
                keyScore > 0 && bodyScore > 0 -> maxOf(keyScore, bodyScore) + 20
                keyScore > 0 -> keyScore
                bodyScore > 0 -> bodyScore
                else -> 0
            }
            if (totalScore > 0) {
                val snippet = if (bodyScore > 0) {
                    extractSnippet(entry.content, query)
                } else {
                    extractSnippet(entry.content.ifBlank { entry.key }, query)
                }
                hits.add(
                    MemorySearchHit(
                        key = entry.key,
                        snippet = snippet,
                        sizeBytes = entry.sizeBytes,
                        updatedAt = entry.updatedAt,
                        score = totalScore,
                    ),
                )
            }
        }
        return hits
            .sortedWith(
                compareByDescending<MemorySearchHit> { it.score }
                    .thenByDescending { it.updatedAt }
                    .thenBy { it.key.lowercase() },
            )
            .take(cap)
    }

    private suspend fun searchWorkspace(
        query: String,
        terms: List<String>,
        workspaceRoot: File,
        includeFileContent: Boolean,
        cap: Int,
    ): List<WorkspaceSearchHit> {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        if (!workspaceRoot.isDirectory) return emptyList()
        val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return emptyList()
        val rootPath = rootCanon.toPath()
        val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separator
        val visitedDirs = HashSet<String>()
        val hits = ArrayList<WorkspaceSearchHit>()
        var scannedCount = 0

        try {
            Files.walkFileTree(
                rootPath,
                emptySet<FileVisitOption>(),
                MAX_WALK_DEPTH,
                object : SimpleFileVisitor<Path>() {
                    override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                        ctx.ensureActive()
                        if (scannedCount >= MAX_FILES_SCANNED) return FileVisitResult.TERMINATE
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(dir)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        val dirFile = dir.toFile()
                        if (dir != rootPath) {
                            val dirName = dirFile.name
                            if (dirName.startsWith(".") || dirName.lowercase() in SKIPPED_DIR_NAMES) {
                                return FileVisitResult.SKIP_SUBTREE
                            }
                        }
                        val dirCanon = runCatching { dirFile.canonicalFile }.getOrNull()
                            ?: return FileVisitResult.SKIP_SUBTREE
                        if (dir != rootPath && !dirCanon.path.startsWith(rootPrefix)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        if (!visitedDirs.add(dirCanon.path)) {
                            return FileVisitResult.SKIP_SUBTREE
                        }
                        if (dir != rootPath) {
                            scannedCount++
                            val rel = dirCanon.relativeTo(rootCanon).path.replace('\\', '/')
                            val nameScore = scoreField(dirCanon.name, query, terms, exactBonus = 125, phraseBonus = 95, termsBonus = 60)
                            val pathScore = scoreField(rel, query, terms, exactBonus = 100, phraseBonus = 80, termsBonus = 50)
                            val best = maxOf(nameScore, pathScore)
                            if (best > 0) {
                                hits.add(
                                    WorkspaceSearchHit(
                                        relativePath = rel,
                                        name = dirCanon.name,
                                        isDir = true,
                                        sizeBytes = 0L,
                                        modifiedAt = dirCanon.lastModified(),
                                        snippet = "目录 · $rel",
                                        matchedByContent = false,
                                        score = best,
                                    ),
                                )
                            }
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                        ctx.ensureActive()
                        if (scannedCount >= MAX_FILES_SCANNED) return FileVisitResult.TERMINATE
                        if (attrs.isSymbolicLink || Files.isSymbolicLink(file)) {
                            return FileVisitResult.CONTINUE
                        }
                        val f = file.toFile()
                        val canon = runCatching { f.canonicalFile }.getOrNull() ?: return FileVisitResult.CONTINUE
                        if (!canon.path.startsWith(rootPrefix)) {
                            return FileVisitResult.CONTINUE
                        }
                        scannedCount++
                        val rel = canon.relativeTo(rootCanon).path.replace('\\', '/')
                        val size = attrs.size()
                        val nameScore = scoreField(canon.name, query, terms, exactBonus = 140, phraseBonus = 105, termsBonus = 68)
                        val pathScore = scoreField(rel, query, terms, exactBonus = 110, phraseBonus = 85, termsBonus = 55)
                        val metaScore = maxOf(nameScore, pathScore)

                        var contentScore = 0
                        var contentSnippet = ""
                        if (includeFileContent && size in 1L..MAX_CONTENT_GREP_BYTES && !isBinaryExtension(canon)) {
                            val text = readUtf8TextIfNotBinary(canon)
                            if (text != null) {
                                contentScore = scoreField(text, query, terms, exactBonus = 85, phraseBonus = 65, termsBonus = 40)
                                if (contentScore > 0) {
                                    contentSnippet = extractSnippet(text, query)
                                }
                            }
                        }

                        if (metaScore > 0 || contentScore > 0) {
                            val combinedScore = when {
                                metaScore > 0 && contentScore > 0 -> maxOf(metaScore, contentScore) + 20
                                metaScore > 0 -> metaScore
                                else -> contentScore
                            }
                            hits.add(
                                WorkspaceSearchHit(
                                    relativePath = rel,
                                    name = canon.name,
                                    isDir = false,
                                    sizeBytes = size,
                                    modifiedAt = canon.lastModified(),
                                    snippet = if (contentSnippet.isNotEmpty()) contentSnippet else rel,
                                    matchedByContent = contentScore > 0 && metaScore == 0,
                                    score = combinedScore,
                                ),
                            )
                        }
                        return FileVisitResult.CONTINUE
                    }

                    override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                        FileVisitResult.CONTINUE
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // 目录读取局部失败时返回已收集到的命中结果
        }

        return hits
            .sortedWith(
                compareByDescending<WorkspaceSearchHit> { it.score }
                    .thenBy { it.isDir } // 文件优先于目录
                    .thenByDescending { it.modifiedAt }
                    .thenBy { it.relativePath.lowercase() },
            )
            .take(cap)
    }

    private fun buildToolMatchText(msg: Message): String = buildString {
        if (!msg.toolName.isNullOrBlank()) {
            append(msg.toolName)
        }
        if (msg.toolCalls.isNotEmpty()) {
            if (isNotEmpty()) append(' ')
            append(msg.toolCalls.joinToString(" ") { it.name })
        }
        if (msg.role == "tool" && !msg.toolResult.isNullOrBlank()) {
            if (isNotEmpty()) append(" · ")
            append(msg.toolResult.take(1000))
        }
    }

    private fun scoreField(
        text: String,
        query: String,
        terms: List<String>,
        exactBonus: Int,
        phraseBonus: Int,
        termsBonus: Int,
    ): Int {
        if (text.isEmpty()) return 0
        val trimmed = text.trim()
        if (trimmed.equals(query, ignoreCase = true)) return exactBonus
        val phraseIdx = text.indexOf(query, ignoreCase = true)
        if (phraseIdx >= 0) {
            val prefixBoost = if (phraseIdx == 0) 15 else 0
            return phraseBonus + prefixBoost
        }
        if (terms.size <= 1) return 0
        var matchedAll = true
        for (term in terms) {
            if (!text.contains(term, ignoreCase = true)) {
                matchedAll = false
                break
            }
        }
        return if (matchedAll) termsBonus else 0
    }

    private fun isBinaryExtension(file: File): Boolean {
        val ext = file.extension.lowercase()
        return ext.isNotEmpty() && ext in BINARY_EXTENSIONS
    }

    /**
     * 通过有界 `InputStream`（最多读取 `MAX_CONTENT_GREP_BYTES + 1` 字节）安全读取 UTF-8 文本文件，
     * 防止大文件并发写入导致的 TOCTOU OOM；含 NUL 字节、过多控制字符或非法 UTF-8 序列的一律返回 null。
     */
    internal fun readUtf8TextIfNotBinary(file: File): String? = runCatching {
        val maxBytes = MAX_CONTENT_GREP_BYTES.toInt()
        val len = file.length()
        if (len <= 0L || len > MAX_CONTENT_GREP_BYTES) return null

        val out = ByteArrayOutputStream(minOf(len.toInt(), 16_384).coerceAtLeast(256))
        val buf = ByteArray(8_192)
        var total = 0
        file.inputStream().buffered().use { input ->
            while (true) {
                val toRead = minOf(buf.size, (maxBytes + 1) - total)
                if (toRead <= 0) break
                val n = input.read(buf, 0, toRead)
                if (n < 0) break
                total += n
                if (total > maxBytes) return null
                for (i in 0 until n) {
                    if (buf[i] == 0.toByte()) return null
                }
                out.write(buf, 0, n)
            }
        }
        if (total <= 0) return null

        val bytes = out.toByteArray()
        val ext = file.extension.lowercase()
        val isKnownText = ext in KNOWN_TEXT_EXTENSIONS
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString()
        if (!isKnownText) {
            var badControls = 0
            val sampleLen = minOf(decoded.length, 4096)
            for (i in 0 until sampleLen) {
                val ch = decoded[i]
                if (ch != '\t' && ch != '\n' && ch != '\r' && Character.isISOControl(ch)) {
                    badControls++
                }
            }
            if (sampleLen > 0 && badControls * 20 > sampleLen) return null
        }
        decoded
    }.getOrNull()
}
