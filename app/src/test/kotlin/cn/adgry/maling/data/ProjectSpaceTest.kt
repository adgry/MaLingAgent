package cn.adgry.maling.data

import cn.adgry.maling.AppViewModel
import cn.adgry.maling.agent.ToolsetProfileId
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectSpaceTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    @Test
    fun legacyAppSettingsJsonWithoutProjectsDefaultsToEmptyListAndRoundTrips() {
        val legacyJson = """
            {
                "globalProxyUrl": "socks5://127.0.0.1:1080",
                "claudeUiMigrated": true
            }
        """.trimIndent()
        val decoded = json.decodeFromString<AppSettings>(legacyJson)
        assertTrue("Legacy settings without projects must default to emptyList()", decoded.projects.isEmpty())

        val project = ProjectSpace(
            id = "proj_android",
            name = "MaLing 架构",
            description = "Android 16 客户端研发空间",
            instructions = "回复保持简洁，优先给出 Kotlin 最小修改方案。",
            pinnedWorkspaceFiles = listOf("README.md", "docs/arch.md"),
            defaultToolProfile = ToolsetProfileId.DEV_CODING.id,
            defaultReasoningEffort = "high",
            workspaceRagEnabled = true,
            updatedAt = 1_700_000_000_000L,
        )
        val encoded = json.encodeToString(AppSettings.serializer(), decoded.copy(projects = listOf(project)))
        val roundTripped = json.decodeFromString<AppSettings>(encoded)
        assertEquals(1, roundTripped.projects.size)
        assertEquals(project, roundTripped.projects.single())
    }

    @Test
    fun sanitizeUpsertRenameAndDeleteProjectBehaveCleanly() {
        // Blank name rejected
        assertNull(AppViewModel.sanitizeProjectSpace(ProjectSpace(id = "p0", name = "   ")))

        val draft = ProjectSpace(
            id = "p1",
            name = "  研究项目  ",
            description = "  深度资料整理  ",
            instructions = "  引用来源  ",
            pinnedWorkspaceFiles = listOf("./notes.md", "notes.md", "../escape.txt", "/etc/passwd", "sub/a.md"),
            defaultToolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
            defaultReasoningEffort = "MEDIUM",
            workspaceRagEnabled = true,
        )
        val clean = AppViewModel.sanitizeProjectSpace(draft, nowMs = 1000L)
        assertNotNull(clean)
        clean!!
        assertEquals("研究项目", clean.name)
        assertEquals("深度资料整理", clean.description)
        assertEquals("引用来源", clean.instructions)
        assertEquals(listOf("notes.md", "sub/a.md"), clean.pinnedWorkspaceFiles)
        assertEquals(ToolsetProfileId.LIGHT_OFFICE.id, clean.defaultToolProfile)
        assertEquals("medium", clean.defaultReasoningEffort)

        // Insert
        val (list1, rename1) = AppViewModel.upsertProjectInList(emptyList(), clean)
        assertEquals(1, list1.size)
        assertNull(rename1)

        // Rename same id reports previous name
        val renamed = AppViewModel.sanitizeProjectSpace(clean.copy(name = "年度研究项目"), nowMs = 2000L)!!
        val (list2, rename2) = AppViewModel.upsertProjectInList(list1, renamed)
        assertEquals(1, list2.size)
        assertEquals("研究项目", rename2)
        assertEquals("年度研究项目", list2.single().name)

        // Case-insensitive folder resolution
        assertEquals(
            renamed.id,
            AppViewModel.resolveProjectForFolder(list2, "  年度研究项目 ")?.id,
        )
        assertNull(AppViewModel.resolveProjectForFolder(list2, ""))
        assertNull(AppViewModel.resolveProjectForFolder(list2, null))
        assertNull(AppViewModel.resolveProjectForFolder(list2, "不存在的项目"))

        // Case-insensitive English folder resolution
        val eng = AppViewModel.sanitizeProjectSpace(ProjectSpace(id = "p2", name = "KotlinLab"), nowMs = 3000L)!!
        val (list3, _) = AppViewModel.upsertProjectInList(list2, eng)
        assertEquals("p2", AppViewModel.resolveProjectForFolder(list3, "kotlinlab")?.id)

        // Delete
        val (list4, removed) = AppViewModel.removeProjectFromList(list3, "p1")
        assertNotNull(removed)
        assertEquals("年度研究项目", removed!!.name)
        assertEquals(1, list4.size)
        assertEquals("p2", list4.single().id)
    }

    @Test
    fun buildSessionForProjectBindsFolderOnlyForDynamicLiveInheritance() {
        val project = ProjectSpace(
            id = "proj_dev",
            name = "客户端开发",
            instructions = "遵循单向数据流",
            pinnedWorkspaceFiles = listOf("./build.gradle.kts", "build.gradle.kts", "src/Main.kt"),
            defaultToolProfile = ToolsetProfileId.DEV_CODING.id,
            defaultReasoningEffort = "high",
            workspaceRagEnabled = true,
        )
        val session = AppViewModel.buildSessionForProject(
            project = project,
            pendingContext = 128_000,
            nowMs = 5_000L,
            sessionId = "sess_proj_1",
        )
        assertEquals("sess_proj_1", session.id)
        assertEquals("客户端开发", session.folder)
        // Wave 22 (#327 P1 #1): leave per-session overrides empty so edits to ProjectSpace propagate live
        assertEquals("", session.toolProfile)
        assertFalse(session.workspaceRagEnabled)
        assertNull(session.reasoningEffortOverride)
        assertTrue(session.pinnedWorkspaceFiles.isEmpty())
        assertEquals(128_000, session.contextOverride)
        assertEquals(5_000L, session.createdAt)
        assertFalse(session.deepThink)
    }
}
