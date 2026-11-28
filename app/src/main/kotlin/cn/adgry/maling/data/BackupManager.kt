package cn.adgry.maling.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.nio.file.Files
import java.security.GeneralSecurityException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Arrays
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.CipherOutputStream
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import cn.adgry.maling.theme.CustomFonts

/** 备份包清单元数据（写入 ZIP 根目录 manifest.json） */
@Serializable
data class BackupManifest(
    val version: Int = 1,
    val appName: String = "MaLingAgent",
    val createdAt: Long = System.currentTimeMillis(),
    val includeSecrets: Boolean = true,
    val filesCount: Int = 0,
    val includedDirs: List<String> = emptyList(),
)

/** 打包摘要 */
data class BackupSummary(
    val filesCount: Int,
    val totalBytes: Long,
    val encrypted: Boolean,
    val createdAt: Long,
    val includeSecrets: Boolean = true,
)

/** 打包产物（最终字节流 + 摘要） */
data class BackupArchive(
    val bytes: ByteArray,
    val summary: BackupSummary,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BackupArchive) return false
        return bytes.contentEquals(other.bytes) && summary == other.summary
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + summary.hashCode()
}

/** 恢复结果明细 */
data class RestoreResult(
    val filesCount: Int,
    val totalBytes: Long,
    val encrypted: Boolean,
    val settingsRestored: Boolean,
    val sessionsCount: Int,
    val memoriesCount: Int,
    val charactersCount: Int,
    val skillsCount: Int,
    val pluginsCount: Int,
    val createdAt: Long,
    val includeSecrets: Boolean = true,
)

/**
 * 全量加密/明文 ZIP 备份与原子恢复引擎（纯 JVM + javax.crypto，零第三方依赖）。
 *
 * 备份范围（白名单，严格排除 PRoot Ubuntu / Termux / 日志 / 缓存 / 临时文件）：
 * - `settings.json`（DataStore 中的 AppSettings 序列化导出，支持 includeSecrets=false 脱敏）
 * - `sessions/`、`characters/`、`memory/`、`skills/`、`plugins/`、`fonts/`、`avatars/`
 *
 * 加密容器格式（二进制头 `MLBK1`）：
 * `[5B "MLBK1"][16B random salt][12B random IV][AES-256-GCM ciphertext + 16B tag]`
 * 密钥派生：PBKDF2WithHmacSHA256，120,000 次迭代，256-bit 密钥；头 33 字节绑定为 GCM AAD。
 *
 * 内存安全：流式 `ZipOutputStream -> CipherOutputStream -> File` 与 `File -> CipherInputStream -> tempZip -> ZipInputStream`，
 * 避免大备份在堆上同时保留多份 100MB 字节数组导致 OOM。
 */
object BackupManager {

    private val MAGIC = byteArrayOf(0x4D, 0x4C, 0x42, 0x4B, 0x31) // "MLBK1"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val HEADER_LEN = 5 + SALT_LEN + IV_LEN // 33 bytes
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 120_000
    private const val AES_KEY_BITS = 256
    private const val IO_BUFFER_SIZE = 16 * 1024

    const val MAX_ENTRY_COUNT = 2000
    const val MAX_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L // 100 MB
    const val MAX_ENCRYPTED_BYTES = 120L * 1024L * 1024L // 120 MB
    const val MAX_MANIFEST_JSON_BYTES = 256L * 1024L // 256 KB
    const val MAX_CONFIG_JSON_BYTES = 4L * 1024L * 1024L // 4 MB
    const val MAX_BOOKMARKS_JSON_BYTES = BookmarkRepo.MAX_FILE_BYTES // 8 MB

    private const val MANIFEST_FILE = "manifest.json"
    private const val SETTINGS_FILE = "settings.json"

    val BACKUP_DIRS: List<String> = listOf(
        "sessions",
        "characters",
        "memory",
        "skills",
        "plugins",
        "fonts",
        "avatars",
    )

    val BACKUP_ROOT_FILES: List<String> = listOf(
        AssistantPresetRepo.FILE_NAME,
        WorkflowMacroRepo.FILE_NAME,
        BookmarkRepo.FILE_NAME,
    )

    private val ALLOWED_DIRS: Set<String> = BACKUP_DIRS.toSet()
    private val ALLOWED_ROOT_FILES: Set<String> = setOf(MANIFEST_FILE, SETTINGS_FILE) + BACKUP_ROOT_FILES
    private val SENSITIVE_HEADER_TOKENS = listOf("auth", "key", "token", "secret", "cookie", "pass")

    private val secureRandom = SecureRandom()
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    /** 自动识别是否为 MLBK1 加密备份格式 */
    fun isEncrypted(bytes: ByteArray): Boolean {
        if (bytes.size < MAGIC.size) return false
        for (i in MAGIC.indices) {
            if (bytes[i] != MAGIC[i]) return false
        }
        return true
    }

    /** 仅读文件头 5 字节判断是否为 MLBK1 加密备份（零堆峰值） */
    fun isEncryptedFile(file: File): Boolean {
        val head = readFileHeader(file, MAGIC.size) ?: return false
        return isEncrypted(head)
    }

    /** 识别是否为标准明文 ZIP 容器（PK\x03\x04 / PK\x05\x06 / PK\x07\x08） */
    fun isPlainZip(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        return (b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06) || (b2 == 0x07 && b3 == 0x08)
    }

    /** 仅读文件头 4 字节判断是否为标准明文 ZIP（零堆峰值） */
    fun isPlainZipFile(file: File): Boolean {
        val head = readFileHeader(file, 4) ?: return false
        return isPlainZip(head)
    }

    private fun readFileHeader(file: File, maxBytes: Int): ByteArray? {
        if (!file.isFile || file.length() < maxBytes) return null
        return runCatching {
            val buf = ByteArray(maxBytes)
            file.inputStream().use { ins ->
                var offset = 0
                while (offset < maxBytes) {
                    val n = ins.read(buf, offset, maxBytes - offset)
                    if (n < 0) return@use null
                    offset += n
                }
                buf
            }
        }.getOrNull()
    }

    /** 生成默认备份文件名（加密用 .mlbak，明文用 .zip） */
    fun defaultBackupFileName(encrypted: Boolean, nowMs: Long = System.currentTimeMillis()): String {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(nowMs))
        val ext = if (encrypted) "mlbak" else "zip"
        return "maling_backup_$stamp.$ext"
    }

    /** 脱敏设置：清除提供商 API Key/轮转密钥、SSH 密码与敏感鉴权请求头 */
    fun stripSecrets(settings: AppSettings): AppSettings = settings.copy(
        providers = settings.providers.map { p ->
            p.copy(
                apiKey = "",
                apiKeys = emptyList(),
                customHeaders = stripSensitiveHeaders(p.customHeaders),
            )
        },
        sshPassword = "",
        mcpServers = settings.mcpServers.map { m ->
            m.copy(headers = stripSensitiveHeaders(m.headers))
        },
    )

    private fun stripSensitiveHeaders(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { key ->
            val lower = key.lowercase(Locale.US)
            SENSITIVE_HEADER_TOKENS.none { token -> lower.contains(token) }
        }

    /** AES-256-GCM + PBKDF2WithHmacSHA256 内存加密（保留供小数据与单元测试兼容） */
    fun encrypt(plainBytes: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "加密密码不能为空" }
        val salt = ByteArray(SALT_LEN).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { secureRandom.nextBytes(it) }
        val header = buildHeader(salt, iv)

        val keyBytes = deriveKey(password, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)
            val cipherText = cipher.doFinal(plainBytes)
            ByteArray(HEADER_LEN + cipherText.size).also { out ->
                System.arraycopy(header, 0, out, 0, HEADER_LEN)
                System.arraycopy(cipherText, 0, out, HEADER_LEN, cipherText.size)
            }
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    /** AES-256-GCM + PBKDF2WithHmacSHA256 内存解密（保留供小数据与单元测试兼容） */
    fun decrypt(encryptedBytes: ByteArray, password: String): Result<ByteArray> {
        if (!isEncrypted(encryptedBytes)) {
            return Result.failure(IllegalArgumentException("不是有效的加密备份文件（缺少 MLBK1 文件头）"))
        }
        if (password.isEmpty()) {
            return Result.failure(IllegalArgumentException("该备份已加密，请输入解密密码"))
        }
        if (encryptedBytes.size < HEADER_LEN + (GCM_TAG_BITS / 8)) {
            return Result.failure(IllegalArgumentException("加密备份文件不完整或已损坏"))
        }
        val header = encryptedBytes.copyOfRange(0, HEADER_LEN)
        val salt = encryptedBytes.copyOfRange(MAGIC.size, MAGIC.size + SALT_LEN)
        val iv = encryptedBytes.copyOfRange(MAGIC.size + SALT_LEN, HEADER_LEN)
        val keyBytes = deriveKey(password, salt)
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(header)
            val plain = cipher.doFinal(encryptedBytes, HEADER_LEN, encryptedBytes.size - HEADER_LEN)
            Result.success(plain)
        } catch (e: Throwable) {
            mapDecryptFailure(e)
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
        }
    }

    /** 流式文件解密：从加密文件经 CipherInputStream 写入临时明文 ZIP（全量验签通过后才交付解包） */
    internal fun decryptFile(encryptedFile: File, destZipFile: File, password: String): Result<Unit> {
        if (!encryptedFile.isFile) {
            return Result.failure(IllegalArgumentException("备份文件不存在"))
        }
        if (!isEncryptedFile(encryptedFile)) {
            return Result.failure(IllegalArgumentException("不是有效的加密备份文件（缺少 MLBK1 文件头）"))
        }
        if (password.isEmpty()) {
            return Result.failure(IllegalArgumentException("该备份已加密，请输入解密密码"))
        }
        val fileLen = encryptedFile.length()
        if (fileLen < HEADER_LEN + (GCM_TAG_BITS / 8)) {
            return Result.failure(IllegalArgumentException("加密备份文件不完整或已损坏"))
        }
        if (fileLen > MAX_ENCRYPTED_BYTES) {
            return Result.failure(
                SecurityException("备份文件体积超出安全限制（最大 ${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB）"),
            )
        }
        val header = ByteArray(HEADER_LEN)
        return try {
            encryptedFile.inputStream().buffered(IO_BUFFER_SIZE).use { rawIn ->
                readFullyExact(rawIn, header)
                val salt = header.copyOfRange(MAGIC.size, MAGIC.size + SALT_LEN)
                val iv = header.copyOfRange(MAGIC.size + SALT_LEN, HEADER_LEN)
                val keyBytes = deriveKey(password, salt)
                try {
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(
                        Cipher.DECRYPT_MODE,
                        SecretKeySpec(keyBytes, "AES"),
                        GCMParameterSpec(GCM_TAG_BITS, iv),
                    )
                    cipher.updateAAD(header)
                    destZipFile.parentFile?.mkdirs()
                    CipherInputStream(rawIn, cipher).use { cis ->
                        destZipFile.outputStream().buffered(IO_BUFFER_SIZE).use { out ->
                            val buf = ByteArray(IO_BUFFER_SIZE)
                            var written = 0L
                            while (true) {
                                val n = cis.read(buf)
                                if (n < 0) break
                                written += n
                                if (written > MAX_ENCRYPTED_BYTES) {
                                    throw SecurityException("解密后的备份体积超过安全限制")
                                }
                                out.write(buf, 0, n)
                            }
                            out.flush()
                        }
                    }
                } finally {
                    Arrays.fill(keyBytes, 0.toByte())
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            runCatching { destZipFile.delete() }
            throw e
        } catch (e: SecurityException) {
            runCatching { destZipFile.delete() }
            Result.failure(e)
        } catch (e: Throwable) {
            runCatching { destZipFile.delete() }
            mapDecryptFailure(e)
        }
    }

    private fun <T> mapDecryptFailure(e: Throwable): Result<T> {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is AEADBadTagException) {
                return Result.failure(IllegalArgumentException("解密失败：密码错误或备份文件已被篡改"))
            }
            if (cur is GeneralSecurityException) {
                return Result.failure(IllegalArgumentException("解密失败：密码错误或备份文件已损坏"))
            }
            cur = cur.cause
        }
        return Result.failure(IllegalArgumentException("解密失败：${e.message ?: "未知错误"}"))
    }

    private fun buildHeader(salt: ByteArray, iv: ByteArray): ByteArray = ByteArray(HEADER_LEN).apply {
        System.arraycopy(MAGIC, 0, this, 0, MAGIC.size)
        System.arraycopy(salt, 0, this, MAGIC.size, SALT_LEN)
        System.arraycopy(iv, 0, this, MAGIC.size + SALT_LEN, IV_LEN)
    }

    private fun readFullyExact(ins: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val n = ins.read(target, offset, target.size - offset)
            if (n < 0) throw EOFException("加密备份文件头不完整")
            offset += n
        }
    }

    private fun deriveKey(password: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, PBKDF2_ITERATIONS, AES_KEY_BITS)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private suspend fun readSettingsOrDefault(settingsRepo: SettingsRepo): AppSettings =
        try {
            settingsRepo.settings.first()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AppSettings()
        }

    // ============ Android 应用层流式文件接口（推荐，零 OOM 堆峰值） ============

    /** Android 应用层流式打包到目标文件（从 SettingsRepo 读取设置，显式重抛 CancellationException） */
    suspend fun createBackupToFileFromApp(
        context: Context,
        settingsRepo: SettingsRepo,
        destFile: File,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupSummary> {
        val settings = readSettingsOrDefault(settingsRepo)
        return createBackupToFile(
            filesDir = context.filesDir,
            settings = settings,
            destFile = destFile,
            password = password,
            includeSecrets = includeSecrets,
            nowMs = nowMs,
        )
    }

    /** Android 应用层流式恢复：直接从本地临时文件流式解包还原并写回 SettingsRepo */
    suspend fun restoreBackupFromFileToApp(
        context: Context,
        settingsRepo: SettingsRepo,
        archiveFile: File,
        password: String? = null,
    ): Result<RestoreResult> = restoreBackupFromFile(
        filesDir = context.filesDir,
        archiveFile = archiveFile,
        password = password,
        onRestoreSettings = { restored -> settingsRepo.update { prepareRestoredSettings(restored) } },
    ).also { if (it.isSuccess) CustomFonts.clearCache() }

    /**
     * 恢复备份时标记历史破坏性/覆盖性迁移已完成（`claudeUiMigrated`、`permissionsMigrated`、
     * `navImmersiveMigrated`、`jianshangMigrationDone`），保护刚恢复的旧版主题、字体、权限默认值、
     * 导航栏位置与安全边界设置不被覆盖（#383 P2 #5）；同时仅运行纯增量工具解锁迁移
     *（#364 P1 #3：使恢复的旧备份立刻解锁 `fs_edit` 与媒体工具，无需重启）。
     */
    internal fun prepareRestoredSettings(restored: AppSettings): AppSettings =
        SettingsRepo.applyStartupMigrations(
            current = restored.copy(
                claudeUiMigrated = true,
                permissionsMigrated = true,
                navImmersiveMigrated = true,
                jianshangMigrationDone = true,
            ),
            hasExistingStoredSettings = false,
        ).settings

    // ============ Android 应用层字节数组兼容接口 ============

    /** Android 应用层便捷打包：从 SettingsRepo 读取最新设置并打包 filesDir 下全部业务数据 */
    suspend fun createBackupFromApp(
        context: Context,
        settingsRepo: SettingsRepo,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupArchive> {
        val settings = readSettingsOrDefault(settingsRepo)
        return createBackup(
            filesDir = context.filesDir,
            settings = settings,
            password = password,
            includeSecrets = includeSecrets,
            nowMs = nowMs,
        )
    }

    /** Android 应用层便捷恢复：解压还原 filesDir 业务数据并同步写回 SettingsRepo */
    suspend fun restoreBackupToApp(
        context: Context,
        settingsRepo: SettingsRepo,
        archiveBytes: ByteArray,
        password: String? = null,
    ): Result<RestoreResult> = restoreBackup(
        filesDir = context.filesDir,
        archiveBytes = archiveBytes,
        password = password,
        onRestoreSettings = { restored -> settingsRepo.update { prepareRestoredSettings(restored) } },
    ).also { if (it.isSuccess) CustomFonts.clearCache() }

    // ============ 纯 JVM 流式打包 / 恢复核心引擎 ============

    /**
     * 纯 JVM 流式打包到文件：`ZipOutputStream -> (CipherOutputStream) -> destFile`，全程恒定 16KB 缓冲。
     * @param password 传入非空字符串即启用 MLBK1 AES-256-GCM 流式加密；null 或空串生成明文 ZIP。
     */
    fun createBackupToFile(
        filesDir: File,
        settings: AppSettings?,
        destFile: File,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupSummary> = try {
        val baseCanon = filesDir.canonicalFile
        val entriesToPack = mutableListOf<Pair<String, File>>()
        val includedDirs = mutableListOf<String>()

        for (dirName in BACKUP_DIRS) {
            val subDir = File(baseCanon, dirName)
            if (!subDir.isDirectory) continue
            includedDirs.add(dirName)
            val subCanon = subDir.canonicalFile
            if (!subCanon.path.startsWith(baseCanon.path + File.separator)) continue
            subDir.walkTopDown()
                .onEnter { d -> !shouldSkipDir(dirName, d.name) }
                .forEach { f ->
                    if (!f.isFile) return@forEach
                    if (shouldSkipFile(dirName, f.name)) return@forEach
                    val fCanon = runCatching { f.canonicalFile }.getOrNull() ?: return@forEach
                    if (!fCanon.path.startsWith(subCanon.path + File.separator)) return@forEach
                    val rel = f.relativeTo(baseCanon).path.replace('\\', '/')
                    entriesToPack.add(rel to f)
                }
        }
        for (rootFileName in BACKUP_ROOT_FILES) {
            val f = File(baseCanon, rootFileName)
            if (!f.isFile || Files.isSymbolicLink(f.toPath())) continue
            val fCanon = runCatching { f.canonicalFile }.getOrNull() ?: continue
            if (!fCanon.path.startsWith(baseCanon.path + File.separator)) continue
            entriesToPack.add(rootFileName to f)
        }
        entriesToPack.sortBy { it.first }

        val packedFilesCount = entriesToPack.size + (if (settings != null) 1 else 0)
        val manifest = BackupManifest(
            version = 1,
            createdAt = nowMs,
            includeSecrets = includeSecrets,
            filesCount = packedFilesCount,
            includedDirs = includedDirs,
        )

        destFile.parentFile?.mkdirs()
        val encrypted = !password.isNullOrEmpty()
        if (!password.isNullOrEmpty()) {
            val salt = ByteArray(SALT_LEN).also { secureRandom.nextBytes(it) }
            val iv = ByteArray(IV_LEN).also { secureRandom.nextBytes(it) }
            val header = buildHeader(salt, iv)
            val keyBytes = deriveKey(password, salt)
            try {
                destFile.outputStream().buffered(IO_BUFFER_SIZE).use { rawOut ->
                    rawOut.write(header)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(
                        Cipher.ENCRYPT_MODE,
                        SecretKeySpec(keyBytes, "AES"),
                        GCMParameterSpec(GCM_TAG_BITS, iv),
                    )
                    cipher.updateAAD(header)
                    CipherOutputStream(rawOut, cipher).use { cipherOut ->
                        ZipOutputStream(cipherOut).use { zos ->
                            writeZipContents(zos, manifest, settings, includeSecrets, entriesToPack)
                        }
                    }
                }
            } finally {
                Arrays.fill(keyBytes, 0.toByte())
            }
        } else {
            destFile.outputStream().buffered(IO_BUFFER_SIZE).use { rawOut ->
                ZipOutputStream(rawOut).use { zos ->
                    writeZipContents(zos, manifest, settings, includeSecrets, entriesToPack)
                }
            }
        }

        Result.success(
            BackupSummary(
                filesCount = packedFilesCount,
                totalBytes = destFile.length(),
                encrypted = encrypted,
                createdAt = nowMs,
                includeSecrets = includeSecrets,
            ),
        )
    } catch (e: CancellationException) {
        runCatching { destFile.delete() }
        throw e
    } catch (e: Throwable) {
        runCatching { destFile.delete() }
        Result.failure(e)
    }

    private fun writeZipContents(
        zos: ZipOutputStream,
        manifest: BackupManifest,
        settings: AppSettings?,
        includeSecrets: Boolean,
        entriesToPack: List<Pair<String, File>>,
    ) {
        val buf = ByteArray(IO_BUFFER_SIZE)

        // 1. manifest.json
        val manifestBytes = json.encodeToString(BackupManifest.serializer(), manifest).toByteArray(Charsets.UTF_8)
        zos.putNextEntry(ZipEntry(MANIFEST_FILE))
        zos.write(manifestBytes)
        zos.closeEntry()

        // 2. settings.json
        if (settings != null) {
            val effectiveSettings = if (includeSecrets) settings else stripSecrets(settings)
            val settingsBytes = json.encodeToString(AppSettings.serializer(), effectiveSettings)
                .toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry(SETTINGS_FILE))
            zos.write(settingsBytes)
            zos.closeEntry()
        }

        // 3. 业务目录文件
        for ((relPath, file) in entriesToPack) {
            zos.putNextEntry(ZipEntry(relPath).apply { time = file.lastModified() })
            file.inputStream().buffered(IO_BUFFER_SIZE).use { ins ->
                while (true) {
                    val n = ins.read(buf)
                    if (n < 0) break
                    zos.write(buf, 0, n)
                }
            }
            zos.closeEntry()
        }
    }

    /**
     * 纯 JVM 打包接口（保留字节数组返回以兼容现有调用与测试，底层复用流式文件引擎）。
     */
    fun createBackup(
        filesDir: File,
        settings: AppSettings?,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupArchive> {
        val tmpFile = Files.createTempFile("maling_backup_", ".tmp").toFile()
        return try {
            val summary = createBackupToFile(
                filesDir = filesDir,
                settings = settings,
                destFile = tmpFile,
                password = password,
                includeSecrets = includeSecrets,
                nowMs = nowMs,
            ).getOrElse { return Result.failure(it) }
            Result.success(BackupArchive(bytes = tmpFile.readBytes(), summary = summary))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        } finally {
            runCatching { tmpFile.delete() }
        }
    }

    /**
     * 纯 JVM 原子恢复（字节数组兼容接口，委托至流式文件恢复引擎）。
     */
    suspend fun restoreBackup(
        filesDir: File,
        archiveBytes: ByteArray,
        password: String? = null,
        onRestoreSettings: (suspend (AppSettings) -> Unit)? = null,
        maxEntries: Int = MAX_ENTRY_COUNT,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
    ): Result<RestoreResult> {
        if (archiveBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        if (archiveBytes.size.toLong() > MAX_ENCRYPTED_BYTES) {
            return Result.failure(
                SecurityException("备份文件体积超出安全限制（最大 ${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB）"),
            )
        }
        val tmpArchive = Files.createTempFile("maling_restore_in_", ".tmp").toFile()
        return try {
            tmpArchive.writeBytes(archiveBytes)
            restoreBackupFromFile(
                filesDir = filesDir,
                archiveFile = tmpArchive,
                password = password,
                onRestoreSettings = onRestoreSettings,
                maxEntries = maxEntries,
                maxUncompressedBytes = maxUncompressedBytes,
            )
        } finally {
            runCatching { tmpArchive.delete() }
        }
    }

    /**
     * 纯 JVM 流式原子恢复接口（零大字节数组堆分配）：
     * 1) 仅读文件头自动检测 MLBK1 加密容器或明文 ZIP；
     * 2) 加密容器通过 CipherInputStream 流式解密至临时 ZIP 并完成 GCM 鉴权；
     * 3) 严格校验 Zip-Slip 规范路径 Containment、条目数上限(2000)与解压总大小上限(100MB)；
     * 4) 全量先解压至隔离暂存目录并预校验 settings.json；
     * 5) 替换前先完成旧目录完整备份并记录 swappedDirs，任一步骤失败均完整回滚。
     */
    suspend fun restoreBackupFromFile(
        filesDir: File,
        archiveFile: File,
        password: String? = null,
        onRestoreSettings: (suspend (AppSettings) -> Unit)? = null,
        maxEntries: Int = MAX_ENTRY_COUNT,
        maxUncompressedBytes: Long = MAX_UNCOMPRESSED_BYTES,
    ): Result<RestoreResult> {
        if (!archiveFile.isFile || archiveFile.length() == 0L) {
            return Result.failure(IllegalArgumentException("备份文件内容为空"))
        }
        if (archiveFile.length() > MAX_ENCRYPTED_BYTES) {
            return Result.failure(
                SecurityException("备份文件体积超出安全限制（最大 ${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB）"),
            )
        }

        val encrypted = isEncryptedFile(archiveFile)
        filesDir.mkdirs()
        val baseCanon = filesDir.canonicalFile
        val suffix = UUID.randomUUID().toString().take(12)
        val decryptedZipFile = if (encrypted) File(baseCanon, ".backup_dec_$suffix.zip") else null
        val stagingDir = File(baseCanon, ".backup_stage_$suffix")
        val rollbackDir = File(baseCanon, ".backup_rollback_$suffix")
        val swappedDirs = mutableListOf<String>()
        val swappedRootFiles = mutableListOf<String>()

        return try {
            val zipFile = if (encrypted) {
                if (password.isNullOrEmpty()) {
                    return Result.failure(IllegalArgumentException("该备份已加密，请输入解密密码"))
                }
                val dec = decryptedZipFile!!
                decryptFile(archiveFile, dec, password).getOrElse { return Result.failure(it) }
                dec
            } else {
                archiveFile
            }

            if (!isPlainZipFile(zipFile)) {
                return Result.failure(IllegalArgumentException("无效的备份文件格式（仅支持 .mlbak 或 .zip 备份）"))
            }

            stagingDir.mkdirs()
            val stagingCanon = stagingDir.canonicalFile
            var entryCount = 0
            var totalExtracted = 0L
            var restoredFileCount = 0
            val buf = ByteArray(IO_BUFFER_SIZE)

            ZipInputStream(zipFile.inputStream().buffered(IO_BUFFER_SIZE)).use { zin ->
                while (true) {
                    val entry = zin.nextEntry ?: break
                    try {
                        entryCount++
                        if (entryCount > maxEntries) {
                            throw SecurityException("备份包条目数量超过安全限制（最多 $maxEntries 个）")
                        }
                        val safeRel = normalizeSafeZipEntryPath(entry.name, entry.isDirectory)
                            ?: continue
                        if (entry.isDirectory) continue

                        // 忽略 macOS 重打包产生的无害元数据，其余未知根目录跳过，但仍计入体积防炸弹
                        val topSegment = safeRel.substringBefore('/')
                        val isAllowed = (safeRel in ALLOWED_ROOT_FILES) ||
                            (safeRel.contains('/') && topSegment in ALLOWED_DIRS)

                        if (!isAllowed) {
                            while (true) {
                                val n = zin.read(buf)
                                if (n < 0) break
                                totalExtracted += n
                                if (totalExtracted > maxUncompressedBytes) {
                                    throw SecurityException(
                                        "备份包解压总大小超过安全限制（最大 ${maxUncompressedBytes / (1024 * 1024)}MB）",
                                    )
                                }
                            }
                            continue
                        }

                        val outFile = File(stagingCanon, safeRel)
                        val outCanon = outFile.canonicalFile
                        if (!outCanon.path.startsWith(stagingCanon.path + File.separator)) {
                            throw SecurityException("检测到非法备份路径（Zip-Slip）：${entry.name}")
                        }
                        val entryMaxBytes = when (safeRel) {
                            MANIFEST_FILE -> MAX_MANIFEST_JSON_BYTES
                            SETTINGS_FILE, AssistantPresetRepo.FILE_NAME, WorkflowMacroRepo.FILE_NAME -> MAX_CONFIG_JSON_BYTES
                            BookmarkRepo.FILE_NAME -> MAX_BOOKMARKS_JSON_BYTES
                            else -> Long.MAX_VALUE
                        }
                        var entryBytes = 0L
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().buffered(IO_BUFFER_SIZE).use { os ->
                            while (true) {
                                val n = zin.read(buf)
                                if (n < 0) break
                                totalExtracted += n
                                entryBytes += n
                                if (entryBytes > entryMaxBytes) {
                                    throw SecurityException(formatJsonSizeLimitMessage(safeRel, entryMaxBytes))
                                }
                                if (totalExtracted > maxUncompressedBytes) {
                                    throw SecurityException(
                                        "备份包解压总大小超过安全限制（最大 ${maxUncompressedBytes / (1024 * 1024)}MB）",
                                    )
                                }
                                os.write(buf, 0, n)
                            }
                        }
                        if (entry.time > 0L) {
                            runCatching { outFile.setLastModified(entry.time) }
                        }
                        if (safeRel != MANIFEST_FILE) {
                            restoredFileCount++
                        }
                    } finally {
                        zin.closeEntry()
                    }
                }
            }

            // 预解析 manifest.json 与 settings.json（任何越限或损坏都在触碰正式目录前中止）
            val manifestFile = File(stagingCanon, MANIFEST_FILE)
            val manifest = if (manifestFile.isFile) {
                val rawManifest = readBoundedJsonText(manifestFile, MAX_MANIFEST_JSON_BYTES, MANIFEST_FILE)
                runCatching {
                    json.decodeFromString(BackupManifest.serializer(), rawManifest)
                }.getOrElse {
                    throw IllegalArgumentException("备份清单 manifest.json 损坏：${it.message}")
                }
            } else {
                null
            }

            val settingsFile = File(stagingCanon, SETTINGS_FILE)
            val parsedSettings = if (settingsFile.isFile) {
                val rawSettings = readBoundedJsonText(settingsFile, MAX_CONFIG_JSON_BYTES, SETTINGS_FILE)
                runCatching {
                    json.decodeFromString(AppSettings.serializer(), rawSettings)
                }.getOrElse {
                    throw IllegalArgumentException("备份中的 settings.json 损坏：${it.message}")
                }
            } else {
                null
            }

            val stagedDirs = BACKUP_DIRS.filter { d ->
                File(stagingCanon, d).isDirectory || (manifest?.includedDirs?.contains(d) == true)
            }
            val stagedRootFiles = BACKUP_ROOT_FILES.filter { name ->
                File(stagingCanon, name).isFile
            }
            // 预校验 assistant_presets.json，越限或损坏均在触碰正式目录前中止
            val stagedPresetsFile = File(stagingCanon, AssistantPresetRepo.FILE_NAME)
            if (stagedPresetsFile.isFile) {
                val rawPresets = readBoundedJsonText(
                    stagedPresetsFile,
                    MAX_CONFIG_JSON_BYTES,
                    AssistantPresetRepo.FILE_NAME,
                ).trim()
                if (rawPresets.isNotEmpty()) {
                    runCatching {
                        json.decodeFromString(ListSerializer(AssistantPreset.serializer()), rawPresets)
                    }.getOrElse {
                        throw IllegalArgumentException("备份中的 ${AssistantPresetRepo.FILE_NAME} 损坏：${it.message}")
                    }
                }
            }
            // 预校验 workflow_macros.json，越限或损坏均在触碰正式目录前中止
            val stagedWorkflowsFile = File(stagingCanon, WorkflowMacroRepo.FILE_NAME)
            if (stagedWorkflowsFile.isFile) {
                val rawWorkflows = readBoundedJsonText(
                    stagedWorkflowsFile,
                    MAX_CONFIG_JSON_BYTES,
                    WorkflowMacroRepo.FILE_NAME,
                ).trim()
                if (rawWorkflows.isNotEmpty()) {
                    runCatching {
                        json.decodeFromString(ListSerializer(WorkflowMacro.serializer()), rawWorkflows)
                    }.getOrElse {
                        throw IllegalArgumentException("备份中的 ${WorkflowMacroRepo.FILE_NAME} 损坏：${it.message}")
                    }
                }
            }
            // 预校验 bookmarks.json，越限或损坏均在触碰正式目录前中止
            val stagedBookmarksFile = File(stagingCanon, BookmarkRepo.FILE_NAME)
            if (stagedBookmarksFile.isFile) {
                val rawBookmarks = readBoundedJsonText(
                    stagedBookmarksFile,
                    MAX_BOOKMARKS_JSON_BYTES,
                    BookmarkRepo.FILE_NAME,
                ).trim()
                if (rawBookmarks.isNotEmpty()) {
                    runCatching {
                        json.decodeFromString(ListSerializer(MessageBookmark.serializer()), rawBookmarks)
                    }.getOrElse {
                        throw IllegalArgumentException("备份中的 ${BookmarkRepo.FILE_NAME} 损坏：${it.message}")
                    }
                }
            }
            if (manifest == null && parsedSettings == null && stagedDirs.isEmpty() && stagedRootFiles.isEmpty()) {
                throw IllegalArgumentException("未在压缩包中找到可识别的码灵助手备份数据")
            }

            // 统计恢复条目数量（基于暂存区）
            val sessionsCount = countMatchingFiles(File(stagingCanon, "sessions")) { it.extension == "json" }
            val memoriesCount = countMatchingFiles(File(stagingCanon, "memory")) {
                it.extension.equals("md", ignoreCase = true) && !it.name.startsWith(".")
            }
            val charactersCount = countMatchingFiles(File(stagingCanon, "characters")) { it.extension == "json" }
            val pluginsCount = countMatchingFiles(File(stagingCanon, "plugins")) { it.extension == "json" }
            val skillsCount = File(stagingCanon, "skills")
                .listFiles { f -> f.isDirectory && !f.name.startsWith(".") && File(f, "SKILL.md").isFile }
                ?.size ?: 0

            // 原子替换正式目录：
            // 1) 若 liveDir 存在，优先原子 rename 至 rollbackDir；rename 不可用时先完整复制至 rollbackDir（期间 liveDir 零改动）
            // 2) 在修改/删除 liveDir 之前先记录 swappedDirs.add(dirName)，保证任何中途异常都能 100% 回滚
            rollbackDir.mkdirs()
            for (dirName in stagedDirs) {
                val liveDir = File(baseCanon, dirName)
                val stagedDir = File(stagingCanon, dirName)
                val rbDir = File(rollbackDir, dirName)
                if (liveDir.exists()) {
                    if (rbDir.exists()) rbDir.deleteRecursively()
                    val renamedToRollback = liveDir.renameTo(rbDir)
                    if (renamedToRollback) {
                        swappedDirs.add(dirName)
                    } else {
                        // 复制完成前不触碰 liveDir；仅在完整副本落盘后才标记 swappedDirs 并删除 liveDir
                        liveDir.copyRecursively(rbDir, overwrite = true)
                        swappedDirs.add(dirName)
                        if (!liveDir.deleteRecursively()) {
                            throw IllegalStateException("无法清理旧目录：$dirName")
                        }
                    }
                } else {
                    swappedDirs.add(dirName)
                }
                if (stagedDir.isDirectory) {
                    moveDirOrCopy(stagedDir, liveDir)
                } else {
                    liveDir.mkdirs()
                }
            }
            // 原子替换白名单根目录数据文件（如 assistant_presets.json），并记录回滚副本
            for (fileName in stagedRootFiles) {
                val liveFile = File(baseCanon, fileName)
                val stagedFile = File(stagingCanon, fileName)
                val rbFile = File(rollbackDir, fileName)
                if (liveFile.isFile) {
                    rbFile.parentFile?.mkdirs()
                    liveFile.copyTo(rbFile, overwrite = true)
                }
                swappedRootFiles.add(fileName)
                moveFileOrCopy(stagedFile, liveFile)
            }

            if (parsedSettings != null && onRestoreSettings != null) {
                onRestoreSettings(parsedSettings)
            }

            Result.success(
                RestoreResult(
                    filesCount = restoredFileCount,
                    totalBytes = totalExtracted,
                    encrypted = encrypted,
                    settingsRestored = parsedSettings != null,
                    sessionsCount = sessionsCount,
                    memoriesCount = memoriesCount,
                    charactersCount = charactersCount,
                    skillsCount = skillsCount,
                    pluginsCount = pluginsCount,
                    createdAt = manifest?.createdAt ?: 0L,
                    includeSecrets = manifest?.includeSecrets ?: true,
                ),
            )
        } catch (e: Throwable) {
            // 发生任意失败时自动回滚已切换的白名单根文件与正式目录
            for (fileName in swappedRootFiles.asReversed()) {
                runCatching {
                    val liveFile = File(baseCanon, fileName)
                    val rbFile = File(rollbackDir, fileName)
                    if (rbFile.isFile) {
                        moveFileOrCopy(rbFile, liveFile)
                    } else {
                        liveFile.delete()
                    }
                }
            }
            for (dirName in swappedDirs.asReversed()) {
                runCatching {
                    val liveDir = File(baseCanon, dirName)
                    val rbDir = File(rollbackDir, dirName)
                    liveDir.deleteRecursively()
                    if (rbDir.exists()) {
                        moveDirOrCopy(rbDir, liveDir)
                    }
                }
            }
            if (e is CancellationException) throw e
            Result.failure(e)
        } finally {
            runCatching { decryptedZipFile?.delete() }
            runCatching { stagingDir.deleteRecursively() }
            runCatching { rollbackDir.deleteRecursively() }
        }
    }

    private fun formatJsonSizeLimitMessage(displayName: String, maxBytes: Long): String {
        val limitText = if (maxBytes >= 1024L * 1024L) {
            "${maxBytes / (1024L * 1024L)}MB"
        } else {
            "${maxBytes / 1024L}KB"
        }
        return "备份中的 $displayName 体积超过安全限制（最大 $limitText）"
    }

    /** Wave 9 (#131 P1 #8)：在调用 readText() 前强校验单 JSON 文件大小上限，防止恶意超大配置触发 OOM */
    internal fun readBoundedJsonText(file: File, maxBytes: Long, displayName: String): String {
        if (file.length() > maxBytes) {
            throw SecurityException(formatJsonSizeLimitMessage(displayName, maxBytes))
        }
        return file.readText(Charsets.UTF_8)
    }

    private fun countMatchingFiles(dir: File, predicate: (File) -> Boolean): Int {
        if (!dir.isDirectory) return 0
        return dir.listFiles { f -> f.isFile && predicate(f) }?.size ?: 0
    }

    private fun moveDirOrCopy(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        if (dest.exists()) dest.deleteRecursively()
        if (src.renameTo(dest)) return
        src.copyRecursively(dest, overwrite = true)
        src.deleteRecursively()
    }

    private fun moveFileOrCopy(src: File, dest: File) {
        dest.parentFile?.mkdirs()
        if (dest.exists()) dest.delete()
        if (src.renameTo(dest)) return
        src.copyTo(dest, overwrite = true)
        src.delete()
    }

    private fun shouldSkipDir(topDir: String, dirName: String): Boolean {
        if (topDir == "skills" && (dirName.startsWith(".stage_") || dirName.startsWith(".gh_dl_"))) {
            return true
        }
        return dirName == ".backup_stage" || dirName.startsWith(".backup_")
    }

    private fun shouldSkipFile(topDir: String, fileName: String): Boolean {
        if (fileName.endsWith(".tmp") || fileName.endsWith(".bak")) return true
        if (topDir == "skills" && (fileName.startsWith(".gh_dl_") || fileName.startsWith(".stage_"))) {
            return true
        }
        if (topDir != "skills" && fileName.startsWith(".")) return true
        return false
    }

    /** 校验并规范化 ZIP 条目路径；遭遇路径穿越、绝对路径或空字节立即抛 SecurityException */
    internal fun normalizeSafeZipEntryPath(rawName: String, isDirectory: Boolean): String? {
        if (rawName.contains('\u0000')) {
            throw SecurityException("备份包路径包含非法空字节")
        }
        var normalized = rawName.replace('\\', '/')
        if (normalized.startsWith("/") || (normalized.length >= 2 && normalized[1] == ':')) {
            throw SecurityException("检测到绝对路径 Zip-Slip：$rawName")
        }
        while (normalized.startsWith("./")) {
            normalized = normalized.removePrefix("./")
        }
        if (isDirectory) {
            normalized = normalized.trimEnd('/')
        }
        if (normalized.isEmpty() || normalized == ".") {
            return if (isDirectory) null else throw SecurityException("备份包条目路径为空：$rawName")
        }
        val segments = normalized.split('/')
        for (seg in segments) {
            if (seg.isEmpty() || seg == "." || seg == "..") {
                throw SecurityException("检测到路径穿越 Zip-Slip：$rawName")
            }
        }
        return normalized
    }
}
