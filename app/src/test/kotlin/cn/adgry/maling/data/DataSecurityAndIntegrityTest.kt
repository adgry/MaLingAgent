package cn.adgry.maling.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class DataSecurityAndIntegrityTest {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun createZipBytes(entries: List<Pair<String, ByteArray>>): ByteArray {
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

    private val validSkillMd = """
        ---
        name: demo-skill
        description: Safe demo skill
        ---
        # Demo Skill Body
    """.trimIndent().toByteArray(Charsets.UTF_8)

    // ============ P0-1: SkillRepo Zip-Slip & Zip-Bomb ============

    @Test
    fun skillRepoInstallsSafeSkillPackAndPreservesDisabledFlag() {
        val tmpDir = Files.createTempDirectory("maling_skill_ok").toFile()
        try {
            val repo = SkillRepo(File(tmpDir, "skills"))
            val zipFile = File(tmpDir, "demo.skill")
            zipFile.writeBytes(
                createZipBytes(
                    listOf(
                        ".disabled" to "off".toByteArray(),
                        "SKILL.md" to validSkillMd,
                        "references/guide.md" to "Guide content".toByteArray(),
                    ),
                ),
            )
            val res = repo.installFromZipFile(zipFile)
            assertTrue("Expected valid skill zip to install: ${res.exceptionOrNull()}", res.isSuccess)
            val sk = res.getOrThrow()
            assertEquals("demo-skill", sk.name)
            assertFalse("Skill with .disabled entry must be disabled", sk.enabled)
            assertEquals("Guide content", File(sk.dir, "references/guide.md").readText())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun skillRepoBlocksZipSlipAndZipBombLimits() {
        val tmpDir = Files.createTempDirectory("maling_skill_sec").toFile()
        try {
            val skillsRoot = File(tmpDir, "skills")
            val repo = SkillRepo(skillsRoot)
            val outsideSentinel = File(tmpDir, "pwned.txt")

            // 1. Relative traversal Zip-Slip in .skill zip
            val evilZip1 = File(tmpDir, "evil1.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to validSkillMd,
                            "../../pwned.txt" to "owned".toByteArray(),
                        ),
                    ),
                )
            }
            val r1 = repo.installFromZipFile(evilZip1)
            assertTrue("Expected Zip-Slip to fail", r1.isFailure)
            assertTrue(r1.exceptionOrNull() is SecurityException)
            assertFalse("Zip-Slip must never write outside skills root", outsideSentinel.exists())

            // 2. Windows backslash traversal & absolute path Zip-Slip
            val evilZip2 = File(tmpDir, "evil2.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to validSkillMd,
                            "sub\\..\\..\\..\\pwned.txt" to "owned".toByteArray(),
                        ),
                    ),
                )
            }
            assertTrue(repo.installFromZipFile(evilZip2).isFailure)
            assertFalse(outsideSentinel.exists())

            val evilZipAbs = File(tmpDir, "evil_abs.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to validSkillMd,
                            "/etc/passwd" to "owned".toByteArray(),
                        ),
                    ),
                )
            }
            assertTrue(repo.installFromZipFile(evilZipAbs).isFailure)

            // 3. GitHub-prefixed zip stream Zip-Slip: repo-main/a/../../../pwned.txt
            val ghEvilBytes = createZipBytes(
                listOf(
                    "repo-main/SKILL.md" to validSkillMd,
                    "repo-main/a/../../../pwned.txt" to "owned".toByteArray(),
                ),
            )
            val rGh = repo.installFromZipStream(
                input = ByteArrayInputStream(ghEvilBytes),
                stripPrefix = "repo-main/",
                allowDotFiles = false,
            )
            assertTrue("Expected GitHub zip stream traversal to fail", rGh.isFailure)
            assertTrue(rGh.exceptionOrNull() is SecurityException)
            assertFalse(outsideSentinel.exists())

            // 4. Zip bomb: entry count limit
            val manyEntries = buildList {
                add("SKILL.md" to validSkillMd)
                for (i in 1..15) add("f$i.txt" to "a".toByteArray())
            }
            val rCount = repo.installFromZipStream(
                input = ByteArrayInputStream(createZipBytes(manyEntries)),
                maxEntries = 10,
            )
            assertTrue("Expected entry count cap to reject zip", rCount.isFailure)
            assertTrue(rCount.exceptionOrNull() is SecurityException)

            // 5. Zip bomb: uncompressed total bytes cap
            val bigPayload = ByteArray(24 * 1024) { 0 }
            val rSize = repo.installFromZipStream(
                input = ByteArrayInputStream(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to validSkillMd,
                            "bomb.bin" to bigPayload,
                        ),
                    ),
                ),
                maxBytes = 4096L,
            )
            assertTrue("Expected total uncompressed byte cap to reject zip bomb", rSize.isFailure)
            assertTrue(rSize.exceptionOrNull() is SecurityException)

            // Staging directories must be cleaned up on failure
            val leftoverStages = skillsRoot.listFiles { f -> f.name.startsWith(".stage_") } ?: emptyArray()
            assertEquals(0, leftoverStages.size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ P0-3 + S3: WorkspaceRepo Containment, Delete Guard, Import, Preview, Editor Helpers ============

    @Test
    fun workspaceRepoEnforcesContainmentDeleteGuardSanitizedImportPreviewAndEditorOps() {
        val tmpDir = Files.createTempDirectory("maling_ws_test").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val siblingDir = File(tmpDir, "workspace_evil").apply { mkdirs() }
            val siblingFile = File(siblingDir, "secret.txt").apply { writeText("do-not-touch") }
            val repo = WorkspaceRepo(wsRoot)

            // Sibling prefix bypass must be blocked
            assertFalse(repo.isWorkspacePath(siblingDir.absolutePath))
            assertFalse(repo.isWorkspacePath(siblingFile.absolutePath))
            assertTrue(repo.isWorkspacePath(wsRoot.absolutePath))
            assertEquals(wsRoot.canonicalFile, repo.resolve("../workspace_evil/secret.txt").canonicalFile)

            // Populate workspace files
            assertTrue(repo.writeTextFile("notes.txt", "hello workspace").isSuccess)
            assertTrue(repo.writeTextFile("sub/code.kt", "fun main() = Unit").isSuccess)

            // Delete guard: "", ".", "./", "/", "../", "../workspace_evil", "sub/.." MUST NOT delete workspace or sibling!
            assertFalse(repo.delete(""))
            assertFalse(repo.delete("   "))
            assertFalse(repo.delete("."))
            assertFalse(repo.delete("./"))
            assertFalse(repo.delete("/"))
            assertFalse(repo.delete("../"))
            assertFalse(repo.delete("../workspace_evil"))
            assertFalse(repo.delete("sub/.."))
            assertTrue("notes.txt must survive blocked delete calls", File(wsRoot, "notes.txt").isFile)
            assertTrue("Sibling secret must survive blocked delete calls", siblingFile.isFile)

            // SAF filename sanitization & importStream
            assertEquals("report.pdf", WorkspaceRepo.sanitizeImportFileName("../../dir/report.pdf", 100L))
            assertEquals("file_100", WorkspaceRepo.sanitizeImportFileName("..", 100L))
            assertEquals("file_100", WorkspaceRepo.sanitizeImportFileName(".", 100L))
            assertEquals("file_100", WorkspaceRepo.sanitizeImportFileName("  \u0000\n\r ", 100L))
            assertFalse(WorkspaceRepo.sanitizeImportFileName("bad\nname\u0000.txt", 100L).any { it.code < 0x20 })

            val imp1 = repo.importStream("../../evil/doc.txt", ByteArrayInputStream("v1".toByteArray())).getOrThrow()
            assertEquals("doc.txt", imp1.name)
            assertEquals(wsRoot.canonicalFile, imp1.file.parentFile?.canonicalFile)
            val imp2 = repo.importStream("doc.txt", ByteArrayInputStream("v2".toByteArray())).getOrThrow()
            assertEquals("doc(1).txt", imp2.name)

            // Bounded textPreview caps reading size instead of unbounded readText()
            val bigTextFile = File(wsRoot, "large.log")
            bigTextFile.writeText("A".repeat(300 * 1024))
            val preview = WorkspaceRepo.textPreview(bigTextFile)
            assertTrue("Expected truncation notice for >256KB file", preview.contains("仅预览前"))
            assertTrue(preview.length < 270 * 1024)

            // isTextFile rejects small (<64B) binary files and accepts small UTF-8 text
            val binFile = File(wsRoot, "small.bin").apply { writeBytes(byteArrayOf(0x00, 0x01, 0x02, 0xFF.toByte())) }
            val txtNoExt = File(wsRoot, "README").apply { writeText("hello 你好\n") }
            assertFalse(repo.isTextFile(WorkspaceRepo.Entry(binFile, binFile.name, binFile.length(), 0L, false, "small.bin")))
            assertTrue(repo.isTextFile(WorkspaceRepo.Entry(txtNoExt, txtNoExt.name, txtNoExt.length(), 0L, false, "README")))

            // S3 writeTextFile + rename + move + search
            assertTrue(repo.writeTextFile("../escape.txt", "nope").isFailure)
            assertTrue(repo.writeTextFile("", "nope").isFailure)
            val updated = repo.writeTextFile("sub/code.kt", "fun main() = println(1)").getOrThrow()
            assertEquals("fun main() = println(1)", updated.file.readText())

            assertTrue(repo.rename("sub/code.kt", "../escape.kt").isFailure)
            assertTrue(repo.rename("sub/code.kt", "bad/name.kt").isFailure)
            assertTrue(repo.rename("sub/code.kt", "..").isFailure)
            val renamed = repo.rename("sub/code.kt", "app.kt").getOrThrow()
            assertEquals("sub/app.kt", renamed.relativePath)
            assertTrue(File(wsRoot, "sub/app.kt").isFile)

            assertTrue(repo.createDir("dest"))
            val moved = repo.move("sub/app.kt", "dest").getOrThrow()
            assertEquals("dest/app.kt", moved.relativePath)

            val hits = repo.search("app.kt")
            assertEquals(1, hits.size)
            assertEquals("dest/app.kt", hits.first().relativePath)

            assertTrue(repo.delete("notes.txt"))
            assertFalse(File(wsRoot, "notes.txt").exists())
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ P0-4 + S2: SessionRepo Atomic Save, ID Sanitization, Pin Sorting ============

    @Test
    fun sessionRepoValidatesIdsSavesAtomicallyAndSortsPinnedFirst() {
        val tmpDir = Files.createTempDirectory("maling_session_test").toFile()
        try {
            val sessionsDir = File(tmpDir, "sessions")
            val repo = SessionRepo(sessionsDir)

            // Reject invalid / traversal session IDs
            assertFalse(SessionRepo.isValidSessionId("../evil"))
            assertFalse(SessionRepo.isValidSessionId("a/b"))
            assertFalse(SessionRepo.isValidSessionId(""))
            assertFalse(SessionRepo.isValidSessionId("has space"))
            assertTrue(SessionRepo.isValidSessionId("imp_1234-abcd_XYZ"))
            assertNull(repo.get("../evil"))
            var threw = false
            try {
                repo.save(ChatSession(id = "../evil"))
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Saving session with invalid ID must throw", threw)

            // Pin sorting: pinned desc by updatedAt first, then unpinned desc by updatedAt
            repo.save(ChatSession(id = "u_old", title = "Unpinned Old", updatedAt = 100L, pinned = false))
            repo.save(ChatSession(id = "u_new", title = "Unpinned New", updatedAt = 500L, pinned = false))
            repo.save(ChatSession(id = "p_old", title = "Pinned Old", updatedAt = 200L, pinned = true))
            repo.save(ChatSession(id = "p_new", title = "Pinned New", updatedAt = 300L, pinned = true))

            val ordered = repo.list()
            assertEquals(listOf("p_new", "p_old", "u_new", "u_old"), ordered.map { it.id })

            // Search across titles and messages
            repo.save(
                ChatSession(
                    id = "s_msg",
                    title = "Random",
                    messages = listOf(Message(id = "m1", role = "user", content = "HarmonyOS proxy guide")),
                    updatedAt = 50L,
                ),
            )
            assertEquals(listOf("s_msg"), repo.search("HarmonyOS").map { it.id })

            // Concurrent writes to the same session must never corrupt JSON or leave .tmp files
            val pool = Executors.newFixedThreadPool(6)
            try {
                val tasks = (1..24).map { i ->
                    Callable {
                        repo.save(
                            ChatSession(
                                id = "concurrent_1",
                                title = "Iter $i",
                                messages = listOf(Message(id = "m_$i", role = "user", content = "payload-$i-" + "x".repeat(200))),
                                updatedAt = 1000L + i,
                                pinned = (i % 2 == 0),
                            ),
                        )
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }
            val loaded = repo.get("concurrent_1")
            assertNotNull("Concurrent atomic saves must always yield valid readable JSON", loaded)
            assertTrue(loaded!!.title.startsWith("Iter "))
            val leftovers = sessionsDir.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") } ?: emptyArray()
            assertEquals(0, leftovers.size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ P1-10: CharacterRepo & ChatImporter JsonNull Guards ============

    @Test
    fun characterRepoAndChatImporterGuardAgainstJsonNullAndTraversal() {
        val tmpDir = Files.createTempDirectory("maling_import_test").toFile()
        try {
            // CharacterRepo: JsonNull must never become literal "null" or disable lore
            val charDir = File(tmpDir, "characters")
            CharacterRepo.initForTest(charDir)
            val cardJson = """
                {
                  "data": {
                    "name": "Alice",
                    "description": null,
                    "personality": "Kind",
                    "scenario": null,
                    "first_mes": null,
                    "tags": [null, "assistant", null],
                    "alternate_greetings": [null, "Hi!"],
                    "character_book": {
                      "name": null,
                      "entries": [
                        {"keys": [null, "magic"], "content": "Lore text", "enabled": null, "insertion_order": 5},
                        null
                      ]
                    }
                  }
                }
            """.trimIndent()
            val card = CharacterRepo.importFromJson(cardJson)
            assertNotNull(card)
            assertEquals("Alice", card!!.name)
            assertEquals("", card.description)
            assertEquals("", card.scenario)
            assertEquals("", card.firstMes)
            assertEquals(listOf("assistant"), card.tags)
            assertEquals(listOf("Hi!"), card.alternateGreetings)
            assertNotNull(card.characterBook)
            assertEquals("", card.characterBook!!.name)
            assertEquals(1, card.characterBook!!.entries.size)
            assertEquals(listOf("magic"), card.characterBook!!.entries[0].keys)
            assertTrue("enabled: null must default to true", card.characterBook!!.entries[0].enabled)
            assertEquals(5, card.characterBook!!.entries[0].insertionOrder)

            // Avatar path traversal blocked
            File(tmpDir, "outside.png").writeBytes(byteArrayOf(1, 2, 3))
            assertNull(CharacterRepo.avatarFile(card.copy(avatar = "../outside.png")))
            assertNull(CharacterRepo.avatarFile(card.copy(avatar = "/etc/passwd")))

            // ChatImporter: generic JSON containing substring "\"sessions\"" must NOT misroute to Chatbox
            val repo = SessionRepo(File(tmpDir, "sessions"))
            val genericWithKeyword = """
                {
                  "title": "Dev notes",
                  "messages": [
                    {"role": "user", "content": "Check \"sessions\" field in logs"},
                    {"role": "assistant", "content": null},
                    null,
                    {"role": "assistant", "content": [{"text": "Done!"}]}
                  ]
                }
            """.trimIndent()
            val gRes = ChatImporter.importJsonText(genericWithKeyword, repo)
            assertEquals(1, gRes.sessions)
            assertEquals(2, gRes.messages)

            // ChatImporter: Chatbox v1.x contentParts + null elements
            val chatboxJson = """
                {
                  "sessions": [
                    null,
                    {"name": null, "messages": null},
                    {
                      "name": "CB Chat",
                      "messages": [
                        {"role": "user", "content": null, "contentParts": [{"type": "text", "text": "Hello from v1"}]},
                        {"role": "assistant", "content": "Reply ok"}
                      ]
                    }
                  ]
                }
            """.trimIndent()
            val cbRes = ChatImporter.importJsonText(chatboxJson, repo)
            assertEquals(1, cbRes.sessions)
            assertEquals(2, cbRes.messages)

            // ChatImporter.parseUiMessage with JsonNull fields
            val uiMsgObj = json.parseToJsonElement(
                """
                {
                  "role": "assistant",
                  "modelId": null,
                  "createdAt": null,
                  "parts": [
                    null,
                    {"type": "UIMessagePart.Text", "text": "Hello"},
                    {"type": "UIMessagePart.Reasoning", "reasoning": null},
                    {"type": "UIMessagePart.Tool", "toolName": "fs_read", "output": null}
                  ]
                }
                """.trimIndent(),
            ).jsonObject
            val parsedUi = ChatImporter.parseUiMessage(uiMsgObj)
            assertNotNull(parsedUi)
            assertEquals("Hello", parsedUi!!.content)
            assertNull(parsedUi.thinking)
            assertEquals("fs_read", parsedUi.toolName)
            assertNull(parsedUi.toolResult)
            assertNull(parsedUi.model)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ P2-2 + Schema Compatibility: SettingsRepo & Models ============

    @Test
    fun settingsRepoBacksUpCorruptJsonAndPreservesAdditiveModelsSchema() {
        val tmpDir = Files.createTempDirectory("maling_settings_test").toFile()
        try {
            val corruptRaw = """{"providers": [{"id": "p1", "apiKey": "broken..."""
            val recovered = SettingsRepo.decodeOrRecover(corruptRaw, tmpDir, nowMs = 1700000000123L)
            assertEquals(AppSettings(), recovered)
            val backupFile = File(tmpDir, "settings.corrupt.1700000000123.json")
            assertTrue("Corrupted settings must be backed up before fallback", backupFile.isFile)
            assertEquals(corruptRaw, backupFile.readText(Charsets.UTF_8))

            // Additive Models.kt schema round-trip + backward compatibility
            val rich = AppSettings(
                providers = listOf(
                    ProviderConfig(
                        id = "p1",
                        name = "Gateway",
                        proxyUrl = "http://127.0.0.1:7890",
                        customHeaders = mapOf("X-Org" to "team-a"),
                    ),
                ),
                globalProxyUrl = "socks5://127.0.0.1:1080",
                keepScreenOnWhileRunning = true,
                autoInjectMemory = false,
                promptTemplates = listOf(
                    PromptTemplate(id = "tpl-1", title = "代码审查", content = "请审查以下代码", category = "编程"),
                ),
            )
            val encoded = json.encodeToString(AppSettings.serializer(), rich)
            val decoded = SettingsRepo.decodeOrRecover(encoded, tmpDir)
            assertEquals("socks5://127.0.0.1:1080", decoded.globalProxyUrl)
            assertTrue(decoded.keepScreenOnWhileRunning)
            assertFalse(decoded.autoInjectMemory)
            assertEquals(1, decoded.promptTemplates.size)
            assertEquals("代码审查", decoded.promptTemplates[0].title)
            assertEquals("http://127.0.0.1:7890", decoded.providers[0].proxyUrl)
            assertEquals(mapOf("X-Org" to "team-a"), decoded.providers[0].customHeaders)

            val session = ChatSession(
                id = "s1",
                pinned = true,
                temperature = 0.7f,
                topP = 0.9f,
                maxTokens = 4096,
                contextBoundaryMsgId = "msg-42",
            )
            val sDecoded = json.decodeFromString<ChatSession>(json.encodeToString(ChatSession.serializer(), session))
            assertTrue(sDecoded.pinned)
            assertEquals(0.7f, sDecoded.temperature)
            assertEquals(0.9f, sDecoded.topP)
            assertEquals(4096, sDecoded.maxTokens)
            assertEquals("msg-42", sDecoded.contextBoundaryMsgId)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ Wave 6B: Schema Round-Trip, Legacy Compat & Folder/Tag Search ============

    @Test
    fun wave6bSchemaRoundTripLegacyCompatAndFolderTagSearch() {
        val tmpDir = Files.createTempDirectory("maling_wave6b_schema_test").toFile()
        try {
            val sessionsDir = File(tmpDir, "sessions")
            val repo = SessionRepo(sessionsDir)

            // 1. Round-trip all 5 new additive fields via JSON + SessionRepo
            val richSession = ChatSession(
                id = "w6b_rich",
                title = "Kernel Architecture Review",
                messages = listOf(
                    Message(
                        id = "m_pin",
                        role = "user",
                        content = "Keep this spec in context",
                        pinnedInContext = true,
                        excludedFromContext = false,
                    ),
                    Message(
                        id = "m_excl",
                        role = "assistant",
                        content = "Transient scratch reply",
                        pinnedInContext = false,
                        excludedFromContext = true,
                    ),
                ),
                updatedAt = 2000L,
                pinned = true,
                pinnedWorkspaceFiles = listOf("docs/spec.md", "src/Main.kt"),
                folder = "工作项目",
                tags = listOf("Kotlin", "Architecture"),
            )
            repo.save(richSession)
            val loadedRich = repo.get("w6b_rich")
            assertNotNull(loadedRich)
            assertEquals(listOf("docs/spec.md", "src/Main.kt"), loadedRich!!.pinnedWorkspaceFiles)
            assertEquals("工作项目", loadedRich.folder)
            assertEquals(listOf("Kotlin", "Architecture"), loadedRich.tags)
            assertEquals(2, loadedRich.messages.size)
            assertTrue(loadedRich.messages[0].pinnedInContext)
            assertFalse(loadedRich.messages[0].excludedFromContext)
            assertFalse(loadedRich.messages[1].pinnedInContext)
            assertTrue(loadedRich.messages[1].excludedFromContext)

            // 2. Legacy JSON without any of the 5 new Wave 6B fields must deserialize with safe defaults
            val legacyJson = """
                {
                  "id": "w6b_legacy",
                  "title": "Old v1.2 Session",
                  "messages": [
                    {"id": "lm1", "role": "user", "content": "Hello from legacy"}
                  ],
                  "createdAt": 1000,
                  "updatedAt": 1500
                }
            """.trimIndent()
            File(sessionsDir, "w6b_legacy.json").writeText(legacyJson, Charsets.UTF_8)
            val loadedLegacy = repo.get("w6b_legacy")
            assertNotNull("Legacy session JSON must decode cleanly", loadedLegacy)
            assertEquals("Old v1.2 Session", loadedLegacy!!.title)
            assertEquals("", loadedLegacy.folder)
            assertEquals(emptyList<String>(), loadedLegacy.tags)
            assertEquals(emptyList<String>(), loadedLegacy.pinnedWorkspaceFiles)
            assertEquals(1, loadedLegacy.messages.size)
            assertFalse(loadedLegacy.messages[0].pinnedInContext)
            assertFalse(loadedLegacy.messages[0].excludedFromContext)

            // 3. SessionRepo.search matches folder & tags (case-insensitive, with or without '#')
            repo.save(
                ChatSession(
                    id = "w6b_other",
                    title = "Daily Notes",
                    updatedAt = 3000L,
                    pinned = false,
                    folder = "Learning",
                    tags = listOf("Rust", "kotlin-notes"),
                ),
            )
            assertEquals(listOf("w6b_rich"), repo.search("工作项目").map { it.id })
            assertEquals(listOf("w6b_other"), repo.search("learning").map { it.id })
            assertEquals(listOf("w6b_rich"), repo.search("#architecture").map { it.id })
            assertEquals(listOf("w6b_rich", "w6b_other"), repo.search("kotlin").map { it.id })
            assertEquals(listOf("w6b_rich", "w6b_other"), repo.search("#kotlin").map { it.id })
            assertEquals(listOf("w6b_legacy"), repo.search("Hello from legacy").map { it.id })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ Wave 9 P0 #3: Symlink-Safe WorkspaceRepo.delete ============

    @Test
    fun workspaceRepoDeleteUnlinksInternalSymlinkWithoutTouchingTargetAndNeverFollowsExternalSymlink() {
        val tmpDir = Files.createTempDirectory("maling_ws_symlink_del").toFile()
        val externalDir = Files.createTempDirectory("maling_ws_external_target").toFile()
        try {
            val wsRoot = File(tmpDir, "workspace").apply { mkdirs() }
            val repo = WorkspaceRepo(wsRoot)

            // (a) Internal symlink: sub/link -> real_dir
            val realDir = File(wsRoot, "real_dir").apply { mkdirs() }
            val realFile = File(realDir, "precious.txt").apply { writeText("keep-me") }
            val subDir = File(wsRoot, "sub").apply { mkdirs() }
            val internalLink = subDir.toPath().resolve("link")
            Files.createSymbolicLink(internalLink, realDir.toPath())

            // Deleting through an intermediate symlink ("sub/link/precious.txt") must be refused
            assertFalse(repo.delete("sub/link/precious.txt"))
            assertTrue("Target file must survive intermediate symlink delete attempt", realFile.isFile)

            // Deleting the internal symlink itself must remove ONLY sub/link and preserve real_dir + its files
            assertTrue(repo.delete("sub/link"))
            assertFalse("Symlink sub/link should be unlinked", Files.isSymbolicLink(internalLink))
            assertFalse("Symlink sub/link should no longer exist", Files.exists(internalLink, java.nio.file.LinkOption.NOFOLLOW_LINKS))
            assertTrue("Target directory real_dir must remain intact", realDir.isDirectory)
            assertTrue("Target file real_dir/precious.txt must remain intact", realFile.isFile)
            assertEquals("keep-me", realFile.readText(Charsets.UTF_8))

            // (b) Directory containing an external symlink: sub/escape -> externalTempDir
            val externalFile = File(externalDir, "outside_secret.txt").apply { writeText("never-delete") }
            val externalNested = File(externalDir, "nested").apply { mkdirs() }
            val externalNestedFile = File(externalNested, "data.txt").apply { writeText("safe") }
            val localFile = File(subDir, "local.txt").apply { writeText("removable") }
            val escapeLink = subDir.toPath().resolve("escape")
            Files.createSymbolicLink(escapeLink, externalDir.toPath())

            // Also include a broken/dangling symlink inside sub/
            val danglingLink = subDir.toPath().resolve("dangling")
            Files.createSymbolicLink(danglingLink, File(tmpDir, "does_not_exist").toPath())

            assertTrue("Deleting sub/ containing external & dangling symlinks must succeed", repo.delete("sub"))
            assertFalse("sub/ directory should be removed", subDir.exists())
            assertFalse("sub/local.txt should be removed", localFile.exists())
            assertTrue("External target directory must remain untouched", externalDir.isDirectory)
            assertTrue("External target file must remain untouched", externalFile.isFile)
            assertEquals("never-delete", externalFile.readText(Charsets.UTF_8))
            assertTrue("External nested file must remain untouched", externalNestedFile.isFile)

            // Direct dangling symlink removal at root level
            val rootDangling = wsRoot.toPath().resolve("broken_link")
            Files.createSymbolicLink(rootDangling, File(tmpDir, "missing_target").toPath())
            assertTrue("Deleting a direct dangling symlink must succeed", repo.delete("broken_link"))
            assertFalse(Files.exists(rootDangling, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        } finally {
            tmpDir.deleteRecursively()
            externalDir.deleteRecursively()
        }
    }
}
