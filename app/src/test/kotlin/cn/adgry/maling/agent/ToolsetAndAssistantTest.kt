package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.AssistantPreset
import cn.adgry.maling.data.AssistantPresetRepo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class ToolsetAndAssistantTest {

    @get:Rule
    val tmp = TemporaryFolder()

    // ============ ToolsetProfiles ============

    @Test
    fun allProfileToolNamesAreValidSubsetsOfDefaultTools() {
        val defaultTools = AppSettings.defaultTools()
        assertTrue(defaultTools.size >= 60)

        for (profile in ToolsetProfiles.all) {
            val unknown = profile.tools - defaultTools
            assertTrue(
                "Profile ${profile.id.id} contains unknown tools not in AppSettings.defaultTools(): $unknown",
                unknown.isEmpty(),
            )
        }

        // CHAT_ONLY: 0 工具且禁用外部工具
        val chatOnly = ToolsetProfiles.of(ToolsetProfileId.CHAT_ONLY)
        assertTrue(chatOnly.tools.isEmpty())
        assertEquals(0, chatOnly.toolCount)
        assertEquals(0L, chatOnly.estimatedSchemaTokens)
        assertFalse(chatOnly.allowExternalTools)
        assertFalse(ToolsetProfiles.allowsExternalTools("chat_only"))
        assertFalse(ToolsetProfiles.allowsExternalTools("  CHAT_ONLY "))

        // LIGHT_OFFICE: 16 工具（含 fs_edit + workspace_rag_search）
        val light = ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE)
        assertEquals(16, light.toolCount)
        assertTrue("fs_edit" in light.tools)
        assertTrue("workspace_rag_search" in light.tools)
        assertTrue(light.allowExternalTools)
        assertTrue(ToolsetProfiles.allowsExternalTools("light_office"))

        // DEV_CODING: 包含全部 16 个 fs_* 工具 + 知识库检索 + 沙盒/终端
        val dev = ToolsetProfiles.of(ToolsetProfileId.DEV_CODING)
        val allFs = defaultTools.filter { it.startsWith("fs_") }.toSet()
        assertEquals(16, allFs.size)
        assertTrue("fs_edit" in dev.tools)
        assertTrue(dev.tools.containsAll(allFs))
        assertTrue("workspace_rag_search" in dev.tools)
        assertTrue("linux_exec" in dev.tools)
        assertTrue("python_run" in dev.tools)
        assertTrue("node_run" in dev.tools)
        assertTrue(dev.allowExternalTools)

        // FULL_AGENT: 完整默认集合（含 fs_edit + workspace_rag_search）
        assertEquals(defaultTools, ToolsetProfiles.of(ToolsetProfileId.FULL_AGENT).tools)
        assertTrue("fs_edit" in ToolsetProfiles.of(ToolsetProfileId.FULL_AGENT).tools)
        assertTrue("workspace_rag_search" in ToolsetProfiles.of(ToolsetProfileId.FULL_AGENT).tools)
        assertTrue(ToolsetProfiles.allowsExternalTools("full_agent"))
        assertTrue(ToolsetProfiles.allowsExternalTools(""))
    }

    @Test
    fun resolveEnabledToolsInferProfileAndSavedTokenMath() {
        val global = setOf("fs_read", "web_search")

        // 空串或未知方案回退全局集合
        assertEquals(global, ToolsetProfiles.resolveEnabledTools("", global))
        assertEquals(global, ToolsetProfiles.resolveEnabledTools("unknown_future_profile", global))

        // 指定方案精确覆盖全局集合
        assertEquals(emptySet<String>(), ToolsetProfiles.resolveEnabledTools("chat_only", AppSettings.defaultTools()))
        assertEquals(
            ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).tools,
            ToolsetProfiles.resolveEnabledTools("light_office", AppSettings.defaultTools()),
        )

        // 反推内置方案
        assertEquals("chat_only", ToolsetProfiles.inferProfile(emptySet()))
        assertEquals("light_office", ToolsetProfiles.inferProfile(ToolsetProfiles.of(ToolsetProfileId.LIGHT_OFFICE).tools))
        assertEquals("dev_coding", ToolsetProfiles.inferProfile(ToolsetProfiles.of(ToolsetProfileId.DEV_CODING).tools))
        assertEquals("full_agent", ToolsetProfiles.inferProfile(AppSettings.defaultTools()))
        assertNull(ToolsetProfiles.inferProfile(setOf("fs_read", "shell_exec")))

        // 节省 Token 计算（61 -> 0 省 8845 tokens ≈ 8.8k）
        val saved61ToChat = ToolsetProfiles.estimateSavedTokens(61, ToolsetProfileId.CHAT_ONLY)
        assertEquals(61L * ContextBudgetAnalyzer.TOKENS_PER_TOOL_SCHEMA, saved61ToChat)
        assertEquals(8_845L, saved61ToChat)
        assertEquals("省 ~8.8k tok", ToolsetProfiles.formatSavedBadge(saved61ToChat))

        // 切到更多工具时节省量恒为 0（不出现负数）
        assertEquals(0L, ToolsetProfiles.estimateSavedTokens(10, ToolsetProfileId.DEV_CODING))
        assertEquals("", ToolsetProfiles.formatSavedBadge(0L))
    }

    // ============ AssistantPresetRepo ============

    @Test
    fun builtinPresetsAreWellFormedAndReferenceValidProfiles() {
        val builtins = AssistantPresetRepo.BUILTIN_PRESETS
        assertEquals(6, builtins.size)
        assertEquals(6, builtins.map { it.id }.toSet().size)

        for (p in builtins) {
            assertTrue(p.isBuiltin)
            assertTrue(p.name.isNotBlank())
            assertTrue(p.subtitle.isNotBlank())
            assertNotNull("Builtin ${p.id} must have valid toolProfile", ToolsetProfileId.fromId(p.toolProfile))
            p.temperature?.let { t ->
                assertTrue("Temperature out of range for ${p.id}: $t", t in 0f..2f)
            }
        }

        val translator = builtins.first { it.name == "翻译润色" }
        assertEquals("chat_only", translator.toolProfile)
        val researcher = builtins.first { it.name == "联网研报员" }
        assertTrue(researcher.webSearch)
    }

    @Test
    fun customPresetAtomicCrudValidationAndBuiltinProtection() {
        val dir = tmp.newFolder("presets")
        val file = File(dir, AssistantPresetRepo.FILE_NAME)
        val repo = AssistantPresetRepo(file)

        // 初始仅包含 6 个内置预设
        assertEquals(6, repo.list().size)
        assertTrue(repo.listCustom().isEmpty())

        // 拒绝空名称与覆写内置 ID
        assertTrue(repo.saveCustom(AssistantPreset(id = "", name = "   ")).isFailure)
        assertTrue(repo.saveCustom(AssistantPreset(id = "builtin_architect", name = "篡改")).isFailure)
        assertTrue(repo.deleteCustom("builtin_architect").isFailure)

        // 新增自定义预设并校验清洗/钳位/强制 isBuiltin=false
        val saved = repo.saveCustom(
            AssistantPreset(
                id = "",
                name = "  前端\t设计\n师  ",
                subtitle = "高保真页面原型",
                iconKey = "code",
                systemPrompt = "你擅长响应式界面设计。",
                temperature = 3.5f, // 钳位到 2.0f
                toolProfile = "DEV_CODING",
                webSearch = true,
                deepThink = true,
                isBuiltin = true, // 必须被强制置为 false
            ),
            nowMs = 1_000L,
        ).getOrThrow()

        assertFalse(saved.isBuiltin)
        assertEquals("前端 设计 师", saved.name)
        assertEquals(2.0f, saved.temperature!!, 0.0001f)
        assertEquals("dev_coding", saved.toolProfile)
        assertTrue(saved.webSearch)
        assertTrue(saved.deepThink)
        // 无残留 .tmp 文件
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })

        // 新建仓库实例重载验证持久化完整性
        val reloaded = AssistantPresetRepo(file)
        assertEquals(7, reloaded.list().size)
        assertEquals(1, reloaded.listCustom().size)
        assertEquals(saved.name, reloaded.findById(saved.id)?.name)

        // 复制内置预设为可编辑自定义预设
        val duplicated = reloaded.duplicate("builtin_quick", nowMs = 2_000L).getOrThrow()
        assertFalse(duplicated.isBuiltin)
        assertTrue(duplicated.name.contains("极简快答"))
        assertEquals("chat_only", duplicated.toolProfile)
        assertEquals(2, reloaded.listCustom().size)
        // 最近更新的排在自定义列表最前
        assertEquals(duplicated.id, reloaded.listCustom().first().id)

        // 删除自定义预设
        assertEquals(true, reloaded.deleteCustom(saved.id).getOrThrow())
        assertEquals(false, reloaded.deleteCustom("non_existent_id").getOrThrow())
        assertEquals(1, reloaded.listCustom().size)
        assertNull(reloaded.findById(saved.id))

        // 损坏 JSON 文件时安全回退内置列表，不崩溃
        file.writeText("{corrupted json!!!")
        val recovered = AssistantPresetRepo(file)
        assertTrue(recovered.listCustom().isEmpty())
        assertEquals(6, recovered.list().size)
    }
}
