package cn.adgry.maling.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import java.io.BufferedReader
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.InterruptedIOException
import java.io.PushbackInputStream
import java.io.Reader
import java.io.StringReader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.Instant
import java.time.OffsetDateTime
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import kotlin.math.abs

/**
 * 多格式聊天记录导入引擎：
 * 1. ChatGPT 官方导出 `.zip`（嗅探 `conversations.json` 流式解析）或独立 `conversations.json`（沿 `current_node` 回溯 `mapping` 树）
 * 2. Claude 官方导出 JSON（对象或数组中的 `chat_messages[]`，保留 `thinking` / `text` / `tool_use` / `tool_result` 块）
 * 3. RikkaHub 完整备份 `.zip`（解压 Room `.db` 读取 `ConversationEntity` + `message_node`，并清理 `-wal/-shm/-journal`）
 * 4. Chatbox 导出 JSON（`sessions[].messages[]` / `contentParts`）
 * 5. MaLingAgent / 通用 Markdown 对话记录（`.md`，CommonMark 围栏保护、锁定说话人样式、支持 UTF-16/UTF-8/GB18030）
 * 6. 通用 JSON（`{messages:[...]}` 或顶层消息数组）
 */
object ChatImporter {

    private const val MAX_DB_EXTRACT_BYTES = 200L * 1024L * 1024L
    internal const val MAX_ZIP_ENTRIES = 5_000
    internal const val MAX_TOTAL_ZIP_SCAN_BYTES = 256L * 1024L * 1024L
    internal const val MAX_JSON_ZIP_ENTRY_BYTES = 32L * 1024L * 1024L
    internal const val MAX_TEXT_IMPORT_BYTES = 32L * 1024L * 1024L
    internal const val MAX_SINGLE_OBJECT_CHARS = 16 * 1024 * 1024

    data class ImportResult(val sessions: Int, val messages: Int, val detail: String)

    private class ImportLimitException(message: String) : IOException(message)

    private enum class SpeakerStyle { BOLD, HEADING }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val GB18030_CHARSET: Charset = runCatching { Charset.forName("GB18030") }
        .getOrDefault(Charsets.UTF_8)

    private val BACKTICK_FENCE_OPEN_REGEX = Regex("^\\s*(`{3,})[^`]*$")
    private val TILDE_FENCE_OPEN_REGEX = Regex("^\\s*(~{3,}).*$")
    private val H1_TITLE_REGEX = Regex("^\\s*#\\s+(.+?)\\s*$")
    private val HEADING_SPEAKER_REGEX = Regex("^\\s*#{2,3}\\s+(.+?)\\s*$")
    private val BOLD_SPEAKER_REGEX = Regex(
        "^\\s*\\*\\*([^*]+?)\\*\\*\\s*(?:[（(][^）)]*[）)])?\\s*[:：]?\\s*(.*)$",
    )
    private val TRAILING_PAREN_REGEX = Regex("\\s*[（(][^）)]*[）)]\\s*$")
    private val HEADER_MODEL_REGEX = Regex("模型\\s*[:：]\\s*`?([^`·\\n]+?)`?(?:\\s*·|\\s*$)")
    private val DETAILS_THINKING_REGEX = Regex(
        "^\\s*<details>\\s*<summary>\\s*(?:思考过程|Thinking|Reasoning)\\s*</summary>\\s*([\\s\\S]*?)\\s*</details>\\s*",
        RegexOption.IGNORE_CASE,
    )
    private val CONTEXT_DIVIDER_REGEX = Regex(
        "(?:^|\\n)---\\n\\*（新上下文分割线）\\*\\n---(?:\\n|$)",
    )

    private val USER_LABELS = setOf(
        "我", "用户", "user", "human", "me", "you", "提问", "提问者",
    )
    private val ASSISTANT_LABELS = setOf(
        "ai", "assistant", "助手", "码灵", "码灵助手", "maling", "chatgpt", "claude", "bot", "model", "回答",
    )
    private val MODEL_HEADING_PREFIXES = listOf(
        "gpt-", "o1", "o3", "o4", "claude-", "deepseek", "qwen", "gemini", "glm-",
        "llama", "kimi", "moonshot", "doubao", "minimax", "step-", "mistral", "grok",
    )

    /** 统一入口：按文件头与内容自动嗅探格式（流式低内存解析大 JSON 数组，自动回退 UTF-16/GB18030） */
    fun import(context: Context, uri: Uri, repo: SessionRepo): ImportResult {
        val bytesHead = runCatching {
            context.contentResolver.openInputStream(uri)?.use { s ->
                val buf = ByteArray(8)
                var off = 0
                while (off < 8) {
                    val n = s.read(buf, off, 8 - off)
                    if (n <= 0) break
                    off += n
                }
                buf.copyOf(off)
            }
        }.getOrNull() ?: return ImportResult(0, 0, "无法读取文件")

        if (isZipMagic(bytesHead)) {
            return importZipUri(context, uri, repo)
        }

        // 先按 BOM（UTF-16LE/BE/UTF-8）或严格 UTF-8 流式导入；遇到 GBK/GB18030 非法 UTF-8 字节时自动重开流回退 GB18030
        val bomCharset = detectBomCharset(bytesHead)
        val firstAttempt = runTextStreamImport(
            openStream = { context.contentResolver.openInputStream(uri) },
            charset = bomCharset ?: Charsets.UTF_8,
            strictDecode = bomCharset == null,
            bomSkipBytes = bomLength(bytesHead),
            repo = repo,
        )
        if (firstAttempt != null) return firstAttempt

        return runTextStreamImport(
            openStream = { context.contentResolver.openInputStream(uri) },
            charset = GB18030_CHARSET,
            strictDecode = false,
            bomSkipBytes = 0,
            repo = repo,
        ) ?: ImportResult(0, 0, "无法读取文件")
    }

    /** 纯 JVM 可测试字节入口：支持 ZIP / UTF-16LE / UTF-16BE / UTF-8 / GB18030 自动探测 */
    internal fun importBytes(bytes: ByteArray, repo: SessionRepo): ImportResult {
        if (bytes.isEmpty()) return ImportResult(0, 0, "文件内容为空")
        if (isZipMagic(bytes)) {
            return importZipStream(ByteArrayInputStream(bytes), repo)
        }
        val text = decodeTextBytes(bytes)
        return importText(text, repo)
    }

    /** 统一文本入口（JSON 优先，顶层数组逐项流式解析，非 JSON 自动回退 Markdown 对话记录解析） */
    internal fun importText(text: String, repo: SessionRepo): ImportResult {
        val cleaned = stripUtf8Bom(text)
        val trimmed = cleaned.trim()
        if (trimmed.isEmpty()) return ImportResult(0, 0, "文件内容为空")
        if (trimmed.startsWith("[")) {
            val streamed = tryImportJsonArrayReader(StringReader(trimmed), repo)
            if (streamed != null) return streamed
        }
        if (trimmed.startsWith("{")) {
            val parsed = runCatching { json.parseToJsonElement(trimmed) }.getOrNull()
            if (parsed != null) {
                return importParsedJson(parsed, repo)
            }
        }
        return importMarkdownText(cleaned, repo)
    }

    /** 保持既有签名兼容：严格解析 JSON 文本（顶层数组流式解析，支持 Chatbox / ChatGPT / Claude / 通用 JSON） */
    internal fun importJsonText(text: String, repo: SessionRepo): ImportResult {
        val cleaned = stripUtf8Bom(text)
        val trimmed = cleaned.trim()
        if (trimmed.startsWith("[")) {
            return tryImportJsonArrayReader(StringReader(trimmed), repo)
                ?: ImportResult(0, 0, "JSON 解析失败")
        }
        val root = runCatching { json.parseToJsonElement(cleaned) }.getOrNull()
            ?: return ImportResult(0, 0, "JSON 解析失败")
        return importParsedJson(root, repo)
    }

    private fun runTextStreamImport(
        openStream: () -> InputStream?,
        charset: Charset,
        strictDecode: Boolean,
        bomSkipBytes: Int,
        repo: SessionRepo,
    ): ImportResult? {
        val rawStream = runCatching { openStream() }.getOrNull()
            ?: return ImportResult(0, 0, "无法读取文件")
        return try {
            rawStream.use { stream ->
                val bounded = CountingBoundedInputStream(
                    delegate = stream,
                    maxEntryBytes = MAX_TEXT_IMPORT_BYTES,
                    maxTotalBytes = MAX_TEXT_IMPORT_BYTES,
                    totalCounter = LongArray(1),
                    entryLimitMessage = "导入文件超过 32 MB 大小限制",
                    totalLimitMessage = "导入文件超过 32 MB 大小限制",
                    closeDelegate = true,
                )
                skipExactBytes(bounded, bomSkipBytes)
                val decoder = charset.newDecoder().apply {
                    if (strictDecode) {
                        onMalformedInput(CodingErrorAction.REPORT)
                        onUnmappableCharacter(CodingErrorAction.REPORT)
                    } else {
                        onMalformedInput(CodingErrorAction.REPLACE)
                        onUnmappableCharacter(CodingErrorAction.REPLACE)
                    }
                }
                val reader = BufferedReader(InputStreamReader(bounded, decoder), 16 * 1024)
                importFromReader(reader, repo)
            }
        } catch (_: CharacterCodingException) {
            // 仅在严格 UTF-8 探测阶段返回 null，交由调用方回退 GB18030
            if (strictDecode) null else ImportResult(0, 0, "文件编码不受支持")
        } catch (e: ImportLimitException) {
            ImportResult(0, 0, e.message ?: "导入文件超过大小限制")
        } catch (_: InterruptedIOException) {
            ImportResult(0, 0, "导入已取消")
        } catch (e: IOException) {
            ImportResult(0, 0, "读取文件失败：${e.message ?: "IO 错误"}")
        }
    }

    /** 流式分发：顶层 `[` 数组逐条解析避免 32MB DOM OOM；其他内容读入后按 JSON/Markdown 解析 */
    private fun importFromReader(reader: BufferedReader, repo: SessionRepo): ImportResult {
        val firstChar = peekFirstNonWhitespaceChar(reader)
            ?: return ImportResult(0, 0, "文件内容为空")
        if (firstChar == '[') {
            val streamed = tryImportJsonArrayReader(reader, repo)
            if (streamed != null) return streamed
            return ImportResult(0, 0, "JSON 解析失败")
        }
        val text = readBoundedChars(reader, MAX_SINGLE_OBJECT_CHARS)
            ?: return ImportResult(0, 0, "单个会话或文本文件超过 16 MB 大小限制")
        return importText(text, repo)
    }

    private fun importParsedJson(root: JsonElement, repo: SessionRepo): ImportResult {
        if (root is JsonObject && root["sessions"] is JsonArray) {
            return importChatboxElement(root, repo)
        }
        if (isChatGptPayload(root)) {
            return importChatGptElement(root, repo)
        }
        if (isClaudePayload(root)) {
            return importClaudeElement(root, repo)
        }
        return importGenericElement(root, repo)
    }

    // ===== 1. ZIP 嗅探：防炸弹有界扫描 + 流式解析 conversations.json + RikkaHub .db =====

    private fun importZipUri(context: Context, uri: Uri, repo: SessionRepo): ImportResult {
        val stream = runCatching { context.contentResolver.openInputStream(uri) }.getOrNull()
            ?: return ImportResult(0, 0, "无法读取压缩包")
        return stream.use { input ->
            importZipStream(
                input = input,
                repo = repo,
                dbExtractDir = context.cacheDir,
                readDb = { dbFile -> readRikkaHubDb(dbFile, repo) },
            )
        }
    }

    internal fun importZipStream(
        input: InputStream,
        repo: SessionRepo,
        dbExtractDir: File? = null,
        maxJsonEntryBytes: Long = MAX_JSON_ZIP_ENTRY_BYTES,
        maxZipEntries: Int = MAX_ZIP_ENTRIES,
        maxTotalScanBytes: Long = MAX_TOTAL_ZIP_SCAN_BYTES,
        readDb: ((File) -> ImportResult)? = null,
    ): ImportResult {
        val dbFile = dbExtractDir?.let {
            File(it, "import_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}.db")
        }
        val totalScanned = LongArray(1)
        var entryCount = 0
        var jsonImportResult: ImportResult? = null
        var foundDb = false
        var errorResult: ImportResult? = null

        try {
            ZipInputStream(input).use { zis ->
                val buf = ByteArray(16 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) {
                        errorResult = ImportResult(0, 0, "导入已取消")
                        break
                    }
                    val entry = zis.nextEntry ?: break
                    entryCount++
                    if (entryCount > maxZipEntries) {
                        errorResult = ImportResult(0, 0, "压缩包条目数量超过安全限制（最多 $maxZipEntries 个）")
                        break
                    }

                    val rawName = entry.name
                    if (entry.isDirectory) {
                        zis.closeEntry()
                        continue
                    }

                    val safePath = isSafeZipEntryPath(rawName)
                    val normalized = rawName.replace('\\', '/').trimStart('/')
                    val leafName = normalized.substringAfterLast('/')

                    when {
                        safePath && leafName.equals("conversations.json", ignoreCase = true) && jsonImportResult == null -> {
                            val bounded = CountingBoundedInputStream(
                                delegate = zis,
                                maxEntryBytes = maxJsonEntryBytes,
                                maxTotalBytes = maxTotalScanBytes,
                                totalCounter = totalScanned,
                                entryLimitMessage = "conversations.json 超过大小限制",
                                totalLimitMessage = "压缩包解压总大小超过安全限制",
                                closeDelegate = false,
                            )
                            jsonImportResult = importJsonEntryStream(bounded, repo)
                            // 找到并流式解析完 conversations.json 后无需继续解压后续无关条目
                            break
                        }
                        safePath && (normalized.endsWith(".db", true) || normalized.endsWith(".sqlite", true)) &&
                            !foundDb && dbFile != null -> {
                            var entryBytes = 0L
                            var aborted = false
                            dbFile.outputStream().buffered().use { out ->
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) {
                                        errorResult = ImportResult(0, 0, "导入已取消")
                                        aborted = true
                                        break
                                    }
                                    val n = zis.read(buf)
                                    if (n < 0) break
                                    entryBytes += n.toLong()
                                    totalScanned[0] += n.toLong()
                                    if (entryBytes > MAX_DB_EXTRACT_BYTES) {
                                        errorResult = ImportResult(0, 0, "备份数据库超过大小限制")
                                        aborted = true
                                        break
                                    }
                                    if (totalScanned[0] > maxTotalScanBytes) {
                                        errorResult = ImportResult(0, 0, "压缩包解压总大小超过安全限制")
                                        aborted = true
                                        break
                                    }
                                    out.write(buf, 0, n)
                                }
                            }
                            if (aborted) {
                                deleteTempDbFiles(dbFile)
                                break
                            }
                            foundDb = true
                            zis.closeEntry()
                        }
                        else -> {
                            // 显式排空跳过条目并计入总解压字节数 + 检查线程中断，超限时直接中止而不调用 closeEntry()
                            var overflowed = false
                            while (true) {
                                if (Thread.currentThread().isInterrupted) {
                                    errorResult = ImportResult(0, 0, "导入已取消")
                                    overflowed = true
                                    break
                                }
                                val n = zis.read(buf)
                                if (n < 0) break
                                totalScanned[0] += n.toLong()
                                if (totalScanned[0] > maxTotalScanBytes) {
                                    errorResult = ImportResult(0, 0, "压缩包解压总大小超过安全限制")
                                    overflowed = true
                                    break
                                }
                            }
                            if (overflowed) break
                            zis.closeEntry()
                        }
                    }
                }
            }
        } catch (e: ImportLimitException) {
            deleteTempDbFiles(dbFile)
            return ImportResult(0, 0, e.message ?: "压缩包超过安全大小限制")
        } catch (_: InterruptedIOException) {
            deleteTempDbFiles(dbFile)
            return ImportResult(0, 0, "导入已取消")
        } catch (e: ZipException) {
            deleteTempDbFiles(dbFile)
            return ImportResult(0, 0, "压缩包已损坏或格式无效：${e.message ?: "ZipException"}")
        } catch (e: IOException) {
            deleteTempDbFiles(dbFile)
            return ImportResult(0, 0, "读取压缩包失败：${e.message ?: "IO 错误"}")
        }

        if (errorResult != null) {
            deleteTempDbFiles(dbFile)
            return errorResult!!
        }
        if (jsonImportResult != null) {
            deleteTempDbFiles(dbFile)
            return jsonImportResult!!
        }
        if (foundDb && dbFile != null && dbFile.exists() && readDb != null) {
            return try {
                readDb(dbFile)
            } finally {
                deleteTempDbFiles(dbFile)
            }
        }
        deleteTempDbFiles(dbFile)
        return ImportResult(0, 0, "zip 中未找到可导入的数据（需 RikkaHub .db 或 ChatGPT conversations.json）")
    }

    /** 流式解析 ZIP 内的 conversations.json（支持 UTF-16/UTF-8 BOM，大数组逐会话解析零整文件 DOM） */
    private fun importJsonEntryStream(bounded: InputStream, repo: SessionRepo): ImportResult {
        val pb = PushbackInputStream(bounded, 4)
        val head = ByteArray(4)
        var headLen = 0
        while (headLen < 4) {
            val n = pb.read(head, headLen, 4 - headLen)
            if (n <= 0) break
            headLen += n
        }
        if (headLen == 0) return ImportResult(0, 0, "文件内容为空")
        val actualHead = head.copyOf(headLen)
        val bomCharset = detectBomCharset(actualHead)
        val skip = bomLength(actualHead)
        if (headLen > skip) {
            pb.unread(actualHead, skip, headLen - skip)
        }
        val charset = bomCharset ?: Charsets.UTF_8
        val reader = BufferedReader(InputStreamReader(pb, charset), 16 * 1024)
        val firstChar = peekFirstNonWhitespaceChar(reader)
            ?: return ImportResult(0, 0, "文件内容为空")
        if (firstChar == '[') {
            return tryImportJsonArrayReader(reader, repo)
                ?: ImportResult(0, 0, "JSON 解析失败")
        }
        val text = readBoundedChars(reader, MAX_SINGLE_OBJECT_CHARS)
            ?: return ImportResult(0, 0, "conversations.json 超过大小限制")
        return importJsonText(text, repo)
    }

    /**
     * 低内存流式解析顶层 JSON 数组（ChatGPT `conversations.json` / Claude 导出数组 / 通用消息数组）。
     * 每次仅解析单个元素，避免 32 MB 文件在内存构造 250 MB 完整 DOM AST。
     */
    private fun tryImportJsonArrayReader(reader: Reader, repo: SessionRepo): ImportResult? {
        var chatGptSessions = 0
        var chatGptMsgs = 0
        var claudeSessions = 0
        var claudeMsgs = 0
        val genericMessages = mutableListOf<Message>()
        var sawAnyElement = false

        val ok = try {
            streamJsonArrayElements(reader, MAX_SINGLE_OBJECT_CHARS) { rawEl ->
                sawAnyElement = true
                val el = json.parseToJsonElement(rawEl)
                val obj = el as? JsonObject ?: return@streamJsonArrayElements
                when {
                    obj["mapping"] is JsonObject -> {
                        val added = importSingleChatGptConversation(obj, repo)
                        if (added > 0) {
                            chatGptSessions++
                            chatGptMsgs += added
                        }
                    }
                    obj["chat_messages"] is JsonArray -> {
                        val added = importSingleClaudeConversation(obj, repo)
                        if (added > 0) {
                            claudeSessions++
                            claudeMsgs += added
                        }
                    }
                    else -> {
                        parseGenericMessageObject(obj)?.let { genericMessages.add(it) }
                    }
                }
            }
        } catch (e: IOException) {
            throw e
        } catch (_: Exception) {
            return null
        }

        if (!ok) return null

        if (chatGptSessions > 0 && claudeSessions == 0) {
            return ImportResult(chatGptSessions, chatGptMsgs, "ChatGPT：$chatGptSessions 个会话 / $chatGptMsgs 条消息")
        }
        if (claudeSessions > 0 && chatGptSessions == 0) {
            return ImportResult(claudeSessions, claudeMsgs, "Claude：$claudeSessions 个会话 / $claudeMsgs 条消息")
        }
        if (chatGptSessions > 0 && claudeSessions > 0) {
            val totalS = chatGptSessions + claudeSessions
            val totalM = chatGptMsgs + claudeMsgs
            return ImportResult(totalS, totalM, "多格式 JSON：$totalS 个会话 / $totalM 条消息")
        }
        if (genericMessages.isNotEmpty()) {
            val title = genericMessages.firstOrNull()?.content?.take(20)?.ifBlank { "导入会话" } ?: "导入会话"
            val now = System.currentTimeMillis()
            repo.save(
                ChatSession(
                    id = "imp_${UUID.randomUUID().toString().take(12)}",
                    title = title,
                    messages = genericMessages,
                    createdAt = now,
                    updatedAt = now,
                ),
            )
            return ImportResult(1, genericMessages.size, "通用 JSON：1 个会话 / ${genericMessages.size} 条消息")
        }
        if (!sawAnyElement) return ImportResult(0, 0, "没有可导入的消息")
        return ImportResult(0, 0, "没有可导入的消息")
    }

    /** 流式切分顶层 JSON 数组的每个元素文本，不构造整数组 AST */
    internal fun streamJsonArrayElements(
        reader: Reader,
        maxElementChars: Int = MAX_SINGLE_OBJECT_CHARS,
        onElement: (String) -> Unit,
    ): Boolean {
        val first = readNextNonWhitespace(reader)
        if (first != '['.code) return false

        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("导入已取消")
            val ch = readNextNonWhitespace(reader)
            if (ch == -1) return false
            if (ch == ']'.code) return true

            val sb = StringBuilder(2048)
            var trailingDelimiter = -1

            when (ch) {
                '{'.code, '['.code -> {
                    var depth = 1
                    var inString = false
                    var escaped = false
                    sb.append(ch.toChar())
                    while (depth > 0) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("导入已取消")
                        val c = reader.read()
                        if (c == -1) return false
                        sb.append(c.toChar())
                        if (sb.length > maxElementChars) {
                            throw ImportLimitException("单条会话 JSON 超过安全大小限制")
                        }
                        if (inString) {
                            if (escaped) {
                                escaped = false
                            } else if (c == '\\'.code) {
                                escaped = true
                            } else if (c == '"'.code) {
                                inString = false
                            }
                        } else {
                            when (c) {
                                '"'.code -> inString = true
                                '{'.code, '['.code -> depth++
                                '}'.code, ']'.code -> depth--
                            }
                        }
                    }
                }
                '"'.code -> {
                    var escaped = false
                    sb.append('"')
                    while (true) {
                        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("导入已取消")
                        val c = reader.read()
                        if (c == -1) return false
                        sb.append(c.toChar())
                        if (sb.length > maxElementChars) {
                            throw ImportLimitException("单条 JSON 字符串超过安全大小限制")
                        }
                        if (escaped) {
                            escaped = false
                        } else if (c == '\\'.code) {
                            escaped = true
                        } else if (c == '"'.code) {
                            break
                        }
                    }
                }
                else -> {
                    sb.append(ch.toChar())
                    while (true) {
                        val c = reader.read()
                        if (c == -1) return false
                        if (c == ','.code || c == ']'.code) {
                            trailingDelimiter = c
                            break
                        }
                        if (isJsonWhitespace(c)) break
                        sb.append(c.toChar())
                        if (sb.length > maxElementChars) {
                            throw ImportLimitException("单条 JSON 元素超过安全大小限制")
                        }
                    }
                }
            }

            onElement(sb.toString())

            val delim = if (trailingDelimiter != -1) trailingDelimiter else readNextNonWhitespace(reader)
            when (delim) {
                ','.code -> continue
                ']'.code -> return true
                else -> return false
            }
        }
    }

    private fun readNextNonWhitespace(reader: Reader): Int {
        while (true) {
            val c = reader.read()
            if (c == -1 || !isJsonWhitespace(c)) return c
        }
    }

    private fun peekFirstNonWhitespaceChar(reader: BufferedReader): Char? {
        while (true) {
            reader.mark(1)
            val c = reader.read()
            if (c == -1) return null
            if (!isJsonWhitespace(c)) {
                reader.reset()
                return c.toChar()
            }
        }
    }

    private fun readBoundedChars(reader: Reader, maxChars: Int): String? {
        val sb = StringBuilder(4096)
        val buf = CharArray(8192)
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("导入已取消")
            val n = reader.read(buf)
            if (n < 0) break
            if (sb.length + n > maxChars) return null
            sb.append(buf, 0, n)
        }
        return sb.toString()
    }

    private fun isJsonWhitespace(c: Int): Boolean =
        c == ' '.code || c == '\t'.code || c == '\r'.code || c == '\n'.code || c == 0xFEFF

    private class CountingBoundedInputStream(
        private val delegate: InputStream,
        private val maxEntryBytes: Long,
        private val maxTotalBytes: Long,
        private val totalCounter: LongArray,
        private val entryLimitMessage: String,
        private val totalLimitMessage: String,
        private val closeDelegate: Boolean,
    ) : InputStream() {
        private var entryBytes = 0L

        override fun read(): Int {
            checkInterrupted()
            val b = delegate.read()
            if (b >= 0) account(1L)
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            checkInterrupted()
            val n = delegate.read(b, off, len)
            if (n > 0) account(n.toLong())
            return n
        }

        override fun close() {
            if (closeDelegate) delegate.close()
        }

        private fun checkInterrupted() {
            if (Thread.currentThread().isInterrupted) {
                throw InterruptedIOException("导入已取消")
            }
        }

        private fun account(delta: Long) {
            entryBytes += delta
            totalCounter[0] += delta
            if (entryBytes > maxEntryBytes) throw ImportLimitException(entryLimitMessage)
            if (totalCounter[0] > maxTotalBytes) throw ImportLimitException(totalLimitMessage)
        }
    }

    internal fun isSafeZipEntryPath(rawName: String): Boolean {
        if (rawName.isBlank() || rawName.contains('\u0000')) return false
        val normalized = rawName.replace('\\', '/')
        if (normalized.startsWith("/")) return false
        val segments = normalized.split('/')
        return segments.none { it == ".." }
    }

    private fun deleteTempDbFiles(dbFile: File?) {
        if (dbFile == null) return
        runCatching { dbFile.delete() }
        runCatching { File("${dbFile.path}-wal").delete() }
        runCatching { File("${dbFile.path}-shm").delete() }
        runCatching { File("${dbFile.path}-journal").delete() }
    }

    private fun isZipMagic(bytes: ByteArray): Boolean =
        bytes.size >= 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()

    private fun detectBomCharset(bytes: ByteArray): Charset? = when {
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> Charsets.UTF_8
        bytes.size >= 2 &&
            bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte() -> Charsets.UTF_16LE
        bytes.size >= 2 &&
            bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte() -> Charsets.UTF_16BE
        else -> null
    }

    private fun bomLength(bytes: ByteArray): Int = when {
        bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte() -> 3
        bytes.size >= 2 &&
            ((bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) ||
                (bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())) -> 2
        else -> 0
    }

    private fun skipExactBytes(input: InputStream, count: Int) {
        var remaining = count
        while (remaining > 0) {
            val n = input.read()
            if (n < 0) break
            remaining--
        }
    }

    /** 字节解码：优先 UTF-16LE/BE/UTF-8 BOM，随后严格 UTF-8，非法 UTF-8 回退 GB18030 */
    internal fun decodeTextBytes(bytes: ByteArray): String {
        if (bytes.isEmpty()) return ""
        val bomCharset = detectBomCharset(bytes)
        val offset = bomLength(bytes)
        val length = bytes.size - offset
        if (length <= 0) return ""
        if (bomCharset != null) {
            return String(bytes, offset, length, bomCharset)
        }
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

    // ===== 2. RikkaHub Room SQLite 数据库 =====

    /** 读 Room 库两张表，转 ChatSession 落库 */
    private fun readRikkaHubDb(dbFile: File, repo: SessionRepo): ImportResult = runCatching {
        val db = SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        var totalMsgs = 0
        val sessions = mutableListOf<ChatSession>()
        try {
            val convs = mutableListOf<Triple<String, String, Long>>()
            db.rawQuery(
                "SELECT id, title, create_at, update_at FROM ConversationEntity ORDER BY update_at DESC",
                null,
            ).use { convCursor ->
                while (convCursor.moveToNext()) {
                    val convId = convCursor.getString(0)?.takeIf { it.isNotBlank() } ?: continue
                    val title = convCursor.getString(1)?.takeIf { it.isNotBlank() } ?: "导入会话"
                    val updatedAt = runCatching { convCursor.getLong(3) }.getOrDefault(System.currentTimeMillis())
                    convs.add(Triple(convId, title, updatedAt))
                }
            }

            for ((convId, title, updatedAt) in convs) {
                val messages = mutableListOf<Message>()
                db.rawQuery(
                    "SELECT messages, select_index FROM message_node WHERE conversation_id = ? ORDER BY node_index ASC",
                    arrayOf(convId),
                ).use { nodeCursor ->
                    while (nodeCursor.moveToNext()) {
                        val messagesJson = nodeCursor.getString(0) ?: continue
                        val selectIndex = runCatching { nodeCursor.getInt(1) }.getOrDefault(0)
                        val variants = runCatching {
                            (json.parseToJsonElement(messagesJson) as? JsonArray)
                                ?.mapNotNull { it as? JsonObject }
                        }.getOrNull() ?: continue
                        val selected = variants.getOrNull(selectIndex) ?: variants.firstOrNull() ?: continue
                        parseUiMessage(selected)?.let { messages.add(it) }
                    }
                }
                if (messages.isEmpty()) continue
                totalMsgs += messages.size
                sessions.add(
                    ChatSession(
                        id = "imp_${UUID.randomUUID().toString().take(12)}",
                        title = title,
                        messages = messages,
                        createdAt = updatedAt,
                        updatedAt = updatedAt,
                    ),
                )
            }
        } finally {
            runCatching { db.close() }
        }
        sessions.forEach { repo.save(it) }
        ImportResult(sessions.size, totalMsgs, "RikkaHub 备份：${sessions.size} 个会话 / ${totalMsgs} 条消息")
    }.getOrElse { err ->
        ImportResult(0, 0, "读取数据库失败：${err.message ?: "格式不兼容"}")
    }

    /** RikkaHub UIMessage → MaLing Message（parts 多态：Text/Reasoning/Tool，严格防 JsonNull/缺省字段） */
    internal fun parseUiMessage(msg: JsonObject): Message? {
        val role = msg["role"].safeStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val parts = msg["parts"] as? JsonArray ?: return null
        val content = StringBuilder()
        var thinking: String? = null
        var toolName: String? = null
        var toolResult: String? = null
        var ts = 0L
        for (partEl in parts) {
            val part = partEl as? JsonObject ?: continue
            val type = part["type"].safeStringOrNull().orEmpty()
            when {
                type.endsWith("UIMessagePart.Text") || (part.containsKey("text") && !type.endsWith("Reasoning") && !part.containsKey("toolCallId")) -> {
                    val t = part["text"].safeStringOrNull()
                    if (!t.isNullOrEmpty()) content.append(t)
                }
                type.endsWith("UIMessagePart.Reasoning") || part.containsKey("reasoning") -> {
                    val r = part["reasoning"].safeStringOrNull()
                    if (!r.isNullOrBlank()) thinking = (thinking ?: "") + r
                }
                type.endsWith("UIMessagePart.Tool") || part.containsKey("toolCallId") -> {
                    if (toolName == null) toolName = part["toolName"].safeStringOrNull()
                    val outputEl = part["output"]
                    val output = when (outputEl) {
                        is JsonArray -> outputEl.mapNotNull { el ->
                            when (el) {
                                is JsonObject -> el["text"].safeStringOrNull()
                                is JsonPrimitive -> el.safeStringOrNull()
                                else -> null
                            }
                        }.joinToString("\n")
                        is JsonPrimitive -> outputEl.safeStringOrNull()
                        else -> null
                    }
                    if (!output.isNullOrBlank()) toolResult = output
                }
            }
        }
        msg["createdAt"].safeLongOrNull()?.let { ts = it }
        if (content.isBlank() && thinking.isNullOrBlank() && toolName == null) return null
        return Message(
            id = "im_${UUID.randomUUID().toString().take(12)}",
            role = if (role == "user") "user" else "assistant",
            content = content.toString(),
            thinking = thinking,
            toolName = toolName,
            toolResult = toolResult,
            model = msg["modelId"].safeStringOrNull(),
            timestamp = ts,
        )
    }

    // ===== 3. ChatGPT 官方导出（conversations.json / 单会话 mapping 树） =====

    private fun isChatGptPayload(root: JsonElement): Boolean = when (root) {
        is JsonObject -> root["mapping"] is JsonObject
        is JsonArray -> root.any { it is JsonObject && it["mapping"] is JsonObject }
        else -> false
    }

    private fun importChatGptElement(root: JsonElement, repo: SessionRepo): ImportResult {
        val convs = when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        var sessionCount = 0
        var totalMsgs = 0

        for (conv in convs) {
            val added = importSingleChatGptConversation(conv, repo)
            if (added > 0) {
                sessionCount++
                totalMsgs += added
            }
        }

        if (sessionCount == 0) return ImportResult(0, 0, "ChatGPT 文件中没有可导入的对话消息")
        return ImportResult(sessionCount, totalMsgs, "ChatGPT：$sessionCount 个会话 / $totalMsgs 条消息")
    }

    private fun importSingleChatGptConversation(conv: JsonObject, repo: SessionRepo): Int {
        val mapping = conv["mapping"] as? JsonObject ?: return 0
        val chain = resolveChatGptNodeChain(mapping, conv["current_node"].safeStringOrNull())
        val messages = mutableListOf<Message>()
        var pendingThinking: String? = null
        var detectedModel: String? = conv["default_model_slug"].safeStringOrNull()?.takeIf { it.isNotBlank() }

        for (node in chain) {
            val msgObj = node["message"] as? JsonObject ?: continue
            val metadata = msgObj["metadata"] as? JsonObject
            if (metadata?.get("is_visually_hidden_from_conversation").safeBooleanOrNull() == true) {
                continue
            }
            val authorRole = (msgObj["author"] as? JsonObject)?.get("role").safeStringOrNull()
                ?.lowercase(Locale.ROOT) ?: continue
            if (authorRole != "user" && authorRole != "assistant") continue

            val msgModel = metadata?.get("model_slug").safeStringOrNull()?.takeIf { it.isNotBlank() }
            if (msgModel != null && detectedModel == null) detectedModel = msgModel

            val contentObj = msgObj["content"] as? JsonObject ?: continue
            val contentType = contentObj["content_type"].safeStringOrNull().orEmpty().lowercase(Locale.ROOT)
            val tsMs = parseTimestampMs(msgObj["create_time"]) ?: 0L

            if (authorRole == "assistant" && (contentType == "thoughts" || contentType == "reasoning_recap")) {
                val thoughtText = extractChatGptThoughts(contentObj)
                if (thoughtText.isNotBlank()) {
                    pendingThinking = if (pendingThinking.isNullOrBlank()) {
                        thoughtText
                    } else {
                        "$pendingThinking\n\n$thoughtText"
                    }
                }
                continue
            }

            var body = extractChatGptContentText(contentObj, contentType)
            if (body.isBlank()) {
                body = extractChatGptAttachmentPlaceholders(metadata)
            }
            if (body.isBlank()) continue

            val attachedThinking = if (authorRole == "assistant") {
                val t = pendingThinking
                pendingThinking = null
                t
            } else {
                pendingThinking = null
                null
            }

            messages.add(
                Message(
                    id = "im_${UUID.randomUUID().toString().take(12)}",
                    role = authorRole,
                    content = body,
                    thinking = attachedThinking,
                    model = if (authorRole == "assistant") msgModel else null,
                    timestamp = tsMs,
                ),
            )
        }

        if (!pendingThinking.isNullOrBlank()) {
            messages.add(
                Message(
                    id = "im_${UUID.randomUUID().toString().take(12)}",
                    role = "assistant",
                    content = "",
                    thinking = pendingThinking,
                    model = detectedModel,
                ),
            )
        }

        if (messages.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val createdAt = parseTimestampMs(conv["create_time"])
            ?: messages.firstOrNull { it.timestamp > 0L }?.timestamp
            ?: now
        val updatedAt = parseTimestampMs(conv["update_time"])
            ?: messages.lastOrNull { it.timestamp > 0L }?.timestamp
            ?: createdAt
        val title = conv["title"].safeStringOrNull()?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull { it.role == "user" }?.content?.take(24)?.ifBlank { null }
            ?: "ChatGPT 导入会话"

        repo.save(
            ChatSession(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = title,
                messages = messages,
                modelId = detectedModel,
                createdAt = createdAt,
                updatedAt = updatedAt,
            ),
        )
        return messages.size
    }

    /** 沿 `current_node` 向 `parent` 回溯至根并反转为时间顺序（带环路保护；缺省时自动选最深/最新叶节点） */
    private fun resolveChatGptNodeChain(mapping: JsonObject, currentNodeId: String?): List<JsonObject> {
        val startId = currentNodeId?.takeIf { it in mapping } ?: findFallbackLeafNodeId(mapping) ?: return emptyList()
        val reversed = ArrayList<JsonObject>()
        val visited = HashSet<String>()
        var cursor: String? = startId

        while (cursor != null && visited.add(cursor)) {
            val node = mapping[cursor] as? JsonObject ?: break
            reversed.add(node)
            cursor = node["parent"].safeStringOrNull()?.takeIf { it.isNotBlank() }
        }
        reversed.reverse()
        return reversed
    }

    private fun findFallbackLeafNodeId(mapping: JsonObject): String? {
        var bestId: String? = null
        var bestTs = Double.NEGATIVE_INFINITY
        for ((id, el) in mapping) {
            val node = el as? JsonObject ?: continue
            val children = node["children"] as? JsonArray
            val isLeaf = children == null || children.isEmpty()
            if (!isLeaf) continue
            val msg = node["message"] as? JsonObject
            val ts = msg?.get("create_time").safeDoubleOrNull() ?: 0.0
            if (bestId == null || ts >= bestTs) {
                bestId = id
                bestTs = ts
            }
        }
        return bestId ?: mapping.keys.lastOrNull()
    }

    private fun extractChatGptThoughts(contentObj: JsonObject): String {
        val thoughts = contentObj["thoughts"] as? JsonArray
        if (thoughts != null) {
            val items = thoughts.mapNotNull { el ->
                val obj = el as? JsonObject ?: return@mapNotNull el.safeStringOrNull()?.takeIf { it.isNotBlank() }
                val summary = obj["summary"].safeStringOrNull()?.trim().orEmpty()
                val body = obj["content"].safeStringOrNull()?.trim().orEmpty()
                when {
                    summary.isNotEmpty() && body.isNotEmpty() -> "$summary\n$body"
                    body.isNotEmpty() -> body
                    summary.isNotEmpty() -> summary
                    else -> null
                }
            }
            if (items.isNotEmpty()) return items.joinToString("\n\n")
        }
        return contentObj["content"].safeStringOrNull()?.trim()
            ?: extractChatGptParts(contentObj["parts"] as? JsonArray)
    }

    private fun extractChatGptContentText(contentObj: JsonObject, contentType: String): String {
        val fromParts = extractChatGptParts(contentObj["parts"] as? JsonArray)
        if (fromParts.isNotBlank()) return fromParts
        val rawText = contentObj["text"].safeStringOrNull()?.trim().orEmpty()
        if (rawText.isNotEmpty()) {
            return if (contentType == "code") "```\n$rawText\n```" else rawText
        }
        return contentObj["result"].safeStringOrNull()?.trim().orEmpty()
    }

    private fun extractChatGptParts(parts: JsonArray?): String {
        if (parts == null) return ""
        return parts.mapNotNull { part ->
            when (part) {
                is JsonNull -> null
                is JsonPrimitive -> part.contentOrNull?.takeIf { it.isNotEmpty() }
                is JsonObject -> {
                    val directText = part["text"].safeStringOrNull()?.takeIf { it.isNotEmpty() }
                        ?: part["content"].safeStringOrNull()?.takeIf { it.isNotEmpty() }
                    if (directText != null) {
                        directText
                    } else {
                        val ct = part["content_type"].safeStringOrNull().orEmpty().lowercase(Locale.ROOT)
                        when {
                            ct == "image_asset_pointer" -> "[图片]"
                            ct.contains("audio") || ct.contains("video") -> "[语音/媒体]"
                            part.containsKey("asset_pointer") || part.containsKey("file_id") -> {
                                val fileName = part["name"].safeStringOrNull()?.takeIf { it.isNotBlank() }
                                if (fileName != null) "[附件: $fileName]" else "[附件]"
                            }
                            else -> null
                        }
                    }
                }
                else -> null
            }
        }.joinToString("\n").trim()
    }

    private fun extractChatGptAttachmentPlaceholders(metadata: JsonObject?): String {
        val attachments = metadata?.get("attachments") as? JsonArray ?: return ""
        return attachments.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val mime = obj["mimeType"].safeStringOrNull()?.lowercase(Locale.ROOT)
                ?: obj["mime_type"].safeStringOrNull()?.lowercase(Locale.ROOT)
                ?: ""
            val name = obj["name"].safeStringOrNull()?.takeIf { it.isNotBlank() }
            when {
                mime.startsWith("image/") -> if (name != null) "[图片: $name]" else "[图片]"
                name != null -> "[附件: $name]"
                else -> "[附件]"
            }
        }.joinToString("\n")
    }

    // ===== 4. Claude 官方导出（chat_messages[]） =====

    private fun isClaudePayload(root: JsonElement): Boolean = when (root) {
        is JsonObject -> root["chat_messages"] is JsonArray
        is JsonArray -> root.any { it is JsonObject && it["chat_messages"] is JsonArray }
        else -> false
    }

    private fun importClaudeElement(root: JsonElement, repo: SessionRepo): ImportResult {
        val convs = when (root) {
            is JsonObject -> listOf(root)
            is JsonArray -> root.mapNotNull { it as? JsonObject }
            else -> emptyList()
        }
        var sessionCount = 0
        var totalMsgs = 0

        for (conv in convs) {
            val added = importSingleClaudeConversation(conv, repo)
            if (added > 0) {
                sessionCount++
                totalMsgs += added
            }
        }

        if (sessionCount == 0) return ImportResult(0, 0, "Claude 文件中没有可导入的对话消息")
        return ImportResult(sessionCount, totalMsgs, "Claude：$sessionCount 个会话 / $totalMsgs 条消息")
    }

    private fun importSingleClaudeConversation(conv: JsonObject, repo: SessionRepo): Int {
        val msgArr = conv["chat_messages"] as? JsonArray ?: return 0
        val messages = mutableListOf<Message>()
        for (mEl in msgArr) {
            val m = mEl as? JsonObject ?: continue
            val sender = m["sender"].safeStringOrNull()?.lowercase(Locale.ROOT)
                ?: m["role"].safeStringOrNull()?.lowercase(Locale.ROOT)
                ?: continue
            val role = when (sender) {
                "human", "user" -> "user"
                "assistant" -> "assistant"
                else -> continue
            }

            val thinkingParts = mutableListOf<String>()
            val textParts = mutableListOf<String>()
            when (val contentEl = m["content"]) {
                is JsonPrimitive -> {
                    contentEl.safeStringOrNull()?.takeIf { it.isNotBlank() }?.let { textParts.add(it) }
                }
                is JsonArray -> {
                    for (blockEl in contentEl) {
                        when (blockEl) {
                            is JsonPrimitive -> blockEl.safeStringOrNull()?.takeIf { it.isNotBlank() }?.let { textParts.add(it) }
                            is JsonObject -> {
                                val blockType = blockEl["type"].safeStringOrNull().orEmpty().lowercase(Locale.ROOT)
                                when (blockType) {
                                    "thinking" -> {
                                        val t = blockEl["thinking"].safeStringOrNull()
                                            ?: blockEl["text"].safeStringOrNull()
                                        if (!t.isNullOrBlank()) thinkingParts.add(t.trim())
                                    }
                                    "text", "" -> {
                                        val t = blockEl["text"].safeStringOrNull()
                                        if (!t.isNullOrBlank()) textParts.add(t)
                                    }
                                    "tool_use" -> {
                                        formatClaudeToolUseBlock(blockEl)?.let { textParts.add(it) }
                                    }
                                    "tool_result" -> {
                                        formatClaudeToolResultBlock(blockEl)?.let { textParts.add(it) }
                                    }
                                    "image" -> textParts.add("[图片]")
                                    "document" -> {
                                        val title = blockEl["title"].safeStringOrNull()?.takeIf { it.isNotBlank() }
                                        textParts.add(if (title != null) "[附件: $title]" else "[附件]")
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }
                else -> Unit
            }

            val body = textParts.joinToString("\n").trim().ifBlank {
                m["text"].safeStringOrNull()?.trim().orEmpty()
            }
            val thinking = thinkingParts.joinToString("\n\n").trim().takeIf { it.isNotEmpty() }
            if (body.isBlank() && thinking.isNullOrBlank()) continue

            val tsMs = parseTimestampMs(m["created_at"]) ?: parseTimestampMs(m["updated_at"]) ?: 0L
            messages.add(
                Message(
                    id = "im_${UUID.randomUUID().toString().take(12)}",
                    role = role,
                    content = body,
                    thinking = thinking,
                    timestamp = tsMs,
                ),
            )
        }

        if (messages.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val createdAt = parseTimestampMs(conv["created_at"])
            ?: messages.firstOrNull { it.timestamp > 0L }?.timestamp
            ?: now
        val updatedAt = parseTimestampMs(conv["updated_at"])
            ?: messages.lastOrNull { it.timestamp > 0L }?.timestamp
            ?: createdAt
        val title = conv["name"].safeStringOrNull()?.takeIf { it.isNotBlank() }
            ?: conv["title"].safeStringOrNull()?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull { it.role == "user" }?.content?.take(24)?.ifBlank { null }
            ?: "Claude 导入会话"

        repo.save(
            ChatSession(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = title,
                messages = messages,
                createdAt = createdAt,
                updatedAt = updatedAt,
            ),
        )
        return messages.size
    }

    private fun formatClaudeToolUseBlock(block: JsonObject): String? {
        val toolName = block["name"].safeStringOrNull()?.takeIf { it.isNotBlank() } ?: "tool"
        val input = block["input"] as? JsonObject
        val artTitle = input?.get("title").safeStringOrNull()?.takeIf { it.isNotBlank() }
        val artContent = input?.get("content").safeStringOrNull()?.takeIf { it.isNotBlank() }
        if (artContent != null && (toolName.equals("artifacts", ignoreCase = true) || artTitle != null)) {
            val label = artTitle ?: "Artifact"
            return "[Artifact: $label]\n$artContent"
        }
        val brief = input?.entries?.firstNotNullOfOrNull { (k, v) ->
            val s = v.safeStringOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            if (s != null) "$k=${s.take(80)}" else null
        }
        return if (brief != null) "[工具调用: $toolName] $brief" else "[工具调用: $toolName]"
    }

    private fun formatClaudeToolResultBlock(block: JsonObject): String? {
        val text = when (val contentEl = block["content"]) {
            is JsonPrimitive -> contentEl.safeStringOrNull()?.trim().orEmpty()
            is JsonArray -> contentEl.mapNotNull { el ->
                when (el) {
                    is JsonPrimitive -> el.safeStringOrNull()
                    is JsonObject -> el["text"].safeStringOrNull() ?: el["content"].safeStringOrNull()
                    else -> null
                }
            }.joinToString("\n").trim()
            else -> ""
        }
        val preview = text.take(240)
        return if (preview.isNotEmpty()) "[工具结果] $preview" else "[工具结果]"
    }

    // ===== 5. Chatbox JSON =====

    private fun importChatboxElement(root: JsonObject, repo: SessionRepo): ImportResult {
        val sessionsArr = root["sessions"] as? JsonArray ?: return ImportResult(0, 0, "缺少 sessions 数组")
        var totalMsgs = 0
        var count = 0
        for (sEl in sessionsArr) {
            val s = sEl as? JsonObject ?: continue
            val msgsArr = s["messages"] as? JsonArray ?: continue
            val messages = mutableListOf<Message>()
            for (mEl in msgsArr) {
                val m = mEl as? JsonObject ?: continue
                val role = m["role"].safeStringOrNull()?.takeIf { it.isNotBlank() } ?: continue
                val content = extractMessageContent(m)
                if (content.isBlank()) continue
                messages.add(
                    Message(
                        id = "im_${UUID.randomUUID().toString().take(12)}",
                        role = if (role == "assistant") "assistant" else "user",
                        content = content,
                    ),
                )
            }
            if (messages.isEmpty()) continue
            totalMsgs += messages.size
            val title = s["name"].safeStringOrNull()?.takeIf { it.isNotBlank() }
                ?: s["title"].safeStringOrNull()?.takeIf { it.isNotBlank() }
                ?: "Chatbox 导入会话"
            repo.save(
                ChatSession(
                    id = "imp_${UUID.randomUUID().toString().take(12)}",
                    title = title,
                    messages = messages,
                ),
            )
            count++
        }
        return ImportResult(count, totalMsgs, "Chatbox：${count} 个会话 / ${totalMsgs} 条消息")
    }

    // ===== 6. 通用 messages JSON =====

    private fun importGenericElement(root: JsonElement, repo: SessionRepo): ImportResult {
        val msgsArr = when {
            root is JsonObject && root.containsKey("messages") -> root["messages"] as? JsonArray
            root is JsonArray -> root
            else -> null
        } ?: return ImportResult(0, 0, "未识别的格式（需要 messages 数组或顶层数组）")
        val messages = mutableListOf<Message>()
        for (mEl in msgsArr) {
            val m = mEl as? JsonObject ?: continue
            parseGenericMessageObject(m)?.let { messages.add(it) }
        }
        if (messages.isEmpty()) return ImportResult(0, 0, "没有可导入的消息")
        val rootObj = root as? JsonObject
        val title = rootObj?.get("title").safeStringOrNull()?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull()?.content?.take(20)?.ifBlank { "导入会话" }
            ?: "导入会话"
        val now = System.currentTimeMillis()
        repo.save(
            ChatSession(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = title,
                messages = messages,
                modelId = rootObj?.get("modelId").safeStringOrNull()?.takeIf { it.isNotBlank() },
                summary = rootObj?.get("summary").safeStringOrNull()?.takeIf { it.isNotBlank() },
                createdAt = parseTimestampMs(rootObj?.get("createdAt")) ?: now,
                updatedAt = parseTimestampMs(rootObj?.get("updatedAt")) ?: now,
            ),
        )
        return ImportResult(1, messages.size, "通用 JSON：1 个会话 / ${messages.size} 条消息")
    }

    private fun parseGenericMessageObject(m: JsonObject): Message? {
        val role = m["role"].safeStringOrNull()?.takeIf { it.isNotBlank() } ?: return null
        if (role == "system" || role == "tool") return null
        val content = extractMessageContent(m)
        val thinking = m["thinking"].safeStringOrNull()?.takeIf { it.isNotBlank() }
        if (content.isBlank() && thinking.isNullOrBlank()) return null
        return Message(
            id = "im_${UUID.randomUUID().toString().take(12)}",
            role = if (role == "assistant") "assistant" else "user",
            content = content,
            thinking = thinking,
            model = m["model"].safeStringOrNull()?.takeIf { it.isNotBlank() },
            timestamp = parseTimestampMs(m["timestamp"]) ?: 0L,
        )
    }

    // ===== 7. MaLingAgent / 通用 Markdown 对话记录（.md） =====

    private data class ParsedSpeakerMarker(
        val role: String,
        val style: SpeakerStyle,
        val model: String? = null,
        val inlineRemainder: String = "",
    )

    internal fun importMarkdownText(text: String, repo: SessionRepo): ImportResult {
        val normalized = stripUtf8Bom(text).replace("\r\n", "\n").replace('\r', '\n')
        val lines = normalized.split('\n')

        var title: String? = null
        var headerModel: String? = null
        var inSummarySection = false
        val summaryLines = mutableListOf<String>()

        var fenceChar: Char? = null
        var fenceLen = 0

        var lockedStyle: SpeakerStyle? = null
        var currentRole: String? = null
        var currentModel: String? = null
        val currentBody = mutableListOf<String>()
        val messages = mutableListOf<Message>()

        fun flushCurrentTurn() {
            val role = currentRole ?: return
            val raw = currentBody.joinToString("\n").trim()
            currentBody.clear()
            if (raw.isEmpty()) return

            var thinking: String? = null
            var cleaned = CONTEXT_DIVIDER_REGEX.replace(raw, "\n").trim()
            if (role == "assistant") {
                val match = DETAILS_THINKING_REGEX.find(cleaned)
                if (match != null) {
                    val extracted = match.groupValues[1].trim()
                    if (extracted.isNotEmpty()) thinking = extracted
                    cleaned = cleaned.removeRange(match.range).trim()
                }
            }
            if (cleaned.isEmpty() && thinking.isNullOrBlank()) return

            messages.add(
                Message(
                    id = "im_${UUID.randomUUID().toString().take(12)}",
                    role = role,
                    content = cleaned,
                    thinking = thinking,
                    model = currentModel,
                ),
            )
        }

        for (line in lines) {
            val trimmed = line.trim()

            // CommonMark 围栏状态维护（围栏内严禁切分轮次）
            if (fenceChar != null) {
                if (currentRole != null) currentBody.add(line)
                else if (inSummarySection) summaryLines.add(line)
                if (isFenceClose(trimmed, fenceChar!!, fenceLen)) {
                    fenceChar = null
                    fenceLen = 0
                }
                continue
            }

            val fenceOpen = matchFenceOpen(line)
            if (fenceOpen != null) {
                fenceChar = fenceOpen.first
                fenceLen = fenceOpen.second
                if (currentRole != null) currentBody.add(line)
                else if (inSummarySection) summaryLines.add(line)
                continue
            }

            // 首轮开始前的标题、元信息与历史摘要解析
            if (currentRole == null) {
                if (title == null) {
                    val h1 = H1_TITLE_REGEX.matchEntire(line)
                    if (h1 != null) {
                        title = h1.groupValues[1].trim()
                        continue
                    }
                }
                if (trimmed.startsWith(">") && headerModel == null) {
                    HEADER_MODEL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.trim()
                        ?.takeIf { it.isNotEmpty() }
                        ?.let { headerModel = it }
                }
                val h23 = HEADING_SPEAKER_REGEX.matchEntire(line)
                if (h23 != null) {
                    val headingLabel = h23.groupValues[1].trim()
                    if (headingLabel == "会话摘要" || headingLabel == "历史摘要") {
                        inSummarySection = true
                        continue
                    }
                }
            }

            val speaker = detectMarkdownSpeakerMarker(line, headerModel, lockedStyle)
            if (speaker != null) {
                if (lockedStyle == null) lockedStyle = speaker.style
                inSummarySection = false
                flushCurrentTurn()
                currentRole = speaker.role
                currentModel = speaker.model
                if (speaker.inlineRemainder.isNotEmpty()) {
                    currentBody.add(speaker.inlineRemainder)
                }
                continue
            }

            if (currentRole != null) {
                currentBody.add(line)
            } else if (inSummarySection) {
                if (trimmed == "---") {
                    inSummarySection = false
                } else {
                    summaryLines.add(line)
                }
            }
        }
        flushCurrentTurn()

        if (messages.isEmpty()) {
            return ImportResult(0, 0, "未识别的格式（支持 ChatGPT/Claude/Chatbox/RikkaHub/通用 JSON 与 Markdown 对话记录）")
        }

        val finalTitle = title?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull { it.role == "user" }?.content?.take(24)?.ifBlank { null }
            ?: "Markdown 导入会话"
        val summary = summaryLines.joinToString("\n").trim().takeIf { it.isNotEmpty() }

        repo.save(
            ChatSession(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = finalTitle,
                messages = messages,
                modelId = headerModel,
                summary = summary,
            ),
        )
        return ImportResult(1, messages.size, "Markdown：1 个会话 / ${messages.size} 条消息")
    }

    /** CommonMark 围栏开启匹配：反引号围栏的 info string 禁止包含反引号，杜绝把行内 ```` ```foo``` ```` 误判为未闭合围栏 */
    private fun matchFenceOpen(line: String): Pair<Char, Int>? {
        val bt = BACKTICK_FENCE_OPEN_REGEX.matchEntire(line)
        if (bt != null) return '`' to bt.groupValues[1].length
        val td = TILDE_FENCE_OPEN_REGEX.matchEntire(line)
        if (td != null) return '~' to td.groupValues[1].length
        return null
    }

    private fun detectMarkdownSpeakerMarker(
        line: String,
        headerModel: String?,
        lockedStyle: SpeakerStyle?,
    ): ParsedSpeakerMarker? {
        if (lockedStyle == null || lockedStyle == SpeakerStyle.BOLD) {
            val boldMatch = BOLD_SPEAKER_REGEX.matchEntire(line)
            if (boldMatch != null) {
                val rawLabel = normalizeSpeakerLabel(boldMatch.groupValues[1])
                val remainder = boldMatch.groupValues[2].trim()
                val role = classifySpeakerLabel(rawLabel, headerModel, allowModelPrefix = false)
                if (role != null) {
                    val model = if (role == "assistant" && rawLabel.equals(headerModel, ignoreCase = true)) {
                        headerModel
                    } else {
                        null
                    }
                    return ParsedSpeakerMarker(
                        role = role,
                        style = SpeakerStyle.BOLD,
                        model = model,
                        inlineRemainder = remainder,
                    )
                }
            }
        }

        if (lockedStyle == null || lockedStyle == SpeakerStyle.HEADING) {
            val headingMatch = HEADING_SPEAKER_REGEX.matchEntire(line)
            if (headingMatch != null) {
                val rawHeading = headingMatch.groupValues[1].trim()
                val normalized = normalizeSpeakerLabel(rawHeading)
                val role = classifySpeakerLabel(normalized, headerModel, allowModelPrefix = true)
                if (role != null) {
                    val lower = normalized.lowercase(Locale.ROOT)
                    val model = if (role == "assistant" && lower !in ASSISTANT_LABELS) normalized else null
                    return ParsedSpeakerMarker(
                        role = role,
                        style = SpeakerStyle.HEADING,
                        model = model,
                    )
                }
            }
        }
        return null
    }

    private fun normalizeSpeakerLabel(raw: String): String =
        raw.trim()
            .replace(TRAILING_PAREN_REGEX, "")
            .trimEnd(':', '：')
            .replace(TRAILING_PAREN_REGEX, "")
            .trim()

    private fun classifySpeakerLabel(
        label: String,
        headerModel: String?,
        allowModelPrefix: Boolean,
    ): String? {
        if (label.isEmpty()) return null
        val lower = label.lowercase(Locale.ROOT)
        if (lower in USER_LABELS) return "user"
        if (lower in ASSISTANT_LABELS) return "assistant"
        if (!headerModel.isNullOrBlank() && lower == headerModel.lowercase(Locale.ROOT)) {
            return "assistant"
        }
        if (allowModelPrefix && !label.any { it.isWhitespace() } &&
            MODEL_HEADING_PREFIXES.any { lower.startsWith(it) }
        ) {
            return "assistant"
        }
        return null
    }

    private fun isFenceClose(trimmedLine: String, fenceChar: Char, minLen: Int): Boolean {
        if (trimmedLine.length < minLen) return false
        return trimmedLine.all { it == fenceChar }
    }

    // ===== 通用 JSON / 时间戳辅助 =====

    private fun stripUtf8Bom(text: String): String =
        if (text.isNotEmpty() && text[0] == '\uFEFF') text.substring(1) else text

    private fun JsonElement?.safeStringOrNull(): String? = when (this) {
        null, is JsonNull -> null
        is JsonPrimitive -> contentOrNull
        else -> null
    }

    private fun JsonElement?.safeLongOrNull(): Long? = when (this) {
        null, is JsonNull -> null
        is JsonPrimitive -> longOrNull
        else -> null
    }

    private fun JsonElement?.safeDoubleOrNull(): Double? = when (this) {
        null, is JsonNull -> null
        is JsonPrimitive -> doubleOrNull
        else -> null
    }

    private fun JsonElement?.safeBooleanOrNull(): Boolean? = when (this) {
        null, is JsonNull -> null
        is JsonPrimitive -> booleanOrNull
        else -> null
    }

    internal fun parseTimestampMs(el: JsonElement?): Long? {
        if (el == null || el is JsonNull || el !is JsonPrimitive) return null
        el.longOrNull?.let { raw ->
            if (raw <= 0L) return null
            return if (abs(raw) < 10_000_000_000L) raw * 1000L else raw
        }
        el.doubleOrNull?.let { raw ->
            if (!raw.isFinite() || raw <= 0.0) return null
            return if (abs(raw) < 10_000_000_000.0) (raw * 1000.0).toLong() else raw.toLong()
        }
        val str = el.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { Instant.parse(str).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(str).toInstant().toEpochMilli() }.getOrNull()
    }

    /** 提取消息文本：支持字符串、Chatbox v1.x contentParts、数组 parts、容忍 JsonNull */
    private fun extractMessageContent(msg: JsonObject): String {
        when (val direct = msg["content"]) {
            is JsonNull, null -> Unit
            is JsonPrimitive -> {
                val s = direct.contentOrNull
                if (!s.isNullOrBlank()) return s
            }
            is JsonArray -> {
                val joined = direct.mapNotNull { partEl ->
                    when (partEl) {
                        is JsonNull -> null
                        is JsonPrimitive -> partEl.contentOrNull
                        is JsonObject -> partEl["text"].safeStringOrNull() ?: partEl["content"].safeStringOrNull()
                        else -> null
                    }
                }.joinToString("")
                if (joined.isNotBlank()) return joined
            }
            is JsonObject -> {
                val s = direct["text"].safeStringOrNull() ?: direct["content"].safeStringOrNull()
                if (!s.isNullOrBlank()) return s
            }
        }
        val parts = msg["contentParts"] as? JsonArray ?: return ""
        return parts.mapNotNull { partEl ->
            val po = partEl as? JsonObject ?: return@mapNotNull null
            val type = po["type"].safeStringOrNull().orEmpty()
            if (type.isEmpty() || type == "text") po["text"].safeStringOrNull() else null
        }.joinToString("")
    }
}
