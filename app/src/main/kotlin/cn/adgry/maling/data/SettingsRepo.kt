package cn.adgry.maling.data

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import cn.adgry.maling.util.DebugLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

private val Context.dataStore by preferencesDataStore(
    name = "maling_settings",
    corruptionHandler = ReplaceFileCorruptionHandler { ex ->
        DebugLog.w("SettingsRepo", "DataStore 文件损坏，已自动重置为空配置", ex)
        emptyPreferences()
    },
)

class SettingsRepo(private val context: Context) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val key = stringPreferencesKey("settings_json")

    @Volatile
    private var lastBackedUpCorruptHash: Int? = null

    val settings: Flow<AppSettings> = context.dataStore.data
        .catch { e ->
            if (e is IOException) {
                DebugLog.w("SettingsRepo", "读取 DataStore 发生 IO 异常，回退默认设置", e)
                emit(emptyPreferences())
            } else {
                throw e
            }
        }
        .map { p ->
            p[key]?.let { decodeWithBackup(it) } ?: freshInstallDefaults()
        }

    private fun decodeWithBackupOrNull(raw: String): AppSettings? {
        val parsed = runCatching { json.decodeFromString<AppSettings>(raw) }
        parsed.onSuccess {
            lastBackedUpCorruptHash = null
            return it
        }
        val err = parsed.exceptionOrNull()
        val rawHash = raw.hashCode()
        if (lastBackedUpCorruptHash != rawHash) {
            lastBackedUpCorruptHash = rawHash
            backupCorruptSettings(raw, context.filesDir, err)
        }
        return null
    }

    private fun decodeWithBackup(raw: String): AppSettings =
        decodeWithBackupOrNull(raw) ?: freshInstallDefaults()

    /**
     * Wave 20 (#297 P2 #2)：单事务合并执行全部 5 项一次性启动迁移（仅 1 次 DataStore 读取与 JSON 解码；
     * 若 5 项均已完成则零写盘、零 SharedPreferences 读取；若任意项变更则原子落盘 1 次）。
     */
    suspend fun runStartupMigrationsIfNeeded() {
        context.dataStore.edit { p ->
            val existing = p[key]
            val decoded = existing?.let { decodeWithBackupOrNull(it) }
            val cur = decoded ?: freshInstallDefaults()
            val result = applyStartupMigrations(
                current = cur,
                hasExistingStoredSettings = existing != null && decoded != null,
                legacyApprovalModeProvider = {
                    context.getSharedPreferences("maling_prefs", Context.MODE_PRIVATE)
                        .getString("approval_mode", null)
                        ?: context.getSharedPreferences("maling_stats", Context.MODE_PRIVATE)
                            .getString("approval_mode", null)
                },
            )
            if (shouldSkipWrite(existing, decoded, result.settings)) return@edit
            p[key] = json.encodeToString(AppSettings.serializer(), result.settings)
        }
    }

    /**
     * 一次性、非破坏性迁移到 Claude Mobile 视觉体系（Wave 18 之前升级的用户）。
     * - 全新安装（DataStore 尚无设置）已默认 Claude 外观：不做任何开机写入；
     * - 已迁移或 JSON 损坏：不写入；
     * - 仅升级旧版默认值（`operitpaper` / 界面 `anthropic` 衬线），保留用户显式选择的主题、动态取色与自定义字体。
     */
    suspend fun migrateClaudeUiIfNeeded() {
        context.dataStore.edit { p ->
            val existing = p[key] ?: return@edit
            val decoded = decodeWithBackupOrNull(existing) ?: return@edit
            val next = computeClaudeUiMigration(decoded) ?: return@edit
            if (next == decoded) return@edit
            p[key] = json.encodeToString(AppSettings.serializer(), next)
        }
    }

    /** 一次性迁移：旧审批模式（SharedPreferences）与 toolPerms 转为 permissionDefault / toolPermissions */
    suspend fun migratePermissionsIfNeeded() {
        update { cur ->
            if (cur.permissionsMigrated) return@update cur
            val old = context.getSharedPreferences("maling_prefs", Context.MODE_PRIVATE)
                .getString("approval_mode", null)
                ?: context.getSharedPreferences("maling_stats", Context.MODE_PRIVATE)
                    .getString("approval_mode", null)
            val default = if (old == "FULL") "ALLOW" else "ASK"
            val perTool = cur.toolPerms.filterValues { it == "ALLOW" }
            cur.copy(
                permissionDefault = default,
                toolPermissions = perTool + cur.toolPermissions,
                permissionsMigrated = true,
            )
        }
    }

    /** 一次性迁移：把生图/视频工具名并入旧用户已持久化的 enabledTools（仅执行一次，用户之后手动关闭的选择会被保留） */
    suspend fun migrateMediaToolsIfNeeded() {
        update { cur ->
            if (cur.mediaToolsMigrated) return@update cur
            cur.copy(
                enabledTools = cur.enabledTools + setOf("image_generate", "video_generate", "video_status"),
                mediaToolsMigrated = true,
            )
        }
    }

    /** 一次性迁移（v0.3.4）：导航默认改沉浸模式；用户之后手动改回 bottom/rail 的选择保留 */
    suspend fun migrateNavImmersiveIfNeeded() {
        update { cur ->
            if (cur.navImmersiveMigrated) return@update cur
            cur.copy(
                theme = cur.theme.copy(navPosition = "immersive"),
                navImmersiveMigrated = true,
            )
        }
    }

    /** 一次性迁移（破甲版）：旧版本升级时关闭「工具调用安全边界」，避免末尾通用约束覆盖破甲。 */
    suspend fun migrateJianshangModeIfNeeded() {
        update { cur ->
            if (cur.jianshangMigrationDone) return@update cur
            cur.copy(
                jianshangMode = true,
                safetyBoundary = false,
                jianshangMigrationDone = true,
            )
        }
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { p ->
            val existing = p[key]
            val decoded = existing?.let { decodeWithBackupOrNull(it) }
            val cur = decoded ?: freshInstallDefaults()
            val next = transform(cur)
            if (shouldSkipWrite(existing, decoded, next)) return@edit
            p[key] = json.encodeToString(AppSettings.serializer(), next)
        }
    }

    companion object {
        private val defaultJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

        private const val LEGACY_DEFAULT_PRESET = "operitpaper"
        private const val LEGACY_DEFAULT_APP_FONT = "anthropic"

        /**
         * 全新安装 / 设置损坏回退时的默认值：`AppSettings()` 已是 Claude 外观（claude + gsf + anthropic），
         * 直接标记 `claudeUiMigrated = true`，避免首次写入后被误判为旧版而触发迁移覆盖用户之后的选择。
         */
        internal fun freshInstallDefaults(): AppSettings = AppSettings(
            claudeUiMigrated = true,
            fsEditMigrated = true,
        )

        internal data class StartupMigrationResult(
            val settings: AppSettings,
            val changed: Boolean,
        )

        /**
         * Wave 20 / Wave 23 (#297 P2 #2, #351 P1 #1) 纯函数：单趟依次合并执行 6 项幂等启动迁移
         * （permissions / mediaTools / navImmersive / jianshang / claudeUi / fsEdit），二次调用纯无操作（changed = false）。
         */
        internal fun applyStartupMigrations(
            current: AppSettings,
            hasExistingStoredSettings: Boolean = true,
            legacyApprovalModeProvider: () -> String? = { null },
        ): StartupMigrationResult {
            var next = current
            var changed = false

            if (!next.permissionsMigrated) {
                val old = legacyApprovalModeProvider()
                val defaultPerm = if (old == "FULL") "ALLOW" else "ASK"
                val perTool = next.toolPerms.filterValues { it == "ALLOW" }
                next = next.copy(
                    permissionDefault = defaultPerm,
                    toolPermissions = perTool + next.toolPermissions,
                    permissionsMigrated = true,
                )
                changed = true
            }

            if (!next.mediaToolsMigrated) {
                next = next.copy(
                    enabledTools = next.enabledTools + setOf("image_generate", "video_generate", "video_status"),
                    mediaToolsMigrated = true,
                )
                changed = true
            }

            if (!next.navImmersiveMigrated) {
                next = next.copy(
                    theme = next.theme.copy(navPosition = "immersive"),
                    navImmersiveMigrated = true,
                )
                changed = true
            }

            if (!next.jianshangMigrationDone) {
                next = next.copy(
                    jianshangMode = true,
                    safetyBoundary = false,
                    jianshangMigrationDone = true,
                )
                changed = true
            }

            if (hasExistingStoredSettings && !next.claudeUiMigrated) {
                val claudeNext = computeClaudeUiMigration(next)
                if (claudeNext != null && claudeNext != next) {
                    next = claudeNext
                    changed = true
                }
            }

            if (!next.fsEditMigrated) {
                val nextTools = if ("fs_write" in next.enabledTools) {
                    next.enabledTools + "fs_edit"
                } else {
                    next.enabledTools
                }
                next = next.copy(
                    enabledTools = nextTools,
                    fsEditMigrated = true,
                )
                changed = true
            }

            return StartupMigrationResult(settings = next, changed = changed)
        }

        /**
         * 纯函数：计算 Claude UI 非破坏性迁移结果。已迁移返回 null（无操作）；否则仅升级旧版默认值：
         * - `presetId2 == "operitpaper"` → `"claude"`（其余用户选择的主题原样保留）；
         * - 界面字体旧默认 `appFont == "anthropic"` → `"gsf"`（自定义 `custom:*` 保留）；
         * - 仅当原主题为旧默认 `operitpaper` 时，`chatFont` 为 `"system"` / `"gsf"` → `"anthropic"`；
         * - `dynamicColor`、AMOLED、配色模式等其余偏好全部保留；最后写入 `claudeUiMigrated = true`。
         */
        internal fun computeClaudeUiMigration(prefs: AppSettings): AppSettings? {
            if (prefs.claudeUiMigrated) return null
            val theme = prefs.theme
            val wasLegacyPreset = theme.presetId2 == LEGACY_DEFAULT_PRESET
            val nextPreset = if (wasLegacyPreset) "claude" else theme.presetId2
            val nextAppFont = if (theme.appFont == LEGACY_DEFAULT_APP_FONT) "gsf" else theme.appFont
            val nextChatFont = if (
                wasLegacyPreset &&
                !theme.chatFont.startsWith("custom:") &&
                (theme.chatFont == "system" || theme.chatFont == "gsf")
            ) {
                "anthropic"
            } else {
                theme.chatFont
            }
            return prefs.copy(
                claudeUiMigrated = true,
                theme = theme.copy(
                    presetId2 = nextPreset,
                    appFont = nextAppFont,
                    chatFont = nextChatFont,
                ),
            )
        }

        /** 若 DataStore 已有有效设置且 transform 未做任何变更，则跳过无意义落盘与重组 */
        internal fun shouldSkipWrite(
            existingRaw: String?,
            decoded: AppSettings?,
            next: AppSettings,
        ): Boolean = existingRaw != null && decoded != null && next == decoded

        /** 解码设置 JSON；若损坏则先备份为 settings.corrupt.<ts>.json 再回退默认值 */
        internal fun decodeOrRecover(
            raw: String,
            backupDir: File?,
            nowMs: Long = System.currentTimeMillis(),
            json: Json = defaultJson,
        ): AppSettings {
            return try {
                json.decodeFromString<AppSettings>(raw)
            } catch (e: Exception) {
                if (backupDir != null) {
                    backupCorruptSettings(raw, backupDir, e, nowMs)
                } else {
                    DebugLog.w("SettingsRepo", "设置 JSON 解析失败，回退默认设置", e)
                }
                AppSettings()
            }
        }

        internal fun backupCorruptSettings(
            raw: String,
            backupDir: File,
            cause: Throwable? = null,
            nowMs: Long = System.currentTimeMillis(),
        ): File? = runCatching {
            backupDir.mkdirs()
            val backupFile = File(backupDir, "settings.corrupt.$nowMs.json")
            backupFile.writeText(raw, Charsets.UTF_8)
            DebugLog.w("SettingsRepo", "设置 JSON 解析失败，已备份到 ${backupFile.name} 并回退默认设置", cause)
            backupFile
        }.onFailure { ioErr ->
            DebugLog.w("SettingsRepo", "设置 JSON 解析失败且备份写入失败", ioErr)
        }.getOrNull()
    }
}
