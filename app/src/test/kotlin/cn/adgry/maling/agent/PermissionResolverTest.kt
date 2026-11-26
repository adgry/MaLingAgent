package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionResolverTest {

    private fun tool(name: String, risk: ToolDef.Risk, desc: String = "测试工具 $name"): ToolDef =
        ToolDef(name = name, description = desc, parameters = buildJsonObject {}, risk = risk) { "OK" }

    @Test
    fun defaultAskAllowsLowInsideWorkspaceAndAsksForMediumHighOrOutsideWrite() {
        val settings = AppSettings(permissionDefault = "ASK")
        val low = tool("fs_read", ToolDef.Risk.LOW)
        val medium = tool("fs_write", ToolDef.Risk.MEDIUM)
        val high = tool("shell_exec", ToolDef.Risk.HIGH)

        assertEquals(
            PermissionLevel.ALLOW,
            PermissionResolver.resolve(low, settings, emptySet(), outsideWorkspaceWrite = false).level,
        )
        assertEquals(
            PermissionLevel.ASK,
            PermissionResolver.resolve(medium, settings, emptySet(), outsideWorkspaceWrite = false).level,
        )
        assertEquals(
            PermissionLevel.ASK,
            PermissionResolver.resolve(high, settings, emptySet(), outsideWorkspaceWrite = false).level,
        )

        val outsideDecision = PermissionResolver.resolve(low, settings, emptySet(), outsideWorkspaceWrite = true)
        assertEquals(PermissionLevel.ASK, outsideDecision.level)
        assertTrue(outsideDecision.reason.contains("工作区之外"))
    }

    @Test
    fun forbidBlocksBothSingleToolOverrideAndGlobalDefaultEvenWithSessionAllow() {
        val high = tool("shell_exec", ToolDef.Risk.HIGH)
        val low = tool("fs_read", ToolDef.Risk.LOW)

        val singleForbid = AppSettings(
            permissionDefault = "ALLOW",
            toolPermissions = mapOf("shell_exec" to "FORBID"),
        )
        assertEquals(
            PermissionLevel.FORBID,
            PermissionResolver.resolve(high, singleForbid, setOf("shell_exec"), outsideWorkspaceWrite = false).level,
        )

        val globalForbid = AppSettings(
            permissionDefault = "FORBID",
            toolPermissions = mapOf("fs_read" to "ALLOW"),
        )
        assertEquals(
            PermissionLevel.FORBID,
            PermissionResolver.resolve(high, globalForbid, setOf("shell_exec"), outsideWorkspaceWrite = false).level,
        )
        assertEquals(
            PermissionLevel.ALLOW,
            PermissionResolver.resolve(low, globalForbid, emptySet(), outsideWorkspaceWrite = false).level,
        )
    }

    @Test
    fun sessionAllowAndLegacyLevelParsingWorkAsExpected() {
        val settings = AppSettings(permissionDefault = "ASK")
        val high = tool("shell_exec", ToolDef.Risk.HIGH)

        assertEquals(
            PermissionLevel.ALLOW,
            PermissionResolver.resolve(high, settings, setOf("shell_exec"), outsideWorkspaceWrite = false).level,
        )
        assertEquals(PermissionLevel.ALLOW, PermissionLevel.parse("FULL"))
        assertEquals(PermissionLevel.ASK, PermissionLevel.parse("CAUTION"))
        assertEquals(PermissionLevel.FORBID, PermissionLevel.parse("forbid"))
        assertEquals(PermissionLevel.ASK, PermissionLevel.parse(null))
    }
}
