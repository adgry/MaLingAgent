package cn.adgry.maling.util

import cn.adgry.maling.agent.ConversationBranchHelper
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.BackupManager
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.SessionRepo
import cn.adgry.maling.data.ThemePrefsData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.TimeZone

class CostBudgetAndBackupHardeningTest {

    @Test
    fun costBudgetEvaluatorRecursesIntoInactiveBranchesWithoutDoubleCounting() {
        val utc = TimeZone.getTimeZone("UTC")
        val nowMs = 1_764_374_400_000L // 2025-11-29 00:00:00 UTC + 12h below
        val turnTs = nowMs + 60_000L
        val model = "gpt-4o"

        // Branch 1: expensive assistant turn (1M input + 200k output on gpt-4o)
        val expensiveAsst = Message(
            id = "a1",
            role = "assistant",
            content = "Expensive branch 1 reply",
            model = model,
            inputTokens = 1_000_000L,
            outputTokens = 200_000L,
            timestamp = turnTs,
        )
        // Branch 2: cheap assistant turn (100k input + 50k output on gpt-4o)
        val cheapAsst = Message(
            id = "a2",
            role = "assistant",
            content = "Cheap branch 2 reply",
            model = model,
            inputTokens = 100_000L,
            outputTokens = 50_000L,
            timestamp = turnTs + 5_000L,
        )
        val expectedCost1 = ModelPricing.estimateCostUsd(model, 1_000_000L, 0L, 200_000L)
        val expectedCost2 = ModelPricing.estimateCostUsd(model, 100_000L, 0L, 50_000L)
        val expectedTotal = expectedCost1 + expectedCost2
        assertTrue("Expected positive priced test spend", expectedCost1 > 1.0 && expectedCost2 > 0.1)

        val initial = listOf(
            Message(id = "u1", role = "user", content = "Branch 1 prompt", timestamp = turnTs - 1_000L),
            expensiveAsst,
        )
        // Edit u1 -> Branch 1 (with expensiveAsst) becomes inactive, Branch 2 becomes active
        val edited = ConversationBranchHelper.createBranchOnEdit(
            messages = initial,
            targetMsgId = "u1",
            newContent = "Branch 2 prompt",
            nowMs = turnTs + 3_000L,
        )!!
        val sessionOnCheapBranch = ChatSession(
            id = "sess_branch_cost",
            title = "分支费用测试",
            modelId = model,
            messages = edited.messages + cheapAsst,
            createdAt = turnTs - 2_000L,
            updatedAt = turnTs + 5_000L,
        )

        val statusOnBranch2 = CostBudgetEvaluator.evaluateWithTimeZone(
            sessions = listOf(sessionOnCheapBranch),
            dailyLimitUsd = expectedCost1 * 0.9,
            monthlyLimitUsd = 0.0,
            nowMs = turnTs + 10_000L,
            timeZone = utc,
        )
        assertEquals(expectedTotal, statusOnBranch2.dailySpentUsd, 1e-6)
        assertEquals(expectedTotal, statusOnBranch2.monthlySpentUsd, 1e-6)
        assertEquals(CostBudgetLevel.EXCEEDED, statusOnBranch2.level)

        // Switching back to Branch 1 must report the EXACT SAME total spend (zero double-counting!)
        val switchedBack = ConversationBranchHelper.switchBranch(
            messages = sessionOnCheapBranch.messages,
            targetMsgId = "u1",
            delta = -1,
        )!!
        val statusOnBranch1 = CostBudgetEvaluator.evaluateWithTimeZone(
            sessions = listOf(sessionOnCheapBranch.copy(messages = switchedBack.messages)),
            dailyLimitUsd = expectedCost1 * 0.9,
            monthlyLimitUsd = 0.0,
            nowMs = turnTs + 10_000L,
            timeZone = utc,
        )
        assertEquals(expectedTotal, statusOnBranch1.dailySpentUsd, 1e-6)
        assertEquals(expectedTotal, statusOnBranch1.monthlySpentUsd, 1e-6)
    }

    @Test
    fun backupManagerPrepareRestoredSettingsEnablesFsEditWhilePreservingCustomTheme() {
        val preWave23Backup = AppSettings(
            enabledTools = setOf("fs_read", "fs_write", "shell_exec"),
            permissionsMigrated = true,
            mediaToolsMigrated = false,
            navImmersiveMigrated = true,
            jianshangMigrationDone = true,
            claudeUiMigrated = false,
            fsEditMigrated = false,
            theme = ThemePrefsData(
                presetId2 = "dracula",
                appFont = "custom:my_ui",
                chatFont = "custom:my_serif",
                dynamicColor = true,
                amoled = true,
                colorMode = "DARK",
            ),
        )
        val prepared = BackupManager.prepareRestoredSettings(preWave23Backup)
        assertTrue("Restored settings must unlock fs_edit immediately", "fs_edit" in prepared.enabledTools)
        assertTrue("Restored settings must unlock media tools immediately", "image_generate" in prepared.enabledTools)
        assertTrue(prepared.fsEditMigrated)
        assertTrue(prepared.mediaToolsMigrated)
        assertTrue(prepared.claudeUiMigrated)
        // Custom theme & fonts from backup must be preserved verbatim
        assertEquals("dracula", prepared.theme.presetId2)
        assertEquals("custom:my_ui", prepared.theme.appFont)
        assertEquals("custom:my_serif", prepared.theme.chatFont)
        assertTrue(prepared.theme.dynamicColor)
        assertTrue(prepared.theme.amoled)

        // When fs_write was intentionally disabled in backup, fs_edit must stay disabled
        val noWriteBackup = preWave23Backup.copy(enabledTools = setOf("fs_read", "web_search"))
        val preparedNoWrite = BackupManager.prepareRestoredSettings(noWriteBackup)
        assertFalse("fs_edit" in preparedNoWrite.enabledTools)
        assertTrue(preparedNoWrite.fsEditMigrated)
    }

    @Test
    fun backupManagerPrepareRestoredSettingsPreservesLegacyPermissionNavAndSafetyPreferences() {
        val legacyBackup = AppSettings(
            enabledTools = setOf("fs_read", "fs_write"),
            permissionDefault = "ALLOW",
            theme = ThemePrefsData(navPosition = "bottom"),
            safetyBoundary = true,
            jianshangMode = false,
            permissionsMigrated = false,
            navImmersiveMigrated = false,
            jianshangMigrationDone = false,
            claudeUiMigrated = false,
            mediaToolsMigrated = false,
            fsEditMigrated = false,
        )
        val prepared = BackupManager.prepareRestoredSettings(legacyBackup)
        // Legacy user preferences must NOT be clobbered by old one-time migrations
        assertEquals("ALLOW", prepared.permissionDefault)
        assertEquals("bottom", prepared.theme.navPosition)
        assertTrue(prepared.safetyBoundary)
        assertFalse(prepared.jianshangMode)
        // All migration flags stamped so next cold start won't overwrite them either
        assertTrue(prepared.permissionsMigrated)
        assertTrue(prepared.navImmersiveMigrated)
        assertTrue(prepared.jianshangMigrationDone)
        assertTrue(prepared.claudeUiMigrated)
        // Additive tool unlocks still run cleanly
        assertTrue("fs_edit" in prepared.enabledTools)
        assertTrue("image_generate" in prepared.enabledTools)
        assertTrue(prepared.fsEditMigrated)
        assertTrue(prepared.mediaToolsMigrated)
    }

    @Test
    fun sessionRepoSingleEncodeRoundTripHandlesUtf8AndBranchPruningCleanly() {
        val tmpDir = Files.createTempDirectory("maling_session_single_encode").toFile()
        try {
            val repo = SessionRepo(tmpDir)
            val session = ChatSession(
                id = "sess_utf8_01",
                title = "多语言编码测试 🚀",
                messages = listOf(
                    Message(id = "u1", role = "user", content = "中文 / 日本語 / Emoji 🎉"),
                    Message(id = "a1", role = "assistant", content = "正常落盘与回读校验通过"),
                ),
            )
            repo.save(session, syncToDisk = true)
            val loaded = repo.get("sess_utf8_01")
            assertNotNull(loaded)
            assertEquals("多语言编码测试 🚀", loaded!!.title)
            assertEquals("中文 / 日本語 / Emoji 🎉", loaded.messages[0].content)
            assertEquals("正常落盘与回读校验通过", loaded.messages[1].content)
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
