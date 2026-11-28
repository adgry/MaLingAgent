package cn.adgry.maling.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeMigrationTest {

    private fun legacy(
        presetId2: String = "operitpaper",
        appFont: String = "anthropic",
        chatFont: String = "anthropic",
        dynamicColor: Boolean = false,
        amoled: Boolean = false,
        colorMode: String = "SYSTEM",
    ): AppSettings = AppSettings(
        claudeUiMigrated = false,
        theme = ThemePrefsData(
            presetId2 = presetId2,
            appFont = appFont,
            chatFont = chatFont,
            dynamicColor = dynamicColor,
            amoled = amoled,
            colorMode = colorMode,
        ),
    )

    @Test
    fun legacyDefaultOperitPaperMigratesToClaudeTypographyAndKeepsOtherPrefs() {
        val before = legacy(amoled = true, colorMode = "DARK").copy(globalProxyUrl = "socks5://127.0.0.1:1080")
        val after = SettingsRepo.computeClaudeUiMigration(before)
        assertNotNull(after)
        after!!
        assertTrue(after.claudeUiMigrated)
        assertEquals("claude", after.theme.presetId2)
        assertEquals("gsf", after.theme.appFont)
        assertEquals("anthropic", after.theme.chatFont)
        // Unrelated preferences must survive untouched.
        assertTrue(after.theme.amoled)
        assertEquals("DARK", after.theme.colorMode)
        assertEquals("socks5://127.0.0.1:1080", after.globalProxyUrl)
    }

    @Test
    fun legacyPresetUpgradesSansOrSystemChatFontToEditorialSerif() {
        val fromGsf = SettingsRepo.computeClaudeUiMigration(legacy(chatFont = "gsf"))!!
        assertEquals("anthropic", fromGsf.theme.chatFont)
        val fromSystem = SettingsRepo.computeClaudeUiMigration(legacy(chatFont = "system"))!!
        assertEquals("anthropic", fromSystem.theme.chatFont)
        // Explicit non-default serif/mono choices are preserved.
        val fromOplus = SettingsRepo.computeClaudeUiMigration(legacy(chatFont = "oplus"))!!
        assertEquals("oplus", fromOplus.theme.chatFont)
        val fromMono = SettingsRepo.computeClaudeUiMigration(legacy(chatFont = "mono"))!!
        assertEquals("mono", fromMono.theme.chatFont)
    }

    @Test
    fun userChosenPresetDynamicColorAndCustomFontsArePreserved() {
        val before = legacy(
            presetId2 = "dracula",
            appFont = "custom:foo",
            chatFont = "custom:bar",
            dynamicColor = true,
        )
        val after = SettingsRepo.computeClaudeUiMigration(before)!!
        assertTrue(after.claudeUiMigrated)
        assertEquals("dracula", after.theme.presetId2)
        assertTrue(after.theme.dynamicColor)
        assertEquals("custom:foo", after.theme.appFont)
        assertEquals("custom:bar", after.theme.chatFont)
    }

    @Test
    fun nonLegacyPresetKeepsSansChatFontButLegacySerifUiFontBecomesSans() {
        val after = SettingsRepo.computeClaudeUiMigration(
            legacy(presetId2 = "miku", appFont = "anthropic", chatFont = "system"),
        )!!
        assertEquals("miku", after.theme.presetId2)
        assertEquals("gsf", after.theme.appFont)
        // chatFont only upgrades when the user was still on the legacy default preset.
        assertEquals("system", after.theme.chatFont)
        assertFalse(after.theme.dynamicColor)
    }

    @Test
    fun alreadyMigratedSettingsReturnNullNoOp() {
        val migrated = legacy(presetId2 = "dracula", appFont = "anthropic").copy(claudeUiMigrated = true)
        assertNull(SettingsRepo.computeClaudeUiMigration(migrated))
        val once = SettingsRepo.computeClaudeUiMigration(legacy())!!
        assertNull("Migration must be idempotent", SettingsRepo.computeClaudeUiMigration(once))
    }

    @Test
    fun freshInstallDefaultsAreClaudeAndAlreadyMarkedMigrated() {
        val fresh = SettingsRepo.freshInstallDefaults()
        assertTrue(fresh.claudeUiMigrated)
        assertEquals("claude", fresh.theme.presetId2)
        assertEquals("gsf", fresh.theme.appFont)
        assertEquals("anthropic", fresh.theme.chatFont)
        assertNull(SettingsRepo.computeClaudeUiMigration(fresh))
    }

    @Test
    fun restoredPreWave18BackupIsStampedSoNextBootNeverClobbersItsTheme() {
        val restoredLegacyBackup = legacy(presetId2 = "operitpaper", appFont = "anthropic", chatFont = "system")
        val stamped = BackupManager.prepareRestoredSettings(restoredLegacyBackup)
        assertTrue(stamped.claudeUiMigrated)
        assertEquals("operitpaper", stamped.theme.presetId2)
        assertEquals("anthropic", stamped.theme.appFont)
        assertEquals("system", stamped.theme.chatFont)
        assertNull(SettingsRepo.computeClaudeUiMigration(stamped))
    }
}
