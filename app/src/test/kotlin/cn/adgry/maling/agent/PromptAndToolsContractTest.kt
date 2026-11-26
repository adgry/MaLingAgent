package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.tools.AdvancedFsTools
import cn.adgry.maling.tools.BuiltinTools
import cn.adgry.maling.tools.ExtraTools
import cn.adgry.maling.tools.MediaTools
import cn.adgry.maling.util.AppConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PromptAndToolsContractTest {

    private val stalePattern = Regex("shizuku|devcodex|moirania|\\broot\\b", RegexOption.IGNORE_CASE)

    @Test
    fun defaultSystemPromptMatchesMaLingNoPrivilegeEnvironment() {
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains(AppConfig.APP_NAME))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("工作区"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("Linux") || DEFAULT_SYSTEM_PROMPT.contains("Termux"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("无障碍"))
        assertTrue(DEFAULT_SYSTEM_PROMPT.contains("SSH"))
        assertFalse(
            "DEFAULT_SYSTEM_PROMPT must not contain stale Shizuku/Root/DevCodex/Moirania references",
            stalePattern.containsMatchIn(DEFAULT_SYSTEM_PROMPT),
        )
    }

    @Test
    fun allBuiltinToolsHaveUniqueNamesNoStaleTermsAndDefaultToolsEnabled() {
        val allTools = BuiltinTools.all + AdvancedFsTools.all + ExtraTools.all + MediaTools.all
        val names = allTools.map { it.name }
        assertEquals("Tool names must be unique", names.size, names.toSet().size)

        val defaultEnabled = AppSettings.defaultTools()
        assertTrue("screenshot_take must be enabled by default", defaultEnabled.contains("screenshot_take"))
        assertEquals(names.toSet(), defaultEnabled)

        allTools.forEach { tool ->
            assertTrue("Tool ${tool.name} description must not be blank", tool.description.isNotBlank())
            assertFalse(
                "Tool ${tool.name} description contains stale term: ${tool.description}",
                stalePattern.containsMatchIn(tool.description),
            )
        }

        val screenshot = ExtraTools.all.find { it.name == "screenshot_take" }
        assertNotNull(screenshot)
        assertEquals(ToolDef.Risk.MEDIUM, screenshot!!.risk)
        assertTrue(screenshot.description.contains("无障碍"))
    }
}
