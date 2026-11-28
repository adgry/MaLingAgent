package cn.adgry.maling.data

import org.junit.After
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

class LegacyStorageHardeningTest {

    @After
    fun tearDown() {
        KeyRotator.clock = { System.currentTimeMillis() }
        KeyRotator.clear()
    }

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

    private fun validSkillMd(name: String = "demo-skill", body: String = "# Body"): ByteArray = """
        ---
        name: $name
        description: Safe demo skill
        ---
        $body
    """.trimIndent().toByteArray(Charsets.UTF_8)

    // ============ #205 P0 #1: SettingsRepo no-op short-circuit ============

    @Test
    fun settingsRepoShortCircuitSkipsNoOpWritesOnlyWhenExistingValidSettingsUnchanged() {
        val base = AppSettings(globalProxyUrl = "http://127.0.0.1:7890")
        assertTrue(
            "Valid existing settings with no-op transform must skip write",
            SettingsRepo.shouldSkipWrite("""{"globalProxyUrl":"http://127.0.0.1:7890"}""", base, base),
        )
        assertFalse(
            "Missing DataStore key must persist initial settings",
            SettingsRepo.shouldSkipWrite(null, null, base),
        )
        assertFalse(
            "Corrupt existing payload must not short-circuit recovery write",
            SettingsRepo.shouldSkipWrite("{corrupt", null, AppSettings()),
        )
        assertFalse(
            "Actual change must not be skipped",
            SettingsRepo.shouldSkipWrite("""{"globalProxyUrl":"http://127.0.0.1:7890"}""", base, base.copy(autoCompact = false)),
        )
    }

    // ============ #205 P0 #3: SkillRepo skipped-entry ZIP bomb, caps & atomic swap ============

    @Test
    fun skillRepoDrainsSkippedZipEntriesCountingBytesAndChecksInterruption() {
        val tmpDir = Files.createTempDirectory("maling_skill_w14_bomb").toFile()
        try {
            val repo = SkillRepo(File(tmpDir, "skills"))
            val bigZeros = ByteArray(24 * 1024) { 0 }

            // 1. Skipped entry outside targetPrefix (subPath) must still count toward maxBytes!
            val outsideSubPathZip = createZipBytes(
                listOf(
                    "repo-main/other/bomb.bin" to bigZeros,
                    "repo-main/skills/demo/SKILL.md" to validSkillMd("demo"),
                ),
            )
            val rOutside = repo.installFromZipStream(
                input = ByteArrayInputStream(outsideSubPathZip),
                stripPrefix = "repo-main/",
                subPath = "skills/demo",
                allowDotFiles = false,
                maxBytes = 8 * 1024L,
            )
            assertTrue("Skipped non-matching prefix entry must trigger ZIP bomb cap", rOutside.isFailure)
            assertTrue(rOutside.exceptionOrNull() is SecurityException)

            // 2. Skipped hidden dotfile (.bomb) when allowDotFiles = false must still count toward maxBytes!
            val dotBombZip = createZipBytes(
                listOf(
                    "repo-main/.bomb" to bigZeros,
                    "repo-main/SKILL.md" to validSkillMd("demo"),
                ),
            )
            val rDot = repo.installFromZipStream(
                input = ByteArrayInputStream(dotBombZip),
                stripPrefix = "repo-main/",
                allowDotFiles = false,
                maxBytes = 8 * 1024L,
            )
            assertTrue("Skipped dotfile entry must trigger ZIP bomb cap", rDot.isFailure)
            assertTrue(rDot.exceptionOrNull() is SecurityException)

            // 3. Thread interruption must abort promptly
            val smallZip = createZipBytes(listOf("SKILL.md" to validSkillMd("demo")))
            Thread.currentThread().interrupt()
            val rInterrupted = try {
                repo.installFromZipStream(ByteArrayInputStream(smallZip))
            } finally {
                Thread.interrupted()
            }
            assertTrue("Interrupted thread must abort zip extraction", rInterrupted.isFailure)
            assertTrue(rInterrupted.exceptionOrNull() is InterruptedException)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun skillRepoEnforcesSkillMdSizeCapAtomicSwapRollbackAndCallTimeout() {
        val tmpDir = Files.createTempDirectory("maling_skill_w14_atomic").toFile()
        try {
            val skillsRoot = File(tmpDir, "skills")
            val repo = SkillRepo(skillsRoot)

            // callTimeout(90s) configured on githubBaseClient
            assertEquals(90_000, SkillRepo.githubBaseClient.callTimeoutMillis)

            // installFromGithub accepts explicit proxyUrl param cleanly without invoking runBlocking
            val badUrlRes = repo.installFromGithub("invalid_only_one_segment", proxyUrl = "")
            assertTrue(badUrlRes.isFailure)

            // install() rejects oversized SKILL.md (> 2 MB)
            val hugeBody = "x".repeat(SkillRepo.MAX_SKILL_MD_BYTES.toInt() + 1024)
            val hugeMd = """
                ---
                name: huge-skill
                description: too big
                ---
                $hugeBody
            """.trimIndent()
            val hugeRes = repo.install(hugeMd)
            assertTrue("Oversized SKILL.md must be rejected", hugeRes.isFailure)
            assertTrue(hugeRes.exceptionOrNull() is SecurityException)

            // list() skips oversized SKILL.md on disk without OOM
            val bloatedDir = File(skillsRoot, "bloated").apply { mkdirs() }
            File(bloatedDir, "SKILL.md").writeBytes(ByteArray(SkillRepo.MAX_SKILL_MD_BYTES.toInt() + 2048) { 'a'.code.toByte() })

            // Atomic swap replaces old auxiliary files cleanly and preserves previous version on failed upgrade
            val v1Zip = File(tmpDir, "v1.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to validSkillMd("swap-skill", "V1 body"),
                            "references/old.md" to "old-ref".toByteArray(),
                        ),
                    ),
                )
            }
            val sk1 = repo.installFromZipFile(v1Zip).getOrThrow()
            assertEquals("swap-skill", sk1.name)
            assertTrue(File(sk1.dir, "references/old.md").isFile)

            // Failed upgrade (invalid frontmatter) must NOT damage v1
            val badUpgradeZip = File(tmpDir, "bad_v2.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "SKILL.md" to "no frontmatter here".toByteArray(),
                            "references/new.md" to "new-ref".toByteArray(),
                        ),
                    ),
                )
            }
            assertTrue(repo.installFromZipFile(badUpgradeZip).isFailure)
            assertTrue("Previous v1 skill must remain intact after failed install", File(sk1.dir, "references/old.md").isFile)

            // Successful v2 upgrade atomically swaps directory (stale old.md gone, new.md present)
            val v2Zip = File(tmpDir, "v2.skill").apply {
                writeBytes(
                    createZipBytes(
                        listOf(
                            "skill.md" to validSkillMd("swap-skill", "V2 body"),
                            "references/new.md" to "new-ref".toByteArray(),
                        ),
                    ),
                )
            }
            val sk2 = repo.installFromZipFile(v2Zip).getOrThrow()
            assertEquals("V2 body", sk2.content.trim())
            assertTrue(File(sk2.dir, "references/new.md").isFile)
            assertFalse("Stale v1 auxiliary file must be cleaned on atomic swap", File(sk2.dir, "references/old.md").exists())

            // list() returns valid swap-skill and skips bloated dir + any hidden staging/backup dirs
            val listed = repo.list()
            assertEquals(listOf("swap-skill"), listed.map { it.name })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ #205 P1 #7: PluginRepo strict validation, atomic save & bounded list ============

    @Test
    fun pluginRepoValidatesToolNamesDuplicatesBuiltinCollisionsMethodsUrlsAndCapsRead() {
        fun manifestJson(
            id: String = "custom-plugin",
            toolsJson: String,
        ) = """
            {
              "id": "$id",
              "name": "Custom Plugin",
              "tools": [$toolsJson]
            }
        """.trimIndent()

        // Valid manifest with parameterized URL template + pipe in query + PATCH method
        val valid = PluginRepo.parseAndValidate(
            manifestJson(
                toolsJson = """
                    {"name":"my_tool-1","parameters":"{}","endpoint":{"method":"PATCH","url":"https://api.example.com/get?q={{text}}&pair={{a}}|{{b}}"}}
                """.trimIndent(),
            ),
        )
        assertEquals("custom-plugin", valid.id)

        // Invalid tool names: dot, slash, CJK, >64 chars
        val invalidToolNames = listOf("bad.tool", "bad/tool", "天气查询", "a".repeat(65), "has space")
        for (badName in invalidToolNames) {
            val failed = runCatching {
                PluginRepo.parseAndValidate(
                    manifestJson(
                        toolsJson = """{"name":"$badName","parameters":"{}","endpoint":{"method":"GET","url":"https://example.com/a"}}""",
                    ),
                )
            }.isFailure
            assertTrue("Expected invalid tool name '$badName' to be rejected", failed)
        }

        // Duplicate tool names (case-insensitive)
        assertTrue(
            runCatching {
                PluginRepo.parseAndValidate(
                    manifestJson(
                        toolsJson = """
                            {"name":"dup_tool","parameters":"{}","endpoint":{"method":"GET","url":"https://example.com/1"}},
                            {"name":"DUP_TOOL","parameters":"{}","endpoint":{"method":"GET","url":"https://example.com/2"}}
                        """.trimIndent(),
                    ),
                )
            }.isFailure,
        )

        // Builtin tool collision (exact and case-insensitive)
        for (builtin in listOf("fs_read", "shell_exec", "HTTP_REQUEST")) {
            assertTrue(
                "Expected builtin collision '$builtin' to be rejected",
                runCatching {
                    PluginRepo.parseAndValidate(
                        manifestJson(
                            toolsJson = """{"name":"$builtin","parameters":"{}","endpoint":{"method":"GET","url":"https://example.com/a"}}""",
                        ),
                    )
                }.isFailure,
            )
        }

        // Invalid HTTP method & non-HTTP(S) URLs
        assertTrue(
            runCatching {
                PluginRepo.parseAndValidate(
                    manifestJson(
                        toolsJson = """{"name":"ok_tool","parameters":"{}","endpoint":{"method":"TRACE","url":"https://example.com/a"}}""",
                    ),
                )
            }.isFailure,
        )
        for (badUrl in listOf("file:///etc/passwd", "javascript:alert(1)", "ftp://example.com/a", "https://", "https://example.com/a b")) {
            assertTrue(
                "Expected bad URL '$badUrl' to be rejected",
                runCatching {
                    PluginRepo.parseAndValidate(
                        manifestJson(
                            toolsJson = """{"name":"ok_tool","parameters":"{}","endpoint":{"method":"GET","url":"$badUrl"}}""",
                        ),
                    )
                }.isFailure,
            )
        }

        // Atomic concurrent save + 512 KB bounded list()
        val tmpDir = Files.createTempDirectory("maling_plugin_w14").toFile()
        try {
            val pluginsDir = File(tmpDir, "plugins")
            val repo = PluginRepo(pluginsDir)
            val pool = Executors.newFixedThreadPool(4)
            try {
                val tasks = (1..16).map { i ->
                    Callable {
                        repo.save(
                            PluginManifest(
                                id = "concurrent-p",
                                name = "P $i",
                                tools = listOf(
                                    PluginTool(
                                        name = "custom_ping",
                                        endpoint = PluginEndpoint(method = "GET", url = "https://example.com/$i"),
                                    ),
                                ),
                            ),
                        )
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }

            // Write an oversized >512 KB file directly into plugins dir
            File(pluginsDir, "oversized.json").writeBytes(ByteArray(PluginRepo.MAX_MANIFEST_BYTES.toInt() + 1024) { ' '.code.toByte() })

            val loaded = repo.list()
            assertEquals(listOf("concurrent-p"), loaded.map { it.id })
            val leftovers = pluginsDir.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") } ?: emptyArray()
            assertEquals(0, leftovers.size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ #205 P2 #11: SessionRepo bounded 16 MB read cap ============

    @Test
    fun sessionRepoEnforcesBoundedReadLimitInListAndGet() {
        assertEquals(16L * 1024L * 1024L, SessionRepo.MAX_SESSION_BYTES)
        val tmpDir = Files.createTempDirectory("maling_session_w14_cap").toFile()
        try {
            val sessionsDir = File(tmpDir, "sessions").apply { mkdirs() }
            val repo = SessionRepo(sessionsDir, maxSessionBytes = 4096L)

            val okSession = ChatSession(id = "small_ok", title = "Normal", updatedAt = 100L)
            repo.save(okSession)

            // Oversized session file (> 4096B)
            val oversized = ChatSession(
                id = "too_big",
                title = "Huge",
                messages = listOf(Message(id = "m1", role = "user", content = "Z".repeat(8192))),
                updatedAt = 200L,
            )
            repo.save(oversized)

            assertNotNull(repo.get("small_ok"))
            assertNull("Oversized session must be skipped safely by get()", repo.get("too_big"))
            assertEquals(listOf("small_ok"), repo.list().map { it.id })
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ #205 P2 #13: WebDavClient saveConfig lock/sync & unencoded href query strip ============

    @Test
    fun webDavClientStripsQueryFragmentOnUnencodedHrefAndSavesConfigAtomically() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:">
              <D:response>
                <D:href>/MaLingAgent/我的 备份.mlbak?version=2#frag</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>4096</D:getcontentlength>
                    <D:getlastmodified>Sat, 28 Nov 2026 10:00:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/MaLingAgent/weekly backup.zip?token=abc</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>2048</D:getcontentlength>
                    <D:getlastmodified>Sat, 28 Nov 2026 09:00:00 GMT</D:getlastmodified>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val items = WebDavClient.parsePropfindResponse(xml, filterBackupsOnly = true)
        assertEquals(2, items.size)
        assertEquals("我的 备份.mlbak", items[0].name)
        assertTrue(items[0].encrypted)
        assertEquals("weekly backup.zip", items[1].name)
        assertFalse(items[1].encrypted)

        // Concurrent saveConfig / loadConfig under ReentrantLock leaves valid JSON and no temp files
        val tmpDir = Files.createTempDirectory("maling_webdav_w14").toFile()
        try {
            val pool = Executors.newFixedThreadPool(6)
            try {
                val tasks = (1..24).map { i ->
                    Callable {
                        WebDavClient.saveConfig(
                            tmpDir,
                            WebDavConfig(
                                url = "https://dav.example.com/$i",
                                username = "u$i",
                                password = "p$i",
                                remoteDir = "/MaLingAgent",
                            ),
                        ).getOrThrow()
                        WebDavClient.loadConfig(tmpDir)
                    }
                }
                pool.invokeAll(tasks).forEach { it.get() }
            } finally {
                pool.shutdownNow()
            }
            val finalCfg = WebDavClient.loadConfig(tmpDir)
            assertTrue(finalCfg.url.startsWith("https://dav.example.com/"))
            val leftovers = tmpDir.listFiles { f -> f.name.endsWith(".tmp") || f.name.endsWith(".bak") } ?: emptyArray()
            assertEquals(0, leftovers.size)
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    // ============ #205 P1 #9: KeyRotator balanced RPM fallback, SHA-256 keys & stale pruning ============

    @Test
    fun keyRotatorBalancesRpmFallbackHashesKeysAndPrunesRemovedPoolEntries() {
        var now = 2_000_000L
        KeyRotator.clock = { now }

        val secretA = "sk-secret-alpha-1111111111111111"
        val secretB = "sk-secret-beta-22222222222222222"
        val secretC = "sk-secret-gamma-3333333333333333"
        val provider = ProviderConfig(
            id = "prov-w14",
            apiKey = "",
            apiKeys = listOf(
                KeyEntry(secretA, rpm = 1),
                KeyEntry(secretB, rpm = 1),
            ),
        )

        // First 2 acquires saturate both keys' 1 RPM caps (count = 1 each, cooldownUntil = 0)
        val firstTwo = listOf(KeyRotator.acquire(provider), KeyRotator.acquire(provider))
        assertEquals(setOf(secretA, secretB), firstTwo.toSet())

        // Next 4 fallback acquires must tie-break by count and balance evenly (2 each, NOT 4 on secretA!)
        val fallbackPicks = (1..4).map { KeyRotator.acquire(provider) }
        val fallbackCounts = fallbackPicks.groupingBy { it }.eachCount()
        assertEquals(2, fallbackCounts[secretA])
        assertEquals(2, fallbackCounts[secretB])

        // lastKey(provider) still resolves cleanly without retaining plaintext in internal maps
        val last = KeyRotator.lastKey(provider)
        assertTrue(last == secretA || last == secretB)
        val stateKeys = KeyRotator.stateKeysSnapshotForTest()
        val lastPickedVals = KeyRotator.lastPickedValuesSnapshotForTest()
        assertTrue(stateKeys.none { secretA in it || secretB in it })
        assertTrue(lastPickedVals.none { secretA in it || secretB in it })

        // Removing secretA and adding secretC prunes secretA's stale hashed state entry
        val updatedProvider = provider.copy(
            apiKeys = listOf(
                KeyEntry(secretB, rpm = 5),
                KeyEntry(secretC, rpm = 5),
            ),
        )
        KeyRotator.snapshot(updatedProvider)
        val prunedKeys = KeyRotator.stateKeysSnapshotForTest()
        assertFalse("Removed key's state must be pruned", KeyRotator.stateKey(provider.id, secretA) in prunedKeys)
        assertTrue("Active key's state must remain", KeyRotator.stateKey(provider.id, secretB) in prunedKeys)
    }
}
