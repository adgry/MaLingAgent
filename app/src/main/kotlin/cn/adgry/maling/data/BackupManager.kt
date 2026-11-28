package cn.adgry.maling.data

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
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
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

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
 */
object BackupManager {

    private val MAGIC = byteArrayOf(0x4D, 0x4C, 0x42, 0x4B, 0x31) // "MLBK1"
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val HEADER_LEN = 5 + SALT_LEN + IV_LEN // 33 bytes
    private const val GCM_TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 120_000
    private const val AES_KEY_BITS = 256

    const val MAX_ENTRY_COUNT = 2000
    const val MAX_UNCOMPRESSED_BYTES = 100L * 1024L * 1024L // 100 MB
    const val MAX_ENCRYPTED_BYTES = 120L * 1024L * 1024L // 120 MB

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

    private val ALLOWED_DIRS: Set<String> = BACKUP_DIRS.toSet()
    private val ALLOWED_ROOT_FILES: Set<String> = setOf(MANIFEST_FILE, SETTINGS_FILE)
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

    /** 识别是否为标准明文 ZIP 容器（PK\x03\x04 / PK\x05\x06 / PK\x07\x08） */
    fun isPlainZip(bytes: ByteArray): Boolean {
        if (bytes.size < 4) return false
        if (bytes[0] != 0x50.toByte() || bytes[1] != 0x4B.toByte()) return false
        val b2 = bytes[2].toInt() and 0xFF
        val b3 = bytes[3].toInt() and 0xFF
        return (b2 == 0x03 && b3 == 0x04) || (b2 == 0x05 && b3 == 0x06) || (b2 == 0x07 && b3 == 0x08)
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

    /** AES-256-GCM + PBKDF2WithHmacSHA256 加密 */
    fun encrypt(plainBytes: ByteArray, password: String): ByteArray {
        require(password.isNotEmpty()) { "加密密码不能为空" }
        val salt = ByteArray(SALT_LEN).also { secureRandom.nextBytes(it) }
        val iv = ByteArray(IV_LEN).also { secureRandom.nextBytes(it) }
        val header = ByteArray(HEADER_LEN)
        System.arraycopy(MAGIC, 0, header, 0, MAGIC.size)
        System.arraycopy(salt, 0, header, MAGIC.size, SALT_LEN)
        System.arraycopy(iv, 0, header, MAGIC.size + SALT_LEN, IV_LEN)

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

    /** AES-256-GCM + PBKDF2WithHmacSHA256 解密 */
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
        } catch (_: AEADBadTagException) {
            Result.failure(IllegalArgumentException("解密失败：密码错误或备份文件已被篡改"))
        } catch (_: GeneralSecurityException) {
            Result.failure(IllegalArgumentException("解密失败：密码错误或备份文件已损坏"))
        } catch (e: Exception) {
            Result.failure(IllegalArgumentException("解密失败：${e.message ?: "未知错误"}"))
        } finally {
            Arrays.fill(keyBytes, 0.toByte())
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

    /** Android 应用层便捷打包：从 SettingsRepo 读取最新设置并打包 filesDir 下全部业务数据 */
    suspend fun createBackupFromApp(
        context: Context,
        settingsRepo: SettingsRepo,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupArchive> {
        val settings = runCatching { settingsRepo.settings.first() }.getOrElse { AppSettings() }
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
        onRestoreSettings = { restored -> settingsRepo.update { restored } },
    )

    /**
     * 纯 JVM 打包接口（无 Android Context 依赖，便于单元测试与 CLI 复用）。
     * @param password 传入非空字符串即启用 AES-256-GCM 加密；null 或空串生成明文 ZIP。
     */
    fun createBackup(
        filesDir: File,
        settings: AppSettings?,
        password: String? = null,
        includeSecrets: Boolean = true,
        nowMs: Long = System.currentTimeMillis(),
    ): Result<BackupArchive> = runCatching {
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
        entriesToPack.sortBy { it.first }

        val packedFilesCount = entriesToPack.size + (if (settings != null) 1 else 0)
        val manifest = BackupManifest(
            version = 1,
            createdAt = nowMs,
            includeSecrets = includeSecrets,
            filesCount = packedFilesCount,
            includedDirs = includedDirs,
        )

        val bos = ByteArrayOutputStream()
        var totalRawBytes = 0L
        val buf = ByteArray(16 * 1024)
        ZipOutputStream(bos).use { zos ->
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
                totalRawBytes += settingsBytes.size
                zos.putNextEntry(ZipEntry(SETTINGS_FILE))
                zos.write(settingsBytes)
                zos.closeEntry()
            }

            // 3. 业务目录文件
            for ((relPath, file) in entriesToPack) {
                zos.putNextEntry(ZipEntry(relPath).apply { time = file.lastModified() })
                file.inputStream().buffered().use { ins ->
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        totalRawBytes += n
                        zos.write(buf, 0, n)
                    }
                }
                zos.closeEntry()
            }
        }

        val zipBytes = bos.toByteArray()
        val encrypted = !password.isNullOrEmpty()
        val finalBytes = if (!password.isNullOrEmpty()) encrypt(zipBytes, password) else zipBytes
        BackupArchive(
            bytes = finalBytes,
            summary = BackupSummary(
                filesCount = packedFilesCount,
                totalBytes = finalBytes.size.toLong(),
                encrypted = encrypted,
                createdAt = nowMs,
                includeSecrets = includeSecrets,
            ),
        )
    }

    /**
     * 纯 JVM 原子恢复接口：
     * 1) 自动检测 MLBK1 加密容器或明文 ZIP；
     * 2) 严格校验 Zip-Slip 规范路径 Containment、条目数上限(2000)与解压总大小上限(100MB)；
     * 3) 全量先解压至隔离暂存目录并预校验 settings.json，再原子切换正式目录（失败自动回滚）。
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
            return Result.failure(SecurityException("备份文件体积超出安全限制（最大 ${MAX_ENCRYPTED_BYTES / (1024 * 1024)}MB）"))
        }

        val encrypted = isEncrypted(archiveBytes)
        val zipBytes = if (encrypted) {
            if (password.isNullOrEmpty()) {
                return Result.failure(IllegalArgumentException("该备份已加密，请输入解密密码"))
            }
            decrypt(archiveBytes, password).getOrElse { return Result.failure(it) }
        } else {
            archiveBytes
        }

        if (!isPlainZip(zipBytes)) {
            return Result.failure(IllegalArgumentException("无效的备份文件格式（仅支持 .mlbak 或 .zip 备份）"))
        }

        filesDir.mkdirs()
        val baseCanon = filesDir.canonicalFile
        val suffix = UUID.randomUUID().toString().take(12)
        val stagingDir = File(baseCanon, ".backup_stage_$suffix")
        val rollbackDir = File(baseCanon, ".backup_rollback_$suffix")
        stagingDir.mkdirs()
        val stagingCanon = stagingDir.canonicalFile
        val swappedDirs = mutableListOf<String>()

        return try {
            var entryCount = 0
            var totalExtracted = 0L
            var restoredFileCount = 0
            val buf = ByteArray(16 * 1024)

            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zin ->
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
                                    throw SecurityException("备份包解压总大小超过安全限制（最大 ${maxUncompressedBytes / (1024 * 1024)}MB）")
                                }
                            }
                            continue
                        }

                        val outFile = File(stagingCanon, safeRel)
                        val outCanon = outFile.canonicalFile
                        if (!outCanon.path.startsWith(stagingCanon.path + File.separator)) {
                            throw SecurityException("检测到非法备份路径（Zip-Slip）：${entry.name}")
                        }
                        outFile.parentFile?.mkdirs()
                        outFile.outputStream().buffered().use { os ->
                            while (true) {
                                val n = zin.read(buf)
                                if (n < 0) break
                                totalExtracted += n
                                if (totalExtracted > maxUncompressedBytes) {
                                    throw SecurityException("备份包解压总大小超过安全限制（最大 ${maxUncompressedBytes / (1024 * 1024)}MB）")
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

            // 预解析 manifest.json 与 settings.json（任何损坏都在触碰正式目录前中止）
            val manifestFile = File(stagingCanon, MANIFEST_FILE)
            val manifest = if (manifestFile.isFile) {
                runCatching {
                    json.decodeFromString(BackupManifest.serializer(), manifestFile.readText(Charsets.UTF_8))
                }.getOrElse {
                    throw IllegalArgumentException("备份清单 manifest.json 损坏：${it.message}")
                }
            } else {
                null
            }

            val settingsFile = File(stagingCanon, SETTINGS_FILE)
            val parsedSettings = if (settingsFile.isFile) {
                runCatching {
                    json.decodeFromString(AppSettings.serializer(), settingsFile.readText(Charsets.UTF_8))
                }.getOrElse {
                    throw IllegalArgumentException("备份中的 settings.json 损坏：${it.message}")
                }
            } else {
                null
            }

            val stagedDirs = BACKUP_DIRS.filter { d ->
                File(stagingCanon, d).isDirectory || (manifest?.includedDirs?.contains(d) == true)
            }
            if (manifest == null && parsedSettings == null && stagedDirs.isEmpty()) {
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

            // 原子替换正式目录（先备份旧目录至 rollbackDir，任一步骤出错立即完整回滚）
            rollbackDir.mkdirs()
            for (dirName in stagedDirs) {
                val liveDir = File(baseCanon, dirName)
                val stagedDir = File(stagingCanon, dirName)
                val rbDir = File(rollbackDir, dirName)
                if (liveDir.exists()) {
                    moveDirOrCopy(liveDir, rbDir)
                }
                swappedDirs.add(dirName)
                if (stagedDir.isDirectory) {
                    moveDirOrCopy(stagedDir, liveDir)
                } else {
                    liveDir.mkdirs()
                }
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
            // 发生任意失败时自动回滚已切换的正式目录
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
            runCatching { stagingDir.deleteRecursively() }
            runCatching { rollbackDir.deleteRecursively() }
        }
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
