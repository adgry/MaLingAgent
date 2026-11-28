package cn.adgry.maling.agent

import cn.adgry.maling.data.ConversationBranch
import cn.adgry.maling.data.Message

/**
 * W22 (#329 #1) 纯 JVM 非破坏式用户提问分支引擎（Claude Mobile `< 1 / N >` 语义）：
 * - 编辑并重发某条用户消息时，将原提问与后续全部回复快照入 `branches[activeBranchIndex]`，再追加新分支；
 * - 切换分支时将当前实时后续对话写回切出分支，恢复目标分支提问与完整对话树（支持嵌套分支与 8 分支上限）；
 * - 当前激活分支的 `tailMessages` 保持为空（实时尾部存储在 `session.messages`），零冗余序列化。
 */
object ConversationBranchHelper {

    const val DEFAULT_MAX_BRANCHES = 8

    data class BranchEditResult(
        val messages: List<Message>,
        val editedMessage: Message,
        val contextBoundaryMsgId: String?,
    )

    data class BranchSwitchResult(
        val messages: List<Message>,
        val contextBoundaryMsgId: String?,
        val activeIndex: Int,
        val totalCount: Int,
    )

    fun createBranchOnEdit(
        messages: List<Message>,
        targetMsgId: String,
        newContent: String,
        currentBoundaryMsgId: String? = null,
        nowMs: Long = System.currentTimeMillis(),
        maxBranches: Int = DEFAULT_MAX_BRANCHES,
    ): BranchEditResult? {
        val cleanNew = newContent.trim()
        if (cleanNew.isEmpty()) return null
        val idx = messages.indexOfFirst { it.id == targetMsgId && it.role == "user" }
        if (idx < 0) return null

        val target = messages[idx]
        val currentTail = if (idx + 1 < messages.size) {
            messages.subList(idx + 1, messages.size).toList()
        } else {
            emptyList()
        }

        val updatedBranches = if (target.branches.isEmpty()) {
            mutableListOf(
                ConversationBranch(
                    userContent = target.content,
                    llmContent = target.llmContent,
                    imagePaths = target.imagePaths,
                    timestamp = target.timestamp,
                    tailMessages = currentTail,
                    contextBoundaryMsgId = currentBoundaryMsgId,
                ),
            )
        } else {
            val activeIdx = target.activeBranchIndex.coerceIn(0, target.branches.lastIndex)
            target.branches.mapIndexed { i, b ->
                if (i == activeIdx) {
                    b.copy(
                        userContent = target.content,
                        llmContent = target.llmContent,
                        imagePaths = target.imagePaths,
                        timestamp = target.timestamp,
                        tailMessages = currentTail,
                        contextBoundaryMsgId = currentBoundaryMsgId,
                    )
                } else {
                    b
                }
            }.toMutableList()
        }

        // 追加新分支（当前激活分支的 tailMessages 为空，避免与 session.messages 重复序列化）
        updatedBranches.add(
            ConversationBranch(
                userContent = cleanNew,
                llmContent = null,
                imagePaths = emptyList(),
                timestamp = nowMs,
                tailMessages = emptyList(),
                contextBoundaryMsgId = null,
            ),
        )

        val safeMax = maxBranches.coerceAtLeast(2)
        while (updatedBranches.size > safeMax) {
            // 新建分支位于末尾，优先淘汰最早的非当前分支
            updatedBranches.removeAt(0)
        }

        val nextActiveIdx = updatedBranches.lastIndex
        val editedMsg = target.copy(
            content = cleanNew,
            llmContent = null,
            imagePaths = emptyList(),
            timestamp = nowMs,
            branches = updatedBranches.toList(),
            activeBranchIndex = nextActiveIdx,
        )
        val kept = messages.take(idx) + editedMsg
        val reconciledBoundary = currentBoundaryMsgId?.takeIf { bid -> kept.any { it.id == bid } }
        return BranchEditResult(
            messages = kept,
            editedMessage = editedMsg,
            contextBoundaryMsgId = reconciledBoundary,
        )
    }

    fun switchBranch(
        messages: List<Message>,
        targetMsgId: String,
        delta: Int,
        currentBoundaryMsgId: String? = null,
    ): BranchSwitchResult? {
        val idx = messages.indexOfFirst { it.id == targetMsgId && it.role == "user" }
        if (idx < 0) return null
        val target = messages[idx]
        if (target.branches.size <= 1) return null

        val curIdx = target.activeBranchIndex.coerceIn(0, target.branches.lastIndex)
        val nextIdx = (curIdx + delta).coerceIn(0, target.branches.lastIndex)
        if (nextIdx == curIdx) return null

        val currentTail = if (idx + 1 < messages.size) {
            messages.subList(idx + 1, messages.size).toList()
        } else {
            emptyList()
        }
        val chosen = target.branches[nextIdx]

        val nextBranches = target.branches.mapIndexed { i, b ->
            when (i) {
                curIdx -> b.copy(
                    userContent = target.content,
                    llmContent = target.llmContent,
                    imagePaths = target.imagePaths,
                    timestamp = target.timestamp,
                    tailMessages = currentTail,
                    contextBoundaryMsgId = currentBoundaryMsgId,
                )
                nextIdx -> b.copy(
                    tailMessages = emptyList(),
                    contextBoundaryMsgId = null,
                )
                else -> b
            }
        }

        val restoredMsg = target.copy(
            content = chosen.userContent,
            llmContent = chosen.llmContent,
            imagePaths = chosen.imagePaths,
            timestamp = chosen.timestamp,
            branches = nextBranches,
            activeBranchIndex = nextIdx,
        )
        val nextMessages = messages.take(idx) + restoredMsg + chosen.tailMessages
        val candidateBoundary = chosen.contextBoundaryMsgId ?: currentBoundaryMsgId
        val reconciledBoundary = candidateBoundary?.takeIf { bid -> nextMessages.any { it.id == bid } }
        return BranchSwitchResult(
            messages = nextMessages,
            contextBoundaryMsgId = reconciledBoundary,
            activeIndex = nextIdx,
            totalCount = nextBranches.size,
        )
    }

    /**
     * W23 (#351 P2 #5)：淘汰最早的一条非激活分支（永不触碰当前激活对话树），
     * 供 `SessionRepo.save` 在序列化体积接近 16 MB 上限时优雅收敛，防止重启后静默丢会话。
     */
    fun pruneOldestInactiveBranch(messages: List<Message>): Pair<List<Message>, Boolean> {
        var bestMsgIdx = -1
        var bestBranchIdx = -1
        var bestTimestamp = Long.MAX_VALUE
        for (mIdx in messages.indices) {
            val m = messages[mIdx]
            if (m.branches.size <= 1) continue
            val activeIdx = m.activeBranchIndex.coerceIn(0, m.branches.lastIndex)
            for (bIdx in m.branches.indices) {
                if (bIdx == activeIdx) continue
                val ts = m.branches[bIdx].timestamp
                if (bestMsgIdx < 0 || ts < bestTimestamp) {
                    bestMsgIdx = mIdx
                    bestBranchIdx = bIdx
                    bestTimestamp = ts
                }
            }
        }
        if (bestMsgIdx < 0) return messages to false

        val target = messages[bestMsgIdx]
        val activeIdx = target.activeBranchIndex.coerceIn(0, target.branches.lastIndex)
        val remaining = target.branches.filterIndexed { i, _ -> i != bestBranchIdx }
        val nextActiveIdx = if (bestBranchIdx < activeIdx) activeIdx - 1 else activeIdx
        val prunedMsg = if (remaining.size <= 1) {
            target.copy(branches = emptyList(), activeBranchIndex = 0)
        } else {
            target.copy(
                branches = remaining,
                activeBranchIndex = nextActiveIdx.coerceIn(0, remaining.lastIndex),
            )
        }
        val nextMessages = messages.mapIndexed { i, m -> if (i == bestMsgIdx) prunedMsg else m }
        return nextMessages to true
    }
}
