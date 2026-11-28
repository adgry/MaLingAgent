package cn.adgry.maling.ui.screens

import android.content.Context
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewModelScope
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.AssistantPresetRepo
import cn.adgry.maling.data.BackupManager
import cn.adgry.maling.data.BackupSummary
import cn.adgry.maling.data.BookmarkRepo
import cn.adgry.maling.data.MemoryRepo
import cn.adgry.maling.data.RemoteBackupItem
import cn.adgry.maling.data.RestoreResult
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.data.WebDavClient
import cn.adgry.maling.data.WebDavConfig
import cn.adgry.maling.data.WorkflowMacroRepo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private class PendingRestorePayload(
    val sourceLabel: String,
    val archiveFile: File,
    val encrypted: Boolean,
)

private data class LocalBackupInventory(
    val sessions: Int = 0,
    val memories: Int = 0,
    val bookmarks: Int = 0,
    val skills: Int = 0,
    val assistantPresets: Int = 0,
    val customWorkflowMacros: Int = 0,
    val loaded: Boolean = false,
)

private data class WebDavServerPreset(
    val label: String,
    val urlTemplate: String,
)

private val WEBDAV_SERVER_PRESETS = listOf(
    WebDavServerPreset("坚果云", "https://dav.jianguoyun.com/dav/"),
    WebDavServerPreset("Nextcloud", "https://cloud.example.com/remote.php/dav/files/username/"),
    WebDavServerPreset("Alist", "https://alist.example.com/dav/"),
    WebDavServerPreset("群晖 NAS", "https://nas.example.com:5006/"),
)

/** Wave 12 隐私脱敏：隐藏代理 URL 中可能存在的 user:pass@ 凭证与 query/fragment，仅展示 scheme://host[:port] */
private fun redactProxyUrlForDisplay(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return ""
    val uri = runCatching { java.net.URI(trimmed) }.getOrNull()
    if (uri != null && !uri.scheme.isNullOrBlank() && !uri.host.isNullOrBlank()) {
        val portPart = if (uri.port in 1..65535) ":${uri.port}" else ""
        return "${uri.scheme}://${uri.host}$portPart"
    }
    val schemeEnd = trimmed.indexOf("://")
    val afterScheme = if (schemeEnd >= 0) schemeEnd + 3 else 0
    val slashIdx = trimmed.indexOf('/', startIndex = afterScheme).let { if (it < 0) trimmed.length else it }
    val authority = trimmed.substring(afterScheme, slashIdx)
    val lastAt = authority.lastIndexOf('@')
    val cleanAuthority = if (lastAt >= 0) authority.substring(lastAt + 1) else authority
    val prefix = if (schemeEnd >= 0) trimmed.substring(0, afterScheme) else ""
    return (prefix + cleanAuthority).substringBefore('?').substringBefore('#')
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BackupSyncScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    val appCtx = ctx.applicationContext
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState(initial = AppSettings())

    // 本地备份状态
    var localPassword by remember { mutableStateOf("") }
    var localPasswordVisible by remember { mutableStateOf(false) }
    var includeSecrets by remember { mutableStateOf(true) }

    // WebDAV 配置与云端列表状态
    var davUrl by remember { mutableStateOf("") }
    var davUser by remember { mutableStateOf("") }
    var davPass by remember { mutableStateOf("") }
    var davPassVisible by remember { mutableStateOf(false) }
    var davRemoteDir by remember { mutableStateOf("/MaLingAgent") }
    var remoteBackups by remember { mutableStateOf<List<RemoteBackupItem>>(emptyList()) }
    var remoteListLoaded by remember { mutableStateOf(false) }
    var deletingRemoteItem by remember { mutableStateOf<RemoteBackupItem?>(null) }

    // 本地数据清单统计（后台 IO 加载，含会话/长期记忆/收藏夹/技能/智能体预设/自定义工作流）
    var inventory by remember { mutableStateOf(LocalBackupInventory()) }
    var inventoryRefreshTick by remember { mutableIntStateOf(0) }

    // 通用状态与弹窗
    var busyMessage by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<Pair<Boolean, String>?>(null) } // isError to message
    var pendingRestore by remember { mutableStateOf<PendingRestorePayload?>(null) }
    var restorePasswordInput by remember { mutableStateOf("") }
    var restorePasswordVisible by remember { mutableStateOf(false) }
    var restoreDialogError by remember { mutableStateOf<String?>(null) }

    val isAlive = remember { AtomicBoolean(true) }
    val restoreInFlight = remember { AtomicBoolean(false) }
    val isBusy = busyMessage != null

    fun discardPendingRestore() {
        val stale = pendingRestore
        pendingRestore = null
        restorePasswordInput = ""
        restoreDialogError = null
        if (stale != null && !restoreInFlight.get()) {
            vm.viewModelScope.launch(Dispatchers.IO) {
                runCatching { stale.archiveFile.delete() }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            isAlive.set(false)
            if (!restoreInFlight.get()) {
                val staleFile = pendingRestore?.archiveFile
                if (staleFile != null) {
                    vm.viewModelScope.launch(Dispatchers.IO) {
                        runCatching { staleFile.delete() }
                    }
                }
            }
        }
    }

    fun handleBackPress() {
        if (isBusy) {
            vm.toast.value = "操作进行中，请稍候"
        } else {
            onBack()
        }
    }

    BackHandler(enabled = true) { handleBackPress() }

    LaunchedEffect(Unit) {
        val loaded = withContext(Dispatchers.IO) { WebDavClient.loadConfig(appCtx) }
        davUrl = loaded.url
        davUser = loaded.username
        davPass = loaded.password
        davRemoteDir = loaded.remoteDir.ifBlank { "/MaLingAgent" }
    }

    LaunchedEffect(inventoryRefreshTick) {
        inventory = withContext(Dispatchers.IO) {
            LocalBackupInventory(
                sessions = runCatching { vm.sessionRepo.list().size }.getOrDefault(0),
                memories = runCatching { MemoryRepo(appCtx).list().size }.getOrDefault(0),
                bookmarks = runCatching { BookmarkRepo(appCtx).loadAll().size }.getOrDefault(0),
                skills = runCatching { SkillRepo(appCtx).list().size }.getOrDefault(0),
                assistantPresets = runCatching { AssistantPresetRepo(appCtx).listCustom().size }.getOrDefault(0),
                customWorkflowMacros = runCatching { WorkflowMacroRepo(appCtx).loadCustom().size }.getOrDefault(0),
                loaded = true,
            )
        }
    }

    fun currentDavConfig(): WebDavConfig = WebDavConfig(
        url = davUrl.trim(),
        username = davUser.trim(),
        password = davPass,
        remoteDir = davRemoteDir.trim().ifBlank { "/MaLingAgent" },
    )

    fun formatRestoreMessage(r: RestoreResult): String = buildString {
        append("恢复成功（")
        append(if (r.encrypted) "加密包" else "明文包")
        append("）：")
        append("${r.sessionsCount} 个会话 · ${r.memoriesCount} 条记忆 · ")
        append("${r.skillsCount} 个技能 · ${r.pluginsCount} 个插件 · ${r.charactersCount} 张角色卡")
        if (r.settingsRestored) {
            append(if (r.includeSecrets) " · 设置已同步" else " · 设置已同步（不含密钥）")
        }
    }

    /** 在 vm.viewModelScope 上执行完整恢复与 reloadAllData，即使页面重建/退出也不会打断内存同步 */
    fun executeRestore(payload: PendingRestorePayload, password: String?) {
        if (!restoreInFlight.compareAndSet(false, true)) return
        busyMessage = "正在停止当前任务并恢复备份…"
        restoreDialogError = null
        statusBanner = null
        vm.viewModelScope.launch {
            var restoreSucceeded = false
            try {
                vm.stopAndJoin()
                if (isAlive.get()) {
                    busyMessage = "正在校验并原子恢复数据…"
                }
                val result = withContext(Dispatchers.IO) {
                    BackupManager.restoreBackupFromFileToApp(
                        context = appCtx,
                        settingsRepo = vm.settingsRepo,
                        archiveFile = payload.archiveFile,
                        password = password,
                    )
                }
                if (result.isSuccess) {
                    restoreSucceeded = true
                    vm.reloadAllData()
                    val summaryMsg = formatRestoreMessage(result.getOrThrow())
                    vm.toast.value = "备份恢复完成"
                    if (isAlive.get()) {
                        pendingRestore = null
                        restorePasswordInput = ""
                        restoreDialogError = null
                        statusBanner = false to summaryMsg
                        inventoryRefreshTick++
                    }
                } else {
                    val errMsg = result.exceptionOrNull()?.message ?: "恢复失败"
                    vm.toast.value = errMsg
                    if (isAlive.get()) {
                        restoreDialogError = errMsg
                        statusBanner = true to errMsg
                    }
                }
            } finally {
                restoreInFlight.set(false)
                if (restoreSucceeded || !isAlive.get()) {
                    withContext(NonCancellable + Dispatchers.IO) { runCatching { payload.archiveFile.delete() } }
                }
                if (isAlive.get()) {
                    busyMessage = null
                }
            }
        }
    }

    // SAF 流式导出本地备份（经临时文件流式写盘再流式写入 SAF，避免 OOM 堆峰值）
    val exportBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/octet-stream"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyMessage = "正在打包并导出本地备份…"
        statusBanner = null
        scope.launch {
            val res: Result<BackupSummary> = withContext(Dispatchers.IO) {
                val tmpOut = File(appCtx.cacheDir, "bk_export_${UUID.randomUUID().toString().take(8)}.tmp")
                try {
                    val summary = BackupManager.createBackupToFileFromApp(
                        context = appCtx,
                        settingsRepo = vm.settingsRepo,
                        destFile = tmpOut,
                        password = localPassword.ifEmpty { null },
                        includeSecrets = includeSecrets,
                    ).getOrElse { return@withContext Result.failure<BackupSummary>(it) }
                    ctx.contentResolver.openOutputStream(uri)?.use { os ->
                        tmpOut.inputStream().buffered(16 * 1024).use { ins ->
                            ins.copyTo(os, bufferSize = 16 * 1024)
                        }
                        os.flush()
                    } ?: error("无法写入目标文件")
                    Result.success(summary)
                } catch (e: Throwable) {
                    if (e is CancellationException) throw e
                    Result.failure(e)
                } finally {
                    runCatching { tmpOut.delete() }
                }
            }
            busyMessage = null
            res.fold(
                onSuccess = { s ->
                    val modeText = if (s.encrypted) "AES-256-GCM 已加密" else "明文 ZIP"
                    val secretText = if (s.includeSecrets) "含密钥" else "已脱敏"
                    val msg = "本地备份已导出：${s.filesCount} 个文件 · ${formatBackupBytes(s.totalBytes)}（$modeText · $secretText）"
                    statusBanner = false to msg
                    vm.toast.value = "本地备份导出成功"
                },
                onFailure = { e ->
                    val msg = "导出失败：${e.message ?: "未知错误"}"
                    statusBanner = true to msg
                    vm.toast.value = msg
                },
            )
        }
    }

    // SAF 流式导入本地备份到临时文件（零整包 ByteArray 堆峰值）
    val importBackupLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busyMessage = "正在读取备份文件…"
        statusBanner = null
        scope.launch {
            val readRes = withContext(Dispatchers.IO) {
                val dest = File(appCtx.cacheDir, "bk_import_${UUID.randomUUID().toString().take(8)}.tmp")
                copyUriToFileCapped(ctx, uri, dest, BackupManager.MAX_ENCRYPTED_BYTES)
            }
            busyMessage = null
            readRes.fold(
                onSuccess = { tmpFile ->
                    val (enc, zip, sizeBytes) = withContext(Dispatchers.IO) {
                        Triple(
                            BackupManager.isEncryptedFile(tmpFile),
                            BackupManager.isPlainZipFile(tmpFile),
                            tmpFile.length(),
                        )
                    }
                    if (!enc && !zip) {
                        withContext(Dispatchers.IO) { runCatching { tmpFile.delete() } }
                        val msg = "无效的备份文件（仅支持 .mlbak 或 .zip 备份）"
                        statusBanner = true to msg
                        vm.toast.value = msg
                    } else {
                        discardPendingRestore()
                        restorePasswordInput = if (enc) localPassword else ""
                        restorePasswordVisible = false
                        restoreDialogError = null
                        pendingRestore = PendingRestorePayload(
                            sourceLabel = "本地备份（${formatBackupBytes(sizeBytes)}）",
                            archiveFile = tmpFile,
                            encrypted = enc,
                        )
                    }
                },
                onFailure = { e ->
                    val msg = "读取文件失败：${e.message ?: "未知错误"}"
                    statusBanner = true to msg
                    vm.toast.value = msg
                },
            )
        }
    }

    val davUrlErr = if (davUrl.isNotBlank()) WebDavClient.validateUrl(davUrl) else null
    val davInsecureHttp = davUrl.isNotBlank() && davUrlErr == null && WebDavClient.isInsecureHttp(davUrl)
    val davReady = davUrl.isNotBlank() && davUrlErr == null

    val cardBorder = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    val cardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("备份与云同步") },
                navigationIcon = {
                    IconButton(onClick = { handleBackPress() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .consumeWindowInsets(padding),
        ) {
            if (busyMessage != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = busyMessage.orEmpty(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                // 操作状态提示卡
                statusBanner?.let { (isErr, msg) ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = if (isErr) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                imageVector = if (isErr) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = if (isErr) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = msg,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isErr) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }
                }

                // ============ Wave 12: 本地数据实时清单卡 ============
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = cardColors,
                    border = cardBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "本地待备份数据清单",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.weight(1f),
                            )
                            IconButton(
                                enabled = !isBusy,
                                onClick = { inventoryRefreshTick++ },
                                modifier = Modifier.size(32.dp),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = "刷新清单", modifier = Modifier.size(18.dp))
                            }
                        }
                        if (!inventory.loaded) {
                            Text(
                                text = "正在统计本地数据…",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(
                                    "会话" to inventory.sessions,
                                    "长期记忆" to inventory.memories,
                                    "收藏夹" to inventory.bookmarks,
                                    "技能" to inventory.skills,
                                    "智能体预设" to inventory.assistantPresets,
                                    "工作流宏" to inventory.customWorkflowMacros,
                                ).forEach { (label, count) ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                    ) {
                                        Text(
                                            text = "$label $count",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                            maxLines = 1,
                                            softWrap = false,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // ============ Card 1: 本地备份与恢复 ============
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = cardColors,
                    border = cardBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Filled.PrivacyTip,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                "本地备份与恢复",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            "打包设置、全部会话、角色卡、长期记忆、收藏夹、技能、插件、智能体预设、工作流宏、自定义字体与头像（自动排除缓存、日志与 Linux 沙箱根文件系统）。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        OutlinedTextField(
                            value = localPassword,
                            onValueChange = { localPassword = it },
                            label = { Text("备份加密密码（可选）") },
                            placeholder = { Text("留空导出明文 .zip；填写则 AES-256-GCM 加密 .mlbak") },
                            singleLine = true,
                            visualTransformation = if (localPasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { localPasswordVisible = !localPasswordVisible }) {
                                    Icon(
                                        if (localPasswordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (localPasswordVisible) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                            supportingText = {
                                Text(
                                    if (localPassword.isNotEmpty()) {
                                        "已启用 PBKDF2 + AES-256-GCM 强加密（云端上传也会复用此密码）"
                                    } else {
                                        "未设置密码：将以标准 ZIP 格式打包（若包含 API 密钥建议设置密码）"
                                    },
                                )
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "包含 API 密钥与凭证",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    "关闭后将自动移除提供商 API Key、轮转密钥、SSH 密码及敏感鉴权头",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = includeSecrets,
                                onCheckedChange = { includeSecrets = it },
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Button(
                                enabled = !isBusy,
                                onClick = {
                                    val defaultName = BackupManager.defaultBackupFileName(
                                        encrypted = localPassword.isNotEmpty(),
                                    )
                                    exportBackupLauncher.launch(defaultName)
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("导出备份")
                            }
                            OutlinedButton(
                                enabled = !isBusy,
                                onClick = { importBackupLauncher.launch(arrayOf("*/*")) },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.FileOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("导入恢复")
                            }
                        }
                    }
                }

                // ============ Card 2: WebDAV 云端同步 ============
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(18.dp),
                    colors = cardColors,
                    border = cardBorder,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                Icons.Filled.Public,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                "WebDAV 云端同步",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                        Text(
                            "支持坚果云、Nextcloud、Alist、群晖等标准 WebDAV 服务。上传时自动遵循上方加密密码与密钥选项。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )

                        if (settings.globalProxyUrl.isNotBlank()) {
                            val safeProxyDisplay = remember(settings.globalProxyUrl) {
                                redactProxyUrlForDisplay(settings.globalProxyUrl)
                            }
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "已自动复用全局代理：$safeProxyDisplay",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                )
                            }
                        }

                        // Wave 12：WebDAV 常用服务一键预设填充
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "常用服务快捷模板",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                WEBDAV_SERVER_PRESETS.forEach { preset ->
                                    val selected = davUrl.trim().equals(preset.urlTemplate, ignoreCase = true)
                                    FilterChip(
                                        selected = selected,
                                        enabled = !isBusy,
                                        onClick = {
                                            davUrl = preset.urlTemplate
                                            if (davRemoteDir.isBlank()) davRemoteDir = "/MaLingAgent"
                                        },
                                        label = { Text(preset.label, maxLines = 1, softWrap = false) },
                                    )
                                }
                            }
                        }

                        OutlinedTextField(
                            value = davUrl,
                            onValueChange = { davUrl = it },
                            label = { Text("服务器地址") },
                            placeholder = { Text("https://dav.jianguoyun.com/dav/") },
                            singleLine = true,
                            isError = davUrlErr != null,
                            supportingText = {
                                when {
                                    davUrlErr != null -> Text(davUrlErr)
                                    davInsecureHttp -> Text(
                                        "当前使用明文 HTTP，建议优先改用 HTTPS 防止账号与数据泄露",
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                    else -> Text("推荐使用 https:// 开头的 WebDAV 根地址")
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = davUser,
                            onValueChange = { davUser = it },
                            label = { Text("用户名") },
                            placeholder = { Text("账号 / 邮箱") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = davPass,
                            onValueChange = { davPass = it },
                            label = { Text("密码 / 应用专用密码") },
                            singleLine = true,
                            visualTransformation = if (davPassVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(onClick = { davPassVisible = !davPassVisible }) {
                                    Icon(
                                        if (davPassVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (davPassVisible) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        OutlinedTextField(
                            value = davRemoteDir,
                            onValueChange = { davRemoteDir = it },
                            label = { Text("远端目录") },
                            placeholder = { Text("/MaLingAgent") },
                            singleLine = true,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(
                                enabled = !isBusy,
                                onClick = {
                                    val cfg = currentDavConfig()
                                    scope.launch {
                                        val res = withContext(Dispatchers.IO) { WebDavClient.saveConfig(appCtx, cfg) }
                                        vm.toast.value = if (res.isSuccess) "WebDAV 配置已保存" else "保存失败：${res.exceptionOrNull()?.message}"
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("保存配置")
                            }
                            OutlinedButton(
                                enabled = !isBusy && davReady,
                                onClick = {
                                    val cfg = currentDavConfig()
                                    busyMessage = "正在测试 WebDAV 连接…"
                                    statusBanner = null
                                    scope.launch {
                                        withContext(Dispatchers.IO) { WebDavClient.saveConfig(appCtx, cfg) }
                                        val res = WebDavClient.testConnection(cfg, settings.globalProxyUrl)
                                        busyMessage = null
                                        res.fold(
                                            onSuccess = { msg ->
                                                statusBanner = false to msg
                                                vm.toast.value = "WebDAV 连接成功"
                                            },
                                            onFailure = { e ->
                                                val msg = e.message ?: "连接失败"
                                                statusBanner = true to msg
                                                vm.toast.value = msg
                                            },
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("测试连接")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Button(
                                enabled = !isBusy && davReady,
                                onClick = {
                                    val cfg = currentDavConfig()
                                    val pwd = localPassword.ifEmpty { null }
                                    busyMessage = "正在打包并上传至 WebDAV…"
                                    statusBanner = null
                                    scope.launch {
                                        val tmpUpload = File(
                                            appCtx.cacheDir,
                                            "bk_upload_${UUID.randomUUID().toString().take(8)}.tmp",
                                        )
                                        try {
                                            withContext(Dispatchers.IO) { WebDavClient.saveConfig(appCtx, cfg) }
                                            val packRes = withContext(Dispatchers.IO) {
                                                BackupManager.createBackupToFileFromApp(
                                                    context = appCtx,
                                                    settingsRepo = vm.settingsRepo,
                                                    destFile = tmpUpload,
                                                    password = pwd,
                                                    includeSecrets = includeSecrets,
                                                )
                                            }
                                            val summary = packRes.getOrElse { e ->
                                                val msg = "打包失败：${e.message ?: "未知错误"}"
                                                statusBanner = true to msg
                                                vm.toast.value = msg
                                                return@launch
                                            }
                                            val fileName = BackupManager.defaultBackupFileName(
                                                encrypted = summary.encrypted,
                                                nowMs = summary.createdAt,
                                            )
                                            val upRes = WebDavClient.uploadFile(
                                                config = cfg,
                                                remoteFileName = fileName,
                                                file = tmpUpload,
                                                proxyUrl = settings.globalProxyUrl,
                                            )
                                            if (upRes.isSuccess) {
                                                val listRes = WebDavClient.listBackups(cfg, settings.globalProxyUrl)
                                                if (listRes.isSuccess) {
                                                    remoteBackups = listRes.getOrDefault(emptyList())
                                                    remoteListLoaded = true
                                                }
                                                val msg = "已上传至云端：$fileName（${formatBackupBytes(summary.totalBytes)}）"
                                                statusBanner = false to msg
                                                vm.toast.value = "云端备份上传成功"
                                            } else {
                                                val msg = upRes.exceptionOrNull()?.message ?: "上传失败"
                                                statusBanner = true to msg
                                                vm.toast.value = msg
                                            }
                                        } finally {
                                            withContext(NonCancellable + Dispatchers.IO) { runCatching { tmpUpload.delete() } }
                                            busyMessage = null
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("立即上传备份")
                            }
                            OutlinedButton(
                                enabled = !isBusy && davReady,
                                onClick = {
                                    val cfg = currentDavConfig()
                                    busyMessage = "正在拉取云端备份列表…"
                                    statusBanner = null
                                    scope.launch {
                                        withContext(Dispatchers.IO) { WebDavClient.saveConfig(appCtx, cfg) }
                                        val res = WebDavClient.listBackups(cfg, settings.globalProxyUrl)
                                        busyMessage = null
                                        res.fold(
                                            onSuccess = { list ->
                                                remoteBackups = list
                                                remoteListLoaded = true
                                                statusBanner = false to if (list.isEmpty()) {
                                                    "云端目录暂无备份文件"
                                                } else {
                                                    "已获取 ${list.size} 个云端备份"
                                                }
                                            },
                                            onFailure = { e ->
                                                val msg = e.message ?: "获取列表失败"
                                                statusBanner = true to msg
                                                vm.toast.value = msg
                                            },
                                        )
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("云端备份列表")
                            }
                        }

                        // 云端备份列表展示
                        if (remoteListLoaded) {
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                            Text(
                                "云端备份列表（${remoteBackups.size}）",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (remoteBackups.isEmpty()) {
                                Text(
                                    "当前远端目录下暂无 .mlbak / .zip 备份文件。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    remoteBackups.forEach { item ->
                                        RemoteBackupRow(
                                            item = item,
                                            enabled = !isBusy,
                                            onDownloadRestore = {
                                                val cfg = currentDavConfig()
                                                busyMessage = "正在下载 ${item.name}…"
                                                statusBanner = null
                                                scope.launch {
                                                    val dest = File(
                                                        appCtx.cacheDir,
                                                        "bk_dl_${UUID.randomUUID().toString().take(8)}.tmp",
                                                    )
                                                    val dlRes = WebDavClient.downloadToFile(
                                                        config = cfg,
                                                        remoteFileName = item.name,
                                                        destFile = dest,
                                                        proxyUrl = settings.globalProxyUrl,
                                                    )
                                                    busyMessage = null
                                                    dlRes.fold(
                                                        onSuccess = { tmpFile ->
                                                            val (enc, zip, sizeBytes) = withContext(Dispatchers.IO) {
                                                                Triple(
                                                                    BackupManager.isEncryptedFile(tmpFile),
                                                                    BackupManager.isPlainZipFile(tmpFile),
                                                                    tmpFile.length(),
                                                                )
                                                            }
                                                            if (!enc && !zip) {
                                                                withContext(Dispatchers.IO) { runCatching { tmpFile.delete() } }
                                                                val msg = "云端文件不是有效的码灵助手备份：${item.name}"
                                                                statusBanner = true to msg
                                                                vm.toast.value = msg
                                                            } else {
                                                                discardPendingRestore()
                                                                restorePasswordInput = if (enc) localPassword else ""
                                                                restorePasswordVisible = false
                                                                restoreDialogError = null
                                                                pendingRestore = PendingRestorePayload(
                                                                    sourceLabel = "云端备份 ${item.name}（${formatBackupBytes(sizeBytes)}）",
                                                                    archiveFile = tmpFile,
                                                                    encrypted = enc,
                                                                )
                                                            }
                                                        },
                                                        onFailure = { e ->
                                                            val msg = e.message ?: "下载失败"
                                                            statusBanner = true to msg
                                                            vm.toast.value = msg
                                                        },
                                                    )
                                                }
                                            },
                                            onDelete = { deletingRemoteItem = item },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
            }
        }
    }

    // 导入 / 下载恢复确认对话框（内置进度条与错误提示，且恢复期间禁用关闭）
    pendingRestore?.let { payload ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) discardPendingRestore() },
            title = { Text(if (payload.encrypted) "解密并恢复备份" else "确认恢复备份") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "来源：${payload.sourceLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = "恢复操作将覆盖当前设备上的设置、会话、长期记忆、收藏夹、角色卡、技能、插件、智能体预设与工作流宏数据（如备份失败会自动回滚保护原数据）。确定继续吗？",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (payload.encrypted) {
                        OutlinedTextField(
                            value = restorePasswordInput,
                            onValueChange = {
                                restorePasswordInput = it
                                if (restoreDialogError != null) restoreDialogError = null
                            },
                            enabled = !isBusy,
                            label = { Text("解密密码") },
                            placeholder = { Text("请输入打包时设置的加密密码") },
                            singleLine = true,
                            isError = restoreDialogError != null,
                            visualTransformation = if (restorePasswordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                            trailingIcon = {
                                IconButton(
                                    enabled = !isBusy,
                                    onClick = { restorePasswordVisible = !restorePasswordVisible },
                                ) {
                                    Icon(
                                        if (restorePasswordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                        contentDescription = if (restorePasswordVisible) "隐藏密码" else "显示密码",
                                    )
                                }
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (isBusy) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                            Text(
                                text = busyMessage.orEmpty(),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    restoreDialogError?.let { errText ->
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = MaterialTheme.colorScheme.errorContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Warning,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = errText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isBusy && (!payload.encrypted || restorePasswordInput.isNotEmpty()),
                    onClick = {
                        executeRestore(
                            payload = payload,
                            password = if (payload.encrypted) restorePasswordInput else null,
                        )
                    },
                ) {
                    Icon(Icons.Filled.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (isBusy) "恢复中…" else "确认恢复")
                }
            },
            dismissButton = {
                TextButton(enabled = !isBusy, onClick = { discardPendingRestore() }) { Text("取消") }
            },
        )
    }

    // 删除云端备份确认对话框
    deletingRemoteItem?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!isBusy) deletingRemoteItem = null },
            title = { Text("删除云端备份") },
            text = { Text("确定从 WebDAV 服务器删除「${item.name}」吗？此操作不可撤销。") },
            confirmButton = {
                Button(
                    enabled = !isBusy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        val cfg = currentDavConfig()
                        deletingRemoteItem = null
                        busyMessage = "正在删除云端备份 ${item.name}…"
                        scope.launch {
                            val delRes = WebDavClient.deleteBackup(cfg, item.name, settings.globalProxyUrl)
                            if (delRes.isSuccess) {
                                remoteBackups = remoteBackups.filterNot { it.name == item.name }
                                vm.toast.value = "已删除云端备份：${item.name}"
                            } else {
                                vm.toast.value = delRes.exceptionOrNull()?.message ?: "删除失败"
                            }
                            busyMessage = null
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(enabled = !isBusy, onClick = { deletingRemoteItem = null }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun RemoteBackupRow(
    item: RemoteBackupItem,
    enabled: Boolean,
    onDownloadRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (item.encrypted) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ) {
                    Text(
                        text = if (item.encrypted) "加密" else "明文",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.encrypted) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = buildString {
                        append(formatBackupBytes(item.sizeBytes))
                        if (item.lastModified.isNotBlank()) {
                            append(" · ").append(item.lastModified)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    enabled = enabled,
                    onClick = onDownloadRestore,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("下载恢复", style = MaterialTheme.typography.labelMedium)
                }
                IconButton(
                    enabled = enabled,
                    onClick = onDelete,
                    modifier = Modifier.size(32.dp),
                ) {
                    Icon(
                        Icons.Filled.Delete,
                        contentDescription = "删除云端备份",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

private fun copyUriToFileCapped(context: Context, uri: Uri, destFile: File, maxBytes: Long): Result<File> = try {
    destFile.parentFile?.mkdirs()
    context.contentResolver.openInputStream(uri)?.use { ins ->
        destFile.outputStream().buffered(16 * 1024).use { out ->
            val buf = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                total += n
                if (total > maxBytes) {
                    throw SecurityException("所选备份文件超过安全限制（最大 ${maxBytes / (1024 * 1024)}MB）")
                }
                out.write(buf, 0, n)
            }
            out.flush()
        }
    } ?: error("无法打开所选文件")
    Result.success(destFile)
} catch (e: Throwable) {
    runCatching { destFile.delete() }
    if (e is CancellationException) throw e
    Result.failure(e)
}

private fun formatBackupBytes(bytes: Long): String = when {
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
