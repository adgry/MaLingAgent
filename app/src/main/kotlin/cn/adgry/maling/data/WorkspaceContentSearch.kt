package cn.adgry.maling.data

import java.io.File
import java.nio.file.Files
import java.util.Locale

data class WorkspaceContentHit(
    val relPath: String,
    val fileName: String,
    val lineNumber: Int,
    val lineText: String,
    val matchStart: Int,
    val matchEnd: Int,
)

data class WorkspaceSearchResult(
    val hits: List<WorkspaceContentHit>,
    val filesScanned: Int,
    val truncated: Boolean,
    val regexFallbackToLiteral: Boolean = false,
)

/**
 * Bounded recursive UTF-8 full-text content search (`grep`) inside the workspace.
 *
 * - Never follows symlinks and enforces canonical containment inside [workspaceRoot].
 * - Skips `.git` / `.maling_checkpoints` / hidden cache directories and binary files.
 * - Enforces hard bounds on scanned files, per-file byte size, and hit count, with cooperative cancellation.
 */
object WorkspaceContentSearch {

    const val DEFAULT_MAX_FILES = 300
    const val DEFAULT_MAX_BYTES_PER_FILE = 512L * 1024L
    const val DEFAULT_MAX_HITS = 100
    private const val MAX_SNIPPET_CHARS = 220

    private val SKIP_DIR_NAMES = setOf(
        ".git",
        ".maling_checkpoints",
        ".gradle",
        ".idea",
        "node_modules",
        "__pycache__",
        ".venv",
        "venv",
        "build",
    )

    private val BINARY_EXTENSIONS = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "ico", "heic", "avif",
        "pdf", "zip", "tar", "gz", "tgz", "7z", "rar", "xz", "bz2",
        "apk", "aab", "jar", "aar", "so", "dex", "class", "o", "a", "dylib",
        "mp3", "mp4", "mkv", "mov", "avi", "wav", "ogg", "flac", "m4a",
        "ttf", "otf", "woff", "woff2",
        "docx", "xlsx", "pptx", "doc", "xls", "ppt",
        "db", "sqlite", "sqlite3", "bin", "dat",
    )

    fun search(
        workspaceRoot: File,
        query: String,
        subDir: String = "",
        useRegex: Boolean = false,
        maxFiles: Int = DEFAULT_MAX_FILES,
        maxBytesPerFile: Long = DEFAULT_MAX_BYTES_PER_FILE,
        maxHits: Int = DEFAULT_MAX_HITS,
        isCancelled: () -> Boolean = { false },
    ): WorkspaceSearchResult {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || maxFiles <= 0 || maxHits <= 0 || maxBytesPerFile <= 0L) {
            return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
        }
        val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull()
            ?: return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
        if (!rootCanon.isDirectory) {
            return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
        }

        val rootPrefix = if (rootCanon.path.endsWith(File.separator)) {
            rootCanon.path
        } else {
            rootCanon.path + File.separator
        }

        val startDir = if (subDir.isBlank()) {
            rootCanon
        } else {
            val candidate = runCatching { File(rootCanon, subDir.trim('/')).canonicalFile }.getOrNull()
                ?: return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
            if (candidate.path != rootCanon.path && !candidate.path.startsWith(rootPrefix)) {
                return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
            }
            if (!candidate.isDirectory) {
                return WorkspaceSearchResult(hits = emptyList(), filesScanned = 0, truncated = false)
            }
            candidate
        }

        var compiledRegex: Regex? = null
        var regexFallback = false
        if (useRegex) {
            compiledRegex = runCatching { Regex(trimmed, setOf(RegexOption.IGNORE_CASE)) }.getOrNull()
            if (compiledRegex == null) {
                regexFallback = true
            }
        }

        val hits = ArrayList<WorkspaceContentHit>(minOf(maxHits, 64))
        var filesScanned = 0
        var truncated = false

        val dirStack = ArrayDeque<File>()
        dirStack.addLast(startDir)

        outer@ while (dirStack.isNotEmpty()) {
            if (isCancelled()) break
            val dir = dirStack.removeLast()
            val children = dir.listFiles()?.sortedBy { it.name.lowercase(Locale.ROOT) } ?: continue

            val subDirs = ArrayList<File>()
            for (child in children) {
                if (isCancelled()) break@outer
                val childPath = child.toPath()
                if (Files.isSymbolicLink(childPath)) continue

                val childName = child.name
                if (child.isDirectory) {
                    if (childName in SKIP_DIR_NAMES || childName.startsWith(".")) continue
                    subDirs.add(child)
                    continue
                }
                if (!child.isFile) continue

                val ext = child.extension.lowercase(Locale.ROOT)
                if (ext in BINARY_EXTENSIONS) continue

                val fileLen = child.length()
                if (fileLen <= 0L) continue
                if (fileLen > maxBytesPerFile) {
                    truncated = true
                    continue
                }

                if (filesScanned >= maxFiles) {
                    truncated = true
                    break@outer
                }

                if (FileCheckpointRepo.isBinaryFile(child)) continue

                val childCanon = runCatching { child.canonicalFile }.getOrNull() ?: continue
                if (!childCanon.path.startsWith(rootPrefix)) continue
                val relPath = runCatching {
                    childCanon.relativeTo(rootCanon).invariantSeparatorsPath
                }.getOrNull() ?: continue

                filesScanned++
                val reachedHitCap = scanFile(
                    file = childCanon,
                    relPath = relPath,
                    query = trimmed,
                    regex = compiledRegex,
                    maxHits = maxHits,
                    hits = hits,
                    isCancelled = isCancelled,
                )
                if (reachedHitCap) {
                    truncated = true
                    break@outer
                }
            }

            // Push subdirectories in reverse order so alphabetical order is preserved on LIFO stack.
            for (i in subDirs.lastIndex downTo 0) {
                dirStack.addLast(subDirs[i])
            }
        }

        return WorkspaceSearchResult(
            hits = hits,
            filesScanned = filesScanned,
            truncated = truncated,
            regexFallbackToLiteral = regexFallback,
        )
    }

    private fun scanFile(
        file: File,
        relPath: String,
        query: String,
        regex: Regex?,
        maxHits: Int,
        hits: MutableList<WorkspaceContentHit>,
        isCancelled: () -> Boolean,
    ): Boolean {
        runCatching {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                var lineNumber = 0
                while (true) {
                    if ((lineNumber and 63) == 0 && isCancelled()) return false
                    val rawLine = reader.readLine() ?: break
                    lineNumber++

                    val matchRange = findMatch(rawLine, query, regex) ?: continue
                    val (snippet, adjStart, adjEnd) = buildSnippet(rawLine, matchRange.first, matchRange.second)
                    hits.add(
                        WorkspaceContentHit(
                            relPath = relPath,
                            fileName = file.name,
                            lineNumber = lineNumber,
                            lineText = snippet,
                            matchStart = adjStart,
                            matchEnd = adjEnd,
                        ),
                    )
                    if (hits.size >= maxHits) {
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun findMatch(line: String, query: String, regex: Regex?): Pair<Int, Int>? {
        if (regex != null) {
            val match = regex.find(line) ?: return null
            val start = match.range.first.coerceIn(0, line.length)
            val end = (match.range.last + 1).coerceIn(start, line.length)
            return start to end
        }
        val idx = line.indexOf(query, ignoreCase = true)
        if (idx < 0) return null
        val end = (idx + query.length).coerceAtMost(line.length)
        return idx to end
    }

    internal fun buildSnippet(
        rawLine: String,
        matchStart: Int,
        matchEnd: Int,
        maxChars: Int = MAX_SNIPPET_CHARS,
    ): Triple<String, Int, Int> {
        val clean = rawLine.replace('\t', ' ')
        val clampedStart = matchStart.coerceIn(0, clean.length)
        val clampedEnd = matchEnd.coerceIn(clampedStart, clean.length)
        if (clean.length <= maxChars) {
            return Triple(clean, clampedStart, clampedEnd)
        }
        val leadContext = (maxChars / 3).coerceAtLeast(24)
        val windowStart = (clampedStart - leadContext).coerceAtLeast(0)
        val windowEnd = (windowStart + maxChars).coerceAtMost(clean.length)
        val prefix = if (windowStart > 0) "…" else ""
        val suffix = if (windowEnd < clean.length) "…" else ""
        val snippet = prefix + clean.substring(windowStart, windowEnd) + suffix
        val adjStart = (clampedStart - windowStart + prefix.length).coerceIn(0, snippet.length)
        val adjEnd = (clampedEnd - windowStart + prefix.length).coerceIn(adjStart, snippet.length)
        return Triple(snippet, adjStart, adjEnd)
    }
}
