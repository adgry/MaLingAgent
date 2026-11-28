package cn.adgry.maling.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class UniversalSearchEngineTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun searchMatchesCjkAcrossMessagesMemoriesAndWorkspaceWithRankingAndExactJumpIds() = runBlocking {
        val ws = tmp.newFolder("ws")
        File(ws, "docs").mkdirs()
        File(ws, "docs/卓易通兼容指南.md").writeText("华为 Mate 80 与 HarmonyOS 7.0 卓易通前台服务适配细节。")
        File(ws, "notes.txt").writeText("今天完成了卓易通沙盒网络代理测试与性能调优。")

        val sessions = listOf(
            ChatSession(
                id = "sess-old",
                title = "日常记录",
                updatedAt = 1_000L,
                messages = listOf(
                    Message(id = "m-1", role = "user", content = "请帮我检查卓易通后台保活日志", timestamp = 1_000L),
                    Message(id = "m-2", role = "assistant", content = "已确认正常", thinking = "检查卓易通 dataSync 类型", timestamp = 1_100L),
                ),
            ),
            ChatSession(
                id = "sess-title-only",
                title = "卓易通专项排查",
                updatedAt = 2_000L,
                messages = listOf(
                    Message(id = "m-3", role = "user", content = "查看启动耗时", timestamp = 2_000L),
                ),
            ),
        )
        val memories = listOf(
            MemoryEntry(key = "device_mate80", content = "目标设备为华为 Mate 80（卓易通 Android 16）", sizeBytes = 64L, updatedAt = 3_000L),
            MemoryEntry(key = "unrelated", content = "只是一条普通备忘", sizeBytes = 24L, updatedAt = 4_000L),
        )

        val result = UniversalSearchEngine.search(
            query = "卓易通",
            sessions = sessions,
            memories = memories,
            workspaceRoot = ws,
            scope = SearchScope.ALL,
        )

        // 对话命中：m-1 正文、m-2 思考、sess-title-only 标题
        assertEquals(3, result.messageHits.size)
        assertTrue(result.messageHits.any { it.sessionId == "sess-old" && it.messageId == "m-1" && it.snippet.contains("卓易通") })
        assertTrue(result.messageHits.any { it.sessionId == "sess-old" && it.messageId == "m-2" && it.snippet.startsWith("[思考]") })
        assertTrue(result.messageHits.any { it.sessionId == "sess-title-only" && it.role == "session" })
        // 标题命中分值最高，排在最前
        assertEquals("sess-title-only", result.messageHits.first().sessionId)

        // 记忆命中
        assertEquals(1, result.memoryHits.size)
        assertEquals("device_mate80", result.memoryHits.single().key)
        assertTrue(result.memoryHits.single().snippet.contains("卓易通"))

        // 工作区文件命中：文件名+内容双命中的文件排在仅内容命中的文件之前
        assertEquals(2, result.fileHits.size)
        assertEquals("docs/卓易通兼容指南.md", result.fileHits[0].relativePath)
        assertFalse(result.fileHits[0].matchedByContent)
        assertEquals("notes.txt", result.fileHits[1].relativePath)
        assertTrue(result.fileHits[1].matchedByContent)
        assertTrue(result.fileHits[1].snippet.contains("卓易通"))
    }

    @Test
    fun extractSnippetCentersAroundMatchWithEllipsisAndPreservesSnakeCase() {
        val prefix = "前导文本".repeat(30)
        val suffix = "后续内容".repeat(30)
        val text = "$prefix\n关键指标 ctx_budget_analyzer_v2 已完成\n$suffix"

        val snippet = UniversalSearchEngine.extractSnippet(text, "ctx_budget_analyzer_v2", radiusChars = 16)
        assertTrue(snippet.startsWith("…"))
        assertTrue(snippet.endsWith("…"))
        assertTrue(snippet.contains("ctx_budget_analyzer_v2"))
        assertFalse(snippet.contains('\n'))
    }

    @Test
    fun workspaceSearchSkipsSymlinksBinaryFilesAndFilesOver256Kb() = runBlocking {
        val ws = tmp.newFolder("ws-guard")
        val outside = tmp.newFolder("outside")
        val secretOutside = File(outside, "escape.txt").apply { writeText("TOP_SECRET_NEEDLE") }

        // 1. 合法小文本文件（应命中内容）
        File(ws, "valid.kt").writeText("val marker = \"TOP_SECRET_NEEDLE\"")

        // 2. 超过 256KB 的大文本文件（内容不 grep，避免卡顿/OOM）
        val hugeText = File(ws, "huge.log")
        hugeText.writeText("x".repeat(260 * 1024) + "TOP_SECRET_NEEDLE")
        assertTrue(hugeText.length() > UniversalSearchEngine.MAX_CONTENT_GREP_BYTES)

        // 3. 含 NUL 字节的伪装二进制文件（即使无二进制扩展名，内容也不 grep）
        val binaryFile = File(ws, "blob.dat")
        binaryFile.writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0x00) + "TOP_SECRET_NEEDLE".toByteArray())

        // 4. 明确二进制扩展名（.png）
        File(ws, "fake.png").writeText("TOP_SECRET_NEEDLE")

        // 5. 指向工作区外部文件的符号链接（严禁跟随）
        val symlinkPath = File(ws, "link_escape.txt").toPath()
        val symlinkCreated = runCatching {
            Files.createSymbolicLink(symlinkPath, secretOutside.toPath())
            true
        }.getOrDefault(false)

        val res = UniversalSearchEngine.search(
            query = "TOP_SECRET_NEEDLE",
            sessions = emptyList(),
            memories = emptyList(),
            workspaceRoot = ws,
            scope = SearchScope.WORKSPACE,
            includeFileContent = true,
        )

        assertEquals(listOf("valid.kt"), res.fileHits.map { it.relativePath })
        if (symlinkCreated) {
            assertFalse(res.fileHits.any { it.relativePath.contains("link_escape") })
        }

        // 大文件与二进制文件按文件名仍可正常检索，但 readUtf8TextIfNotBinary 明确返回 null
        assertNull(UniversalSearchEngine.readUtf8TextIfNotBinary(hugeText))
        assertNull(UniversalSearchEngine.readUtf8TextIfNotBinary(binaryFile))
        val byName = UniversalSearchEngine.search(
            query = "huge.log",
            sessions = emptyList(),
            memories = emptyList(),
            workspaceRoot = ws,
            scope = SearchScope.WORKSPACE,
        )
        assertEquals(listOf("huge.log"), byName.fileHits.map { it.relativePath })
        assertFalse(byName.fileHits.single().matchedByContent)
    }

    @Test
    fun searchHonorsScopeCapsAndBlankQueryAndCancellation() = runBlocking {
        // 空白查询安全返回空结果
        val blank = UniversalSearchEngine.search(
            query = "   ",
            sessions = listOf(ChatSession(id = "s1", title = "hello")),
            memories = listOf(MemoryEntry("k", "hello", 5, 1)),
            workspaceRoot = null,
        )
        assertTrue(blank.isEmpty)

        // 命中上限截断验证
        val manyMsgs = (1..50).map { i ->
            Message(id = "m-$i", role = "user", content = "keyword item $i", timestamp = i.toLong())
        }
        val capped = UniversalSearchEngine.search(
            query = "keyword",
            sessions = listOf(ChatSession(id = "s-many", messages = manyMsgs)),
            memories = (1..30).map { i -> MemoryEntry("mem_$i", "keyword body $i", 20, i.toLong()) },
            workspaceRoot = null,
            scope = SearchScope.ALL,
            maxMessageHits = 10,
            maxMemoryHits = 5,
        )
        assertEquals(10, capped.messageHits.size)
        assertEquals(5, capped.memoryHits.size)
        // 同分按最新时间倒序
        assertEquals("m-50", capped.messageHits.first().messageId)
        assertEquals("mem_30", capped.memoryHits.first().key)

        // Scope 过滤：仅搜记忆时不返回对话命中
        val memOnly = UniversalSearchEngine.search(
            query = "keyword",
            sessions = listOf(ChatSession(id = "s-many", messages = manyMsgs)),
            memories = listOf(MemoryEntry("mem_1", "keyword", 7, 1L)),
            workspaceRoot = null,
            scope = SearchScope.MEMORIES,
        )
        assertTrue(memOnly.messageHits.isEmpty())
        assertEquals(1, memOnly.memoryHits.size)

        // 已取消协程立即抛 CancellationException
        var cancelledThrown = false
        try {
            runBlocking {
                cancel("abort search")
                UniversalSearchEngine.search(
                    query = "keyword",
                    sessions = listOf(ChatSession(id = "s-many", messages = manyMsgs)),
                    memories = emptyList(),
                    workspaceRoot = null,
                )
            }
        } catch (_: CancellationException) {
            cancelledThrown = true
        }
        assertTrue("Expected CancellationException on cancelled scope", cancelledThrown)
    }
}
