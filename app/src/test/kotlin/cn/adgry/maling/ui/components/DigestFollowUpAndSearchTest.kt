package cn.adgry.maling.ui.components

import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.SearchScope
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.data.UniversalSearchEngine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DigestFollowUpAndSearchTest {

    private fun makeTurn(
        prose: String = "已完成处理。",
        steps: List<ProcessStep> = emptyList(),
    ): ChatRenderItem.AssistantTurn {
        val anchor = Message(
            id = "a_anchor",
            role = "assistant",
            content = prose,
        )
        return ChatRenderItem.AssistantTurn(
            leadMessageId = anchor.id,
            anchorMessage = anchor,
            processSteps = steps,
            allMessageIds = setOf(anchor.id),
            allToolCalls = steps.filterIsInstance<ProcessStep.ToolStep>().map { it.call },
            totalThinkingMs = 0L,
            totalToolCount = steps.count { it is ProcessStep.ToolStep },
            hasFinalProse = prose.isNotBlank(),
            showBoundaryAfter = false,
        )
    }

    private fun toolStep(
        id: String,
        name: String,
        argsJson: String,
        resultContent: String = "OK",
        toolResult: String? = null,
        timestamp: Long = 1000L,
        isRunning: Boolean = false,
        isError: Boolean = false,
        isAborted: Boolean = false,
    ): ProcessStep.ToolStep = ProcessStep.ToolStep(
        call = ToolCall(id = id, name = name, argsJson = argsJson),
        resultMsg = Message(
            id = "t_$id",
            role = "tool",
            content = resultContent,
            toolCallId = id,
            toolResult = toolResult,
            toolStatus = if (isError) ToolStatus.ERROR else ToolStatus.DONE,
            timestamp = timestamp,
        ),
        verbActive = "执行",
        verbDone = "已执行",
        targetSummary = "",
        isRunning = isRunning,
        isError = isError,
        isAborted = isAborted,
    )

    @Test
    fun buildTurnFileDigest_aggregatesMultiEditsLinksEarliestCheckpointAndSkipsErrors() {
        val step1 = toolStep(
            id = "c1",
            name = "fs_write",
            argsJson = """{"path":"/root/workspace/src/App.kt","content":"line1\nline2\nline3"}""",
            resultContent = "已写入 (+3 / -0)",
            timestamp = 2000L,
        )
        val step2 = toolStep(
            id = "c2",
            name = "fs_edit",
            argsJson = """{"path":"src/App.kt","old_text":"line2","new_text":"line2_updated\nline2b"}""",
            resultContent = "已替换 (+2 / -1)",
            timestamp = 3000L,
        )
        val step3 = toolStep(
            id = "c3",
            name = "fs_delete",
            argsJson = """{"path":"old/legacy.txt"}""",
            resultContent = "已删除",
            timestamp = 3500L,
        )
        val failedStep = toolStep(
            id = "c4",
            name = "fs_write",
            argsJson = """{"path":"broken.kt","content":"bad"}""",
            isError = true,
            timestamp = 3600L,
        )
        val abortedStep = toolStep(
            id = "c5",
            name = "fs_edit",
            argsJson = """{"path":"aborted.kt","old_text":"a","new_text":"b"}""",
            isAborted = true,
            timestamp = 3700L,
        )
        val readStep = toolStep(
            id = "c6",
            name = "fs_read",
            argsJson = """{"path":"README.md"}""",
            timestamp = 3800L,
        )

        val checkpoints = listOf(
            // Newest-first order as returned by FileCheckpointRepo.list()
            FileCheckpoint(
                id = "cp_app_2",
                relPath = "src/App.kt",
                toolName = "fs_edit",
                existedBefore = true,
                sizeBefore = 18L,
                timestamp = 2900L,
            ),
            FileCheckpoint(
                id = "cp_app_1",
                relPath = "src/App.kt",
                toolName = "fs_write",
                existedBefore = false,
                sizeBefore = 0L,
                timestamp = 1900L,
            ),
            FileCheckpoint(
                id = "cp_legacy",
                relPath = "old/legacy.txt",
                toolName = "fs_delete",
                existedBefore = true,
                sizeBefore = 42L,
                timestamp = 3400L,
            ),
        )

        val turn = makeTurn(steps = listOf(step1, step2, step3, failedStep, abortedStep, readStep))
        val digest = buildTurnFileDigest(turn, checkpoints)

        assertEquals(2, digest.files.size)
        assertEquals(5, digest.totalAdded)
        assertEquals(1, digest.totalRemoved)

        val appChange = digest.files[0]
        assertEquals("src/App.kt", appChange.relativePath)
        assertEquals("新建", appChange.op)
        assertEquals(5, appChange.addedLines)
        assertEquals(1, appChange.removedLines)
        assertEquals("cp_app_1", appChange.checkpointId)

        val delChange = digest.files[1]
        assertEquals("old/legacy.txt", delChange.relativePath)
        assertEquals("删除", delChange.op)
        assertEquals("cp_legacy", delChange.checkpointId)
    }

    @Test
    fun buildTurnFileDigest_prefersToolResultForLineCounts() {
        val step = toolStep(
            id = "c_tr",
            name = "fs_edit",
            argsJson = """{"path":"src/Main.kt","old_text":"x","new_text":"y"}""",
            resultContent = "",
            toolResult = "OK（工作区: src/Main.kt，+5 / -2 行）",
            timestamp = 10_000L,
        )
        val digest = buildTurnFileDigest(makeTurn(steps = listOf(step)))
        assertEquals(1, digest.files.size)
        assertEquals(5, digest.files.first().addedLines)
        assertEquals(2, digest.files.first().removedLines)
        assertEquals(5, digest.totalAdded)
        assertEquals(2, digest.totalRemoved)
    }

    @Test
    fun buildTurnFileDigest_enforcesStrictInTurnCheckpointBoundsAndMutatingTools() {
        val editStep = toolStep(
            id = "c_turn2",
            name = "fs_edit",
            argsJson = """{"path":"src/App.kt","old_text":"a","new_text":"b"}""",
            toolResult = "OK (+1 / -1)",
            timestamp = 20_000L,
        )
        val patchStep = toolStep(
            id = "c_patch",
            name = "fs_patch",
            argsJson = """{"path":"src/Patched.kt","old_text":"a","new_text":"b"}""",
            toolResult = "OK (+1 / -1)",
            timestamp = 20_500L,
        )
        val turn = makeTurn(steps = listOf(editStep, patchStep))

        val otherTurnCheckpoints = listOf(
            FileCheckpoint(
                id = "cp_turn1_old",
                relPath = "src/App.kt",
                toolName = "fs_edit",
                existedBefore = true,
                sizeBefore = 10L,
                timestamp = 5_000L,
            ),
            FileCheckpoint(
                id = "cp_turn3_future",
                relPath = "src/App.kt",
                toolName = "fs_edit",
                existedBefore = true,
                sizeBefore = 12L,
                timestamp = 40_000L,
            ),
            FileCheckpoint(
                id = "cp_patch_in_window",
                relPath = "src/Patched.kt",
                toolName = "fs_write",
                existedBefore = true,
                sizeBefore = 12L,
                timestamp = 19_500L,
            ),
        )
        val isolatedDigest = buildTurnFileDigest(turn, otherTurnCheckpoints)
        assertEquals(2, isolatedDigest.files.size)
        // Must never link checkpoints from Turn 1 or Turn 3, and must not link for fs_patch (non-checkpointed)
        assertEquals(null, isolatedDigest.files[0].checkpointId)
        assertEquals(null, isolatedDigest.files[1].checkpointId)

        val withInTurnCheckpoint = otherTurnCheckpoints + FileCheckpoint(
            id = "cp_turn2_exact",
            relPath = "src/App.kt",
            toolName = "fs_edit",
            existedBefore = true,
            sizeBefore = 11L,
            timestamp = 19_500L,
        )
        val matchedDigest = buildTurnFileDigest(turn, withInTurnCheckpoint)
        assertEquals("cp_turn2_exact", matchedDigest.files[0].checkpointId)
        assertEquals(null, matchedDigest.files[1].checkpointId)
    }

    @Test
    fun followUpSuggestionEngine_coversAllFiveHeuristics() {
        val fileSuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("已更新代码"),
            hasFileChanges = true,
            hasWebSources = false,
        )
        assertEquals(3, fileSuggestions.size)
        assertTrue(fileSuggestions.any { it.contains("单元测试") })

        val codeSuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("示例：\n```kotlin\nfun hi() = 1\n```"),
            hasFileChanges = false,
            hasWebSources = false,
        )
        assertEquals(3, codeSuggestions.size)
        assertTrue(codeSuggestions.any { it.contains("实现逻辑") })

        val tableSuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("| 方案 | 耗时 |\n| --- | --- |\n| A | 10ms |"),
            hasFileChanges = false,
            hasWebSources = false,
        )
        assertEquals(3, tableSuggestions.size)
        assertTrue(tableSuggestions.any { it.contains("表格") })

        val webSuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("根据最新资料整理如下。"),
            hasFileChanges = false,
            hasWebSources = true,
        )
        assertEquals(3, webSuggestions.size)
        assertTrue(webSuggestions.any { it.contains("来源") })

        val generalSuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("这是一个常规的文字解答。"),
            hasFileChanges = false,
            hasWebSources = false,
        )
        assertEquals(3, generalSuggestions.size)
        assertTrue(generalSuggestions.any { it.contains("示例") })

        val emptySuggestions = FollowUpSuggestionEngine.suggest(
            turn = makeTurn("   "),
            hasFileChanges = false,
            hasWebSources = false,
        )
        assertTrue(emptySuggestions.isEmpty())
    }

    @Test
    fun universalSearchEngine_filtersByProjectFolderAndBookmarks() = runBlocking {
        val sessions = listOf(
            ChatSession(
                id = "s_backend",
                title = "Backend API",
                folder = "Backend",
                messages = listOf(
                    Message(id = "m_b1", role = "user", content = "kotlin coroutine retry", timestamp = 100L),
                    Message(id = "m_b2", role = "assistant", content = "kotlin coroutine backoff guide", timestamp = 200L),
                ),
            ),
            ChatSession(
                id = "s_mobile",
                title = "Mobile UI",
                folder = "Mobile",
                messages = listOf(
                    Message(id = "m_m1", role = "assistant", content = "kotlin compose search bar", timestamp = 300L),
                ),
            ),
        )
        val memories = listOf(
            MemoryEntry(key = "kotlin_notes", content = "kotlin style preference", sizeBytes = 23L, updatedAt = 400L),
        )

        val folderResult = UniversalSearchEngine.search(
            query = "kotlin",
            sessions = sessions,
            memories = memories,
            workspaceRoot = null,
            scope = SearchScope.ALL,
            projectFolder = "backend",
        )
        assertEquals(2, folderResult.messageHits.size)
        assertTrue(folderResult.messageHits.all { it.sessionId == "s_backend" })
        assertEquals(1, folderResult.memoryHits.size)

        val bookmarkResult = UniversalSearchEngine.search(
            query = "kotlin",
            sessions = sessions,
            memories = memories,
            workspaceRoot = null,
            scope = SearchScope.ALL,
            bookmarkedMsgIds = setOf("m_b2"),
        )
        assertEquals(1, bookmarkResult.messageHits.size)
        assertEquals("m_b2", bookmarkResult.messageHits.first().messageId)
        assertTrue(bookmarkResult.memoryHits.isEmpty())
        assertTrue(bookmarkResult.fileHits.isEmpty())

        val combinedResult = UniversalSearchEngine.search(
            query = "kotlin",
            sessions = sessions,
            memories = memories,
            workspaceRoot = null,
            scope = SearchScope.ALL,
            projectFolder = "Mobile",
            bookmarkedMsgIds = setOf("m_b2"),
        )
        assertTrue(combinedResult.messageHits.isEmpty())
    }
}
