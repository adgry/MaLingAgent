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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.UUID
import java.util.zip.ZipInputStream

/**
 * 聊天记录导入（v0.4.6）：
 * 1. RikkaHub 完整备份 zip——解压找 Room 数据库（.db），读 ConversationEntity + message_node 两表，
 *    还原全部会话（分支消息取 select_index 选中项；Text→content / Reasoning→thinking / Tool→工具卡片）
 * 2. Chatbox 导出 JSON——sessions[].messages[] {role, content / contentParts}
 * 3. 通用 JSON——{messages:[{role,content}]} 或顶层数组，导入为单个会话
 *
 * 表结构来源：rikkaparser db_reader.py（RikkaHub Room schema 实测解析）
 */
object ChatImporter {

    private const val MAX_DB_EXTRACT_BYTES = 200L * 1024L * 1024L

    data class ImportResult(val sessions: Int, val messages: Int, val detail: String)

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    /** 统一入口：按内容嗅探格式 */
    fun import(context: Context, uri: Uri, repo: SessionRepo): ImportResult {
        val bytesHead = runCatching {
            context.contentResolver.openInputStream(uri)?.use { s ->
                val buf = ByteArray(8); var off = 0
                while (off < 8) { val n = s.read(buf, off, 8 - off); if (n <= 0) break; off += n }
                buf.copyOf(off)
            }
        }.getOrNull()
        // zip 魔数 PK\x03\x04
        if (bytesHead != null && bytesHead.size >= 4 && bytesHead[0] == 'P'.code.toByte() && bytesHead[1] == 'K'.code.toByte()) {
            return importRikkaHubZip(context, uri, repo)
        }
        val text = runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
        }.getOrNull() ?: return ImportResult(0, 0, "无法读取文件")
        return importJsonText(text, repo)
    }

    internal fun importJsonText(text: String, repo: SessionRepo): ImportResult {
        val root = runCatching { json.parseToJsonElement(text) }.getOrNull()
            ?: return ImportResult(0, 0, "JSON 解析失败")
        if (root is JsonObject && root["sessions"] is JsonArray) {
            return importChatboxElement(root, repo)
        }
        return importGenericElement(root, repo)
    }

    // ===== 1. RikkaHub 备份 zip =====

    private fun importRikkaHubZip(context: Context, uri: Uri, repo: SessionRepo): ImportResult {
        val dbFile = File(context.cacheDir, "import_${System.currentTimeMillis()}.db")
        var found = false
        var sizeExceeded = false
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                ZipInputStream(input).use { zis ->
                    var e = zis.nextEntry
                    val buf = ByteArray(16 * 1024)
                    while (e != null) {
                        try {
                            val name = e.name.replace('\\', '/')
                            val safe = !name.contains("..") && !name.startsWith("/")
                            if (!e.isDirectory && safe && (name.endsWith(".db", true) || name.endsWith(".sqlite", true)) && !found) {
                                var written = 0L
                                dbFile.outputStream().buffered().use { out ->
                                    while (true) {
                                        val n = zis.read(buf)
                                        if (n < 0) break
                                        written += n
                                        if (written > MAX_DB_EXTRACT_BYTES) {
                                            sizeExceeded = true
                                            break
                                        }
                                        out.write(buf, 0, n)
                                    }
                                }
                                if (sizeExceeded) {
                                    dbFile.delete()
                                    break
                                }
                                found = true
                            }
                        } finally {
                            zis.closeEntry()
                        }
                        e = zis.nextEntry
                    }
                }
            }
        }
        if (sizeExceeded) return ImportResult(0, 0, "备份数据库超过大小限制")
        if (!found || !dbFile.exists()) return ImportResult(0, 0, "zip 中未找到数据库文件（.db）")
        return try {
            readRikkaHubDb(dbFile, repo)
        } finally {
            dbFile.delete()
        }
    }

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

    // ===== 2. Chatbox JSON =====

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

    // ===== 3. 通用 messages JSON =====

    private fun importGenericElement(root: JsonElement, repo: SessionRepo): ImportResult {
        val msgsArr = when {
            root is JsonObject && root.containsKey("messages") -> root["messages"] as? JsonArray
            root is JsonArray -> root
            else -> null
        } ?: return ImportResult(0, 0, "未识别的格式（需要 messages 数组或顶层数组）")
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
        if (messages.isEmpty()) return ImportResult(0, 0, "没有可导入的消息")
        val title = (root as? JsonObject)?.get("title").safeStringOrNull()?.takeIf { it.isNotBlank() }
            ?: messages.firstOrNull()?.content?.take(20)?.ifBlank { "导入会话" }
            ?: "导入会话"
        repo.save(
            ChatSession(
                id = "imp_${UUID.randomUUID().toString().take(12)}",
                title = title,
                messages = messages,
            ),
        )
        return ImportResult(1, messages.size, "通用 JSON：1 个会话 / ${messages.size} 条消息")
    }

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
