package cn.adgry.maling.data

import cn.adgry.maling.ui.components.formatBudgetInput
import cn.adgry.maling.util.CostBudgetEvaluator
import cn.adgry.maling.util.CostBudgetLevel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Calendar
import java.util.TimeZone
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BookmarkAndBudgetTest {

    @Test
    fun bookmarkRepoToggleMetaRemoveReplaceExportAndGuardsWorkCleanly() {
        val dir = Files.createTempDirectory("maling_bookmark_repo").toFile()
        try {
            val file = File(dir, BookmarkRepo.FILE_NAME)
            val repo = BookmarkRepo(file)

            assertTrue(repo.loadAll().isEmpty())
            assertFalse(repo.isBookmarked("s1", "m1"))

            // Toggle ON
            val (added1, list1) = repo.toggle(
                sessionId = "s1",
                sessionTitle = "架构复盘",
                messageId = "m1",
                role = "assistant",
                model = "gpt-5",
                content = "关键结论：采用原子写盘与增量索引。",
                nowMs = 1_000L,
            )
            assertTrue(added1)
            assertEquals(1, list1.size)
            assertTrue(repo.isBookmarked("s1", "m1"))

            val (added2, list2) = repo.toggle(
                sessionId = "s2",
                sessionTitle = "性能排查",
                messageId = "m2",
                role = "assistant",
                model = "claude-sonnet-4",
                content = "缓存命中率提升至 86%。",
                nowMs = 2_000L,
            )
            assertTrue(added2)
            assertEquals(2, list2.size)
            assertEquals("m2", list2.first().messageId)

            // Update note & tags (normalizes case-insensitive duplicates and trims)
            val bm2Id = list2.first().id
            val afterMeta = repo.updateMeta(
                id = bm2Id,
                note = "  季度汇报引用  ",
                tags = listOf("#性能", "Kotlin", "kotlin", "  ", "缓存"),
            )
            val updatedBm2 = afterMeta.first { it.id == bm2Id }
            assertEquals("季度汇报引用", updatedBm2.note)
            assertEquals(listOf("性能", "Kotlin", "缓存"), updatedBm2.tags)

            // Persistence across fresh repo instance
            val reloaded = BookmarkRepo(file)
            assertEquals(2, reloaded.loadAll().size)
            assertEquals("季度汇报引用", reloaded.loadAll().first { it.id == bm2Id }.note)

            // Markdown export contains title, model, tags, note, and content
            val md = reloaded.exportMarkdown(reloaded.loadAll(), nowMs = 1_770_000_000_000L)
            assertTrue(md.contains("# 码灵助手消息收藏夹"))
            assertTrue(md.contains("性能排查"))
            assertTrue(md.contains("claude-sonnet-4"))
            assertTrue(md.contains("#性能"))
            assertTrue(md.contains("> 季度汇报引用"))
            assertTrue(md.contains("缓存命中率提升至 86%。"))

            // Toggle OFF removes existing (sessionId, messageId)
            val (addedAgain, afterToggleOff) = reloaded.toggle(
                sessionId = "s1",
                sessionTitle = "架构复盘",
                messageId = "m1",
                content = "ignored",
            )
            assertFalse(addedAgain)
            assertEquals(1, afterToggleOff.size)
            assertFalse(reloaded.isBookmarked("s1", "m1"))

            // Remove by ID
            val afterRemove = reloaded.remove(bm2Id)
            assertTrue(afterRemove.isEmpty())

            // replaceAll deduplicates by (sessionId, messageId) and caps at MAX_BOOKMARKS (500)
            val bulk = (1..520).map { i ->
                MessageBookmark(
                    id = "id_$i",
                    sessionId = "sess_$i",
                    sessionTitle = "会话 $i",
                    messageId = "msg_$i",
                    content = "内容 $i",
                    createdAt = i.toLong(),
                )
            } + MessageBookmark(
                id = "dup_id",
                sessionId = "sess_520",
                sessionTitle = "重复",
                messageId = "msg_520",
                content = "duplicate",
                createdAt = 999L,
            )
            val replaced = reloaded.replaceAll(bulk)
            assertEquals(BookmarkRepo.MAX_BOOKMARKS, replaced.size)
            assertEquals("sess_520", replaced.first().sessionId)

            // Corrupted JSON falls back cleanly
            file.writeText("{invalid-bookmarks-json", Charsets.UTF_8)
            assertTrue(reloaded.loadAll().isEmpty())

            // Oversized (> 8 MB) file falls back cleanly without OOM
            val oversized = ByteArray((BookmarkRepo.MAX_FILE_BYTES + 1024L).toInt()) { ' '.code.toByte() }
            file.writeBytes(oversized)
            assertTrue(reloaded.loadAll().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun backupManagerRoundTripsBookmarksInEncryptedZipAndRejectsCorruptOrOversized() = runBlocking {
        val srcFilesDir = Files.createTempDirectory("maling_bm_bak_src").toFile()
        val dstFilesDir = Files.createTempDirectory("maling_bm_bak_dst").toFile()
        try {
            val srcRepo = BookmarkRepo(File(srcFilesDir, BookmarkRepo.FILE_NAME))
            val (_, list) = srcRepo.toggle(
                sessionId = "s-bak",
                sessionTitle = "加密备份会话",
                messageId = "m-bak",
                model = "deepseek-v4",
                content = "请确保收藏夹随 AES-256-GCM 备份完整迁徙。",
                nowMs = 1_770_000_000_000L,
            )
            srcRepo.updateMeta(list.single().id, note = "核心结论", tags = listOf("安全", "备份"))

            val settings = AppSettings(dailyBudgetUsd = 5.0, monthlyBudgetUsd = 50.0)
            val archive = BackupManager.createBackup(
                filesDir = srcFilesDir,
                settings = settings,
                password = "bookmark-bak-password-2026",
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(BackupManager.isEncrypted(archive.bytes))

            var restoredSettings: AppSettings? = null
            val restored = BackupManager.restoreBackup(
                filesDir = dstFilesDir,
                archiveBytes = archive.bytes,
                password = "bookmark-bak-password-2026",
                onRestoreSettings = { restoredSettings = it },
            ).getOrThrow()
            assertTrue(restored.encrypted)
            assertEquals(5.0, restoredSettings?.dailyBudgetUsd ?: -1.0, 1e-6)
            assertEquals(50.0, restoredSettings?.monthlyBudgetUsd ?: -1.0, 1e-6)

            val dstRepo = BookmarkRepo(File(dstFilesDir, BookmarkRepo.FILE_NAME))
            val loaded = dstRepo.loadAll()
            assertEquals(1, loaded.size)
            assertEquals("s-bak", loaded.single().sessionId)
            assertEquals("核心结论", loaded.single().note)
            assertEquals(listOf("安全", "备份"), loaded.single().tags)

            // Corrupted bookmarks.json must abort BEFORE mutating live bookmarks.json
            val corruptZip = buildZip(BookmarkRepo.FILE_NAME to "{bad-json".toByteArray(Charsets.UTF_8))
            val corruptRes = BackupManager.restoreBackup(filesDir = dstFilesDir, archiveBytes = corruptZip)
            assertTrue(corruptRes.isFailure)
            assertEquals(1, dstRepo.loadAll().size)

            // Oversized (> 8 MB) bookmarks.json must be rejected with SecurityException
            val hugeBytes = ByteArray((BackupManager.MAX_BOOKMARKS_JSON_BYTES + 2048L).toInt()) { 'x'.code.toByte() }
            val hugeZip = buildZip(BookmarkRepo.FILE_NAME to hugeBytes)
            val hugeRes = BackupManager.restoreBackup(filesDir = dstFilesDir, archiveBytes = hugeZip)
            assertTrue(hugeRes.isFailure)
            assertTrue(hugeRes.exceptionOrNull() is SecurityException)
            assertEquals(1, dstRepo.loadAll().size)
        } finally {
            srcFilesDir.deleteRecursively()
            dstFilesDir.deleteRecursively()
        }
    }

    @Test
    fun costBudgetEvaluatorHandlesCalendarCutoffsLevelsAndInputValidation() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        // Fixed moment: 2026-11-15 14:30:00 Asia/Shanghai
        val nowMs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 15, 14, 30, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val todayMsgTs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 15, 9, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val earlierThisMonthTs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 2, 18, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val prevMonthTs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.OCTOBER, 31, 23, 59, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // gpt-5 default rate: $1.25 / 1M fresh input, $10.00 / 1M output
        // Today: 100_000 output tokens -> $1.00
        // Earlier this month: 300_000 output tokens -> $3.00 (monthly total = $4.00)
        // Previous month: 1_000_000 output tokens -> $10.00 (MUST NOT count toward current month!)
        val sessions = listOf(
            ChatSession(
                id = "s-cost",
                modelId = "gpt-5",
                updatedAt = todayMsgTs,
                messages = listOf(
                    Message(id = "m-today", role = "assistant", outputTokens = 100_000L, timestamp = todayMsgTs),
                    Message(id = "m-month", role = "assistant", model = "gpt-5", outputTokens = 300_000L, timestamp = earlierThisMonthTs),
                    Message(id = "m-prev", role = "assistant", model = "gpt-5", outputTokens = 1_000_000L, timestamp = prevMonthTs),
                ),
            ),
        )

        // OFF when both limits are 0
        val off = CostBudgetEvaluator.evaluateWithTimeZone(sessions, 0.0, 0.0, nowMs, tz)
        assertEquals(CostBudgetLevel.OFF, off.level)
        assertEquals(1.0, off.dailySpentUsd, 1e-4)
        assertEquals(4.0, off.monthlySpentUsd, 1e-4)
        assertEquals(0f, off.dailyRatio, 1e-6f)

        // OK (< 80% on both)
        val ok = CostBudgetEvaluator.evaluateWithTimeZone(sessions, 5.0, 20.0, nowMs, tz)
        assertEquals(CostBudgetLevel.OK, ok.level)
        assertEquals(0.20f, ok.dailyRatio, 1e-3f)
        assertEquals(0.20f, ok.monthlyRatio, 1e-3f)

        // WARNING_80 (monthly = 4 / 5 = 80%)
        val warn = CostBudgetEvaluator.evaluateWithTimeZone(sessions, 5.0, 5.0, nowMs, tz)
        assertEquals(CostBudgetLevel.WARNING_80, warn.level)
        assertTrue(warn.summaryText.contains("80%"))

        // EXCEEDED (daily = 1.0 / 0.80 >= 100%)
        val exceeded = CostBudgetEvaluator.evaluateWithTimeZone(sessions, 0.80, 50.0, nowMs, tz)
        assertEquals(CostBudgetLevel.EXCEEDED, exceeded.level)
        assertTrue(exceeded.dailyRatio >= 1.24f)
        assertTrue(exceeded.summaryText.contains("超额"))

        // Public default-TZ evaluate() smoke check + NaN/negative limit safety
        val safeNan = CostBudgetEvaluator.evaluate(sessions, Double.NaN, -5.0, nowMs)
        assertEquals(CostBudgetLevel.OFF, safeNan.level)

        // Budget input sanitizer
        assertEquals(0.0, CostBudgetEvaluator.sanitizeBudgetUsd("")!!, 1e-9)
        assertEquals(0.0, CostBudgetEvaluator.sanitizeBudgetUsd("0")!!, 1e-9)
        assertEquals(12.5, CostBudgetEvaluator.sanitizeBudgetUsd(" $12.50 ")!!, 1e-9)
        assertNull(CostBudgetEvaluator.sanitizeBudgetUsd("-1"))
        assertNull(CostBudgetEvaluator.sanitizeBudgetUsd("NaN"))
        assertNull(CostBudgetEvaluator.sanitizeBudgetUsd("Infinity"))
        assertNull(CostBudgetEvaluator.sanitizeBudgetUsd("abc"))
        assertEquals("2026-11-15", CostBudgetEvaluator.localDateKey(nowMs, tz))
    }

    @Test
    fun bookmarkRepoBinarySearchByteTrimMatchesDiskAndExportClosesUnclosedFences() {
        val dir = Files.createTempDirectory("maling_bm_trim_fence").toFile()
        try {
            val file = File(dir, BookmarkRepo.FILE_NAME)
            // Small byte cap (1800 bytes) to exercise O(log N) binary-search trim cleanly
            val repo = BookmarkRepo(file, maxFileBytes = 1_800L)

            val initial = (1..20).map { i ->
                MessageBookmark(
                    id = "bm_$i",
                    sessionId = "s_$i",
                    sessionTitle = "会话 $i",
                    messageId = "m_$i",
                    content = "内容_$i " + "A".repeat(120),
                    createdAt = i.toLong() * 100L,
                )
            }
            val replaced = repo.replaceAll(initial)
            val fromDisk = repo.loadAll()
            assertTrue("Trimmed list must be strictly smaller than 20", replaced.size in 1 until 20)
            assertEquals("Returned list must match disk exactly (no ghost items)", fromDisk, replaced)
            assertEquals("Newest bookmark must be retained first", "bm_20", replaced.first().id)
            assertTrue("Persisted file must obey byte cap", file.length() <= 1_800L)

            // toggle ON another newest item must also return exact persisted list matching disk
            val (added, afterToggle) = repo.toggle(
                sessionId = "s_new",
                sessionTitle = "最新",
                messageId = "m_new",
                content = "NEW " + "B".repeat(120),
                nowMs = 99_999L,
            )
            assertTrue(added)
            assertEquals(repo.loadAll(), afterToggle)
            assertEquals("m_new", afterToggle.first().messageId)
            assertTrue(file.length() <= 1_800L)

            // exportMarkdown closes unclosed backtick & tilde fences and strips backticks from model
            val tricky = listOf(
                MessageBookmark(
                    id = "bm_fence_1",
                    sessionId = "s1",
                    sessionTitle = "截断代码块",
                    messageId = "m1",
                    model = "custom`model`v1",
                    content = "说明如下：\n```kotlin\nfun main() { println(1) }",
                    createdAt = 2_000L,
                ),
                MessageBookmark(
                    id = "bm_fence_2",
                    sessionId = "s2",
                    sessionTitle = "波浪线围栏",
                    messageId = "m2",
                    model = "gpt-5",
                    content = "~~~~bash\necho hi",
                    createdAt = 1_000L,
                ),
            )
            val md = repo.exportMarkdown(tricky, nowMs = 1_770_000_000_000L)
            assertTrue("Backticks inside model name must be stripped", md.contains("模型：`custom'model'v1`"))
            assertTrue("Unclosed ``` fence must be closed before --- separator", md.contains("println(1) }\n```\n\n---\n\n## 2."))
            assertTrue("Unclosed ~~~~ fence must be closed at end", md.trimEnd().endsWith("echo hi\n~~~~"))
            // Already-closed fence must not gain an extra stray closing fence
            val closedOnly = BookmarkRepo.closeUnclosedCodeFence("```kt\nval x = 1\n```")
            assertEquals("```kt\nval x = 1\n```", closedOnly)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun costBudgetEvaluatorSumsAllMessageVersionsUsesCreatedAtFallbackAndCapsWarningAt99() {
        val tz = TimeZone.getTimeZone("Asia/Shanghai")
        val nowMs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 15, 16, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val todayTs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.NOVEMBER, 15, 10, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val prevMonthTs = Calendar.getInstance(tz).apply {
            set(2026, Calendar.OCTOBER, 20, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Regenerated message with 2 versions (gpt-5 output $10 / 1M):
        // v0 = 100k out ($1.00 today), v1 = 50k out ($0.50 today) -> total $1.50 regardless of activeVersionIndex!
        val regenMsg = Message(
            id = "m-regen",
            role = "assistant",
            model = "gpt-5",
            outputTokens = 50_000L,
            timestamp = todayTs,
            versions = listOf(
                MessageVersion(content = "v1", model = "gpt-5", outputTokens = 100_000, timestamp = todayTs),
                MessageVersion(content = "v2", model = "gpt-5", outputTokens = 50_000, timestamp = todayTs),
            ),
            activeVersionIndex = 1,
        )
        // Legacy session from last month that was renamed/pinned today (updatedAt = todayTs, createdAt = prevMonthTs, msg.timestamp = 0L)
        val renamedOldSession = ChatSession(
            id = "s-legacy",
            modelId = "gpt-5",
            createdAt = prevMonthTs,
            updatedAt = todayTs,
            messages = listOf(
                Message(id = "m-old", role = "assistant", model = "gpt-5", outputTokens = 500_000L, timestamp = 0L),
            ),
        )
        val sessions = listOf(
            ChatSession(id = "s-regen", modelId = "gpt-5", createdAt = todayTs, updatedAt = todayTs, messages = listOf(regenMsg)),
            renamedOldSession,
        )

        val status = CostBudgetEvaluator.evaluateWithTimeZone(sessions, dailyLimitUsd = 10.0, monthlyLimitUsd = 100.0, nowMs = nowMs, timeZone = tz)
        assertEquals("Both regenerated versions must be summed ($1.50) and legacy pinned session excluded", 1.50, status.dailySpentUsd, 1e-4)
        assertEquals(1.50, status.monthlySpentUsd, 1e-4)

        // Switching activeVersionIndex to 0 must NOT alter summed spend
        val switchedSessions = listOf(
            ChatSession(
                id = "s-regen",
                modelId = "gpt-5",
                createdAt = todayTs,
                updatedAt = todayTs,
                messages = listOf(regenMsg.copy(activeVersionIndex = 0, outputTokens = 100_000L)),
            ),
        )
        val switchedStatus = CostBudgetEvaluator.evaluateWithTimeZone(switchedSessions, 10.0, 100.0, nowMs, tz)
        assertEquals(1.50, switchedStatus.dailySpentUsd, 1e-4)

        // WARNING_80 right below 100% (Float rounds ratio to 1.0f) must clamp display to 99%, never 100%
        val nearLimit = CostBudgetEvaluator.evaluateWithTimeZone(
            sessions = switchedSessions,
            dailyLimitUsd = 1.5000001,
            monthlyLimitUsd = 0.0,
            nowMs = nowMs,
            timeZone = tz,
        )
        assertEquals(CostBudgetLevel.WARNING_80, nearLimit.level)
        assertTrue("Expected 99% clamp in summaryText, got: ${nearLimit.summaryText}", nearLimit.summaryText.contains("99%"))
        assertFalse("WARNING_80 must never display 100%", nearLimit.summaryText.contains("100%"))

        // Sub-cent budget input formatting preserves small positive values
        assertEquals("0.004", formatBudgetInput(0.004))
        assertEquals("0.0005", formatBudgetInput(0.0005))
        assertEquals("5", formatBudgetInput(5.0))
        assertEquals("1.5", formatBudgetInput(1.5))
        assertEquals("", formatBudgetInput(0.0))
    }

    private fun buildZip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, bytes) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }
}
