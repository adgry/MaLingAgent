package cn.adgry.maling.data

import cn.adgry.maling.ui.components.PINNED_FILES_MAX_TOTAL_BYTES
import cn.adgry.maling.ui.components.PINNED_FILE_MAX_SINGLE_BYTES
import cn.adgry.maling.ui.components.canPinAdditional
import cn.adgry.maling.ui.components.computePinnedBudget
import cn.adgry.maling.ui.components.scanWorkspaceCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.util.Calendar
import java.util.zip.ZipFile

class SessionOrganizationTest {

    // ============ Folder & Tag Normalization ============

    @Test
    fun normalizeFolderNameTrimsCollapsesStripsControlCharsAndCapsLength() {
        assertEquals("", BatchExportHelper.normalizeFolderName(null))
        assertEquals("", BatchExportHelper.normalizeFolderName("   \t\n  "))
        assertEquals("项目 开发", BatchExportHelper.normalizeFolderName("  项目\t\n   开发 \u0000\u001B "))
        val overLong = "ABCDEFGHIJKLMNOPQRSTUVWXYZ123456"
        val normalized = BatchExportHelper.normalizeFolderName(overLong)
        assertEquals(BatchExportHelper.MAX_FOLDER_LENGTH, normalized.length)
        assertEquals(overLong.take(24), normalized)

        val cjkLong = "这是一个非常非常非常非常非常非常非常非常长的分组名称超出二十四字"
        assertEquals(24, BatchExportHelper.normalizeFolderName(cjkLong).length)
    }

    @Test
    fun normalizeTagsStripsHashesDedupsCaseInsensitivelyAndCapsCountAndLength() {
        val raw = listOf(
            "  #Kotlin ",
            "##kotlin",
            "  ",
            "#UI\u0000设计  ",
            "A".repeat(25),
            "tag3",
            "tag4",
            "tag5",
            "tag6",
            "tag7_overflow",
        )
        val tags = BatchExportHelper.normalizeTags(raw)
        assertEquals(6, tags.size)
        assertEquals("Kotlin", tags[0]) // preserves first-seen casing
        assertEquals("UI设计", tags[1])
        assertEquals("A".repeat(16), tags[2])
        assertEquals("tag3", tags[3])
        assertEquals("tag4", tags[4])
        assertEquals("tag5", tags[5])

        val parsed = BatchExportHelper.parseTagsInput("#开发，#AI; 开发, \n 测试")
        assertEquals(listOf("开发", "AI", "测试"), parsed)
    }

    // ============ Combined Session Filtering & Grouping ============

    @Test
    fun filterSessionsSupportsQueryFolderTagPinnedAndCombinedCriteria() {
        val s1 = ChatSession(
            id = "s1",
            title = "Mate 80 架构设计",
            pinned = true,
            updatedAt = 3000L,
            messages = listOf(
                Message(id = "m1", role = "user", content = "讨论 HarmonyOS 适配"),
                Message(id = "m2", role = "tool", content = "SECRET_TOOL_OUTPUT_ONLY"),
            ),
        )
        val s2 = ChatSession(
            id = "s2",
            title = "周报整理",
            pinned = false,
            updatedAt = 2000L,
            messages = listOf(Message(id = "m3", role = "assistant", content = "本周完成离线图表")),
        )
        val s3 = ChatSession(
            id = "s3",
            title = "Python 脚本调试",
            pinned = true,
            updatedAt = 1000L,
            messages = listOf(Message(id = "m4", role = "user", content = "修复 PRoot 沙箱")),
        )
        val all = listOf(s1, s2, s3)
        val folders = mapOf("s1" to "开发", "s2" to "办公", "s3" to "开发")
        val tags = mapOf(
            "s1" to listOf("Android", "架构"),
            "s2" to listOf("周报"),
            "s3" to listOf("android", "Python"),
        )

        // Empty filter returns all
        assertEquals(listOf("s1", "s2", "s3"), BatchExportHelper.filterSessions(all).map { it.id })

        // Pinned only
        assertEquals(
            listOf("s1", "s3"),
            BatchExportHelper.filterSessions(all, pinnedOnly = true).map { it.id },
        )

        // Folder filter
        assertEquals(
            listOf("s1", "s3"),
            BatchExportHelper.filterSessions(all, folderFilter = "开发", folderOf = { folders[it.id].orEmpty() }).map { it.id },
        )

        // Case-insensitive tag filter with leading '#'
        assertEquals(
            listOf("s1", "s3"),
            BatchExportHelper.filterSessions(all, tagFilter = "#ANDROID", tagsOf = { tags[it.id].orEmpty() }).map { it.id },
        )

        // Query matches message content but ignores tool-role payloads
        assertEquals(
            listOf("s1"),
            BatchExportHelper.filterSessions(all, query = "HarmonyOS").map { it.id },
        )
        assertTrue(BatchExportHelper.filterSessions(all, query = "SECRET_TOOL_OUTPUT_ONLY").isEmpty())

        // Combined: pinned + folder + tag + query
        assertEquals(
            listOf("s3"),
            BatchExportHelper.filterSessions(
                sessions = all,
                query = "PRoot",
                folderFilter = "开发",
                tagFilter = "android",
                pinnedOnly = true,
                folderOf = { folders[it.id].orEmpty() },
                tagsOf = { tags[it.id].orEmpty() },
            ).map { it.id },
        )

        // Distinct folders & frequency-ordered tags
        assertEquals(listOf("办公", "开发"), BatchExportHelper.collectDistinctFolders(all) { folders[it.id].orEmpty() })
        val distinctTags = BatchExportHelper.collectDistinctTags(all) { tags[it.id].orEmpty() }
        assertEquals("Android", distinctTags.first()) // frequency 2 beats frequency 1
    }

    @Test
    fun groupSessionsForDrawerBucketsPinnedAndRelativeDatesAccurately() {
        val cal = Calendar.getInstance().apply {
            set(2026, Calendar.NOVEMBER, 28, 15, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val now = cal.timeInMillis
        val dayMs = 86_400_000L

        val sPinned = ChatSession(id = "pin", title = "Pinned", pinned = true, updatedAt = now - 30 * dayMs)
        val sToday = ChatSession(id = "today", title = "Today", updatedAt = now - 1000L)
        val sYesterday = ChatSession(id = "yest", title = "Yesterday", updatedAt = now - dayMs)
        val sWeek = ChatSession(id = "week", title = "Week", updatedAt = now - 4 * dayMs)
        val sOld = ChatSession(id = "old", title = "Old", updatedAt = now - 20 * dayMs)

        val groups = BatchExportHelper.groupSessionsForDrawer(
            listOf(sOld, sWeek, sYesterday, sToday, sPinned),
            nowMs = now,
        )
        assertEquals(listOf("置顶", "今天", "昨天", "7 天内", "更早"), groups.keys.toList())
        assertEquals(listOf("pin"), groups["置顶"]!!.map { it.id })
        assertEquals(listOf("today"), groups["今天"]!!.map { it.id })
        assertEquals(listOf("yest"), groups["昨天"]!!.map { it.id })
        assertEquals(listOf("week"), groups["7 天内"]!!.map { it.id })
        assertEquals(listOf("old"), groups["更早"]!!.map { it.id })
    }

    // ============ Batch ZIP Export Sanitization, Uniqueness & Round-Trip ============

    @Test
    fun exportSessionsToZipSanitizesNamesDeduplicatesCollisionsAndPreservesExactContents() {
        val tmpDir = Files.createTempDirectory("maling_batch_zip").toFile()
        try {
            val destZip = File(tmpDir, "exports/sessions_batch.zip")

            // Empty list must fail cleanly
            assertTrue(
                BatchExportHelper.exportSessionsToZip(emptyList(), destZip, { "" }, { "" }).isFailure,
            )

            val s1 = ChatSession(id = "id-1", title = "../../etc/passwd")
            val s2 = ChatSession(id = "id-2", title = "项目规划")
            val s3 = ChatSession(id = "id-3", title = "项目规划") // exact duplicate title
            val s4 = ChatSession(id = "id-4", title = "   ") // blank title -> fallback id
            val s5 = ChatSession(id = "id-5", title = "a:b*c?d<e>f|g")

            val res = BatchExportHelper.exportSessionsToZip(
                sessions = listOf(s1, s2, s3, s4, s5),
                destZip = destZip,
                markdownOf = { "# ${it.id}\n你好，${it.title}" },
                jsonOf = { """{"id":"${it.id}"}""" },
            )
            assertTrue("ZIP export must succeed: ${res.exceptionOrNull()}", res.isSuccess)
            val outZip = res.getOrThrow()
            assertTrue(outZip.isFile && outZip.length() > 0L)

            // Verify zero leftover temp/bak files in export directory
            val leftovers = outZip.parentFile!!.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") }
                ?: emptyArray()
            assertEquals(0, leftovers.size)

            ZipFile(outZip).use { zf ->
                val entries = zf.entries().asSequence().toList()
                val names = entries.map { it.name }
                // 5 sessions * 2 formats + 1 manifest.txt = 11 entries
                assertEquals(11, names.size)
                assertTrue(names.contains("manifest.txt"))

                // Every entry must be strictly free of traversal / absolute path / backslashes
                for (name in names) {
                    assertFalse("No traversal allowed: $name", name.contains(".."))
                    assertFalse("No leading slash allowed: $name", name.startsWith("/"))
                    assertFalse("No backslash allowed: $name", name.contains('\\'))
                }

                // Duplicate titles must produce distinct files
                assertTrue(names.contains("markdown/项目规划.md"))
                assertTrue(names.contains("markdown/项目规划_2.md"))
                assertTrue(names.contains("json/项目规划.json"))
                assertTrue(names.contains("json/项目规划_2.json"))
                assertTrue(names.contains("markdown/session_id-4.md"))

                // Verify exact UTF-8 round-trip content
                val md2 = zf.getInputStream(zf.getEntry("markdown/项目规划.md")).readBytes().toString(StandardCharsets.UTF_8)
                val md3 = zf.getInputStream(zf.getEntry("markdown/项目规划_2.md")).readBytes().toString(StandardCharsets.UTF_8)
                assertEquals("# id-2\n你好，项目规划", md2)
                assertEquals("# id-3\n你好，项目规划", md3)

                val j1Name = names.first { it.startsWith("json/") && zf.getInputStream(zf.getEntry(it)).readBytes().toString(StandardCharsets.UTF_8).contains("id-1") }
                assertFalse(j1Name.contains(".."))
            }

            // Re-exporting over an existing ZIP atomically overwrites cleanly (with open-FD fsync & zero temp leftovers)
            val res2 = BatchExportHelper.exportSessionsToZip(
                sessions = listOf(s2),
                destZip = destZip,
                markdownOf = { "# updated" },
                jsonOf = { """{"ok":true}""" },
            )
            assertTrue(res2.isSuccess)
            val postOverwriteLeftovers = destZip.parentFile!!.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") }
                ?: emptyArray()
            assertEquals(0, postOverwriteLeftovers.size)
            ZipFile(destZip).use { zf ->
                assertEquals(3, zf.size())
                val updatedMd = zf.getInputStream(zf.getEntry("markdown/项目规划.md")).readBytes().toString(StandardCharsets.UTF_8)
                val updatedJson = zf.getInputStream(zf.getEntry("json/项目规划.json")).readBytes().toString(StandardCharsets.UTF_8)
                val manifest = zf.getInputStream(zf.getEntry("manifest.txt")).readBytes().toString(StandardCharsets.UTF_8)
                assertEquals("# updated", updatedMd)
                assertEquals("""{"ok":true}""", updatedJson)
                assertTrue("Manifest must reflect exported session count", manifest.contains("Count: 1"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ PinnedFilesPickerSheet Pure Budget & Scanner Guards ============

    @Test
    fun pinnedFilesScannerAndBudgetEnforceSingleAndTotalCapsAndBlockBinaryAndSymlinks() {
        val tmpDir = Files.createTempDirectory("maling_pin_scan").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val outsideFile = File(tmpDir, "outside_secret.txt").apply { writeText("secret") }

            File(wsRoot, "readme.md").writeText("hello world\n".repeat(100)) // ~1.2 KB
            File(wsRoot, "big_doc.txt").writeText("x".repeat((PINNED_FILE_MAX_SINGLE_BYTES + 512).toInt()))
            File(wsRoot, "photo.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x00, 0x01))
            File(wsRoot, ".hidden/secret.txt").apply {
                parentFile?.mkdirs()
                writeText("hidden")
            }
            runCatching {
                Files.createSymbolicLink(File(wsRoot, "escape_link.txt").toPath(), outsideFile.toPath())
            }

            val candidates = scanWorkspaceCandidates(wsRoot)
            val byPath = candidates.associateBy { it.relPath }

            assertFalse("Hidden dotdir must be skipped", byPath.containsKey(".hidden/secret.txt"))
            assertFalse("Symlink must be skipped", byPath.containsKey("escape_link.txt"))

            val readme = byPath["readme.md"]
            assertNotNull(readme)
            assertTrue(readme!!.isEligible)
            assertNull(canPinAdditional(0L, readme))

            val bigDoc = byPath["big_doc.txt"]
            assertNotNull(bigDoc)
            assertTrue(bigDoc!!.tooLarge)
            assertFalse(bigDoc.isEligible)
            assertNotNull(canPinAdditional(0L, bigDoc))

            val photo = byPath["photo.png"]
            assertNotNull(photo)
            assertTrue(photo!!.isBinary)
            assertFalse(photo.isEligible)
            assertNotNull(canPinAdditional(0L, photo))

            // Total 64 KB cap enforcement
            val budget = computePinnedBudget(candidates, listOf("readme.md"))
            assertEquals(readme.sizeBytes, budget.usedBytes)
            assertEquals(1, budget.pinnedCount)
            assertNotNull(canPinAdditional(PINNED_FILES_MAX_TOTAL_BYTES - 10L, readme))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
