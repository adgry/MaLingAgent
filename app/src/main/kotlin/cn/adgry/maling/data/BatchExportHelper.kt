package cn.adgry.maling.data

import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Wave 6A 会话分组/标签规范化、组合过滤、抽屉时间分组与批量 ZIP 导出纯 JVM 工具集。
 *
 * - 零 Android 依赖、零外部依赖（纯 `java.util.zip`）；
 * - 所有文件夹/标签经过空白折叠与控制字符清洗；
 * - ZIP 导出对文件名做严格清洗与大小写不敏感去重，并以临时文件 + fsync + rename 原子落盘。
 */
object BatchExportHelper {

    const val MAX_FOLDER_LENGTH = 24
    const val MAX_TAG_COUNT = 6
    const val MAX_TAG_LENGTH = 16
    private const val MAX_ZIP_STEM_LENGTH = 48

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val UNSAFE_FILE_CHARS_REGEX = Regex("[:*?\"<>|/\\\\]")
    private val MULTI_UNDERSCORE_REGEX = Regex("_+")
    private val TAG_SPLIT_REGEX = Regex("[,，;；\\n\\r]+")

    /**
     * 规范化分组名称：移除控制字符、修剪首尾空白、折叠连续空白并限制在 24 字符以内。
     */
    fun normalizeFolderName(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = raw
            .filter { it.code >= 0x20 && it.code != 0x7F }
            .trim()
            .let { WHITESPACE_REGEX.replace(it, " ") }
            .trim()
        if (cleaned.isEmpty()) return ""
        return cleaned.take(MAX_FOLDER_LENGTH).trim()
    }

    /**
     * 规范化标签列表：移除控制字符、去除前导 `#`、折叠空白、按大小写不敏感去重，
     * 最多保留 6 个标签，每个标签最多 16 字符。
     */
    fun normalizeTags(rawTags: List<String>): List<String> {
        if (rawTags.isEmpty()) return emptyList()
        val result = ArrayList<String>(minOf(rawTags.size, MAX_TAG_COUNT))
        val seenLower = HashSet<String>()
        for (raw in rawTags) {
            if (result.size >= MAX_TAG_COUNT) break
            val cleaned = raw
                .filter { it.code >= 0x20 && it.code != 0x7F }
                .trim()
                .trimStart('#')
                .trim()
                .let { WHITESPACE_REGEX.replace(it, " ") }
                .take(MAX_TAG_LENGTH)
                .trim()
            if (cleaned.isEmpty()) continue
            val key = cleaned.lowercase(Locale.ROOT)
            if (seenLower.add(key)) {
                result.add(cleaned)
            }
        }
        return result
    }

    /** 将用户以逗号/中文逗号/分号/换行分隔输入的标签文本解析并规范化。 */
    fun parseTagsInput(rawInput: String?): List<String> {
        if (rawInput.isNullOrBlank()) return emptyList()
        return normalizeTags(TAG_SPLIT_REGEX.split(rawInput))
    }

    /**
     * 组合过滤会话列表（保留调用方顺序）：
     * - [pinnedOnly]：仅保留置顶会话；
     * - [folderFilter]：按规范化分组名精确匹配（大小写不敏感）；
     * - [tagFilter]：按规范化标签名匹配（忽略前导 `#`，大小写不敏感）；
     * - [query]：匹配标题、分组名、标签名及非 `tool` 角色消息正文（大小写不敏感）。
     */
    fun filterSessions(
        sessions: List<ChatSession>,
        query: String = "",
        folderFilter: String? = null,
        tagFilter: String? = null,
        pinnedOnly: Boolean = false,
        folderOf: (ChatSession) -> String = { "" },
        tagsOf: (ChatSession) -> List<String> = { emptyList() },
    ): List<ChatSession> {
        val normQuery = query.trim()
        val normFolderFilter = normalizeFolderName(folderFilter)
        val normTagFilter = normalizeTags(listOfNotNull(tagFilter)).firstOrNull().orEmpty()

        return sessions.filter { s ->
            if (pinnedOnly && !s.pinned) return@filter false

            val sessionFolder = normalizeFolderName(folderOf(s))
            if (normFolderFilter.isNotEmpty() && !sessionFolder.equals(normFolderFilter, ignoreCase = true)) {
                return@filter false
            }

            val sessionTags = normalizeTags(tagsOf(s))
            if (normTagFilter.isNotEmpty() && sessionTags.none { it.equals(normTagFilter, ignoreCase = true) }) {
                return@filter false
            }

            if (normQuery.isNotEmpty()) {
                val titleHit = s.title.contains(normQuery, ignoreCase = true)
                val folderHit = sessionFolder.isNotEmpty() && sessionFolder.contains(normQuery, ignoreCase = true)
                val tagHit = sessionTags.any { it.contains(normQuery, ignoreCase = true) }
                val msgHit = s.messages.any { m -> m.role != "tool" && m.content.contains(normQuery, ignoreCase = true) }
                if (!titleHit && !folderHit && !tagHit && !msgHit) return@filter false
            }

            true
        }
    }

    /** 收集所有去重且规范化后的非空分组名（保留首次大小写，按字母序排列）。 */
    fun collectDistinctFolders(
        sessions: List<ChatSession>,
        folderOf: (ChatSession) -> String = { "" },
    ): List<String> {
        val byLower = LinkedHashMap<String, String>()
        for (s in sessions) {
            val f = normalizeFolderName(folderOf(s))
            if (f.isNotEmpty()) {
                val key = f.lowercase(Locale.ROOT)
                if (key !in byLower) byLower[key] = f
            }
        }
        return byLower.values.sortedBy { it.lowercase(Locale.ROOT) }
    }

    /** 收集所有去重且规范化后的非空标签（按出现频次降序、名称升序排列）。 */
    fun collectDistinctTags(
        sessions: List<ChatSession>,
        tagsOf: (ChatSession) -> List<String> = { emptyList() },
    ): List<String> {
        val canonical = LinkedHashMap<String, String>()
        val counts = HashMap<String, Int>()
        for (s in sessions) {
            for (tag in normalizeTags(tagsOf(s))) {
                val key = tag.lowercase(Locale.ROOT)
                if (key !in canonical) canonical[key] = tag
                counts[key] = (counts[key] ?: 0) + 1
            }
        }
        return canonical.entries
            .sortedWith(compareByDescending<Map.Entry<String, String>> { counts[it.key] ?: 0 }.thenBy { it.key })
            .map { it.value }
    }

    /** 按抽屉标准分桶（「置顶」/「今天」/「昨天」/「7 天内」/「更早」）对会话排序分组。 */
    fun groupSessionsForDrawer(
        sessions: List<ChatSession>,
        nowMs: Long = System.currentTimeMillis(),
    ): LinkedHashMap<String, List<ChatSession>> {
        val sorted = sessions.sortedByDescending { it.updatedAt }
        val (pinnedList, normalList) = sorted.partition { it.pinned }
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val todayStart = cal.timeInMillis
        val yesterdayStart = todayStart - 86_400_000L
        val weekStart = todayStart - 86_400_000L * 7

        val groups = LinkedHashMap<String, List<ChatSession>>()
        if (pinnedList.isNotEmpty()) groups["置顶"] = pinnedList
        val byDate = normalList.groupBy { s ->
            when {
                s.updatedAt >= todayStart -> "今天"
                s.updatedAt >= yesterdayStart -> "昨天"
                s.updatedAt >= weekStart -> "7 天内"
                else -> "更早"
            }
        }
        listOf("今天", "昨天", "7 天内", "更早").forEach { key ->
            byDate[key]?.takeIf { it.isNotEmpty() }?.let { groups[key] = it }
        }
        return groups
    }

    /**
     * 将多个会话批量打包导出为标准 ZIP 文件（每个会话包含 `markdown/<stem>.md` 与 `json/<stem>.json`，
     * 根目录附 `manifest.txt` 索引），采用临时文件 + fsync + 原子重命名落盘。
     */
    fun exportSessionsToZip(
        sessions: List<ChatSession>,
        destZip: File,
        markdownOf: (ChatSession) -> String,
        jsonOf: (ChatSession) -> String,
    ): Result<File> = runCatching {
        require(sessions.isNotEmpty()) { "没有可导出的会话" }
        val target = destZip.canonicalFile
        val parent = target.parentFile ?: throw IllegalArgumentException("无法确定导出目录")
        if (!parent.exists() && !parent.mkdirs()) {
            throw IllegalStateException("无法创建导出目录：${parent.absolutePath}")
        }

        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        val usedStemsLower = HashSet<String>()
        val manifestLines = ArrayList<String>(sessions.size + 4)
        val tsFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        manifestLines.add("MaLingAgent Batch Session Export")
        manifestLines.add("ExportedAt: ${tsFormatter.format(Date())}")
        manifestLines.add("Count: ${sessions.size}")
        manifestLines.add("---")

        try {
            tmp.outputStream().use { fos ->
                ZipOutputStream(fos.buffered()).use { zos ->
                    for (session in sessions) {
                        val baseStem = sanitizeEntryStem(session.title, session.id)
                        val uniqueStem = allocateUniqueStem(baseStem, usedStemsLower)
                        val mdPath = "markdown/$uniqueStem.md"
                        val jsonPath = "json/$uniqueStem.json"

                        writeZipTextEntry(zos, mdPath, markdownOf(session))
                        writeZipTextEntry(zos, jsonPath, jsonOf(session))
                        manifestLines.add("${session.id}\t${session.title.replace('\t', ' ').replace('\n', ' ')}\t$mdPath\t$jsonPath")
                    }
                    writeZipTextEntry(zos, "manifest.txt", manifestLines.joinToString("\n") + "\n")
                    zos.finish()
                    zos.flush()
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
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
                            throw IllegalStateException("原子替换导出文件失败：${target.name}")
                        }
                    } else {
                        throw IllegalStateException("无法替换已存在的导出文件：${target.name}")
                    }
                } else {
                    tmp.inputStream().use { input ->
                        target.outputStream().use { out -> input.copyTo(out) }
                    }
                }
            }
            target
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
    }

    /** 清洗单个 ZIP 条目的安全文件主名（去除路径穿越、控制符与非法符号，长度受限）。 */
    internal fun sanitizeEntryStem(rawTitle: String, fallbackId: String): String {
        val noCtrl = rawTitle.filter { it.code >= 0x20 && it.code != 0x7F }.trim()
        val replaced = UNSAFE_FILE_CHARS_REGEX.replace(noCtrl, "_")
            .replace("..", "_")
            .let { WHITESPACE_REGEX.replace(it, "_") }
            .let { MULTI_UNDERSCORE_REGEX.replace(it, "_") }
            .trim('.', '_', '-', ' ')
            .take(MAX_ZIP_STEM_LENGTH)
            .trim('.', '_', '-', ' ')

        if (replaced.isNotEmpty() && replaced != "." && replaced != "..") {
            return replaced
        }
        val safeFallback = fallbackId
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .take(12)
            .ifBlank { "chat" }
        return "session_$safeFallback"
    }

    private fun allocateUniqueStem(baseStem: String, usedLower: MutableSet<String>): String {
        if (usedLower.add(baseStem.lowercase(Locale.ROOT))) return baseStem
        var idx = 2
        while (true) {
            val suffix = "_$idx"
            val candidate = baseStem.take((MAX_ZIP_STEM_LENGTH - suffix.length).coerceAtLeast(1)) + suffix
            if (usedLower.add(candidate.lowercase(Locale.ROOT))) return candidate
            idx++
        }
    }

    private fun writeZipTextEntry(zos: ZipOutputStream, entryName: String, content: String) {
        require(!entryName.startsWith("/") && !entryName.contains("..") && !entryName.contains('\\')) {
            "非法 ZIP 条目路径：$entryName"
        }
        zos.putNextEntry(ZipEntry(entryName))
        zos.write(content.toByteArray(StandardCharsets.UTF_8))
        zos.closeEntry()
    }
}
