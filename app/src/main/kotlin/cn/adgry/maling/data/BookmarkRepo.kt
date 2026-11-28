package cn.adgry.maling.data

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * W15 消息收藏条目（支持跨会话收藏精选回答/提问、附加个人备注与标签、跳回原对话及 Markdown 导出）。
 */
@Serializable
data class MessageBookmark(
    val id: String,
    val sessionId: String,
    val sessionTitle: String = "",
    val messageId: String,
    val role: String = "assistant",
    val model: String = "",
    val content: String,
    val note: String = "",
    val tags: List<String> = emptyList(),
    val createdAt: Long = 0L,
)

/**
 * 精选消息收藏夹仓库：
 * - `ReentrantLock` + `tmp -> flush -> fd.sync -> rename` 原子持久化至 `filesDir/bookmarks.json`；
 * - 强制 `<= 8 MB` 流式有界读取与最多 `500` 条上限，防异常或损坏文件导致 OOM。
 */
class BookmarkRepo internal constructor(
    private val file: File,
    private val maxFileBytes: Long,
) {

    constructor(file: File) : this(file, MAX_FILE_BYTES)

    constructor(context: Context) : this(File(context.filesDir, FILE_NAME), MAX_FILE_BYTES)

    private val lock = ReentrantLock()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    val storageFile: File get() = file

    /** 读取全部收藏（按收藏时间倒序，损坏或超限时安全回退空列表） */
    fun loadAll(): List<MessageBookmark> = lock.withLock {
        readAllLocked()
    }

    /** 判断指定会话的某条消息是否已在收藏夹中 */
    fun isBookmarked(sessionId: String, messageId: String): Boolean {
        val sid = sessionId.trim()
        val mid = messageId.trim()
        if (sid.isEmpty() || mid.isEmpty()) return false
        return lock.withLock {
            readAllLocked().any { it.sessionId == sid && it.messageId == mid }
        }
    }

    /**
     * 切换单条消息的收藏状态：
     * - 若已收藏则移除，返回 `false to updatedList`；
     * - 若未收藏则新增并置顶，返回 `true to updatedList`。
     */
    fun toggle(
        sessionId: String,
        sessionTitle: String,
        messageId: String,
        role: String = "assistant",
        model: String = "",
        content: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<Boolean, List<MessageBookmark>> = lock.withLock {
        val sid = sessionId.trim()
        val mid = messageId.trim()
        val current = readAllLocked()
        if (sid.isEmpty() || mid.isEmpty()) {
            return@withLock false to current
        }
        val exists = current.any { it.sessionId == sid && it.messageId == mid }
        if (exists) {
            val next = current.filterNot { it.sessionId == sid && it.messageId == mid }
            val persisted = writeAtomicLocked(next)
            return@withLock false to persisted
        }
        val safeRole = role.trim().lowercase(Locale.US).takeIf { it in VALID_ROLES } ?: "assistant"
        val created = MessageBookmark(
            id = "bm_${UUID.randomUUID().toString().take(12)}",
            sessionId = sid,
            sessionTitle = sanitizeSingleLine(sessionTitle, MAX_TITLE_LEN).ifEmpty { "未命名对话" },
            messageId = mid,
            role = safeRole,
            model = sanitizeSingleLine(model, MAX_MODEL_LEN),
            content = content.trim().take(MAX_CONTENT_CHARS),
            note = "",
            tags = emptyList(),
            createdAt = nowMs,
        )
        val next = (listOf(created) + current)
            .sortedWith(BOOKMARK_COMPARATOR)
            .take(MAX_BOOKMARKS)
        val persisted = writeAtomicLocked(next)
        val kept = persisted.any { it.sessionId == sid && it.messageId == mid }
        kept to persisted
    }

    /** 更新收藏条目的备注与标签（不存在时保持原列表） */
    fun updateMeta(id: String, note: String, tags: List<String>): List<MessageBookmark> = lock.withLock {
        val cleanId = id.trim()
        val current = readAllLocked()
        if (cleanId.isEmpty() || current.none { it.id == cleanId }) return@withLock current
        val safeNote = sanitizeMultiline(note, MAX_NOTE_CHARS)
        val safeTags = normalizeTags(tags)
        val next = current.map { bm ->
            if (bm.id == cleanId) bm.copy(note = safeNote, tags = safeTags) else bm
        }
        writeAtomicLocked(next)
    }

    /** 按 ID 移除收藏条目 */
    fun remove(id: String): List<MessageBookmark> = lock.withLock {
        val cleanId = id.trim()
        val current = readAllLocked()
        if (cleanId.isEmpty()) return@withLock current
        val next = current.filterNot { it.id == cleanId }
        if (next.size != current.size) {
            writeAtomicLocked(next)
        } else {
            current
        }
    }

    /** 整体替换全部收藏（自动清洗、去重、按时间倒序并截断至 `MAX_BOOKMARKS`） */
    fun replaceAll(
        list: List<MessageBookmark>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<MessageBookmark> = lock.withLock {
        val cleaned = sanitizeList(list, nowMs)
        writeAtomicLocked(cleaned)
    }

    /** 将收藏列表导出为结构化可读 Markdown 文档 */
    fun exportMarkdown(
        list: List<MessageBookmark>,
        nowMs: Long = System.currentTimeMillis(),
    ): String {
        val stampFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        return buildString {
            append("# 码灵助手消息收藏夹\n\n")
            append("> 导出时间：").append(stampFmt.format(Date(nowMs)))
            append(" · 共 ").append(list.size).append(" 条收藏\n\n")
            if (list.isEmpty()) {
                append("（暂无收藏内容）\n")
                return@buildString
            }
            list.forEachIndexed { idx, bm ->
                val title = bm.sessionTitle.ifBlank { "未命名对话" }
                append("## ").append(idx + 1).append(". ").append(title).append("\n\n")
                val safeModel = bm.model.replace('`', '\'').trim()
                val metaParts = buildList {
                    add(if (bm.role == "user") "角色：提问" else "角色：回复")
                    if (safeModel.isNotEmpty()) add("模型：`$safeModel`")
                    if (bm.createdAt > 0L) add("收藏于：${stampFmt.format(Date(bm.createdAt))}")
                    if (bm.tags.isNotEmpty()) add("标签：${bm.tags.joinToString(" ") { "#$it" }}")
                }
                append("- ").append(metaParts.joinToString(" · ")).append("\n\n")
                if (bm.note.isNotBlank()) {
                    bm.note.lines().forEach { line ->
                        append("> ").append(line).append("\n")
                    }
                    append("\n")
                }
                append(closeUnclosedCodeFence(bm.content.trim())).append("\n")
                if (idx < list.lastIndex) {
                    append("\n---\n\n")
                }
            }
        }
    }

    private fun readAllLocked(): List<MessageBookmark> {
        if (!file.isFile) return emptyList()
        return runCatching {
            val raw = readBoundedUtf8(file, maxFileBytes)?.trim().orEmpty()
            if (raw.isEmpty()) return emptyList()
            val decoded = json.decodeFromString(ListSerializer(MessageBookmark.serializer()), raw)
            sanitizeList(decoded, fallbackNowMs = 0L)
        }.getOrDefault(emptyList())
    }

    private fun sanitizeList(
        list: List<MessageBookmark>,
        fallbackNowMs: Long,
    ): List<MessageBookmark> {
        val seenIds = HashSet<String>()
        val seenPairs = HashSet<Pair<String, String>>()
        val out = ArrayList<MessageBookmark>(list.size.coerceAtMost(MAX_BOOKMARKS))
        for (raw in list) {
            val sid = raw.sessionId.trim()
            val mid = raw.messageId.trim()
            if (sid.isEmpty() || mid.isEmpty()) continue
            if (!seenPairs.add(sid to mid)) continue
            val candidateId = raw.id.trim().takeIf { it.isNotEmpty() && VALID_ID_RX.matches(it) }
                ?: "bm_${UUID.randomUUID().toString().take(12)}"
            val safeId = if (seenIds.add(candidateId)) {
                candidateId
            } else {
                var gen = "bm_${UUID.randomUUID().toString().take(12)}"
                while (!seenIds.add(gen)) {
                    gen = "bm_${UUID.randomUUID().toString().take(12)}"
                }
                gen
            }
            val safeRole = raw.role.trim().lowercase(Locale.US).takeIf { it in VALID_ROLES } ?: "assistant"
            out.add(
                MessageBookmark(
                    id = safeId,
                    sessionId = sid,
                    sessionTitle = sanitizeSingleLine(raw.sessionTitle, MAX_TITLE_LEN).ifEmpty { "未命名对话" },
                    messageId = mid,
                    role = safeRole,
                    model = sanitizeSingleLine(raw.model, MAX_MODEL_LEN),
                    content = raw.content.take(MAX_CONTENT_CHARS),
                    note = sanitizeMultiline(raw.note, MAX_NOTE_CHARS),
                    tags = normalizeTags(raw.tags),
                    createdAt = if (raw.createdAt > 0L) raw.createdAt else fallbackNowMs,
                ),
            )
        }
        return out.sortedWith(BOOKMARK_COMPARATOR).take(MAX_BOOKMARKS)
    }

    private fun encodeBookmarks(bookmarks: List<MessageBookmark>): ByteArray =
        json.encodeToString(ListSerializer(MessageBookmark.serializer()), bookmarks)
            .toByteArray(Charsets.UTF_8)

    /** 二分裁剪超限收藏列表至 `maxFileBytes` 内（O(log N) 编码，返回真实落盘列表与字节数组） */
    private fun trimToByteBudget(bookmarks: List<MessageBookmark>): Pair<List<MessageBookmark>, ByteArray> {
        val fullPayload = encodeBookmarks(bookmarks)
        if (fullPayload.size.toLong() <= maxFileBytes) {
            return bookmarks to fullPayload
        }
        if (bookmarks.size <= 1) {
            throw IllegalArgumentException("收藏夹数据超过体积上限")
        }
        var lo = 1
        var hi = bookmarks.size - 1
        var bestList: List<MessageBookmark>? = null
        var bestPayload: ByteArray? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val candidate = bookmarks.subList(0, mid)
            val encoded = encodeBookmarks(candidate)
            if (encoded.size.toLong() <= maxFileBytes) {
                bestList = candidate
                bestPayload = encoded
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (bestList == null || bestPayload == null) {
            throw IllegalArgumentException("收藏夹数据超过体积上限")
        }
        return bestList.toList() to bestPayload
    }

    private fun writeAtomicLocked(bookmarks: List<MessageBookmark>): List<MessageBookmark> {
        val parent = file.parentFile?.apply { mkdirs() }
            ?: throw IllegalStateException("无法确定收藏夹父目录")
        val (persisted, payload) = trimToByteBudget(bookmarks)
        val tmp = File(parent, ".${file.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payload)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmp.renameTo(file)) {
                file.outputStream().use { fos ->
                    fos.write(payload)
                    fos.flush()
                    runCatching { fos.fd.sync() }
                }
            }
        } finally {
            if (tmp.exists()) runCatching { tmp.delete() }
        }
        return persisted
    }

    companion object {
        const val FILE_NAME = "bookmarks.json"
        const val MAX_FILE_BYTES = 8L * 1024L * 1024L // 8 MB
        const val MAX_BOOKMARKS = 500
        const val MAX_CONTENT_CHARS = 24_000
        const val MAX_NOTE_CHARS = 500
        const val MAX_TITLE_LEN = 80
        const val MAX_MODEL_LEN = 96
        const val MAX_TAGS = 10
        const val MAX_TAG_LEN = 24

        private const val IO_BUF_SIZE = 16 * 1024
        private val VALID_ROLES = setOf("assistant", "user", "system", "tool")
        private val VALID_ID_RX = Regex("^[a-zA-Z0-9._-]{1,64}$")
        private val WS_RX = Regex("\\s+")
        private val TAG_SPLIT_RX = Regex("[,，、;#\\s]+")
        private val BOOKMARK_COMPARATOR =
            compareByDescending<MessageBookmark> { it.createdAt }.thenBy { it.id }

        /** 生成默认收藏夹导出文件名 */
        fun defaultExportFileName(nowMs: Long = System.currentTimeMillis()): String {
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
            return "maling_bookmarks_$stamp.md"
        }

        /** 解析用户输入的逗号/空格/井号分隔标签文本 */
        fun parseTagsInput(raw: String): List<String> =
            normalizeTags(raw.split(TAG_SPLIT_RX))

        /** 清洗并去重标签列表（大小写不敏感去重，最多 10 个，单个最长 24 字） */
        fun normalizeTags(tags: List<String>): List<String> {
            val seen = HashSet<String>()
            val out = ArrayList<String>(tags.size.coerceAtMost(MAX_TAGS))
            for (raw in tags) {
                val clean = sanitizeSingleLine(raw.removePrefix("#"), MAX_TAG_LEN)
                if (clean.isEmpty()) continue
                if (seen.add(clean.lowercase(Locale.US))) {
                    out.add(clean)
                    if (out.size >= MAX_TAGS) break
                }
            }
            return out
        }

        internal fun sanitizeSingleLine(raw: String, maxLen: Int): String =
            raw.replace(WS_RX, " ")
                .filter { it.code >= 0x20 && it.code != 0x7F }
                .replace(WS_RX, " ")
                .trim()
                .take(maxLen)

        internal fun sanitizeMultiline(raw: String, maxLen: Int): String =
            raw.replace("\r\n", "\n")
                .replace('\r', '\n')
                .filter { it == '\n' || (it.code >= 0x20 && it.code != 0x7F) }
                .trim()
                .take(maxLen)

        /** 闭合收藏正文中未闭合的围栏代码块（``` / ~~~），防止导出 Markdown 吞掉后续分隔线与条目 */
        internal fun closeUnclosedCodeFence(content: String): String {
            var openChar: Char? = null
            var openLen = 0
            for (rawLine in content.lines()) {
                var i = 0
                while (i < rawLine.length && i < 3 && rawLine[i] == ' ') i++
                if (i >= rawLine.length) continue
                val ch = rawLine[i]
                if (openChar == null) {
                    if (ch == '`' || ch == '~') {
                        var j = i
                        while (j < rawLine.length && rawLine[j] == ch) j++
                        val runLen = j - i
                        if (runLen >= 3) {
                            val rest = rawLine.substring(j)
                            if (ch == '~' || !rest.contains('`')) {
                                openChar = ch
                                openLen = runLen
                            }
                        }
                    }
                } else if (ch == openChar) {
                    var j = i
                    while (j < rawLine.length && rawLine[j] == ch) j++
                    val runLen = j - i
                    val trailingBlank = rawLine.substring(j).all { it == ' ' || it == '\t' }
                    if (runLen >= openLen && trailingBlank) {
                        openChar = null
                        openLen = 0
                    }
                }
            }
            val unclosed = openChar ?: return content
            return if (content.isEmpty()) {
                unclosed.toString().repeat(openLen)
            } else {
                content + "\n" + unclosed.toString().repeat(openLen)
            }
        }

        internal fun readBoundedUtf8(file: File, maxBytes: Long): String? {
            if (!file.isFile || file.length() > maxBytes) return null
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(IO_BUF_SIZE)
            var total = 0L
            file.inputStream().buffered(IO_BUF_SIZE).use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    total += n
                    if (total > maxBytes) return null
                    bos.write(buf, 0, n)
                }
            }
            return bos.toString(Charsets.UTF_8.name())
        }
    }
}
