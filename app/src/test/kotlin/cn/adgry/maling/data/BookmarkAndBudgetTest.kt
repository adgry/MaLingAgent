package cn.adgry.maling.data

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
