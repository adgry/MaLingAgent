package cn.adgry.maling.data

import cn.adgry.maling.provider.McpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.Proxy
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class MemoryAndBackupTest {

    private fun createRawZip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val bos = ByteArrayOutputStream()
        ZipOutputStream(bos).use { zos ->
            for ((name, data) in entries) {
                zos.putNextEntry(ZipEntry(name))
                zos.write(data)
                zos.closeEntry()
            }
        }
        return bos.toByteArray()
    }

    private fun listZipEntries(zipBytes: ByteArray): Set<String> {
        val names = linkedSetOf<String>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zin ->
            while (true) {
                val e = zin.nextEntry ?: break
                names.add(e.name)
                zin.closeEntry()
            }
        }
        return names
    }

    private fun sampleSettings(): AppSettings = AppSettings(
        providers = listOf(
            ProviderConfig(
                id = "p-deepseek",
                name = "DeepSeek",
                type = ProviderType.OPENAI_COMPAT,
                baseUrl = "https://api.deepseek.com/v1",
                apiKey = "sk-live-secret-key-123456",
                apiKeys = listOf(
                    KeyEntry(key = "sk-rot-1", label = "backup1", rpm = 10),
                    KeyEntry(key = "sk-rot-2", label = "backup2", rpm = 20),
                ),
                models = listOf("deepseek-chat", "deepseek-reasoner"),
                enabledModels = listOf("deepseek-chat"),
                isDefault = true,
                proxyUrl = "http://127.0.0.1:7890",
                customHeaders = mapOf(
                    "Authorization" to "Bearer secret-header-tok",
                    "X-API-Key" to "secret-x-key",
                    "X-Title" to "MaLingAgent",
                ),
            ),
        ),
        sshHost = "10.0.0.5",
        sshPort = 2222,
        sshUser = "dev",
        sshPassword = "super-secret-ssh-password",
        mcpServers = listOf(
            McpClient.McpServerConfig(
                id = "mcp-1",
                name = "LocalMCP",
                url = "https://mcp.example.com",
                headers = mapOf(
                    "Authorization" to "Bearer mcp-secret",
                    "X-Client" to "maling",
                ),
            ),
        ),
        globalProxyUrl = "socks5://127.0.0.1:1080",
        autoInjectMemory = true,
        promptTemplates = listOf(
            PromptTemplate(id = "tpl-1", title = "代码审查", content = "请逐行审查这段代码"),
        ),
    )

    private fun seedFullFilesDir(filesDir: File) {
        // Allowlisted business directories
        File(filesDir, "sessions").apply { mkdirs() }
            .also { dir ->
                File(dir, "s1.json").writeText("""{"id":"s1","title":"测试会话","messages":[]}""", Charsets.UTF_8)
                File(dir, ".s1.json.tmp").writeText("transient temp", Charsets.UTF_8)
            }
        File(filesDir, "characters").apply { mkdirs() }
            .also { dir ->
                File(dir, "alice.json").writeText("""{"name":"Alice","description":"Helper"}""", Charsets.UTF_8)
                File(dir, "avatar_alice.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            }
        File(filesDir, "memory").apply { mkdirs() }
            .also { dir ->
                File(dir, "user_pref.md").writeText("喜欢简洁回复，用 Kotlin 17。", Charsets.UTF_8)
                File(dir, ".hidden.md").writeText("should be skipped", Charsets.UTF_8)
            }
        File(filesDir, "skills/demo").apply { mkdirs() }
            .also { dir ->
                File(dir, "SKILL.md").writeText("---\nname: demo\ndescription: test\n---\nBody", Charsets.UTF_8)
                File(dir, ".disabled").writeText("off", Charsets.UTF_8)
                File(dir, "references").apply { mkdirs() }.also { ref ->
                    File(ref, "guide.md").writeText("Nested guide", Charsets.UTF_8)
                }
            }
        File(filesDir, "skills/.stage_temp").apply { mkdirs() }
            .also { File(it, "junk.txt").writeText("must skip") }
        File(filesDir, "plugins").apply { mkdirs() }
            .also { File(it, "weather.json").writeText("""{"id":"weather","name":"Weather"}""", Charsets.UTF_8) }
        File(filesDir, "fonts").apply { mkdirs() }
            .also { File(it, "custom.ttf").writeBytes(byteArrayOf(0x00, 0x01, 0x00, 0x00, 0x11, 0x22)) }
        File(filesDir, "avatars").apply { mkdirs() }
            .also { File(it, "user_abc.png").writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D)) }

        // Excluded directories (MUST NOT be backed up)
        File(filesDir, "ubuntu/bin").apply { mkdirs() }
            .also { File(it, "rootfs.bin").writeBytes(ByteArray(1024) { 0x55 }) }
        File(filesDir, "termux/usr/bin").apply { mkdirs() }
            .also { File(it, "bash").writeBytes(ByteArray(256) { 0x44 }) }
        File(filesDir, "logs").apply { mkdirs() }
            .also { File(it, "debug.log").writeText("log line") }
        File(filesDir, "crash").apply { mkdirs() }
            .also { File(it, "crash.txt").writeText("stacktrace") }
        File(filesDir, "workspace").apply { mkdirs() }
            .also { File(it, "large.bin").writeBytes(ByteArray(512) { 0x33 }) }
    }

    // ============ A1: MemoryRepo CRUD, Search, Rename, Security ============

    @Test
    fun memoryRepoCrudSearchRenameAndExportWorkCleanly() {
        val tmp = Files.createTempDirectory("maling_mem_repo").toFile()
        try {
            val memDir = File(tmp, "memory")
            val repo = MemoryRepo(memDir)

            // Empty initially
            assertTrue(repo.list().isEmpty())
            assertEquals(0L, repo.totalBytes())
            assertNull(repo.read("missing"))

            // Save & read (ASCII + Chinese + symbols)
            val saved1 = repo.save("user_profile", "偏好使用 Kotlin 和 Jetpack Compose").getOrThrow()
            assertEquals("user_profile", saved1.key)
            assertTrue(saved1.sizeBytes > 0L)

            val saved2 = repo.save("项目规范_v1.2-beta", "不要引入第三方臃肿 SDK").getOrThrow()
            assertEquals("项目规范_v1.2-beta", saved2.key)

            // Hidden dotfile must be ignored by list() and totalBytes()
            File(memDir, ".hidden.md").writeText("secret-dotfile", Charsets.UTF_8)

            val listed = repo.list()
            assertEquals(2, listed.size)
            assertEquals(saved1.sizeBytes + saved2.sizeBytes, repo.totalBytes())
            assertEquals("偏好使用 Kotlin 和 Jetpack Compose", repo.read("user_profile")?.content)

            // Overwrite existing key
            val updated = repo.save("user_profile", "偏好使用 Kotlin + Material 3").getOrThrow()
            assertEquals("偏好使用 Kotlin + Material 3", repo.read("user_profile")?.content)
            assertEquals(updated.sizeBytes + saved2.sizeBytes, repo.totalBytes())

            // Search (case-insensitive across key and content)
            assertEquals(1, repo.search("material").size)
            assertEquals("user_profile", repo.search("material").first().key)
            assertEquals(1, repo.search("项目规范").size)
            assertEquals(2, repo.search("   ").size)

            // Rename
            assertTrue(
                "Renaming to existing key must fail without overwriting",
                repo.rename("user_profile", "项目规范_v1.2-beta").isFailure,
            )
            val renamed = repo.rename("user_profile", "dev_preferences").getOrThrow()
            assertEquals("dev_preferences", renamed.key)
            assertNull(repo.read("user_profile"))
            assertEquals("偏好使用 Kotlin + Material 3", repo.read("dev_preferences")?.content)
            assertTrue(repo.rename("nonexistent", "other").isFailure)

            // Export Markdown
            val md = repo.exportMarkdown(nowMs = 1_770_000_000_000L)
            assertTrue(md.contains("## dev_preferences"))
            assertTrue(md.contains("## 项目规范_v1.2-beta"))
            assertTrue(md.contains("偏好使用 Kotlin + Material 3"))

            // Delete
            assertTrue(repo.delete("dev_preferences"))
            assertFalse(repo.delete("dev_preferences"))
            assertEquals(1, repo.list().size)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun memoryRepoRejectsPathTraversalAndInvalidKeys() {
        val tmp = Files.createTempDirectory("maling_mem_sec").toFile()
        try {
            val memDir = File(tmp, "memory").apply { mkdirs() }
            val repo = MemoryRepo(memDir)
            val outsideSentinel = File(tmp, "escaped.md")

            val badKeys = listOf(
                "",
                "   ",
                ".",
                "..",
                ".hidden",
                "../escaped",
                "sub/key",
                "sub\\key",
                "a..b",
                "key with space",
                "cmd;rm",
                "null\u0000byte",
                "k".repeat(129),
            )
            for (bad in badKeys) {
                assertTrue("Expected validateKey('$bad') to fail", MemoryRepo.validateKey(bad).isFailure)
                assertTrue("Expected save('$bad') to fail", repo.save(bad, "evil").isFailure)
                assertNull("Expected read('$bad') to be null", repo.read(bad))
                assertFalse("Expected delete('$bad') to be false", repo.delete(bad))
            }
            assertFalse("Path traversal must never create files outside memoryDir", outsideSentinel.exists())
        } finally {
            tmp.deleteRecursively()
        }
    }

    // ============ A2: BackupManager Plain ZIP & AES-256-GCM Round-Trip ============

    @Test
    fun backupManagerPlainZipRoundTripExcludesSandboxAndRestoresAllData() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_plain").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val dstFiles = File(tmp, "dst_files").apply { mkdirs() }
            seedFullFilesDir(srcFiles)
            val origSettings = sampleSettings()

            val archive = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = origSettings,
                password = null,
                includeSecrets = true,
                nowMs = 1_770_000_000_000L,
            ).getOrThrow()

            assertFalse(BackupManager.isEncrypted(archive.bytes))
            assertTrue(BackupManager.isPlainZip(archive.bytes))
            assertFalse(archive.summary.encrypted)
            assertTrue(archive.summary.includeSecrets)

            val entries = listZipEntries(archive.bytes)
            assertTrue(entries.contains("manifest.json"))
            assertTrue(entries.contains("settings.json"))
            assertTrue(entries.contains("sessions/s1.json"))
            assertTrue(entries.contains("characters/alice.json"))
            assertTrue(entries.contains("characters/avatar_alice.png"))
            assertTrue(entries.contains("memory/user_pref.md"))
            assertTrue(entries.contains("skills/demo/SKILL.md"))
            assertTrue(entries.contains("skills/demo/.disabled"))
            assertTrue(entries.contains("skills/demo/references/guide.md"))
            assertTrue(entries.contains("plugins/weather.json"))
            assertTrue(entries.contains("fonts/custom.ttf"))
            assertTrue(entries.contains("avatars/user_abc.png"))

            // Excluded paths MUST NOT appear in backup archive
            assertTrue(entries.none { it.startsWith("ubuntu/") })
            assertTrue(entries.none { it.startsWith("termux/") })
            assertTrue(entries.none { it.startsWith("logs/") })
            assertTrue(entries.none { it.startsWith("crash/") })
            assertTrue(entries.none { it.startsWith("workspace/") })
            assertTrue(entries.none { it.contains(".stage_temp") })
            assertTrue(entries.none { it.endsWith(".tmp") })
            assertTrue(entries.none { it == "memory/.hidden.md" })

            var restoredSettings: AppSettings? = null
            val restoreRes = BackupManager.restoreBackup(
                filesDir = dstFiles,
                archiveBytes = archive.bytes,
                password = null,
                onRestoreSettings = { restoredSettings = it },
            ).getOrThrow()

            assertFalse(restoreRes.encrypted)
            assertTrue(restoreRes.settingsRestored)
            assertEquals(1, restoreRes.sessionsCount)
            assertEquals(1, restoreRes.memoriesCount)
            assertEquals(1, restoreRes.charactersCount)
            assertEquals(1, restoreRes.skillsCount)
            assertEquals(1, restoreRes.pluginsCount)
            assertEquals(origSettings, restoredSettings)
            assertEquals("喜欢简洁回复，用 Kotlin 17。", File(dstFiles, "memory/user_pref.md").readText(Charsets.UTF_8))
            assertTrue(File(dstFiles, "skills/demo/.disabled").isFile)
            assertArrayEquals(
                File(srcFiles, "fonts/custom.ttf").readBytes(),
                File(dstFiles, "fonts/custom.ttf").readBytes(),
            )
            assertArrayEquals(
                File(srcFiles, "avatars/user_abc.png").readBytes(),
                File(dstFiles, "avatars/user_abc.png").readBytes(),
            )
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupManagerAesGcmEncryptedRoundTripAndWrongPasswordRejection() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_enc").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val dstFiles = File(tmp, "dst_files").apply { mkdirs() }
            seedFullFilesDir(srcFiles)
            // Put pre-existing file in dstFiles to verify failed decryption does not touch live data
            File(dstFiles, "memory").apply { mkdirs() }
                .also { File(it, "existing.md").writeText("keep-me-intact", Charsets.UTF_8) }

            val origSettings = sampleSettings()
            val password = "MaLing#2026!StrongPassword"

            val archive1 = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = origSettings,
                password = password,
                includeSecrets = true,
            ).getOrThrow()
            val archive2 = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = origSettings,
                password = password,
                includeSecrets = true,
            ).getOrThrow()

            assertTrue(BackupManager.isEncrypted(archive1.bytes))
            assertFalse(BackupManager.isPlainZip(archive1.bytes))
            assertEquals("MLBK1", String(archive1.bytes.copyOfRange(0, 5), Charsets.US_ASCII))
            // Random salt + IV must produce distinct ciphertexts for identical input
            assertFalse(archive1.bytes.contentEquals(archive2.bytes))
            // Plaintext secret must not appear in encrypted container
            assertFalse(String(archive1.bytes, Charsets.ISO_8859_1).contains("sk-live-secret-key-123456"))

            // Missing password must fail cleanly
            val missingPwd = BackupManager.restoreBackup(dstFiles, archive1.bytes, password = null)
            assertTrue(missingPwd.isFailure)
            assertEquals("keep-me-intact", File(dstFiles, "memory/existing.md").readText(Charsets.UTF_8))

            // Wrong password must fail cleanly without modifying dstFiles
            val wrongPwd = BackupManager.restoreBackup(dstFiles, archive1.bytes, password = "wrong-password")
            assertTrue(wrongPwd.isFailure)
            assertTrue(wrongPwd.exceptionOrNull()?.message?.contains("密码错误") == true)
            assertEquals("keep-me-intact", File(dstFiles, "memory/existing.md").readText(Charsets.UTF_8))

            // Tampered ciphertext must fail GCM authentication
            val tampered = archive1.bytes.copyOf()
            tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
            val tamperedRes = BackupManager.restoreBackup(dstFiles, tampered, password = password)
            assertTrue(tamperedRes.isFailure)

            // Correct password succeeds and restores everything
            var restoredSettings: AppSettings? = null
            val okRes = BackupManager.restoreBackup(
                filesDir = dstFiles,
                archiveBytes = archive1.bytes,
                password = password,
                onRestoreSettings = { restoredSettings = it },
            ).getOrThrow()

            assertTrue(okRes.encrypted)
            assertEquals(origSettings, restoredSettings)
            assertEquals("喜欢简洁回复，用 Kotlin 17。", File(dstFiles, "memory/user_pref.md").readText(Charsets.UTF_8))
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupManagerStreamingFileRoundTripAndCrossCompatibility() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_stream").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val dstPlain = File(tmp, "dst_plain").apply { mkdirs() }
            val dstEnc = File(tmp, "dst_enc").apply { mkdirs() }
            seedFullFilesDir(srcFiles)
            val origSettings = sampleSettings()
            val password = "Stream#GCM!Password99"

            // 1. Streaming plain ZIP file round-trip
            val plainFile = File(tmp, "stream_backup.zip")
            val plainSummary = BackupManager.createBackupToFile(
                filesDir = srcFiles,
                settings = origSettings,
                destFile = plainFile,
                password = null,
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(plainFile.isFile && plainFile.length() == plainSummary.totalBytes)
            assertFalse(BackupManager.isEncryptedFile(plainFile))
            assertTrue(BackupManager.isPlainZipFile(plainFile))

            var plainSettings: AppSettings? = null
            val plainRestore = BackupManager.restoreBackupFromFile(
                filesDir = dstPlain,
                archiveFile = plainFile,
                password = null,
                onRestoreSettings = { plainSettings = it },
            ).getOrThrow()
            assertEquals(origSettings, plainSettings)
            assertEquals(1, plainRestore.sessionsCount)
            assertEquals("喜欢简洁回复，用 Kotlin 17。", File(dstPlain, "memory/user_pref.md").readText(Charsets.UTF_8))

            // 2. Streaming AES-256-GCM MLBK1 file round-trip + cross-compatibility with decrypt(ByteArray)
            val encFile = File(tmp, "stream_backup.mlbak")
            val encSummary = BackupManager.createBackupToFile(
                filesDir = srcFiles,
                settings = origSettings,
                destFile = encFile,
                password = password,
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(encSummary.encrypted)
            assertTrue(BackupManager.isEncryptedFile(encFile))
            assertFalse(BackupManager.isPlainZipFile(encFile))
            assertEquals(encFile.length(), encSummary.totalBytes)

            // Stream-encrypted file MUST be byte-format compatible with in-memory decrypt()
            val decryptedPlainBytes = BackupManager.decrypt(encFile.readBytes(), password).getOrThrow()
            assertTrue(BackupManager.isPlainZip(decryptedPlainBytes))

            // Wrong password on streaming restore must fail cleanly & leave zero temp files
            val wrongRes = BackupManager.restoreBackupFromFile(dstEnc, encFile, password = "nope")
            assertTrue(wrongRes.isFailure)
            assertTrue(wrongRes.exceptionOrNull()?.message?.contains("密码错误") == true)
            assertEquals(0, (dstEnc.listFiles { f -> f.name.startsWith(".backup_") } ?: emptyArray()).size)

            // Correct password streaming restore succeeds cleanly
            var encSettings: AppSettings? = null
            val encRestore = BackupManager.restoreBackupFromFile(
                filesDir = dstEnc,
                archiveFile = encFile,
                password = password,
                onRestoreSettings = { encSettings = it },
            ).getOrThrow()
            assertTrue(encRestore.encrypted)
            assertEquals(origSettings, encSettings)
            assertEquals("喜欢简洁回复，用 Kotlin 17。", File(dstEnc, "memory/user_pref.md").readText(Charsets.UTF_8))
            assertEquals(0, (dstEnc.listFiles { f -> f.name.startsWith(".backup_") } ?: emptyArray()).size)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupManagerRollsBackLiveDirsAtomicallyWhenSettingsWriteFails() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_rollback").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val liveFiles = File(tmp, "live_files").apply { mkdirs() }
            seedFullFilesDir(srcFiles)

            // Live device has its own existing memory + sessions, and NO plugins directory yet
            File(liveFiles, "memory").apply { mkdirs() }
                .also { File(it, "live_only.md").writeText("original-live-memory", Charsets.UTF_8) }
            File(liveFiles, "sessions").apply { mkdirs() }
                .also { File(it, "live_s1.json").writeText("""{"id":"live_s1"}""", Charsets.UTF_8) }

            val archiveFile = File(tmp, "bk.mlbak")
            BackupManager.createBackupToFile(
                filesDir = srcFiles,
                settings = sampleSettings(),
                destFile = archiveFile,
                password = "rollback-test-password",
            ).getOrThrow()

            // Simulate failure in onRestoreSettings AFTER all directories have been swapped
            val res = BackupManager.restoreBackupFromFile(
                filesDir = liveFiles,
                archiveFile = archiveFile,
                password = "rollback-test-password",
                onRestoreSettings = { throw IOException("Simulated DataStore write failure") },
            )

            assertTrue("Restore must fail when settings callback throws", res.isFailure)
            assertEquals("original-live-memory", File(liveFiles, "memory/live_only.md").readText(Charsets.UTF_8))
            assertFalse("Restored memory must be rolled back", File(liveFiles, "memory/user_pref.md").exists())
            assertEquals("""{"id":"live_s1"}""", File(liveFiles, "sessions/live_s1.json").readText(Charsets.UTF_8))
            assertFalse("Restored session must be rolled back", File(liveFiles, "sessions/s1.json").exists())
            assertFalse("Directory absent before restore must be removed on rollback", File(liveFiles, "plugins").exists())
            assertEquals(0, (liveFiles.listFiles { f -> f.name.startsWith(".backup_") } ?: emptyArray()).size)
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupManagerIncludeSecretsFalseStripsCredentialsWhileKeepingConfig() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_nosecret").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val dstFiles = File(tmp, "dst_files").apply { mkdirs() }
            seedFullFilesDir(srcFiles)
            val orig = sampleSettings()

            val archive = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = orig,
                password = null,
                includeSecrets = false,
            ).getOrThrow()
            assertFalse(archive.summary.includeSecrets)

            var restored: AppSettings? = null
            val res = BackupManager.restoreBackup(
                filesDir = dstFiles,
                archiveBytes = archive.bytes,
                onRestoreSettings = { restored = it },
            ).getOrThrow()

            assertFalse(res.includeSecrets)
            val s = restored!!
            assertEquals("", s.sshPassword)
            assertEquals("10.0.0.5", s.sshHost)
            assertEquals("dev", s.sshUser)

            val p = s.providers.single()
            assertEquals("DeepSeek", p.name)
            assertEquals("https://api.deepseek.com/v1", p.baseUrl)
            assertEquals("", p.apiKey)
            assertTrue(p.apiKeys.isEmpty())
            assertFalse(p.customHeaders.containsKey("Authorization"))
            assertFalse(p.customHeaders.containsKey("X-API-Key"))
            assertEquals("MaLingAgent", p.customHeaders["X-Title"])

            val mcp = s.mcpServers.single()
            assertFalse(mcp.headers.containsKey("Authorization"))
            assertEquals("maling", mcp.headers["X-Client"])
        } finally {
            tmp.deleteRecursively()
        }
    }

    @Test
    fun backupManagerBlocksZipSlipZipBombAndCorruptSettingsWithoutMutatingLiveData() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_sec").toFile()
        try {
            val liveFiles = File(tmp, "live_files").apply { mkdirs() }
            File(liveFiles, "memory").apply { mkdirs() }
                .also { File(it, "safe.md").writeText("untouched-live-memory", Charsets.UTF_8) }
            val outsideSentinel = File(tmp, "pwned.txt")

            // 1. Relative Zip-Slip
            val slip1 = createRawZip(
                listOf(
                    "memory/a.md" to "ok".toByteArray(),
                    "../../pwned.txt" to "owned".toByteArray(),
                ),
            )
            val r1 = BackupManager.restoreBackup(liveFiles, slip1)
            assertTrue(r1.isFailure)
            assertTrue(r1.exceptionOrNull() is SecurityException)
            assertFalse(outsideSentinel.exists())
            assertEquals("untouched-live-memory", File(liveFiles, "memory/safe.md").readText(Charsets.UTF_8))

            // 2. Backslash & nested traversal Zip-Slip
            val slip2 = createRawZip(
                listOf(
                    "sessions/sub\\..\\..\\..\\pwned.txt" to "owned".toByteArray(),
                ),
            )
            assertTrue(BackupManager.restoreBackup(liveFiles, slip2).exceptionOrNull() is SecurityException)
            assertFalse(outsideSentinel.exists())

            // 3. Absolute path Zip-Slip
            val slipAbs = createRawZip(listOf("/etc/passwd" to "owned".toByteArray()))
            assertTrue(BackupManager.restoreBackup(liveFiles, slipAbs).exceptionOrNull() is SecurityException)

            // 4. Entry count zip-bomb cap
            val manyEntries = (1..15).map { i -> "memory/k$i.md" to "v".toByteArray() }
            val rCount = BackupManager.restoreBackup(liveFiles, createRawZip(manyEntries), maxEntries = 10)
            assertTrue(rCount.isFailure)
            assertTrue(rCount.exceptionOrNull() is SecurityException)
            assertEquals("untouched-live-memory", File(liveFiles, "memory/safe.md").readText(Charsets.UTF_8))

            // 5. Uncompressed total bytes zip-bomb cap
            val rBomb = BackupManager.restoreBackup(
                filesDir = liveFiles,
                archiveBytes = createRawZip(listOf("memory/big.md" to ByteArray(24 * 1024) { 0x41 })),
                maxUncompressedBytes = 4096L,
            )
            assertTrue(rBomb.isFailure)
            assertTrue(rBomb.exceptionOrNull() is SecurityException)
            assertEquals("untouched-live-memory", File(liveFiles, "memory/safe.md").readText(Charsets.UTF_8))

            // 6. Corrupt settings.json must abort before swapping live directories
            val corruptSettingsZip = createRawZip(
                listOf(
                    "settings.json" to "{not-valid-json".toByteArray(),
                    "memory/new.md" to "overwrite".toByteArray(),
                ),
            )
            val rCorrupt = BackupManager.restoreBackup(liveFiles, corruptSettingsZip)
            assertTrue(rCorrupt.isFailure)
            assertEquals("untouched-live-memory", File(liveFiles, "memory/safe.md").readText(Charsets.UTF_8))
            assertFalse(File(liveFiles, "memory/new.md").exists())

            // Staging & rollback temp directories must always be cleaned up
            val leftover = liveFiles.listFiles { f -> f.name.startsWith(".backup_") } ?: emptyArray()
            assertEquals(0, leftover.size)
        } finally {
            tmp.deleteRecursively()
        }
    }

    // ============ A2: WebDavClient XML Parsing, URL Normalization, Proxy & Shared Pool ============

    @Test
    fun webDavClientValidatesAndNormalizesUrlsAndPaths() {
        assertNull(WebDavClient.validateUrl("https://dav.jianguoyun.com/dav/"))
        assertNull(WebDavClient.validateUrl("http://192.168.1.10:5244/dav"))
        assertFalse(WebDavClient.isInsecureHttp("https://dav.jianguoyun.com/dav/"))
        assertFalse(WebDavClient.isInsecureHttp("http://127.0.0.1:8080/dav"))
        assertTrue(WebDavClient.isInsecureHttp("http://192.168.1.10:5244/dav"))

        listOf("", "   ", "ftp://example.com/dav", "javascript:alert(1)", "not-a-url", "https://").forEach { bad ->
            assertNotNull("Expected invalid URL '$bad' to fail", WebDavClient.validateUrl(bad))
        }

        assertEquals("https://dav.example.com/dav", WebDavClient.normalizeBaseUrl("  https://dav.example.com/dav///  "))
        assertEquals("/MaLingAgent", WebDavClient.normalizeRemoteDir("MaLingAgent/"))
        assertEquals("/a/b", WebDavClient.normalizeRemoteDir("/a//b/"))
        assertEquals("", WebDavClient.normalizeRemoteDir("/"))
        assertEquals("", WebDavClient.normalizeRemoteDir("  "))

        var dirTraversalThrew = false
        try {
            WebDavClient.normalizeRemoteDir("/MaLing/../secret")
        } catch (_: IllegalArgumentException) {
            dirTraversalThrew = true
        }
        assertTrue(dirTraversalThrew)

        assertEquals(
            "https://dav.example.com/dav/MaLingAgent/maling_backup_2026.mlbak",
            WebDavClient.buildRemoteUrl("https://dav.example.com/dav/", "/MaLingAgent/", "maling_backup_2026.mlbak"),
        )
        assertEquals(
            "https://dav.example.com/",
            WebDavClient.buildRemoteUrl("https://dav.example.com", "", null).trimEnd('/') + "/",
        )
        val encodedChinese = WebDavClient.buildRemoteUrl("https://dav.example.com/dav", "备份目录", "我的备份.mlbak")
        assertTrue(encodedChinese.startsWith("https://dav.example.com/dav/"))
        assertTrue(encodedChinese.endsWith(".mlbak"))
        assertFalse(encodedChinese.contains("//备份"))

        var fileTraversalThrew = false
        try {
            WebDavClient.buildRemoteUrl("https://dav.example.com/dav", "/MaLingAgent", "../evil.zip")
        } catch (_: IllegalArgumentException) {
            fileTraversalThrew = true
        }
        assertTrue(fileTraversalThrew)
    }

    @Test
    fun webDavClientParsesPropfindXmlAcrossNamespacesAndSortsNewestFirst() {
        val sampleXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <D:multistatus xmlns:D="DAV:" xmlns:lp1="DAV:">
              <D:response>
                <D:href>/dav/MaLingAgent/</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection/></D:resourcetype>
                  </D:prop>
                </D:propstat>
              </D:response>
              <d:response>
                <d:href>/dav/MaLingAgent/maling_old.zip</d:href>
                <d:propstat>
                  <d:prop>
                    <d:getcontentlength>10240</d:getcontentlength>
                    <d:getlastmodified>Mon, 01 Jan 2026 08:00:00 GMT</d:getlastmodified>
                    <d:resourcetype/>
                  </d:prop>
                </d:propstat>
              </d:response>
              <response xmlns="DAV:">
                <href>/dav/MaLingAgent/maling_%E5%A4%87%E4%BB%BD_new.mlbak</href>
                <propstat>
                  <prop>
                    <lp1:getcontentlength>25600</lp1:getcontentlength>
                    <lp1:getlastmodified>Thu, 28 Nov 2026 10:30:00 GMT</lp1:getlastmodified>
                    <resourcetype></resourcetype>
                  </prop>
                </propstat>
              </response>
              <D:response>
                <D:href>/dav/MaLingAgent/readme.txt</D:href>
                <D:propstat>
                  <D:prop>
                    <D:getcontentlength>128</D:getcontentlength>
                    <D:getlastmodified>Fri, 29 Nov 2026 00:00:00 GMT</D:getlastmodified>
                    <D:resourcetype/>
                  </D:prop>
                </D:propstat>
              </D:response>
              <D:response>
                <D:href>/dav/MaLingAgent/subdir</D:href>
                <D:propstat>
                  <D:prop>
                    <D:resourcetype><D:collection></D:collection></D:resourcetype>
                  </D:prop>
                </D:propstat>
              </D:response>
            </D:multistatus>
        """.trimIndent()

        val backups = WebDavClient.parsePropfindResponse(sampleXml, filterBackupsOnly = true)
        assertEquals(2, backups.size)

        // Newest backup first
        assertEquals("maling_备份_new.mlbak", backups[0].name)
        assertEquals(25600L, backups[0].sizeBytes)
        assertTrue(backups[0].encrypted)
        assertTrue(backups[0].lastModifiedMs > backups[1].lastModifiedMs)

        assertEquals("maling_old.zip", backups[1].name)
        assertEquals(10240L, backups[1].sizeBytes)
        assertFalse(backups[1].encrypted)

        // Unfiltered includes readme.txt too, still skips collections
        val allFiles = WebDavClient.parsePropfindResponse(sampleXml, filterBackupsOnly = false)
        assertEquals(3, allFiles.size)
        assertTrue(allFiles.any { it.name == "readme.txt" })
    }

    @Test
    fun webDavClientPersistsConfigSharesClientPoolsAndRethrowsCancellation() = runBlocking {
        val tmp = Files.createTempDirectory("maling_dav_cfg").toFile()
        try {
            val defaultCfg = WebDavClient.loadConfig(tmp)
            assertEquals("", defaultCfg.url)
            assertEquals("/MaLingAgent", defaultCfg.remoteDir)

            val savedCfg = WebDavConfig(
                url = "https://dav.example.com/dav",
                username = "alice@example.com",
                password = "app-specific-password",
                remoteDir = "/MaLingBackups",
            )
            assertTrue(WebDavClient.saveConfig(tmp, savedCfg).isSuccess)
            assertEquals(savedCfg, WebDavClient.loadConfig(tmp))
            assertTrue(WebDavClient.clearConfig(tmp))
            assertEquals(WebDavConfig(), WebDavClient.loadConfig(tmp))

            // Shared baseClient pool + dispatcher verification (no leaked pools per call)
            val direct1 = WebDavClient.buildClient("")
            val direct2 = WebDavClient.buildClient(null)
            val proxiedHttp = WebDavClient.buildClient("http://127.0.0.1:7890")
            val proxiedSocks = WebDavClient.buildClient("socks5://127.0.0.1:1080")

            assertSame("Direct calls must reuse the singleton baseClient", direct1, direct2)
            assertSame("Proxied client must share baseClient ConnectionPool", direct1.connectionPool, proxiedHttp.connectionPool)
            assertSame("Proxied client must share baseClient Dispatcher", direct1.dispatcher, proxiedHttp.dispatcher)
            assertSame("SOCKS client must share baseClient ConnectionPool", direct1.connectionPool, proxiedSocks.connectionPool)
            assertFalse("WebDAV client must block HTTPS->HTTP SSL redirects", proxiedHttp.followSslRedirects)
            assertEquals(Proxy.Type.HTTP, proxiedHttp.proxy?.type())
            assertEquals(Proxy.Type.SOCKS, proxiedSocks.proxy?.type())
            assertNotEquals(Proxy.NO_PROXY, proxiedHttp.proxy)

            // CancellationException must be rethrown rather than swallowed into Result.failure
            val cancelledJob = Job().apply { cancel() }
            var caughtCancel = false
            try {
                withContext(cancelledJob) {
                    WebDavClient.testConnection(savedCfg)
                }
            } catch (_: CancellationException) {
                caughtCancel = true
            }
            assertTrue("WebDavClient must rethrow CancellationException", caughtCancel)
        } finally {
            tmp.deleteRecursively()
        }
    }

    // ============ Wave 8B: AssistantPresetRepo assistant_presets.json Backup, Restore & Rollback ============

    @Test
    fun backupManagerRoundTripsAssistantPresetsAndRollsBackOnFailure() = runBlocking {
        val tmp = Files.createTempDirectory("maling_bk_presets").toFile()
        try {
            val srcFiles = File(tmp, "src_files").apply { mkdirs() }
            val dstFiles = File(tmp, "dst_files").apply { mkdirs() }
            seedFullFilesDir(srcFiles)

            val srcPresetRepo = AssistantPresetRepo(File(srcFiles, AssistantPresetRepo.FILE_NAME))
            val custom = srcPresetRepo.saveCustom(
                AssistantPreset(
                    id = "custom_reviewer",
                    name = "安全审计专家",
                    subtitle = "聚焦移动端安全与并发缺陷",
                    iconKey = "code",
                    systemPrompt = "逐行检查并发竞态与路径穿越。",
                    temperature = 0.25f,
                    toolProfile = "dev_coding",
                    webSearch = false,
                    deepThink = true,
                ),
            ).getOrThrow()

            val archive = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = sampleSettings(),
                password = "PresetBackupPassword!8",
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(BackupManager.isEncrypted(archive.bytes))

            val plainArchive = BackupManager.createBackup(
                filesDir = srcFiles,
                settings = sampleSettings(),
                password = null,
                includeSecrets = true,
            ).getOrThrow()
            assertTrue(
                "ZIP archive must include assistant_presets.json",
                listZipEntries(plainArchive.bytes).contains(AssistantPresetRepo.FILE_NAME),
            )

            // 1. 加密备份恢复到空目录：自定义预设完整还原
            BackupManager.restoreBackup(
                filesDir = dstFiles,
                archiveBytes = archive.bytes,
                password = "PresetBackupPassword!8",
            ).getOrThrow()
            val dstPresetRepo = AssistantPresetRepo(File(dstFiles, AssistantPresetRepo.FILE_NAME))
            val restoredList = dstPresetRepo.listCustom()
            assertEquals(1, restoredList.size)
            assertEquals(custom.id, restoredList.first().id)
            assertEquals("安全审计专家", restoredList.first().name)
            assertEquals("dev_coding", restoredList.first().toolProfile)
            assertTrue(restoredList.first().deepThink)

            // 2. 原子回滚验证：目标目录原有预设在 onRestoreSettings 失败后必须完整恢复原状
            val dstLive = File(tmp, "dst_rollback").apply { mkdirs() }
            val livePresetRepo = AssistantPresetRepo(File(dstLive, AssistantPresetRepo.FILE_NAME))
            livePresetRepo.saveCustom(
                AssistantPreset(id = "keep_local", name = "本地原有预设", systemPrompt = "keep me"),
            ).getOrThrow()

            val failedRes = BackupManager.restoreBackup(
                filesDir = dstLive,
                archiveBytes = plainArchive.bytes,
                password = null,
                onRestoreSettings = { throw IOException("simulated datastore failure") },
            )
            assertTrue(failedRes.isFailure)
            val afterRollback = livePresetRepo.listCustom()
            assertEquals(1, afterRollback.size)
            assertEquals("keep_local", afterRollback.first().id)
            assertEquals("本地原有预设", afterRollback.first().name)
        } finally {
            tmp.deleteRecursively()
        }
    }
}
