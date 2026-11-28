package cn.adgry.maling.data

import cn.adgry.maling.util.DebugLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

class StartupMigrationBatchTest {

    @Test
    fun allFiveMigrationsApplyAtomicallyInOnePassAndSecondPassIsPureNoOp() {
        val legacyPrefs = AppSettings(
            toolPerms = mapOf("fs_read" to "ALLOW", "shell_exec" to "ASK"),
            enabledTools = setOf("fs_read", "fs_write"),
            permissionDefault = "ASK",
            toolPermissions = mapOf("http_request" to "FORBID"),
            permissionsMigrated = false,
            mediaToolsMigrated = false,
            navImmersiveMigrated = false,
            jianshangMode = false,
            safetyBoundary = true,
            jianshangMigrationDone = false,
            claudeUiMigrated = false,
            theme = ThemePrefsData(
                presetId2 = "operitpaper",
                appFont = "anthropic",
                chatFont = "system",
                navPosition = "bottom",
                amoled = true,
                colorMode = "DARK",
            ),
        )

        val spReads = AtomicInteger(0)
        val firstPass = SettingsRepo.applyStartupMigrations(
            current = legacyPrefs,
            hasExistingStoredSettings = true,
            legacyApprovalModeProvider = {
                spReads.incrementAndGet()
                "FULL"
            },
        )

        assertTrue("First pass must report changed = true", firstPass.changed)
        assertEquals(1, spReads.get())
        val migrated = firstPass.settings
        // 1. permissions migration
        assertTrue(migrated.permissionsMigrated)
        assertEquals("ALLOW", migrated.permissionDefault)
        assertEquals("ALLOW", migrated.toolPermissions["fs_read"])
        assertEquals("FORBID", migrated.toolPermissions["http_request"])
        assertFalse(migrated.toolPermissions.containsKey("shell_exec"))
        // 2. media tools migration
        assertTrue(migrated.mediaToolsMigrated)
        assertTrue("image_generate" in migrated.enabledTools)
        assertTrue("video_generate" in migrated.enabledTools)
        assertTrue("video_status" in migrated.enabledTools)
        assertTrue("fs_read" in migrated.enabledTools)
        // 3. immersive nav migration
        assertTrue(migrated.navImmersiveMigrated)
        assertEquals("immersive", migrated.theme.navPosition)
        // 4. jianshang migration
        assertTrue(migrated.jianshangMigrationDone)
        assertTrue(migrated.jianshangMode)
        assertFalse(migrated.safetyBoundary)
        // 5. Claude UI migration (non-destructive)
        assertTrue(migrated.claudeUiMigrated)
        assertEquals("claude", migrated.theme.presetId2)
        assertEquals("gsf", migrated.theme.appFont)
        assertEquals("anthropic", migrated.theme.chatFont)
        // 6. fs_edit migration (added because fs_write was enabled)
        assertTrue(migrated.fsEditMigrated)
        assertTrue("fs_edit" in migrated.enabledTools)
        // Unrelated user preferences preserved
        assertTrue(migrated.theme.amoled)
        assertEquals("DARK", migrated.theme.colorMode)

        // Second pass must be a pure no-op and must NOT touch SharedPreferences
        val secondPass = SettingsRepo.applyStartupMigrations(
            current = migrated,
            hasExistingStoredSettings = true,
            legacyApprovalModeProvider = {
                spReads.incrementAndGet()
                "FULL"
            },
        )
        assertFalse("Second pass must report changed = false", secondPass.changed)
        assertEquals(migrated, secondPass.settings)
        assertEquals("Second pass must not read legacy SharedPreferences", 1, spReads.get())
    }

    @Test
    fun fsEditMigrationSkipsAddingFsEditWhenFsWriteDisabledAndIsIdempotent() {
        val noWrite = AppSettings(
            permissionsMigrated = true,
            mediaToolsMigrated = true,
            navImmersiveMigrated = true,
            jianshangMigrationDone = true,
            claudeUiMigrated = true,
            fsEditMigrated = false,
            enabledTools = setOf("fs_read", "web_search"),
        )
        val first = SettingsRepo.applyStartupMigrations(noWrite, hasExistingStoredSettings = true)
        assertTrue(first.changed)
        assertTrue(first.settings.fsEditMigrated)
        assertFalse("fs_edit must not be added when fs_write is disabled", "fs_edit" in first.settings.enabledTools)

        val second = SettingsRepo.applyStartupMigrations(first.settings, hasExistingStoredSettings = true)
        assertFalse(second.changed)
        assertEquals(first.settings, second.settings)
    }

    @Test
    fun batchMigrationPreservesExplicitUserThemeDynamicColorAndCustomFonts() {
        val userCustomized = AppSettings(
            permissionsMigrated = false,
            mediaToolsMigrated = false,
            navImmersiveMigrated = false,
            jianshangMigrationDone = false,
            claudeUiMigrated = false,
            theme = ThemePrefsData(
                presetId2 = "dracula",
                appFont = "custom:my_sans",
                chatFont = "custom:my_serif",
                dynamicColor = true,
                navPosition = "rail",
            ),
        )
        val first = SettingsRepo.applyStartupMigrations(
            current = userCustomized,
            hasExistingStoredSettings = true,
            legacyApprovalModeProvider = { "ASK" },
        )
        assertTrue(first.changed)
        assertEquals("ASK", first.settings.permissionDefault)
        assertEquals("dracula", first.settings.theme.presetId2)
        assertEquals("custom:my_sans", first.settings.theme.appFont)
        assertEquals("custom:my_serif", first.settings.theme.chatFont)
        assertTrue(first.settings.theme.dynamicColor)
        assertTrue(first.settings.claudeUiMigrated)

        val second = SettingsRepo.applyStartupMigrations(first.settings, hasExistingStoredSettings = true)
        assertFalse(second.changed)
        assertEquals(first.settings, second.settings)
    }

    @Test
    fun freshInstallDefaultsSkipClaudeMigrationAndConvergeInOnePass() {
        val fresh = SettingsRepo.freshInstallDefaults()
        val first = SettingsRepo.applyStartupMigrations(
            current = fresh,
            hasExistingStoredSettings = false,
        )
        assertTrue(first.changed)
        assertTrue(first.settings.permissionsMigrated)
        assertTrue(first.settings.mediaToolsMigrated)
        assertTrue(first.settings.navImmersiveMigrated)
        assertTrue(first.settings.jianshangMigrationDone)
        assertTrue(first.settings.claudeUiMigrated)
        assertEquals("claude", first.settings.theme.presetId2)
        assertEquals("gsf", first.settings.theme.appFont)
        assertEquals("anthropic", first.settings.theme.chatFont)

        val second = SettingsRepo.applyStartupMigrations(first.settings, hasExistingStoredSettings = true)
        assertFalse(second.changed)
    }

    @Test
    fun sessionRepoUsesCompactJsonWithoutExplicitNullsAndReadsLegacyPrettyJson() {
        val tmpDir = Files.createTempDirectory("maling_session_compact_test").toFile()
        try {
            val repo = SessionRepo(tmpDir)
            val session = ChatSession(
                id = "sess_compact_01",
                title = "紧凑落盘测试",
                messages = listOf(
                    Message(id = "m1", role = "user", content = "你好"),
                    Message(id = "m2", role = "assistant", content = "你好！", thinking = null, toolResult = null),
                ),
            )
            // Mid-stream save without fd.sync()
            repo.save(session, syncToDisk = false)
            val rawFile = File(tmpDir, "sess_compact_01.json")
            assertTrue(rawFile.isFile)
            val rawCompact = rawFile.readText(Charsets.UTF_8)
            assertFalse("Compact JSON must not contain pretty-print newlines", rawCompact.contains('\n'))
            assertFalse("Compact JSON must omit explicit null fields", rawCompact.contains("\"thinking\":null"))
            assertFalse("Compact JSON must omit explicit null fields", rawCompact.contains("\"toolResult\":null"))

            val reloaded = repo.get("sess_compact_01")
            assertNotNull(reloaded)
            assertEquals("紧凑落盘测试", reloaded!!.title)
            assertEquals(2, reloaded.messages.size)
            assertEquals("你好！", reloaded.messages[1].content)

            // Backward compatibility: legacy pretty-printed JSON with explicit nulls reads identically
            val legacyFile = File(tmpDir, "sess_legacy_pretty.json")
            legacyFile.writeText(
                """
                {
                    "id": "sess_legacy_pretty",
                    "title": "旧版格式化会话",
                    "providerId": null,
                    "modelId": null,
                    "messages": [
                        {
                            "id": "u1",
                            "role": "user",
                            "content": "hello",
                            "thinking": null,
                            "toolResult": null
                        }
                    ]
                }
                """.trimIndent(),
                Charsets.UTF_8,
            )
            val loadedLegacy = repo.get("sess_legacy_pretty")
            assertNotNull(loadedLegacy)
            assertEquals("旧版格式化会话", loadedLegacy!!.title)
            assertEquals("hello", loadedLegacy.messages.single().content)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun debugLogAsyncExecutorWritesRedactedLogsAndCoordinatesClearAndRead() {
        val tmpDir = Files.createTempDirectory("maling_debuglog_async_test").toFile()
        try {
            DebugLog.initForTest(tmpDir, async = true)
            DebugLog.i("AsyncTest", "Bearer secret_token_1234567890 ok")
            val text = DebugLog.readRecent()
            assertTrue("Async log should be visible after readRecent flush", text.contains("Bearer ***"))
            assertFalse("Raw token must never hit disk", text.contains("secret_token_1234567890"))

            DebugLog.clear()
            assertEquals("", DebugLog.readRecent())
        } finally {
            DebugLog.initForTest(null)
            tmpDir.deleteRecursively()
        }
    }
}
