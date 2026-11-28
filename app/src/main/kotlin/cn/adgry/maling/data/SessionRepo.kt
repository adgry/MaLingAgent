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
        val converged = convergeSessionToBudget(session, maxSessionBytes)
        lockFor(session.id).withLock {
            atomicWrite(target, converged.second, syncToDisk = syncToDisk)
        }
    }

    /**
     * 分级收敛会话大小至 [limitBytes] 以内，杜绝 > 16MB 线性会话落盘后重启被 `readFileBoundedUtf8` 静默丢弃：
     * 1) 裁剪最旧非活跃分支 (`ConversationBranch`)
     * 2) 裁剪最旧非活跃版本快照 (`Message.versions`)
     * 3) 截断最近 20 条消息之外最旧的超大 `toolResult` / `llmContent` / `thinking`
     * 4) 极端兜底：必要时逐级收紧截断阈值直至严格 `<= limitBytes`
     */
    internal fun convergeSessionToBudget(
        session: ChatSession,
        limitBytes: Long = maxSessionBytes,
    ): Pair<ChatSession, ByteArray> {
        var working = session
        var payloadBytes = encodeUtf8(working)
        val pruneThreshold = minOf(BRANCH_PRUNE_THRESHOLD_BYTES, (limitBytes * 3L) / 4L)

        // Stage 1: prune oldest inactive branches
        var prunedBranches = 0
        while (payloadBytes.size.toLong() > pruneThreshold && prunedBranches < MAX_BRANCH_PRUNE_STEPS) {
            val (prunedMessages, didPrune) = ConversationBranchHelper.pruneOldestInactiveBranch(working.messages)
            if (!didPrune) break
            working = working.copy(messages = prunedMessages)
            payloadBytes = encodeUtf8(working)
            prunedBranches++
        }
        if (prunedBranches > 0) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 体积接近上限，已自动裁剪 $prunedBranches 条较早历史分支")
        }

        // Stage 2: prune oldest Message.versions snapshots (active content is preserved on Message)
        if (payloadBytes.size.toLong() > limitBytes) {
            var prunedVersions = 0
            val msgs = working.messages.toMutableList()
            for (i in msgs.indices) {
                if (payloadBytes.size.toLong() <= limitBytes) break
                val m = msgs[i]
                if (m.versions.isNotEmpty()) {
                    msgs[i] = m.copy(versions = emptyList(), activeVersionIndex = 0)
                    prunedVersions++
                    working = working.copy(messages = msgs.toList())
                    payloadBytes = encodeUtf8(working)
                }
            }
            if (prunedVersions > 0) {
                DebugLog.w("SessionRepo", "会话 ${session.id} 超出落盘上限，已清理 $prunedVersions 条历史版本快照")
            }
        }

        // Stage 3: truncate bulky toolResult / llmContent / thinking outside last PROTECTED_TAIL_MESSAGES
        if (payloadBytes.size.toLong() > limitBytes) {
            val resultPair = truncateBulkyFields(
                session = working,
                currentBytes = payloadBytes,
                limitBytes = limitBytes,
                protectTailCount = PROTECTED_TAIL_MESSAGES,
                toolResultCap = BULKY_TOOL_RESULT_CHARS,
                thinkingCap = BULKY_THINKING_CHARS,
            )
            working = resultPair.first
            payloadBytes = resultPair.second
        }

        // Stage 3b: tighten caps outside last PROTECTED_TAIL_MESSAGES if still over limitBytes
        if (payloadBytes.size.toLong() > limitBytes) {
            val resultPair = truncateBulkyFields(
                session = working,
                currentBytes = payloadBytes,
                limitBytes = limitBytes,
                protectTailCount = PROTECTED_TAIL_MESSAGES,
                toolResultCap = TIGHT_TOOL_RESULT_CHARS,
                thinkingCap = TIGHT_THINKING_CHARS,
            )
            working = resultPair.first
            payloadBytes = resultPair.second
        }

        // Stage 4: emergency fallback across all messages so disk file never exceeds limitBytes
        if (payloadBytes.size.toLong() > limitBytes) {
            val resultPair = truncateBulkyFields(
                session = working,
                currentBytes = payloadBytes,
                limitBytes = limitBytes,
                protectTailCount = 0,
                toolResultCap = TIGHT_TOOL_RESULT_CHARS,
                thinkingCap = TIGHT_THINKING_CHARS,
            )
            working = resultPair.first
            payloadBytes = resultPair.second
        }

        if (payloadBytes.size.toLong() > limitBytes) {
            val msgs = working.messages.toMutableList()
            while (payloadBytes.size.toLong() > limitBytes && msgs.size > 2) {
                val dropIdx = msgs.indexOfFirst { !it.pinnedInContext }.takeIf { it >= 0 } ?: 0
                msgs.removeAt(dropIdx)
                working = working.copy(messages = msgs.toList())
                payloadBytes = encodeUtf8(working)
            }
        }

        if (payloadBytes.size.toLong() > limitBytes) {
            DebugLog.w(
                "SessionRepo",
                "会话 ${session.id} 经分级收敛后体积仍为 ${payloadBytes.size}B（上限 ${limitBytes}B）",
            )
        }
        return working to payloadBytes
    }

    private fun encodeUtf8(session: ChatSession): ByteArray =
        json.encodeToString(ChatSession.serializer(), session).toByteArray(Charsets.UTF_8)

    private fun truncateBulkyFields(
        session: ChatSession,
        currentBytes: ByteArray,
        limitBytes: Long,
        protectTailCount: Int,
        toolResultCap: Int,
        thinkingCap: Int,
    ): Pair<ChatSession, ByteArray> {
        var working = session
        var payloadBytes = currentBytes
        val msgs = working.messages.toMutableList()
        val endExclusive = (msgs.size - protectTailCount).coerceAtLeast(0)
        var truncatedCount = 0
        for (i in 0 until endExclusive) {
            if (payloadBytes.size.toLong() <= limitBytes) break
            val m = msgs[i]
            val newToolResult = m.toolResult?.let { tr ->
                if (tr.length > toolResultCap) tr.take(toolResultCap) + TRUNCATED_SUFFIX else tr
            }
            val newLlmContent = m.llmContent?.let { lc ->
                if (lc.length > toolResultCap) lc.take(toolResultCap) + TRUNCATED_SUFFIX else lc
            }
            val newThinking = m.thinking?.let { th ->
                if (th.length > thinkingCap) th.take(thinkingCap) + TRUNCATED_SUFFIX else th
            }
            val newContent = if (m.role == "tool" && m.content.length > toolResultCap) {
                m.content.take(toolResultCap) + TRUNCATED_SUFFIX
            } else {
                m.content
            }
            if (newToolResult != m.toolResult ||
                newLlmContent != m.llmContent ||
                newThinking != m.thinking ||
                newContent != m.content
            ) {
                msgs[i] = m.copy(
                    toolResult = newToolResult,
                    llmContent = newLlmContent,
                    thinking = newThinking,
                    content = newContent,
                )
                truncatedCount++
                working = working.copy(messages = msgs.toList())
                payloadBytes = encodeUtf8(working)
            }
        }
        if (truncatedCount > 0) {
            DebugLog.w(
                "SessionRepo",
                "会话 ${session.id} 超出落盘上限，已截断 $truncatedCount 条较早消息的大体积工具结果/思考文本",
            )
        }
        return working to payloadBytes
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
        private const val PROTECTED_TAIL_MESSAGES = 20
        private const val BULKY_TOOL_RESULT_CHARS = 16_384
        private const val BULKY_THINKING_CHARS = 4_096
        private const val TIGHT_TOOL_RESULT_CHARS = 1_024
        private const val TIGHT_THINKING_CHARS = 512
        private const val TRUNCATED_SUFFIX = "\n…（历史超长内容已按单会话大小上限裁剪）"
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
