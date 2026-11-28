package cn.adgry.maling.preview

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/**
 * 聊天消息工具调用与助手回复的工作区文件探测器。
 *
 * 从 `argsJson`、工具输出及助手回复文本中识别真实存在且位于 `workspaceRoot.canonicalFile` 边界内的文件，
 * 自动忽略不存在路径、目录、外链 URL、越界路径与符号链接逃逸，按发现顺序去重并限制最多返回 `maxCount` 个。
 */
object WorkspaceFileDetector {

    private const val CONTAINER_PREFIX_ROOT = "/root/workspace/"
    private const val CONTAINER_PREFIX_HOME = "/home/user/workspace/"
    private const val CONTAINER_PREFIX_BODY = """/(?:root|home/user)/workspace/"""
    private const val LEFT_BOUNDARY_PREFIX = """(?:^|(?<=[\s"'`<>()\[\]{}，。；：！？、（）【】「」『』《》“”‘’=:,;|]))"""
    private const val DISALLOWED_TOKEN_CHARS = """\s"'`<>()\[\]{}，。；：！？、（）【】「」『』《》“”‘’"""
    private const val DISALLOWED_SPACED_CHARS = """\r\n"'`<>()\[\]{}，。；：！？、（）【】「」『』《》“”‘’"""
    private const val RIGHT_BOUNDARY_SUFFIX = """(?=$|[\s"'`<>()\[\]{}，。；：！？、（）【】「」『』《》“”‘’,.;:!?|])"""

    private val PATH_ARG_KEYS = setOf(
        "path", "file", "file_path", "out", "output", "output_path", "output_file",
        "dest", "dst", "target", "src", "source", "image_path", "paths", "files",
    )
    private val IGNORED_ARG_KEYS = setOf("content", "text", "code", "prompt", "command")

    private val JSON_LENIENT = Json { isLenient = true; ignoreUnknownKeys = true }
    private val UTF8_NAME: String = StandardCharsets.UTF_8.name()

    private val URL_SCHEME_PREFIX_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://|^(?:data|blob|about|javascript|mailto|tel|file|content):", RegexOption.IGNORE_CASE)
    private val URL_SPAN_REGEX = Regex(
        """(?i)(?:[A-Za-z][A-Za-z0-9+.-]*://|(?:data|blob|about|javascript|mailto|tel|file|content):)[^$DISALLOWED_TOKEN_CHARS]+""",
    )
    private val FILE_LINE_REGEX = Regex("""(?m)^[ \t]*FILE:[ \t]*([^\r\n]+)$""")
    private val INLINE_BACKTICK_REGEX = Regex("""(?<!`)`([^`\r\n]{1,300})`(?!`)""")
    private val MARKDOWN_LINK_REGEX = Regex("""\[[^\]\r\n]*\]\(((?:[^()\r\n]|\([^()\r\n]*\)){1,300})\)""")
    private val DOUBLE_QUOTED_REGEX = Regex(""""([^"\r\n]{1,300})"""")
    private val SINGLE_QUOTED_REGEX = Regex("""'([^'\r\n]{1,300})'""")
    private val STANDALONE_TOKEN_REGEX = Regex(
        """[^$DISALLOWED_TOKEN_CHARS=:,;|]+""",
    )
    private val FALLBACK_JSON_PATH_REGEX = Regex(
        """"(?:path|file|file_path|out|output|output_path|output_file|dest|dst|target|src|source|image_path)"\s*:\s*"([^"\r\n]+)"""",
    )
    private val LEADING_NON_ASCII_TO_REL_REGEX = Regex("""^[^\x00-\x7F]+([A-Za-z0-9_./-]+\.[A-Za-z0-9]{1,10})$""")

    private data class CandidateMatch(
        val startOffset: Int,
        val priority: Int,
        val raw: String,
        val requirePreviewableExt: Boolean,
        val isMarkdownLink: Boolean = false,
    )

    /**
     * 从已完成工具调用的参数 JSON 与返回文本中探测工作区文件。
     */
    fun detectInToolCall(
        toolName: String,
        argsJson: String,
        result: String?,
        workspaceRoot: File,
        maxCount: Int = 6,
    ): List<File> {
        if (maxCount <= 0) return emptyList()
        val rootCanon = canonicalDirOrNull(workspaceRoot) ?: return emptyList()
        val rootPrefix = dirPrefix(rootCanon)

        val seen = LinkedHashSet<String>()
        val found = ArrayList<File>(maxCount)

        if (argsJson.isNotBlank()) {
            for (candidate in extractFromArgsJson(argsJson)) {
                addResolvedIfValid(candidate, allowAnyExtension = true, isMarkdownLink = false, rootCanon, rootPrefix, seen, found, maxCount)
                if (found.size >= maxCount) return found
            }
        }

        if (!result.isNullOrBlank()) {
            collectMatchesFromText(result, workspaceRoot, rootCanon).forEach { match ->
                if (found.size >= maxCount) return found
                addResolvedIfValid(
                    candidate = match.raw,
                    allowAnyExtension = !match.requirePreviewableExt,
                    isMarkdownLink = match.isMarkdownLink,
                    rootCanon = rootCanon,
                    rootPrefix = rootPrefix,
                    seen = seen,
                    found = found,
                    maxCount = maxCount,
                )
            }
        }

        return found
    }

    /**
     * 从助手回复文本中探测工作区文件（支持反引号、Markdown 链接、容器路径、绝对路径与常见相对路径）。
     */
    fun detectInAssistantText(
        text: String,
        workspaceRoot: File,
        maxCount: Int = 6,
    ): List<File> {
        if (maxCount <= 0 || text.isBlank()) return emptyList()
        val rootCanon = canonicalDirOrNull(workspaceRoot) ?: return emptyList()
        val rootPrefix = dirPrefix(rootCanon)

        val seen = LinkedHashSet<String>()
        val found = ArrayList<File>(maxCount)

        collectMatchesFromText(text, workspaceRoot, rootCanon).forEach { match ->
            if (found.size >= maxCount) return found
            addResolvedIfValid(
                candidate = match.raw,
                allowAnyExtension = !match.requirePreviewableExt,
                isMarkdownLink = match.isMarkdownLink,
                rootCanon = rootCanon,
                rootPrefix = rootPrefix,
                seen = seen,
                found = found,
                maxCount = maxCount,
            )
        }

        return found
    }

    private fun extractFromArgsJson(argsJson: String): List<String> {
        val parsed = runCatching { JSON_LENIENT.parseToJsonElement(argsJson) }.getOrNull()
        if (parsed != null) {
            val out = mutableListOf<String>()
            collectJsonPathArgs(parsed, out)
            return out
        }
        return FALLBACK_JSON_PATH_REGEX.findAll(argsJson)
            .map { it.groupValues[1] }
            .toList()
    }

    private fun collectJsonPathArgs(element: JsonElement, out: MutableList<String>) {
        when (element) {
            is JsonObject -> {
                for ((key, value) in element) {
                    val keyLower = key.lowercase()
                    when {
                        keyLower in PATH_ARG_KEYS -> extractStringValues(value, out)
                        keyLower !in IGNORED_ARG_KEYS -> collectJsonPathArgs(value, out)
                    }
                }
            }
            is JsonArray -> {
                for (item in element) {
                    collectJsonPathArgs(item, out)
                }
            }
            is JsonPrimitive -> Unit
        }
    }

    private fun extractStringValues(element: JsonElement, out: MutableList<String>) {
        when (element) {
            is JsonPrimitive -> if (element.isString && element.content.isNotBlank()) out.add(element.content)
            is JsonArray -> element.forEach { item ->
                if (item is JsonPrimitive && item.isString && item.content.isNotBlank()) out.add(item.content)
            }
            is JsonObject -> collectJsonPathArgs(element, out)
        }
    }

    private fun collectMatchesFromText(
        text: String,
        workspaceRoot: File,
        rootCanon: File,
    ): List<CandidateMatch> {
        val matches = mutableListOf<CandidateMatch>()
        val excludedUrlRanges = URL_SPAN_REGEX.findAll(text).map { it.range }.toList()

        for (m in FILE_LINE_REGEX.findAll(text)) {
            matches += CandidateMatch(m.range.first, priority = 0, raw = m.groupValues[1].trim(), requirePreviewableExt = false)
        }
        for (m in INLINE_BACKTICK_REGEX.findAll(text)) {
            matches += CandidateMatch(m.range.first, priority = 1, raw = m.groupValues[1].trim(), requirePreviewableExt = false)
        }
        for (m in MARKDOWN_LINK_REGEX.findAll(text)) {
            matches += CandidateMatch(
                startOffset = m.range.first,
                priority = 2,
                raw = m.groupValues[1].trim(),
                requirePreviewableExt = false,
                isMarkdownLink = true,
            )
        }
        for (m in DOUBLE_QUOTED_REGEX.findAll(text)) {
            matches += CandidateMatch(m.range.first, priority = 3, raw = m.groupValues[1].trim(), requirePreviewableExt = false)
        }
        for (m in SINGLE_QUOTED_REGEX.findAll(text)) {
            matches += CandidateMatch(m.range.first, priority = 3, raw = m.groupValues[1].trim(), requirePreviewableExt = false)
        }
        val hostPrefixes = listOf(workspaceRoot.path, rootCanon.path)
            .map { it.trimEnd(File.separatorChar) }
            .filter { it.isNotEmpty() }
            .distinct()
        val escapedHostPrefixes = hostPrefixes.map { Regex.escape(it + File.separator) }
        val allPrefixAlternation = (listOf(CONTAINER_PREFIX_BODY) + escapedHostPrefixes).joinToString("|")

        collectPrefixedMatches(
            text = text,
            prefixBodyRegex = CONTAINER_PREFIX_BODY,
            allPrefixAlternation = allPrefixAlternation,
            excludedUrlRanges = excludedUrlRanges,
            tokenPriority = 4,
            spacedPriority = 5,
            out = matches,
        )
        for (escapedHost in escapedHostPrefixes) {
            collectPrefixedMatches(
                text = text,
                prefixBodyRegex = escapedHost,
                allPrefixAlternation = allPrefixAlternation,
                excludedUrlRanges = excludedUrlRanges,
                tokenPriority = 6,
                spacedPriority = 7,
                out = matches,
            )
        }

        for (m in STANDALONE_TOKEN_REGEX.findAll(text)) {
            if (overlapsAnyRange(m.range, excludedUrlRanges)) continue
            val token = trimTrailingSentencePunct(m.value)
            if (token.isEmpty()) continue
            if (token.startsWith("/") || token.startsWith("~/") || token.startsWith("../") || token.startsWith("./../")) continue
            if (URL_SCHEME_PREFIX_REGEX.containsMatchIn(token)) continue

            matches += CandidateMatch(m.range.first, priority = 8, raw = token, requirePreviewableExt = true)
            val asciiTail = LEADING_NON_ASCII_TO_REL_REGEX.matchEntire(token)?.groupValues?.get(1)
            if (asciiTail != null) {
                matches += CandidateMatch(m.range.first, priority = 9, raw = asciiTail, requirePreviewableExt = true)
            }
        }

        return matches.sortedWith(compareBy<CandidateMatch>({ it.startOffset }, { it.priority }))
    }

    private fun collectPrefixedMatches(
        text: String,
        prefixBodyRegex: String,
        allPrefixAlternation: String,
        excludedUrlRanges: List<IntRange>,
        tokenPriority: Int,
        spacedPriority: Int,
        out: MutableList<CandidateMatch>,
    ) {
        val prefixFinder = Regex("""$LEFT_BOUNDARY_PREFIX($prefixBodyRegex)""")
        val tokenAtPrefix = Regex("""$prefixBodyRegex[^$DISALLOWED_TOKEN_CHARS]+""")
        val spacedAtPrefix = Regex(
            """$prefixBodyRegex(?:(?!$allPrefixAlternation)[^$DISALLOWED_SPACED_CHARS]){1,200}?\.[A-Za-z0-9]{1,10}$RIGHT_BOUNDARY_SUFFIX""",
        )

        for (pm in prefixFinder.findAll(text)) {
            val start = pm.range.first
            if (overlapsAnyRange(pm.range, excludedUrlRanges)) continue

            tokenAtPrefix.matchAt(text, start)?.let { tokenMatch ->
                if (!overlapsAnyRange(tokenMatch.range, excludedUrlRanges)) {
                    out += CandidateMatch(
                        startOffset = tokenMatch.range.first,
                        priority = tokenPriority,
                        raw = trimTrailingSentencePunct(tokenMatch.value),
                        requirePreviewableExt = false,
                    )
                }
            }
            spacedAtPrefix.matchAt(text, start)?.let { spacedMatch ->
                if (!overlapsAnyRange(spacedMatch.range, excludedUrlRanges)) {
                    out += CandidateMatch(
                        startOffset = spacedMatch.range.first,
                        priority = spacedPriority,
                        raw = spacedMatch.value,
                        requirePreviewableExt = false,
                    )
                }
            }
        }
    }

    private fun addResolvedIfValid(
        candidate: String,
        allowAnyExtension: Boolean,
        isMarkdownLink: Boolean,
        rootCanon: File,
        rootPrefix: String,
        seen: MutableSet<String>,
        found: MutableList<File>,
        maxCount: Int,
    ) {
        if (found.size >= maxCount) return
        val variants = buildCandidateVariants(candidate, isMarkdownLink)
        for (variant in variants) {
            if (!allowAnyExtension && !hasPreviewableExtension(variant)) continue
            val resolved = resolveSafeInWorkspace(variant, rootCanon, rootPrefix) ?: continue
            if (seen.add(resolved.path)) {
                found.add(resolved)
            }
            return
        }
    }

    private fun buildCandidateVariants(raw: String, isMarkdownLink: Boolean): List<String> {
        val cleaned = raw.trim().trim('"', '\'', '`')
        if (cleaned.isEmpty()) return emptyList()

        val variants = LinkedHashSet<String>()
        fun addWithDecoded(pathStr: String) {
            val trimmed = pathStr.trim()
            if (trimmed.isEmpty()) return
            variants.add(trimmed)
            if ('%' in trimmed) {
                runCatching { URLDecoder.decode(trimmed.replace("+", "%2B"), UTF8_NAME) }
                    .getOrNull()
                    ?.takeIf { it.isNotBlank() }
                    ?.let { variants.add(it) }
            }
        }

        if (isMarkdownLink) {
            var linkTarget = cleaned
            if (linkTarget.startsWith("<") && linkTarget.endsWith(">") && linkTarget.length > 2) {
                linkTarget = linkTarget.substring(1, linkTarget.length - 1).trim()
            }
            addWithDecoded(linkTarget)
            // Markdown 链接可能附带标题（path "title"）或锚点/查询（path#sec）
            val beforeTitle = stripMarkdownTitle(linkTarget)
            if (beforeTitle != linkTarget) addWithDecoded(beforeTitle)
            val beforeQueryOrHash = beforeTitle.substringBefore('#').substringBefore('?')
            if (beforeQueryOrHash != beforeTitle) addWithDecoded(beforeQueryOrHash)
        } else {
            addWithDecoded(cleaned)
            val withoutTrailing = trimTrailingSentencePunct(cleaned)
            if (withoutTrailing != cleaned) addWithDecoded(withoutTrailing)
        }

        return variants.toList()
    }

    private fun stripMarkdownTitle(target: String): String {
        val spaceQuote = target.indexOf(" \"")
        val spaceSingle = target.indexOf(" '")
        val cut = listOf(spaceQuote, spaceSingle).filter { it > 0 }.minOrNull()
        return if (cut != null) target.substring(0, cut).trim() else target
    }

    private fun hasPreviewableExtension(candidate: String): Boolean {
        val ext = candidate.substringAfterLast('/', candidate).substringAfterLast('.', "")
        if (ext.isEmpty() || ext.length > 12) return false
        return FilePreviewClassifier.classify(File("probe.$ext")) != FilePreviewType.BINARY
    }

    private fun resolveSafeInWorkspace(
        candidate: String,
        rootCanon: File,
        rootPrefix: String,
    ): File? {
        if (candidate.isEmpty() || '\u0000' in candidate) return null
        if (URL_SCHEME_PREFIX_REGEX.containsMatchIn(candidate)) return null
        if (candidate.startsWith("~/")) return null

        val file = when {
            candidate.startsWith(CONTAINER_PREFIX_ROOT) ->
                File(rootCanon, candidate.removePrefix(CONTAINER_PREFIX_ROOT))
            candidate.startsWith(CONTAINER_PREFIX_HOME) ->
                File(rootCanon, candidate.removePrefix(CONTAINER_PREFIX_HOME))
            candidate.startsWith("/") ->
                File(candidate)
            else ->
                File(rootCanon, candidate.removePrefix("./"))
        }

        val canon = runCatching { file.canonicalFile }.getOrNull() ?: return null
        if (!canon.path.startsWith(rootPrefix)) return null
        if (!canon.isFile) return null
        return canon
    }

    private fun trimTrailingSentencePunct(token: String): String {
        var end = token.length
        while (end > 0) {
            val ch = token[end - 1]
            if (ch == '.' || ch == ':' || ch == ',' || ch == ';' || ch == '!' || ch == '?' || ch == '`' || ch == '\'' || ch == '"') {
                end--
            } else {
                break
            }
        }
        return token.substring(0, end)
    }

    private fun overlapsAnyRange(range: IntRange, excluded: List<IntRange>): Boolean =
        excluded.any { ex -> range.first <= ex.last && ex.first <= range.last }

    private fun canonicalDirOrNull(file: File): File? =
        runCatching { file.canonicalFile }.getOrNull()?.takeIf { it.isDirectory }

    private fun dirPrefix(dirCanon: File): String =
        if (dirCanon.path.endsWith(File.separator)) dirCanon.path else dirCanon.path + File.separator
}
