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
            p[key]?.let { decodeWithBackup(it) } ?: AppSettings()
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
        decodeWithBackupOrNull(raw) ?: AppSettings()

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
            val cur = decoded ?: AppSettings()
            val next = transform(cur)
            if (shouldSkipWrite(existing, decoded, next)) return@edit
            p[key] = json.encodeToString(AppSettings.serializer(), next)
        }
    }

    companion object {
        private val defaultJson = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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
