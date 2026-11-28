package cn.adgry.maling.data

import android.content.Context
import cn.adgry.maling.agent.ConversationBranchHelper
import cn.adgry.maling.util.DebugLog
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** 会话持久化：filesDir/sessions/<id>.json，一个会话一个文件（按会话加锁 + 原子落盘 + 有界读取防 OOM） */
class SessionRepo private constructor(
    private val dirProvider: () -> File,
    private val maxSessionBytes: Long = MAX_SESSION_BYTES,
) {
    constructor(context: Context) : this({ File(context.filesDir, "sessions").apply { mkdirs() } })

    internal constructor(sessionsDir: File, maxSessionBytes: Long = MAX_SESSION_BYTES) : this(
        dirProvider = { sessionsDir.apply { mkdirs() } },
        maxSessionBytes = maxSessionBytes,
    )

    // Wave 20 (#297 P1 #5)：紧凑 JSON（关闭 prettyPrint 与显式 null），向后 100% 兼容旧格式读取，体积缩小 ~40-60%
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
        explicitNulls = false
    }
    private val dir: File get() = dirProvider()
    private val sessionLocks = ConcurrentHashMap<String, ReentrantLock>()

    private fun lockFor(id: String): ReentrantLock =
        sessionLocks.computeIfAbsent(id) { ReentrantLock() }

    private fun safeFileForId(id: String): File {
        require(isValidSessionId(id)) { "非法会话 ID：$id" }
        val base = dir.canonicalFile
        val target = File(base, "$id.json")
        require(target.canonicalPath.startsWith(base.path + File.separator)) { "非法会话文件路径" }
        return target
    }

    private fun readSessionBounded(file: File): ChatSession? {
        val raw = readFileBoundedUtf8(file, maxSessionBytes) ?: return null
        return runCatching { json.decodeFromString<ChatSession>(raw) }.getOrNull()
    }

    /** 列出所有会话：置顶会话在前，再按 updatedAt 倒序 */
    fun list(): List<ChatSession> =
        dir.listFiles { f -> f.isFile && f.extension == "json" }
            ?.mapNotNull { file ->
                val id = file.nameWithoutExtension
                if (!isValidSessionId(id)) return@mapNotNull null
                lockFor(id).withLock {
                    readSessionBounded(file)
                }
            }
            ?.sortedWith(compareByDescending<ChatSession> { it.pinned }.thenByDescending { it.updatedAt })
            ?: emptyList()

    /** 搜索会话（按标题、分组、标签或消息内容模糊匹配，保持置顶优先排序） */
    fun search(query: String): List<ChatSession> {
        val q = query.trim()
        if (q.isEmpty()) return list()
        val tagQuery = q.removePrefix("#").trim()
        return list().filter { s ->
            s.title.contains(q, ignoreCase = true) ||
                s.folder.contains(q, ignoreCase = true) ||
                s.tags.any { tag ->
                    tag.contains(q, ignoreCase = true) ||
                        (tagQuery.isNotEmpty() && tag.contains(tagQuery, ignoreCase = true))
                } ||
                s.messages.any { m -> m.content.contains(q, ignoreCase = true) }
        }
    }

    fun get(id: String): ChatSession? {
        if (!isValidSessionId(id)) return null
        return lockFor(id).withLock {
            val file = runCatching { safeFileForId(id) }.getOrNull() ?: return null
            file.takeIf { it.isFile }?.let { readSessionBounded(it) }
        }
    }

    fun save(session: ChatSession, syncToDisk: Boolean = true) {
        val target = safeFileForId(session.id)
        var working = session
        var payloadBytes = json.encodeToString(ChatSession.serializer(), working).toByteArray(Charsets.UTF_8)
        val pruneThreshold = minOf(BRANCH_PRUNE_THRESHOLD_BYTES, (maxSessionBytes * 3L) / 4L)
        var prunedCount = 0
        while (payloadBytes.size.toLong() > pruneThreshold && prunedCount < MAX_BRANCH_PRUNE_STEPS) {
            val (prunedMessages, didPrune) = ConversationBranchHelper.pruneOldestInactiveBranch(working.messages)
            if (!didPrune) break
            working = working.copy(messages = prunedMessages)
            payloadBytes = json.encodeToString(ChatSession.serializer(), working).toByteArray(Charsets.UTF_8)
            prunedCount++
        }
        if (prunedCount > 0) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 体积接近上限，已自动裁剪 $prunedCount 条较早历史分支")
        }
        if (payloadBytes.size.toLong() > maxSessionBytes) {
            DebugLog.w(
                "SessionRepo",
                "会话 ${session.id} 落盘体积 (${payloadBytes.size}B) 超过单会话上限 ${maxSessionBytes}B（无更多历史分支可裁剪），建议压缩或拆分会话",
            )
        }
        lockFor(session.id).withLock {
            atomicWrite(target, payloadBytes, syncToDisk = syncToDisk)
        }
    }

    fun delete(id: String) {
        if (!isValidSessionId(id)) return
        lockFor(id).withLock {
            runCatching { safeFileForId(id).delete() }
        }
    }

    fun newSession(): ChatSession {
        val s = ChatSession(id = UUID.randomUUID().toString())
        save(s)
        return s
    }

    private fun atomicWrite(target: File, payloadBytes: ByteArray, syncToDisk: Boolean = true) {
        val parent = target.parentFile?.apply { mkdirs() } ?: dir
        val tmp = File(parent, ".${target.name}.${UUID.randomUUID().toString().take(8)}.tmp")
        try {
            tmp.outputStream().use { fos ->
                fos.write(payloadBytes)
                fos.flush()
                if (syncToDisk) {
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
                            target.writeBytes(payloadBytes)
                        }
                    } else {
                        target.writeBytes(payloadBytes)
                    }
                } else {
                    target.writeBytes(payloadBytes)
                }
            }
        } finally {
            if (tmp.exists()) tmp.delete()
        }
    }

    companion object {
        internal const val MAX_SESSION_BYTES: Long = 16L * 1024L * 1024L
        internal const val BRANCH_PRUNE_THRESHOLD_BYTES: Long = 12L * 1024L * 1024L
        private const val MAX_BRANCH_PRUNE_STEPS = 64
        private val VALID_ID_REGEX = Regex("^[a-zA-Z0-9_-]{1,128}$")

        fun isValidSessionId(id: String): Boolean = VALID_ID_REGEX.matches(id)

        internal fun readFileBoundedUtf8(file: File, maxBytes: Long = MAX_SESSION_BYTES): String? {
            if (!file.isFile) return null
            val declaredLen = file.length()
            if (declaredLen > maxBytes) {
                DebugLog.w("SessionRepo", "跳过超大或异常会话文件 ${file.name} (${declaredLen}B > ${maxBytes}B)")
                return null
            }
            return runCatching {
                val out = ByteArrayOutputStream(minOf(declaredLen.coerceAtLeast(256L), 65_536L).toInt())
                val buf = ByteArray(16 * 1024)
                var total = 0L
                file.inputStream().buffered().use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) {
                            DebugLog.w("SessionRepo", "会话文件 ${file.name} 读取超过上限 ${maxBytes}B，已跳过")
                            return@runCatching null
                        }
                        out.write(buf, 0, n)
                    }
                }
                out.toString("UTF-8")
            }.getOrNull()
        }
    }
}
