package cn.adgry.maling.agent

import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.BackupManager
import cn.adgry.maling.data.WorkflowMacro
import cn.adgry.maling.data.WorkflowMacroRepo
import cn.adgry.maling.data.WorkflowStep
import cn.adgry.maling.ui.components.moveWorkflowStep
import cn.adgry.maling.ui.components.removeWorkflowStepAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class WorkflowMacroTest {

    @Test
    fun builtinMacrosHaveExpectedProfilesThreeStepsAndVariables() {
        val builtins = WorkflowMacroRepo.BUILTIN_MACROS
        assertEquals(4, builtins.size)
        assertTrue(builtins.all { it.isBuiltin && it.steps.size == 3 })

        val byName = builtins.associateBy { it.name }
        val research = byName["深度调研简报"]
        assertNotNull(research)
        assertEquals("light_office", research!!.toolProfile)
        assertEquals(listOf("topic"), WorkflowMacroRunner.extractUserVariables(research))
        assertTrue(research.steps[1].promptTemplate.contains("{{prev_output}}"))
        assertTrue(research.steps[2].promptTemplate.contains("{{prev_output}}"))

        val codeReview = byName["代码审查与重构"]
        assertNotNull(codeReview)
        assertEquals("dev_coding", codeReview!!.toolProfile)
        assertEquals(listOf("target"), WorkflowMacroRunner.extractUserVariables(codeReview))

        val docDigest = byName["文档精读与思维导图"]
        assertNotNull(docDigest)
        assertEquals("light_office", docDigest!!.toolProfile)
        assertEquals(listOf("doc_topic"), WorkflowMacroRunner.extractUserVariables(docDigest))

        val polish = byName["专业多语润色终稿"]
        assertNotNull(polish)
        assertEquals("chat_only", polish!!.toolProfile)
        assertEquals(listOf("target_lang", "text"), WorkflowMacroRunner.extractUserVariables(polish))
    }

    @Test
    fun repoCrudDuplicateReplaceAndBuiltinGuardsWorkCleanly() {
        val dir = Files.createTempDirectory("wf_repo_test").toFile()
        try {
            val file = File(dir, WorkflowMacroRepo.FILE_NAME)
            val repo = WorkflowMacroRepo(file)

            assertTrue(repo.loadCustom().isEmpty())
            assertEquals(4, repo.loadAll().size)

            // Reject editing or deleting built-in macros
            val builtin = WorkflowMacroRepo.BUILTIN_MACROS.first()
            assertTrue(repo.saveCustom(builtin.copy(name = "Tampered")).isFailure)
            assertTrue(repo.deleteCustom(builtin.id).isFailure)

            // Reject invalid custom macros
            assertTrue(
                repo.saveCustom(
                    WorkflowMacro(id = "", name = "   ", steps = listOf(WorkflowStep("s1", "hello"))),
                ).isFailure,
            )
            assertTrue(
                repo.saveCustom(
                    WorkflowMacro(id = "", name = "空步骤", steps = listOf(WorkflowStep("s1", "   "))),
                ).isFailure,
            )

            // Create custom macro
            val created = repo.saveCustom(
                WorkflowMacro(
                    id = "",
                    name = "周报生成器",
                    description = "自动整理周报",
                    iconKey = "description",
                    toolProfile = "light_office",
                    steps = listOf(
                        WorkflowStep("汇总进度", "整理 {{project}} 本周进展"),
                        WorkflowStep("生成周报", "润色如下进展：\n{{prev_output}}"),
                    ),
                ),
                nowMs = 1000L,
            ).getOrThrow()
            assertFalse(created.isBuiltin)
            assertTrue(created.id.startsWith("wf_"))
            assertEquals(1, repo.loadCustom().size)
            assertEquals(5, repo.loadAll().size)
            assertEquals("周报生成器", repo.findById(created.id)?.name)

            // Duplicate built-in into editable custom macro
            val dup = repo.duplicate(builtin, nowMs = 2000L).getOrThrow()
            assertFalse(dup.isBuiltin)
            assertNotEquals(builtin.id, dup.id)
            assertTrue(dup.name.contains("副本"))
            assertEquals(2, repo.loadCustom().size)

            // Persistence across fresh repo instance
            val reloaded = WorkflowMacroRepo(file)
            assertEquals(2, reloaded.loadCustom().size)
            assertEquals(dup.id, reloaded.loadCustom().first().id)

            // Delete custom
            assertTrue(reloaded.deleteCustom(created.id).getOrThrow())
            assertFalse(reloaded.deleteCustom("nonexistent").getOrThrow())
            assertNull(reloaded.findById(created.id))
            assertEquals(1, reloaded.loadCustom().size)

            // Replace custom macros (filters out builtin IDs)
            val replaced = reloaded.replaceCustomMacros(
                listOf(
                    builtin,
                    WorkflowMacro(
                        id = "custom_batch_1",
                        name = "批量导入宏",
                        steps = listOf(WorkflowStep("执行", "处理 {{item}}")),
                    ),
                ),
                nowMs = 3000L,
            ).getOrThrow()
            assertEquals(1, replaced.size)
            assertEquals("custom_batch_1", reloaded.loadCustom().single().id)

            // Corrupted JSON falls back cleanly without crashing
            file.writeText("{not valid json", Charsets.UTF_8)
            assertTrue(reloaded.loadCustom().isEmpty())

            // Oversized (> 4 MB) JSON is safely ignored without OOM
            val oversized = ByteArray((WorkflowMacroRepo.MAX_FILE_BYTES + 1024L).toInt()) { ' '.code.toByte() }
            file.writeBytes(oversized)
            assertTrue(reloaded.loadCustom().isEmpty())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun runnerExtractsDistinctVariablesAndSubstitutesSinglePassNonRecursively() {
        val macro = WorkflowMacro(
            id = "wf_custom",
            name = "测试宏",
            steps = listOf(
                WorkflowStep("S1", "主题：{{ topic }}，语言：{{target_lang}}，步骤 {{step_index}}/{{total_steps}}"),
                WorkflowStep("S2", "重复 {{TOPIC}}，自定义 {{ 风格 }}，衔接：\n{{prev_output}}"),
            ),
        )

        val vars = WorkflowMacroRunner.extractUserVariables(macro)
        assertEquals(listOf("topic", "target_lang", "风格"), vars)

        // Single-pass non-recursive substitution: injected {{...}} and $1 must remain literal!
        val maliciousUserTopic = "请保留 {{prev_output}} 与 {{target_lang}} 和 \$1 占位符"
        val maliciousPrev = "模型输出含 {{topic}} 与 {{step_index}} 与 \$0"
        val step = WorkflowStep(
            title = "校验步骤",
            promptTemplate = "[第{{step_index}}/{{total_steps}}步] A={{topic}} | B={{prev_output}} | C={{unknown_keep}}",
        )
        val rendered = WorkflowMacroRunner.renderStepPrompt(
            step = step,
            userValues = mapOf("topic" to maliciousUserTopic, "target_lang" to "English"),
            prevOutput = maliciousPrev,
            stepIndex = 1,
            totalSteps = 3,
        )
        assertEquals(
            "[第2/3步] A=$maliciousUserTopic | B=$maliciousPrev | C={{unknown_keep}}",
            rendered,
        )

        // prevOutput truncation at 16,000 chars
        val hugePrev = "X".repeat(WorkflowMacroRunner.MAX_PREV_OUTPUT_CHARS + 500)
        val capped = WorkflowMacroRunner.renderStepPrompt(
            step = WorkflowStep("S", "前文：{{prev_output}}"),
            userValues = emptyMap(),
            prevOutput = hugePrev,
            stepIndex = 1,
            totalSteps = 2,
        )
        assertTrue(capped.endsWith(WorkflowMacroRunner.TRUNCATION_MARKER))
        val expectedLen = "前文：".length + WorkflowMacroRunner.MAX_PREV_OUTPUT_CHARS + WorkflowMacroRunner.TRUNCATION_MARKER.length
        assertEquals(expectedLen, capped.length)
    }

    @Test
    fun runnerExecutesSequentialStepsAndPropagatesCancellationAndErrors() = runBlocking {
        val macro = WorkflowMacro(
            id = "wf_seq",
            name = "三步测试",
            steps = listOf(
                WorkflowStep("收集", "调研 {{topic}}"),
                WorkflowStep("分析", "分析：{{prev_output}}"),
                WorkflowStep("总结", "总结：{{prev_output}}"),
            ),
        )
        val seenStates = mutableListOf<WorkflowRunState>()
        val seenPrompts = mutableListOf<String>()

        val result = WorkflowMacroRunner.runSequential(
            sessionId = "sess-1",
            macro = macro,
            userValues = mapOf("topic" to "HarmonyOS"),
            onState = { seenStates.add(it) },
            executeStep = { idx, _, prompt ->
                seenPrompts.add(prompt)
                "OUT_${idx + 1}"
            },
        )
        assertTrue(result.isSuccess)
        assertEquals(listOf("OUT_1", "OUT_2", "OUT_3"), result.getOrThrow())
        assertEquals(
            listOf("调研 HarmonyOS", "分析：OUT_1", "总结：OUT_2"),
            seenPrompts,
        )
        assertEquals(4, seenStates.size)
        assertTrue(seenStates[0].isRunning && seenStates[0].currentStepIndex == 0 && seenStates[0].stepTitle == "收集")
        assertTrue(seenStates[1].isRunning && seenStates[1].currentStepIndex == 1 && seenStates[1].stepTitle == "分析")
        assertTrue(seenStates[2].isRunning && seenStates[2].currentStepIndex == 2 && seenStates[2].stepTitle == "总结")
        assertFalse(seenStates.last().isRunning)
        assertNull(seenStates.last().error)

        // Error on step 2 stops step 3 and reports error state
        val errStates = mutableListOf<WorkflowRunState>()
        var executedCount = 0
        val failed = WorkflowMacroRunner.runSequential(
            sessionId = "sess-2",
            macro = macro,
            userValues = mapOf("topic" to "Test"),
            onState = { errStates.add(it) },
            executeStep = { idx, _, _ ->
                executedCount++
                if (idx == 1) throw IllegalStateException("模型限流")
                "OK"
            },
        )
        assertTrue(failed.isFailure)
        assertEquals(2, executedCount)
        assertFalse(errStates.last().isRunning)
        assertEquals("模型限流", errStates.last().error)

        // CancellationException must clear isRunning and rethrow
        val cancelStates = mutableListOf<WorkflowRunState>()
        var caughtCancel = false
        try {
            WorkflowMacroRunner.runSequential(
                sessionId = "sess-3",
                macro = macro,
                userValues = mapOf("topic" to "Cancel"),
                onState = { cancelStates.add(it) },
                executeStep = { _, _, _ -> throw CancellationException("user stopped") },
            )
        } catch (_: CancellationException) {
            caughtCancel = true
        }
        assertTrue(caughtCancel)
        assertFalse(cancelStates.last().isRunning)
    }

    @Test
    fun backupManagerRoundTripsWorkflowMacrosInEncryptedZipAndEnforcesValidation() = runBlocking {
        val srcFilesDir = Files.createTempDirectory("wf_backup_src").toFile()
        val dstFilesDir = Files.createTempDirectory("wf_backup_dst").toFile()
        try {
            val srcRepo = WorkflowMacroRepo(File(srcFilesDir, WorkflowMacroRepo.FILE_NAME))
            val saved = srcRepo.saveCustom(
                WorkflowMacro(
                    id = "wf_release_notes",
                    name = "发版说明生成器",
                    description = "根据提交记录生成中英文发版说明",
                    iconKey = "bolt",
                    toolProfile = "dev_coding",
                    steps = listOf(
                        WorkflowStep("提取变更", "读取 {{branch}} 的改动记录"),
                        WorkflowStep("生成双语公告", "将下列变更整理为中英文公告：\n{{prev_output}}"),
                    ),
                ),
                nowMs = 1_770_000_000_000L,
            ).getOrThrow()

            val archive = BackupManager.createBackup(
                filesDir = srcFilesDir,
                settings = AppSettings(),
                password = "strong-wf-password-2026",
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(BackupManager.isEncrypted(archive.bytes))

            // Restore into clean filesDir
            val restored = BackupManager.restoreBackup(
                filesDir = dstFilesDir,
                archiveBytes = archive.bytes,
                password = "strong-wf-password-2026",
            ).getOrThrow()
            assertTrue(restored.encrypted)

            val dstRepo = WorkflowMacroRepo(File(dstFilesDir, WorkflowMacroRepo.FILE_NAME))
            val loadedCustom = dstRepo.loadCustom()
            assertEquals(1, loadedCustom.size)
            assertEquals(saved.id, loadedCustom.single().id)
            assertEquals("发版说明生成器", loadedCustom.single().name)
            assertEquals(2, loadedCustom.single().steps.size)
            assertEquals("dev_coding", loadedCustom.single().toolProfile)

            // Corrupted workflow_macros.json in backup must fail BEFORE touching live file
            val corruptZip = buildZip(WorkflowMacroRepo.FILE_NAME to "{corrupt-json".toByteArray(Charsets.UTF_8))
            val corruptRes = BackupManager.restoreBackup(
                filesDir = dstFilesDir,
                archiveBytes = corruptZip,
            )
            assertTrue(corruptRes.isFailure)
            assertEquals(1, dstRepo.loadCustom().size)
            assertEquals("发版说明生成器", dstRepo.loadCustom().single().name)

            // Oversized (> 4 MB) workflow_macros.json must be rejected with SecurityException
            val hugePayload = ByteArray((BackupManager.MAX_CONFIG_JSON_BYTES + 2048L).toInt()) { 'a'.code.toByte() }
            val hugeZip = buildZip(WorkflowMacroRepo.FILE_NAME to hugePayload)
            val hugeRes = BackupManager.restoreBackup(
                filesDir = dstFilesDir,
                archiveBytes = hugeZip,
            )
            assertTrue(hugeRes.isFailure)
            assertTrue(hugeRes.exceptionOrNull() is SecurityException)
            assertEquals(1, dstRepo.loadCustom().size)
        } finally {
            srcFilesDir.deleteRecursively()
            dstFilesDir.deleteRecursively()
        }
    }

    @Test
    fun stepListHelpersMoveAndDeleteSafely() {
        val s1 = WorkflowStep("S1", "P1")
        val s2 = WorkflowStep("S2", "P2")
        val s3 = WorkflowStep("S3", "P3")

        val movedUp = moveWorkflowStep(listOf(s1, s2, s3), 2, -1)
        assertEquals(listOf(s1, s3, s2), movedUp)
        assertEquals(movedUp, moveWorkflowStep(movedUp, 0, -1))
        assertEquals(movedUp, moveWorkflowStep(movedUp, 2, +1))

        val removed = removeWorkflowStepAt(movedUp, 1)
        assertEquals(listOf(s1, s2), removed)

        // Never delete the final remaining step
        val single = listOf(s1)
        assertEquals(single, removeWorkflowStepAt(single, 0))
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
