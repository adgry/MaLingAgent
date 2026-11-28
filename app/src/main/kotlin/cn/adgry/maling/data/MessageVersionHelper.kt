package cn.adgry.maling.data

/**
 * Wave 10 纯 JVM 消息回复版本管理助手（`< 1 / 3 >` 再生历史切换）：
 * - 重新生成或换模型重试时保留既有回复快照（最多保留 [MAX_VERSIONS] 个版本）；
 * - 切换或删除版本时同步镜像当前激活版本的 `content` / `thinking` / `model` / Token 与耗时统计至 [Message] 顶层字段，
 *   确保 `AgentEngine`、`ChatExportRenderer`、`UniversalSearchEngine`、`StatsScreen` 与 `TtsSpeaker` 零改动透明兼容；
 * - 旧数据（`versions.isEmpty()`）自然视为单版本，100% 向后兼容。
 */
object MessageVersionHelper {

    const val MAX_VERSIONS = 8

    /** 从 [Message] 顶层字段提取一份 [MessageVersion] 快照 */
    fun snapshotOf(msg: Message): MessageVersion = MessageVersion(
        content = msg.content,
        thinking = msg.thinking.orEmpty(),
        model = msg.model.orEmpty(),
        inputTokens = msg.inputTokens.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        outputTokens = msg.outputTokens.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        cachedTokens = msg.cachedTokens.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(),
        firstTokenMs = msg.firstTokenMs.coerceAtLeast(0L),
        totalMs = msg.totalMs.coerceAtLeast(0L),
        timestamp = if (msg.timestamp > 0L) msg.timestamp else System.currentTimeMillis(),
    )

    /**
     * 重新生成 / 换模型重试前，整理已有助手消息的历史版本基座：
     * - 若已有 `versions`，先将当前顶层字段同步回 `activeVersionIndex`（避免手动编辑丢失），再返回历史列表；
     * - 若尚无 `versions` 且存在正文或思考内容，返回单元素 `[snapshotOf(existingAssistant)]`；
     * - 若为空壳（无正文、无思考且无历史版本），返回 `emptyList()`；
     * - 预留 1 个新版本槽位：超过 `MAX_VERSIONS - 1` 时淘汰最旧版本。
     */
    fun prepareRegenerateBase(existingAssistant: Message): List<MessageVersion> {
        val base = when {
            existingAssistant.versions.isNotEmpty() -> syncActiveIntoVersions(existingAssistant)
            existingAssistant.content.isNotBlank() || !existingAssistant.thinking.isNullOrBlank() ->
                listOf(snapshotOf(existingAssistant))
            else -> emptyList()
        }
        val cap = (MAX_VERSIONS - 1).coerceAtLeast(1)
        return if (base.size > cap) base.takeLast(cap) else base
    }

    /**
     * 将新生成的助手回复附加到 [priorVersions] 末尾并激活最新版本：
     * - 若 [priorVersions] 为空，直接保持 `versions = emptyList(), activeVersionIndex = 0`（单版本消息不膨胀 JSON）；
     * - 若 [priorVersions] 非空，追加新版本快照并截断至最多 [MAX_VERSIONS] 条，同时将新版本字段镜像至 [Message] 顶层。
     */
    fun attachNewVersion(newMsg: Message, priorVersions: List<MessageVersion>): Message {
        if (priorVersions.isEmpty()) {
            return newMsg.copy(versions = emptyList(), activeVersionIndex = 0)
        }
        val freshSnap = snapshotOf(newMsg)
        val combined = (priorVersions + freshSnap).let { list ->
            if (list.size > MAX_VERSIONS) list.takeLast(MAX_VERSIONS) else list
        }
        return applyVersionAt(newMsg, combined, combined.lastIndex)
    }

    /**
     * 按偏移量 [delta]（如 `-1` / `+1`）切换激活版本，并镜像该版本内容与统计字段到 [Message] 顶层。
     * 切换前先回写当前版本顶层改动，防止用户手动编辑正文后切换版本时丢失编辑。
     */
    fun switchVersion(msg: Message, delta: Int): Message {
        if (msg.versions.size <= 1) return msg
        val synced = syncActiveIntoVersions(msg)
        val curIdx = msg.activeVersionIndex.coerceIn(0, synced.lastIndex)
        val nextIdx = (curIdx + delta).coerceIn(0, synced.lastIndex)
        if (nextIdx == curIdx && msg.activeVersionIndex == curIdx) return msg
        return applyVersionAt(msg, synced, nextIdx)
    }

    /**
     * 删除当前激活版本并切换到相邻版本：
     * - 若版本数 `<= 1`，不执行删除并原样返回；
     * - 若删除后仅剩 1 个版本，将其内容镜像到顶层并收起 `versions = emptyList(), activeVersionIndex = 0`。
     */
    fun deleteActiveVersion(msg: Message): Message {
        if (msg.versions.size <= 1) return msg
        val synced = syncActiveIntoVersions(msg)
        val curIdx = msg.activeVersionIndex.coerceIn(0, synced.lastIndex)
        val remaining = synced.filterIndexed { i, _ -> i != curIdx }
        if (remaining.isEmpty()) return msg
        val nextIdx = curIdx.coerceIn(0, remaining.lastIndex)
        return if (remaining.size == 1) {
            applyVersionAt(msg, remaining, 0).copy(versions = emptyList(), activeVersionIndex = 0)
        } else {
            applyVersionAt(msg, remaining, nextIdx)
        }
    }

    /** 返回消息的版本总数（无历史版本的传统消息恒返回 1） */
    fun versionCount(msg: Message): Int = if (msg.versions.isEmpty()) 1 else msg.versions.size

    private fun syncActiveIntoVersions(msg: Message): List<MessageVersion> {
        val list = msg.versions
        if (list.isEmpty()) return emptyList()
        val idx = msg.activeVersionIndex.coerceIn(0, list.lastIndex)
        val curSnap = snapshotOf(msg)
        if (list[idx] == curSnap) return list
        return list.toMutableList().also { it[idx] = curSnap }
    }

    private fun applyVersionAt(
        msg: Message,
        versions: List<MessageVersion>,
        targetIndex: Int,
    ): Message {
        val safeIdx = targetIndex.coerceIn(0, versions.lastIndex)
        val target = versions[safeIdx]
        return msg.copy(
            content = target.content,
            thinking = target.thinking.ifBlank { null },
            thinkingSignature = null,
            toolCalls = emptyList(),
            model = target.model.ifBlank { msg.model },
            inputTokens = target.inputTokens.toLong().coerceAtLeast(0L),
            outputTokens = target.outputTokens.toLong().coerceAtLeast(0L),
            cachedTokens = target.cachedTokens.toLong().coerceAtLeast(0L),
            firstTokenMs = target.firstTokenMs.coerceAtLeast(0L),
            totalMs = target.totalMs.coerceAtLeast(0L),
            timestamp = if (target.timestamp > 0L) target.timestamp else msg.timestamp,
            versions = versions,
            activeVersionIndex = safeIdx,
        )
    }
}
