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
import java.util.concurrent.atomic.AtomicInteger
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

    /** 完整会话 JSON 编码次数（仅用于单测断言收敛路径不会触发重复整会话序列化风暴） */
    internal val fullEncodeCount = AtomicInteger(0)

    /**
     * 分级收敛会话大小至 [limitBytes] 以内，杜绝 > 16MB 线性会话落盘后重启被 `readFileBoundedUtf8` 静默丢弃。
     *
     * 性能约束（#469 P1 #6）：整会话 JSON 编码仅在「入口 / 各阶段汇总后复核」发生，**总计 <= 5 次**；
     * 各阶段内部使用「单条消息编码字节长度」做算术增量估算，杜绝每改一个字段就重编码整个 16MB 会话导致的 GC 风暴。
     *
     * 阶段：1) 裁剪最旧非活跃分支 2) 清理最旧版本快照 3) 截断最近 20 条之外的超大 toolResult/llmContent/thinking
     * 3b) 收紧截断阈值 4) 全量收紧 5) 丢弃最旧未固定消息（并把被丢弃的 `contextBoundaryMsgId` 迁移到最早保留消息，
     * 与 `relocateBoundaryAfterDelete` 语义一致，避免已清空的旧上下文在重启后悄悄回流）。
     */
    internal fun convergeSessionToBudget(
        session: ChatSession,
        limitBytes: Long = maxSessionBytes,
    ): Pair<ChatSession, ByteArray> {
        var payloadBytes = encodeUtf8(session)
        val pruneThreshold = minOf(BRANCH_PRUNE_THRESHOLD_BYTES, (limitBytes * 3L) / 4L)
        if (payloadBytes.size.toLong() <= pruneThreshold) return session to payloadBytes

        val msgs = session.messages.toMutableList()
        val sizes = ArrayList<Long>(msgs.size).also { list -> msgs.forEach { list.add(messageUtf8Size(it)) } }
        var current = payloadBytes.size.toLong()
        val droppedIds = HashSet<String>()
        var boundaryId = session.contextBoundaryMsgId

        fun setMessage(i: Int, updated: Message) {
            val ns = messageUtf8Size(updated)
            current += ns - sizes[i]
            sizes[i] = ns
            msgs[i] = updated
        }

        // Stage 1: prune oldest inactive branches (size delta applied per changed message only)
        var prunedBranches = 0
        while (current > pruneThreshold && prunedBranches < MAX_BRANCH_PRUNE_STEPS) {
            val (pruned, didPrune) = ConversationBranchHelper.pruneOldestInactiveBranch(msgs.toList())
            if (!didPrune) break
            if (pruned.size == msgs.size) {
                for (i in pruned.indices) {
                    if (pruned[i] !== msgs[i]) setMessage(i, pruned[i])
                }
            } else {
                val oldSum = sizes.sum()
                msgs.clear(); msgs.addAll(pruned)
                sizes.clear(); pruned.forEach { sizes.add(messageUtf8Size(it)) }
                current += sizes.sum() - oldSum
            }
            prunedBranches++
        }
        if (prunedBranches > 0) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 体积接近上限，已自动裁剪 $prunedBranches 条较早历史分支")
        }

        // Stage 2: prune oldest Message.versions snapshots (active content stays on Message)
        if (current > limitBytes) {
            var prunedVersions = 0
            for (i in msgs.indices) {
                if (current <= limitBytes) break
                val m = msgs[i]
                if (m.versions.isNotEmpty()) {
                    setMessage(i, m.copy(versions = emptyList(), activeVersionIndex = 0))
                    prunedVersions++
                }
            }
            if (prunedVersions > 0) {
                DebugLog.w("SessionRepo", "会话 ${session.id} 超出落盘上限，已清理 $prunedVersions 条历史版本快照")
            }
        }

        // Stage 3 / 3b / 4: truncate bulky fields outside protected tail, then tighten, then everywhere
        val truncationPlan = listOf(
            Triple(PROTECTED_TAIL_MESSAGES, BULKY_TOOL_RESULT_CHARS, BULKY_THINKING_CHARS),
            Triple(PROTECTED_TAIL_MESSAGES, TIGHT_TOOL_RESULT_CHARS, TIGHT_THINKING_CHARS),
            Triple(0, TIGHT_TOOL_RESULT_CHARS, TIGHT_THINKING_CHARS),
        )
        var truncatedCount = 0
        for ((protectTail, toolCap, thinkCap) in truncationPlan) {
            if (current <= limitBytes) break
            val endExclusive = (msgs.size - protectTail).coerceAtLeast(0)
            for (i in 0 until endExclusive) {
                if (current <= limitBytes) break
                val m = msgs[i]
                val truncated = truncateBulkyMessage(m, toolCap, thinkCap)
                if (truncated != m) {
                    setMessage(i, truncated)
                    truncatedCount++
                }
            }
        }
        if (truncatedCount > 0) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 超出落盘上限，已截断 $truncatedCount 条较早消息的大体积工具结果/思考文本")
        }

        // Stage 5: drop oldest unpinned messages (estimated), relocating the boundary
        fun dropOldestUntil(targetBytes: Long): Int {
            var dropped = 0
            while (current > targetBytes && msgs.size > 2) {
                val idx = msgs.indexOfFirst { !it.pinnedInContext }.takeIf { it >= 0 } ?: 0
                droppedIds.add(msgs[idx].id)
                current -= sizes[idx] + 1L
                msgs.removeAt(idx); sizes.removeAt(idx)
                dropped++
            }
            // 丢弃后不留孤儿 tool 消息作为队首
            while (dropped > 0 && msgs.size > 2 && msgs.first().role == "tool") {
                droppedIds.add(msgs.first().id)
                current -= sizes[0] + 1L
                msgs.removeAt(0); sizes.removeAt(0)
                dropped++
            }
            return dropped
        }

        var droppedTotal = dropOldestUntil(limitBytes)
        fun relocatedBoundary(): String? {
            val b = boundaryId ?: return null
            if (b !in droppedIds) return b
            val origIdx = session.messages.indexOfFirst { it.id == b }
            if (origIdx > 0) {
                for (i in origIdx - 1 downTo 0) {
                    val cand = session.messages[i]
                    if (cand.id !in droppedIds && cand.role != "system") return cand.id
                }
            }
            return msgs.firstOrNull()?.id
        }

        var working = session.copy(messages = msgs.toList(), contextBoundaryMsgId = relocatedBoundary())
        payloadBytes = encodeUtf8(working)

        // 估算漂移兜底复核（最多 3 次，各一次整会话编码）
        var verifyRounds = 0
        while (payloadBytes.size.toLong() > limitBytes && verifyRounds < 3 && msgs.size > 2) {
            current = payloadBytes.size.toLong()
            val extra = dropOldestUntil(limitBytes)
            if (extra == 0) break
            droppedTotal += extra
            working = session.copy(messages = msgs.toList(), contextBoundaryMsgId = relocatedBoundary())
            payloadBytes = encodeUtf8(working)
            verifyRounds++
        }
        if (droppedTotal > 0) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 极端超限，已丢弃最旧 $droppedTotal 条消息以保证可重新加载")
        }
        if (payloadBytes.size.toLong() > limitBytes) {
            DebugLog.w("SessionRepo", "会话 ${session.id} 经分级收敛后体积仍为 ${payloadBytes.size}B（上限 ${limitBytes}B）")
        }
        return working to payloadBytes
    }

    private fun encodeUtf8(session: ChatSession): ByteArray {
        fullEncodeCount.incrementAndGet()
        return json.encodeToString(ChatSession.serializer(), session).toByteArray(Charsets.UTF_8)
    }

    private fun messageUtf8Size(m: Message): Long =
        utf8Length(json.encodeToString(Message.serializer(), m))

    private fun truncateBulkyMessage(m: Message, toolCap: Int, thinkCap: Int): Message {
        val newToolResult = m.toolResult?.let { tr -> if (tr.length > toolCap) tr.take(toolCap) + TRUNCATED_SUFFIX else tr }
        val newLlmContent = m.llmContent?.let { lc -> if (lc.length > toolCap) lc.take(toolCap) + TRUNCATED_SUFFIX else lc }
        val newThinking = m.thinking?.let { th -> if (th.length > thinkCap) th.take(thinkCap) + TRUNCATED_SUFFIX else th }
        val newContent = if (m.role == "tool" && m.content.length > toolCap) m.content.take(toolCap) + TRUNCATED_SUFFIX else m.content
        if (newToolResult == m.toolResult && newLlmContent == m.llmContent && newThinking == m.thinking && newContent == m.content) {
            return m
        }
        return m.copy(toolResult = newToolResult, llmContent = newLlmContent, thinking = newThinking, content = newContent)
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

        /** 不分配字节数组地计算字符串 UTF-8 字节长度 */
        internal fun utf8Length(text: String): Long {
            var n = 0L
            var i = 0
            while (i < text.length) {
                val c = text[i]
                when {
                    c.code < 0x80 -> n += 1
                    c.code < 0x800 -> n += 2
                    Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1]) -> {
                        n += 4
                        i++
                    }
                    else -> n += 3
                }
                i++
            }
            return n
        }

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
