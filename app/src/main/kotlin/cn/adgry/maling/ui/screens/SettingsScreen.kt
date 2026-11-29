package cn.adgry.maling.ui.screens

import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.IconButton
import androidx.compose.runtime.LaunchedEffect
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.activity.compose.rememberLauncherForActivityResult
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Accessibility
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.School
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.path
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import cn.adgry.maling.ui.components.ClaudeCardSurface
import cn.adgry.maling.ui.components.ClaudeDialogTitle
import cn.adgry.maling.ui.components.ClaudeFilterChip
import cn.adgry.maling.ui.components.ClaudeSearchPill
import cn.adgry.maling.ui.components.ClaudeTopBar
import cn.adgry.maling.ui.components.McpInspectorSheet
import cn.adgry.maling.ui.components.claudeSheetContainerColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.agent.ToolDef
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.ThemePrefsData
import cn.adgry.maling.shell.ShellAccess
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.theme.PresetThemes
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.AppUpdate
import cn.adgry.maling.util.SourceProbeStat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.ui.components.ToolsetProfilePicker
import cn.adgry.maling.util.Haptics
import cn.adgry.maling.util.ProxySupport
import cn.adgry.maling.util.ReleaseNotes
import cn.adgry.maling.util.TtsPreferencesHelper
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val settings by vm.settings.collectAsState(initial = AppSettings())
    var page by remember { mutableStateOf("root") }
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var importing by remember { mutableStateOf(false) }
    var showChatImportSheet by remember { mutableStateOf(false) }
    var rootSearchQuery by remember { mutableStateOf("") }
    var hapticsEnabled by remember { mutableStateOf(true) }
    LaunchedEffect(ctx) {
        hapticsEnabled = withContext(Dispatchers.IO) { Haptics.isEnabled(ctx) }
    }
    var globalProxyInput by remember(settings.globalProxyUrl) { mutableStateOf(settings.globalProxyUrl) }

    BackHandler(enabled = page != "root") {
        page = "root"
    }

    LaunchedEffect(Unit) {
        vm.settingsPageRequest.collect { req ->
            if (req != null) {
                page = req
                vm.settingsPageRequest.value = null
            }
        }
    }

    // A1 / A2 独立顶栏全屏子页（自带 Scaffold + TopAppBar + BackHandler）
    if (page == "memory") {
        MemoryVaultScreen(vm = vm, onBack = { page = "root" })
        return
    }
    if (page == "backup") {
        BackupSyncScreen(vm = vm, onBack = { page = "root" })
        return
    }

    // 聊天记录导入：RikkaHub zip / Chatbox JSON / 通用 messages JSON，SAF 权限加 runCatching 兼容卓易通
    val importPicker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        importing = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    runCatching {
                        ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    cn.adgry.maling.data.ChatImporter.import(ctx, uri, vm.sessionRepo)
                }.getOrElse { cn.adgry.maling.data.ChatImporter.ImportResult(0, 0, "导入失败：${it.message}") }
            }
            importing = false
            if (result.sessions > 0) vm.reloadSessions()
            vm.toast.value = if (result.sessions > 0) "已导入 ${result.detail}" else result.detail
        }
    }

    Scaffold(topBar = {
        ClaudeTopBar(
            title = when (page) {
                "theme" -> "主题与字体"
                "tools" -> "工具与权限"
                "prompt" -> "系统提示词"
                "stats" -> "使用统计"
                "skills" -> "技能"
                "about" -> "关于"
                else -> "设置"
            },
            onBack = when {
                page != "root" -> { { page = "root" } }
                onBack != null -> onBack
                else -> null
            },
        )
    }) { padding ->
        when (page) {
            "theme" -> ThemePage(vm, settings, Modifier.padding(padding))
            "tools" -> ToolsPermPage(vm, settings, Modifier.padding(padding))
            "prompt" -> PromptPage(vm, settings, Modifier.padding(padding))
            "stats" -> StatsScreen(vm, onBack = { page = "root" }, modifier = Modifier.padding(padding), showTopBar = false)
            "skills" -> SkillsPage(
                vm = vm,
                codeTheme = settings.theme.codeTheme,
                globalProxyUrl = settings.globalProxyUrl,
                modifier = Modifier.padding(padding),
            ) { page = "root" }
            "about" -> AboutPage(Modifier.padding(padding), vm = vm) { page = "root" }
            else -> {
                val navItems = listOf(
                    SettingsRootNavItem(
                        title = "长期记忆库",
                        subtitle = "查看与编辑 AI 跨会话记住的偏好与背景",
                        icon = Icons.Filled.Psychology,
                        keywords = "长期记忆库 memory 记忆 偏好 背景 知识 4kb 自动注入",
                        onClick = { page = "memory" },
                    ),
                    SettingsRootNavItem(
                        title = "备份与云同步",
                        subtitle = "AES-256 加密本地备份 · WebDAV 云同步恢复（含收藏夹）",
                        icon = Icons.Filled.CloudUpload,
                        keywords = "备份 云同步 backup sync webdav 坚果云 nextcloud alist 群晖 加密 恢复 导出 收藏 收藏夹 bookmarks",
                        onClick = { page = "backup" },
                    ),
                    SettingsRootNavItem(
                        title = "技能 Skills",
                        subtitle = "SKILL.md 技能包 · 预览/安装/开关/删除",
                        icon = Icons.Filled.School,
                        keywords = "技能 skill skills skill.md github 安装 预览",
                        onClick = { page = "skills" },
                    ),
                    SettingsRootNavItem(
                        title = "插件管理",
                        subtitle = "本地 HTTP 工具插件与插件市场",
                        icon = Icons.Filled.Extension,
                        keywords = "插件 plugin plugins http 市场 扩展工具",
                        onClick = { vm.navRequest.value = "plugins" },
                    ),
                    SettingsRootNavItem(
                        title = "在线扩展",
                        subtitle = "从扩展源一键安装技能与插件",
                        icon = Icons.Filled.Public,
                        keywords = "在线扩展 extensions 扩展源 市场 安装",
                        onClick = { vm.navRequest.value = "extensions" },
                    ),
                    SettingsRootNavItem(
                        title = "使用统计",
                        subtitle = "消息热力图 · 模型性能排行 · 费用预算预警",
                        icon = Icons.Filled.BarChart,
                        keywords = "使用统计 stats token 费用 预算 budget 预警 单价 速度 排行 热力图 缓存",
                        onClick = { page = "stats" },
                    ),
                    SettingsRootNavItem(
                        title = "导入历史对话",
                        subtitle = if (importing) "正在导入，请稍候…" else "ChatGPT · Claude · Chatbox · RikkaHub · Markdown",
                        icon = Icons.Filled.FileDownload,
                        keywords = "导入 聊天记录 历史对话 import chatgpt claude chatbox rikkahub markdown zip json md",
                        enabled = !importing,
                        onClick = { showChatImportSheet = true },
                    ),
                    SettingsRootNavItem(
                        title = "主题与字体",
                        subtitle = "Claude 手机版 · 深色/AMOLED · 双轨字体 · 语音朗读 TTS",
                        icon = Icons.Filled.Palette,
                        keywords = "主题 字体 theme font claude anthropic google sans flex 界面字体 正文字体 衬线 dark amoled 配色 缩放 语音 朗读 tts 语速 自动朗读 头像 昵称",
                        onClick = { page = "theme" },
                    ),
                    SettingsRootNavItem(
                        title = "工具与权限",
                        subtitle = "执行环境 · 无障碍 · SSH · 内置工具开关",
                        icon = Icons.Filled.Construction,
                        keywords = "工具 权限 tools permission 无障碍 accessibility ssh linux termux 沙箱 工作区 workspace 审批 mcp",
                        onClick = { page = "tools" },
                    ),
                    SettingsRootNavItem(
                        title = "系统提示词",
                        subtitle = (if (settings.customSystemPrompt.isBlank()) (if (settings.jianshangMode) "内置破甲" else "内置默认") else "自定义 · ${settings.customSystemPrompt.take(14)}…") + (if (settings.safetyBoundary) " · 安全边界开" else ""),
                        icon = Icons.Filled.Notes,
                        keywords = "系统提示词 prompt 安全边界 safety 破甲 人设 角色",
                        onClick = { page = "prompt" },
                    ),
                    SettingsRootNavItem(
                        title = "关于",
                        subtitle = "版本 · 更新日志 · 检查更新 · 诊断信息 · 隐私政策",
                        icon = Icons.Filled.Info,
                        keywords = "关于 about 版本 更新 更新日志 changelog whats new update github 隐私 日志 诊断",
                        onClick = { page = "about" },
                    ),
                )
                val filteredNavItems = navItems.filter {
                    matchesSettingsQuery(rootSearchQuery, it.title, it.subtitle, it.keywords)
                }
                val showAutoCollapse = matchesSettingsQuery(rootSearchQuery, "思考内容自动折叠", "思考 折叠 thinking collapse 对话 运行")
                val showAutoTitle = matchesSettingsQuery(rootSearchQuery, "智能自动命名对话", "自动命名 标题 title rename ai autoGenerateTitle 对话 运行")
                val showAutoMemory = matchesSettingsQuery(rootSearchQuery, "自动注入记忆", "记忆 memory 注入 autoInjectMemory 对话 运行")
                val showKeepScreen = matchesSettingsQuery(rootSearchQuery, "运行时保持屏幕常亮", "常亮 息屏 休眠 screen keepScreenOn 鸿蒙 卓易通 对话 运行")
                val showHaptics = matchesSettingsQuery(rootSearchQuery, "触觉反馈", "震动 触觉 反馈 haptics vibration 对话 运行")
                val showBehaviorCard = showAutoCollapse || showAutoTitle || showAutoMemory || showKeepScreen || showHaptics
                val showProxyCard = matchesSettingsQuery(rootSearchQuery, "全局网络代理", "代理 proxy http socks5 网络 科学上网")
                val hasAnyMatch = filteredNavItems.isNotEmpty() || showBehaviorCard || showProxyCard

                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    if (importing) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }

                    // Wave 20：Claude 风格无边框搜索胶囊
                    ClaudeSearchPill(
                        value = rootSearchQuery,
                        onValueChange = { rootSearchQuery = it },
                        placeholder = "搜索设置（代理 / 预算 / 收藏 / 备份 / 更新日志…）",
                    )

                    if (!hasAnyMatch) {
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    "未找到与「${rootSearchQuery.trim()}」匹配的设置项",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = { rootSearchQuery = "" }) {
                                    Text("清空搜索")
                                }
                            }
                        }
                    }

                    val transparentListColors = ListItemDefaults.colors(containerColor = Color.Transparent)

                    // 主导航设置卡
                    if (filteredNavItems.isNotEmpty()) {
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            filteredNavItems.forEachIndexed { idx, item ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(horizontal = 16.dp),
                                        thickness = 0.5.dp,
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                                    )
                                }
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text(item.title) },
                                    supportingContent = { Text(item.subtitle) },
                                    leadingContent = { Icon(item.icon, null) },
                                    modifier = Modifier.clickable(enabled = item.enabled, onClick = item.onClick),
                                )
                            }
                        }
                    }

                    // 对话行为与运行保护（A1 / B3 / 思考自动折叠）
                    if (showBehaviorCard) {
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Text(
                                "对话与运行",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(start = 16.dp, top = 14.dp, bottom = 4.dp),
                            )
                            var printedAny = false
                            if (showAutoCollapse) {
                                printedAny = true
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text("思考内容自动折叠") },
                                    supportingContent = { Text("开启后，模型思考结束将自动折叠思考过程") },
                                    trailingContent = {
                                        Switch(
                                            checked = settings.theme.autoCollapseThinking,
                                            onCheckedChange = { on -> vm.saveSettings { s -> s.copy(theme = s.theme.copy(autoCollapseThinking = on)) } },
                                        )
                                    },
                                )
                            }
                            if (showAutoTitle) {
                                if (printedAny) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                printedAny = true
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text("智能自动命名对话") },
                                    supportingContent = { Text("首轮回复后自动提炼精炼标题（不覆盖手动重命名）") },
                                    trailingContent = {
                                        Switch(
                                            checked = settings.autoGenerateTitle,
                                            onCheckedChange = { on -> vm.setAutoGenerateTitle(on) },
                                        )
                                    },
                                )
                            }
                            if (showAutoMemory) {
                                if (printedAny) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                printedAny = true
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text("自动注入记忆") },
                                    supportingContent = { Text("跨会话自动将已保存的长期记忆注入系统提示词") },
                                    trailingContent = {
                                        Switch(
                                            checked = settings.autoInjectMemory,
                                            onCheckedChange = { on -> vm.updateAutoInjectMemory(on) },
                                        )
                                    },
                                )
                            }
                            if (showKeepScreen) {
                                if (printedAny) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                printedAny = true
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text("运行时保持屏幕常亮") },
                                    supportingContent = { Text("智能体执行长任务期间防息屏休眠（适合鸿蒙卓易通）") },
                                    trailingContent = {
                                        Switch(
                                            checked = settings.keepScreenOnWhileRunning,
                                            onCheckedChange = { on -> vm.updateKeepScreenOn(on) },
                                        )
                                    },
                                )
                            }
                            if (showHaptics) {
                                if (printedAny) HorizontalDivider(modifier = Modifier.padding(horizontal = 16.dp), thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                                val localView = LocalView.current
                                ListItem(
                                    colors = transparentListColors,
                                    headlineContent = { Text("触觉反馈") },
                                    supportingContent = { Text("发送消息、复制、审批与完成时提供轻柔震动反馈") },
                                    trailingContent = {
                                        Switch(
                                            checked = hapticsEnabled,
                                            onCheckedChange = { on ->
                                                hapticsEnabled = on
                                                Haptics.setEnabled(ctx, on)
                                                if (on) Haptics.tick(localView)
                                            },
                                        )
                                    },
                                )
                            }
                        }
                    }

                    // S5 全局网络代理（统一作用于 LLM / MCP / 媒体 / 插件 / 扩展 / 更新兜底）
                    if (showProxyCard) {
                        val globalProxyError = ProxySupport.validateProxyUrl(globalProxyInput)
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text("全局网络代理", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                                Text(
                                    "统一作用于 AI 提供商、MCP、插件、扩展与联网搜索（提供商若填写独立代理则优先使用独立代理）。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = globalProxyInput,
                                    onValueChange = { globalProxyInput = it },
                                    label = { Text("代理地址（可选）") },
                                    placeholder = { Text("http://127.0.0.1:7890 或 socks5://127.0.0.1:1080") },
                                    singleLine = true,
                                    isError = globalProxyError != null,
                                    supportingText = globalProxyError?.let { err -> { Text(err) } },
                                    shape = RoundedCornerShape(12.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Button(
                                        enabled = globalProxyError == null && globalProxyInput.trim() != settings.globalProxyUrl,
                                        onClick = {
                                            val cleaned = globalProxyInput.trim()
                                            vm.updateGlobalProxy(cleaned)
                                            vm.toast.value = if (cleaned.isEmpty()) "已关闭全局代理" else "全局代理已保存"
                                        },
                                    ) { Text("保存") }
                                    if (settings.globalProxyUrl.isNotBlank() || globalProxyInput.isNotBlank()) {
                                        OutlinedButton(onClick = {
                                            globalProxyInput = ""
                                            vm.updateGlobalProxy("")
                                            vm.toast.value = "已清除全局代理"
                                        }) { Text("清除") }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showChatImportSheet) {
        ChatImportSheet(
            importing = importing,
            onPickFile = {
                showChatImportSheet = false
                importPicker.launch(arrayOf("*/*"))
            },
            onDismiss = { showChatImportSheet = false },
        )
    }
}

private data class SettingsRootNavItem(
    val title: String,
    val subtitle: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val keywords: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

private fun matchesSettingsQuery(query: String, vararg fields: String): Boolean {
    val trimmed = query.trim().lowercase()
    if (trimmed.isEmpty()) return true
    val terms = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
    val combined = fields.joinToString(" ").lowercase()
    return terms.all { combined.contains(it) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatImportSheet(
    importing: Boolean,
    onPickFile: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val formats = remember {
        listOf(
            Triple("ChatGPT 官方导出", ".zip / conversations.json", "自动沿当前对话分支还原完整消息顺序与时间戳"),
            Triple("Claude 官方导出", ".json", "兼容 chat_messages 格式，同时保留正文与思考过程"),
            Triple("Chatbox 导出", ".json", "支持 Chatbox 会话列表及通用 messages JSON"),
            Triple("RikkaHub 备份", ".zip / .db", "自动读取 SQLite 数据库并批量恢复历史会话"),
            Triple("Markdown 对话记录", ".md", "支持码灵助手导出及通用标题/问答记录（保留代码块）"),
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "导入历史对话",
                style = MaterialTheme.typography.titleLarge,
                fontFamily = LocalEditorialFontFamily.current,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "选择以下任意来源的导出文件，码灵助手将在本地离线识别格式并转换为独立会话（绝不上传云端）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                formats.forEach { (name, ext, desc) ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = name,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.widthIn(max = 116.dp),
                                ) {
                                    Text(
                                        text = ext,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = LocalCodeFontFamily.current,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                            Text(
                                text = desc,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("取消")
                }
                Button(
                    enabled = !importing,
                    onClick = onPickFile,
                    modifier = Modifier.weight(1.4f),
                ) {
                    Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (importing) "导入中…" else "选择文件导入")
                }
            }
        }
    }
}

@Composable
private fun ThemePage(vm: AppViewModel, settings: AppSettings, modifier: Modifier) {
    val t = settings.theme
    fun save(transform: (ThemePrefsData) -> ThemePrefsData) =
        vm.saveSettings { s -> s.copy(theme = transform(s.theme)) }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        // ===== 个性化：昵称与头像 =====
        Text("个性化", style = MaterialTheme.typography.titleMedium)
        ListItem(
            headlineContent = { Text("显示昵称") },
            supportingContent = { Text("在头像上方显示 AI 与用户昵称") },
            trailingContent = {
                Switch(checked = t.nickEnabled, onCheckedChange = { on -> save { it.copy(nickEnabled = on) } })
            },
        )
        ListItem(
            headlineContent = { Text("显示头像") },
            supportingContent = { Text("关闭后聊天两侧不显示头像（昵称开关独立）") },
            trailingContent = {
                Switch(checked = t.avatarEnabled, onCheckedChange = { on -> save { it.copy(avatarEnabled = on) } })
            },
        )
        // v0.4.7 比例缩放：自适应不同分辨率手机/平板（全局字号系数）
        Text("界面缩放", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            listOf(0.85f to "小", 1.0f to "标准", 1.15f to "大", 1.3f to "特大").forEach { (scale, label) ->
                ClaudeFilterChip(
                    selected = t.uiScale == scale,
                    onClick = { save { it.copy(uiScale = scale) } },
                    label = label,
                )
            }
        }
        var userNick by remember(t.userNick) { mutableStateOf(t.userNick) }
        var aiNick by remember(t.aiNick) { mutableStateOf(t.aiNick) }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            cn.adgry.maling.ui.components.Avatar(name = t.userNick, avatarFile = t.userAvatar, defaultColor = MaterialTheme.colorScheme.secondary, size = 44.dp)
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(value = userNick, onValueChange = { userNick = it }, label = { Text("你的昵称") }, singleLine = true, modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { save { it.copy(userNick = userNick) } }) { Text("保存") }
        }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            cn.adgry.maling.ui.components.Avatar(name = t.aiNick, avatarFile = t.aiAvatar, defaultColor = MaterialTheme.colorScheme.primary, size = 44.dp)
            Spacer(Modifier.width(10.dp))
            OutlinedTextField(value = aiNick, onValueChange = { aiNick = it }, label = { Text("AI 昵称") }, singleLine = true, modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { save { it.copy(aiNick = aiNick) } }) { Text("保存") }
        }
        Spacer(Modifier.height(8.dp))
        // 头像从图库选择（后台线程复制进 filesDir/avatars）
        val ctx = LocalContext.current
        val themeScope = rememberCoroutineScope()
        val userImgPicker = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            uri ?: return@rememberLauncherForActivityResult
            themeScope.launch {
                val savedName = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = java.io.File(ctx.filesDir, "avatars").apply { mkdirs() }
                        val name = "user_" + java.util.UUID.randomUUID().toString().take(6) + ".png"
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            java.io.File(dir, name).outputStream().use { input.copyTo(it) }
                        } ?: return@runCatching null
                        name
                    }.getOrNull()
                }
                if (savedName != null) save { it.copy(userAvatar = savedName) }
                else vm.toast.value = "读取头像失败"
            }
        }
        val aiImgPicker = rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
            uri ?: return@rememberLauncherForActivityResult
            themeScope.launch {
                val savedName = withContext(Dispatchers.IO) {
                    runCatching {
                        val dir = java.io.File(ctx.filesDir, "avatars").apply { mkdirs() }
                        val name = "ai_" + java.util.UUID.randomUUID().toString().take(6) + ".png"
                        ctx.contentResolver.openInputStream(uri)?.use { input ->
                            java.io.File(dir, name).outputStream().use { input.copyTo(it) }
                        } ?: return@runCatching null
                        name
                    }.getOrNull()
                }
                if (savedName != null) save { it.copy(aiAvatar = savedName) }
                else vm.toast.value = "读取头像失败"
            }
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { userImgPicker.launch("image/*") }, modifier = Modifier.weight(1f)) { Text("更换你的头像") }
            OutlinedButton(onClick = { aiImgPicker.launch("image/*") }, modifier = Modifier.weight(1f)) { Text("更换 AI 头像") }
        }
        Spacer(Modifier.height(14.dp))

        // ===== 界面偏好 =====
        Text("界面偏好", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text("导航位置", style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 4.dp)) {
            listOf("bottom" to "底部", "rail" to "左侧", "immersive" to "沉浸").forEach { (v, label) ->
                ClaudeFilterChip(selected = t.navPosition == v, onClick = { save { it.copy(navPosition = v) } }, label = label)
            }
        }
        if (t.navPosition == "immersive") {
            Text(
                "沉浸模式：仅对话页隐藏导航栏，可通过对话页顶栏右上角菜单前往工作区、提供商、终端与设置，其它页面仍显示导航栏与返回键",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ListItem(
            headlineContent = { Text("沉浸模式（对话页隐藏导航）") },
            supportingContent = { Text("底部/左侧导航时也可单独开启") },
            trailingContent = {
                Switch(checked = t.immersive, onCheckedChange = { on -> save { it.copy(immersive = on) } })
            },
        )
        Spacer(Modifier.height(10.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        val isDarkUi = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val claudePreset = remember { PresetThemes.firstOrNull { it.id == "claude" } }
        val otherPresets = remember { PresetThemes.filterNot { it.id == "claude" } }
        Text("主题预设", style = MaterialTheme.typography.titleMedium)
        Text(
            text = if (t.dynamicColor) {
                "当前已启用「动态取色」；点选任一预设将立即切换并生效"
            } else {
                "默认采用 Claude 手机版暖纸色调；点选任意预设立即生效"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp),
        )
        Spacer(Modifier.height(8.dp))
        // 默认推荐：Claude 手机版（默认）整行精选卡，避免 4 列窄格截断标签
        claudePreset?.let { preset ->
            val previewScheme = preset.scheme(isDarkUi)
            val selected = t.presetId2 == preset.id && !t.dynamicColor
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .border(
                        width = if (selected) 2.dp else 0.8.dp,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                        shape = RoundedCornerShape(14.dp),
                    )
                    .clickable { save { it.copy(presetId2 = preset.id, dynamicColor = false) } },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(
                        Modifier
                            .width(72.dp)
                            .height(54.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(previewScheme.surface)
                            .border(0.8.dp, previewScheme.outlineVariant, RoundedCornerShape(10.dp))
                            .padding(5.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(previewScheme.primary))
                        Box(
                            Modifier
                                .align(Alignment.End)
                                .clip(RoundedCornerShape(5.dp, 5.dp, 2.dp, 5.dp))
                                .background(previewScheme.surfaceContainerHigh)
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        ) {
                            Text("Hi", style = MaterialTheme.typography.labelSmall, color = previewScheme.onSurface)
                        }
                        Box(
                            Modifier
                                .fillMaxWidth(0.75f)
                                .height(8.dp)
                                .clip(RoundedCornerShape(3.dp))
                                .background(previewScheme.primaryContainer),
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            "Claude 手机版（默认）",
                            style = MaterialTheme.typography.titleSmall,
                            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            "温暖纸感画布 · 陶土橙点缀 · 浅色 / 深色 / AMOLED",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (selected) {
                        Icon(
                            Icons.Filled.CheckCircle,
                            contentDescription = "已选中",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }
        // 非嵌套网格布局：其余预设 4 列自动撑开全部行，绝不裁切色卡与文字
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            otherPresets.chunked(4).forEach { rowPresets ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    rowPresets.forEach { preset ->
                        val previewScheme = preset.scheme(isDarkUi)
                        val selected = t.presetId2 == preset.id && !t.dynamicColor
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { save { it.copy(presetId2 = preset.id, dynamicColor = false) } }
                                .padding(vertical = 2.dp),
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .height(82.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(previewScheme.surface)
                                    .border(
                                        width = if (selected) 2.5.dp else 0.8.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary else previewScheme.outlineVariant,
                                        shape = RoundedCornerShape(12.dp),
                                    )
                                    .padding(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(previewScheme.primary))
                                Box(
                                    Modifier
                                        .align(Alignment.End)
                                        .clip(RoundedCornerShape(6.dp, 6.dp, 2.dp, 6.dp))
                                        .background(previewScheme.primaryContainer)
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                ) {
                                    Text("Hi", style = MaterialTheme.typography.labelSmall, color = previewScheme.onPrimaryContainer)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(Modifier.size(8.dp).clip(CircleShape).background(previewScheme.secondary))
                                    Spacer(Modifier.width(4.dp))
                                    Box(
                                        Modifier
                                            .weight(1f)
                                            .height(14.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(previewScheme.surfaceContainerHigh),
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                preset.name,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    repeat(4 - rowPresets.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        // 代码块配色预览（跟随当前深浅色模式，使用统一等宽字体 LocalCodeFontFamily）
        ClaudeCardSurface(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text("代码块配色预览", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                val codeFont = LocalCodeFontFamily.current
                val pv = if (isDarkUi) cn.adgry.maling.m3l.darkPaletteForTheme(t.codeTheme)
                else cn.adgry.maling.m3l.lightPaletteForTheme(t.codeTheme)
                Column(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(pv.background).padding(10.dp),
                ) {
                    Text("fun bubble(msg: Message) {", fontFamily = codeFont, style = MaterialTheme.typography.bodySmall, color = pv.text)
                    Text("    val color = Color(0xFF4285F4)", fontFamily = codeFont, style = MaterialTheme.typography.bodySmall, color = pv.string)
                    Text("    // 主题注释色", fontFamily = codeFont, style = MaterialTheme.typography.bodySmall, color = pv.comment)
                    Text("    return shape(color)", fontFamily = codeFont, style = MaterialTheme.typography.bodySmall, color = pv.keyword)
                }
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    listOf("github" to "GitHub", "dracula" to "Dracula", "onedark" to "One Dark", "solar" to "Solarized", "monokai" to "Monokai", "nord" to "Nord", "gruvbox" to "Gruvbox", "vscode" to "VSCode", "highcontrast" to "高对比").forEach { (v, label) ->
                        ClaudeFilterChip(
                            selected = t.codeTheme == v,
                            onClick = {
                                save { it.copy(codeTheme = v) }
                                cn.adgry.maling.m3l.CodeThemeHolder.current = v
                            },
                            label = label,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))

        Text("外观模式", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            listOf("SYSTEM" to "跟随系统", "LIGHT" to "浅色", "DARK" to "深色").forEach { (v, label) ->
                ClaudeFilterChip(selected = t.colorMode == v, onClick = { save { it.copy(colorMode = v) } }, label = label)
            }
        }
        Spacer(Modifier.height(8.dp))

        Text("字体", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text("界面字体", style = MaterialTheme.typography.labelLarge)
        Text(
            "默认 Google Sans Flex 无衬线 — 顶栏、按钮、用户输入、思考步骤",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        val appFonts = listOf(
            "gsf" to "Google Sans Flex（默认）",
            "system" to "系统默认",
            "anthropic" to "Anthropic Serif",
            "oplus" to "Oplus Serif",
            "serif" to "衬线",
            "mono" to "JetBrains Mono",
        )
        val chatFonts = listOf(
            "anthropic" to "Anthropic Serif（默认）",
            "oplus" to "Oplus Serif",
            "gsf" to "Google Sans Flex",
            "serif" to "衬线",
            "mono" to "JetBrains Mono",
            "system" to "系统默认",
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            appFonts.forEach { (v, label) ->
                val isSelected = t.appFont == v
                ClaudeFilterChip(
                    selected = isSelected,
                    onClick = { save { it.copy(appFont = v) } },
                    label = "Aa $label",
                    labelFontFamily = cn.adgry.maling.theme.FlexFonts.byId(v),
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("AI 正文字体", style = MaterialTheme.typography.labelLarge)
        Text(
            "默认 Anthropic Serif（Claude 原版衬线，含完整中文）— AI 回答与首页问候",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 2.dp, bottom = 6.dp),
        )
        ClaudeCardSurface(
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    "下午好，今天想做点什么？",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = cn.adgry.maling.theme.LocalEditorialFontFamily.current,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    "AI 回答正文实时预览：中英文与标点以当前正文字体优雅混排，代码块独立保持等宽字体。",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = cn.adgry.maling.theme.LocalEditorialFontFamily.current,
                    ),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            chatFonts.forEach { (v, label) ->
                val isSelected = t.chatFont == v
                ClaudeFilterChip(
                    selected = isSelected,
                    onClick = { save { it.copy(chatFont = v) } },
                    label = "Aa $label",
                    labelFontFamily = cn.adgry.maling.theme.FlexFonts.byId(v),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        var fontRefreshTick by remember { mutableIntStateOf(0) }
        var customFontNames by remember { mutableStateOf<List<String>>(emptyList()) }
        LaunchedEffect(fontRefreshTick) {
            customFontNames = withContext(Dispatchers.IO) {
                cn.adgry.maling.theme.CustomFonts.list(ctx)
            }
        }
        // 自定义字体导入：查询原始文件名保留 .ttf/.otf 扩展名，在 IO 线程导入并立即应用于 AI 正文字体
        val fontPicker = rememberLauncherForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.GetContent()
        ) { uri: android.net.Uri? ->
            if (uri != null) {
                themeScope.launch {
                    val imported = withContext(Dispatchers.IO) {
                        runCatching {
                            val displayName = runCatching {
                                ctx.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                    val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                    if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                                }
                            }.getOrNull() ?: uri.lastPathSegment
                            val tmp = java.io.File(ctx.cacheDir, "font_import_" + System.currentTimeMillis() + ".tmp")
                            try {
                                ctx.contentResolver.openInputStream(uri)?.use { input ->
                                    tmp.outputStream().use { input.copyTo(it) }
                                } ?: return@runCatching null
                                cn.adgry.maling.theme.CustomFonts.import(ctx, tmp, displayName)
                            } finally {
                                tmp.delete()
                            }
                        }.getOrNull()
                    }
                    if (imported != null) {
                        fontRefreshTick++
                        save { it.copy(chatFont = "custom:$imported") }
                        vm.toast.value = "字体已导入并设为 AI 正文字体：$imported"
                    } else {
                        vm.toast.value = "导入失败：请选择有效的 .ttf 或 .otf 字体文件"
                    }
                }
            }
        }
        OutlinedButton(onClick = { fontPicker.launch("*/*") }) {
            Icon(Icons.Filled.Add, null, Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text("导入自定义 AI 正文字体（ttf/otf）", style = MaterialTheme.typography.labelSmall)
        }
        if (customFontNames.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                customFontNames.forEach { name ->
                    ClaudeFilterChip(
                        selected = t.chatFont == "custom:$name",
                        onClick = { save { it.copy(chatFont = "custom:$name") } },
                        label = "Aa " + name.take(14),
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        ListItem(
            headlineContent = { Text("AMOLED 纯黑") },
            supportingContent = { Text("深色模式下使用纯黑背景（省电）") },
            trailingContent = {
                Switch(checked = t.amoled, onCheckedChange = { on -> save { it.copy(amoled = on) } })
            },
        )
        ListItem(
            headlineContent = { Text("动态取色") },
            supportingContent = { Text("Android 12+ 跟随壁纸取色（覆盖预设）") },
            trailingContent = {
                Switch(checked = t.dynamicColor, onCheckedChange = { on -> save { it.copy(dynamicColor = on) } })
            },
        )
        Spacer(Modifier.height(10.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))

        // W8-4 语音朗读（持久化语速预设 + 前台免提自动朗读）
        val currentTtsRate = TtsPreferencesHelper.clampRate(settings.ttsSpeechRate)
        Text("语音朗读", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text("默认朗读语速", style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.height(4.dp))
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TtsPreferencesHelper.RATE_PRESETS.forEach { presetRate ->
                ClaudeFilterChip(
                    selected = abs(currentTtsRate - presetRate) < 0.01f,
                    onClick = { vm.updateTtsPrefs(rate = presetRate) },
                    label = TtsPreferencesHelper.formatRate(presetRate),
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        ListItem(
            headlineContent = { Text("自动朗读 AI 回复") },
            supportingContent = { Text("对话页前台生成完成后自动播报正文（跳过纯代码与工具阻塞消息）") },
            trailingContent = {
                Switch(
                    checked = settings.ttsAutoReadReplies,
                    onCheckedChange = { on -> vm.updateTtsPrefs(autoRead = on) },
                )
            },
        )
    }
}

private data class EnvProbeState(
    val ubuntu: Pair<Boolean, String?>,
    val termuxReady: Boolean,
    val bashReady: Boolean,
    val activeMode: ShellAccess.Mode,
)

@Composable
private fun ToolsPermPage(vm: AppViewModel, settings: AppSettings, modifier: Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    var refreshTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    var ubuntuSt by remember { mutableStateOf<Pair<Boolean, String?>?>(null) }
    var termuxReady by remember { mutableStateOf(false) }
    var bashReady by remember { mutableStateOf(false) }
    var activeMode by remember { mutableStateOf(ShellAccess.Mode.LOCAL_SANDBOX) }
    var a11yEnabled by remember { mutableStateOf(cn.adgry.maling.service.MlAccessibilityService.isEnabled()) }
    var envBusy by remember { mutableStateOf(false) }

    var axsInput by remember(settings.axsUrl) { mutableStateOf(settings.axsUrl) }
    var axsTesting by remember { mutableStateOf(false) }
    var axsStatusMsg by remember { mutableStateOf<String?>(null) }

    var sshHost by remember(settings.sshHost) { mutableStateOf(settings.sshHost) }
    var sshPort by remember(settings.sshPort) { mutableStateOf(settings.sshPort.toString()) }
    var sshUser by remember(settings.sshUser) { mutableStateOf(settings.sshUser) }
    var sshPass by remember(settings.sshPassword) { mutableStateOf(settings.sshPassword) }
    var sshKey by remember(settings.sshKeyPath) { mutableStateOf(settings.sshKeyPath) }
    var sshPassVisible by remember { mutableStateOf(false) }
    var sshTesting by remember { mutableStateOf(false) }
    var sshStatusMsg by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(refreshTick, settings.axsUrl) {
        a11yEnabled = cn.adgry.maling.service.MlAccessibilityService.isEnabled()
        val probed = withContext(Dispatchers.IO) {
            EnvProbeState(
                ubuntu = runCatching {
                    cn.adgry.maling.shell.PRootUbuntu.probe(context)
                    cn.adgry.maling.shell.PRootUbuntu.status(context)
                }.getOrDefault(false to "状态读取失败"),
                termuxReady = runCatching { cn.adgry.maling.shell.TermuxRuntime.isReady(context) }.getOrDefault(false),
                bashReady = runCatching { java.io.File(context.filesDir, "termux/usr/bin/bash").isFile }.getOrDefault(false),
                activeMode = runCatching { ShellAccess.availableMode(context) }.getOrDefault(ShellAccess.Mode.LOCAL_SANDBOX),
            )
        }
        ubuntuSt = probed.ubuntu
        termuxReady = probed.termuxReady
        bashReady = probed.bashReady
        activeMode = probed.activeMode
    }

    fun openAccessibilitySettings() {
        runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure { vm.toast.value = "无法打开系统无障碍设置，请手动在系统设置中开启" }
    }

    fun runAxsTest(rawUrl: String) {
        val target = rawUrl.trim()
        if (target.isBlank()) {
            axsStatusMsg = "请先填写 AXS 服务地址"
            vm.toast.value = "请先填写 AXS 服务地址"
            return
        }
        axsTesting = true
        axsStatusMsg = "正在测试 AXS 桥接…"
        scope.launch(Dispatchers.IO) {
            val test = ShellAccess.axsExec("id", urlOverride = target)
            withContext(Dispatchers.Main) {
                axsTesting = false
                val ok = !test.startsWith("ERROR")
                axsStatusMsg = if (ok) "测试通过：${test.trim().take(80)}" else test.take(120)
                vm.toast.value = if (ok) "AXS 测试通过" else "AXS 测试失败：${test.removePrefix("ERROR(axs): ").take(60)}"
            }
        }
    }

    fun runSshTest() {
        val host = sshHost.trim()
        if (host.isBlank()) {
            sshStatusMsg = "请先填写 SSH 主机地址"
            vm.toast.value = "请先填写 SSH 主机地址"
            return
        }
        val port = (sshPort.toIntOrNull() ?: 22).coerceIn(1, 65535)
        val candidate = cn.adgry.maling.shell.SshClient.SshConfig(
            host = host, port = port, user = sshUser.trim(), password = sshPass, keyPath = sshKey.trim(),
        )
        sshTesting = true
        sshStatusMsg = "正在测试连接 $host:$port…"
        scope.launch(Dispatchers.IO) {
            val r = cn.adgry.maling.shell.SshClient.exec("echo ok && uname -n", configOverride = candidate)
            withContext(Dispatchers.Main) {
                sshTesting = false
                val ok = !r.startsWith("ERROR")
                sshStatusMsg = if (ok) "连接成功：${r.trim().replace("\n", " / ").take(80)}" else r.take(120)
                vm.toast.value = if (ok) "SSH 连接成功" else "SSH 连接失败：${r.removePrefix("ERROR(ssh): ").take(60)}"
            }
        }
    }

    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {

        // ============ W8-1 一键工具配置方案 ============
        Text("工具配置方案", style = MaterialTheme.typography.titleMedium)
        Text(
            "按场景一键切换全局默认工具集，精简模型上下文中的工具定义占用（也可在单会话内单独覆盖）。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 10.dp),
        )
        ToolsetProfilePicker(
            selectedProfileId = ToolsetProfiles.inferProfile(settings.enabledTools).orEmpty(),
            currentToolCount = settings.enabledTools.size,
            onSelectProfile = { vm.applyGlobalToolProfile(it.id) },
            compact = false,
        )
        Spacer(Modifier.height(16.dp))
        HorizontalDivider()
        Spacer(Modifier.height(14.dp))

        // ============ 本机执行环境与能力通道 ============
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("执行环境与能力通道", style = MaterialTheme.typography.titleMedium)
            val modeName = when (activeMode) {
                ShellAccess.Mode.PROOT_UBUNTU -> "Ubuntu 沙箱"
                ShellAccess.Mode.TERMUX_EMBED -> "Termux/BusyBox"
                ShellAccess.Mode.AXS -> "AXS 桥接"
                ShellAccess.Mode.LOCAL_SANDBOX -> "本地沙箱"
            }
            Surface(
                color = if (activeMode == ShellAccess.Mode.LOCAL_SANDBOX) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(50),
            ) {
                Text(
                    "当前：$modeName",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (activeMode == ShellAccess.Mode.LOCAL_SANDBOX) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(MaterialTheme.colorScheme.surfaceContainerLowest).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            @Composable
            fun EnvChannelRow(
                title: String,
                ok: Boolean,
                statusText: String,
                actionLabel: String,
                actionEnabled: Boolean = true,
                onAction: () -> Unit,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(title, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            (if (ok) "✓ " else "· ") + statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    TextButton(
                        onClick = onAction,
                        enabled = actionEnabled,
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    ) { Text(actionLabel, style = MaterialTheme.typography.labelMedium) }
                }
            }

            val ubOk = ubuntuSt?.first == true
            EnvChannelRow(
                title = "内置 Ubuntu 沙箱（PRoot）",
                ok = ubOk,
                statusText = if (ubOk) "已就绪（完整 Linux 工具链）" else (ubuntuSt?.second ?: "未初始化（按需自动解压）"),
                actionLabel = if (envBusy) "检测中" else if (ubOk) "重新检测" else "初始化重试",
                actionEnabled = !envBusy,
                onAction = {
                    envBusy = true
                    vm.toast.value = if (ubOk) "正在复检 Ubuntu 沙箱…" else "正在重新初始化 Ubuntu（约 1 分钟，请勿关闭应用）"
                    scope.launch(Dispatchers.IO) {
                        if (!ubOk) cn.adgry.maling.shell.PRootUbuntu.resetAndRetry(context)
                        val ensured = runCatching { cn.adgry.maling.shell.PRootUbuntu.ensure(context) }.getOrDefault(false)
                        if (ensured) {
                            runCatching { cn.adgry.maling.shell.PRootUbuntu.probe(context) }
                        }
                        val stNow = cn.adgry.maling.shell.PRootUbuntu.status(context)
                        val modeNow = ShellAccess.availableMode(context)
                        withContext(Dispatchers.Main) {
                            ubuntuSt = stNow
                            activeMode = modeNow
                            envBusy = false
                            vm.toast.value = if (stNow.first) {
                                "Ubuntu 沙箱已就绪"
                            } else {
                                stNow.second ?: "初始化未完成，可继续使用 Termux/本地沙箱"
                            }
                        }
                    }
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            EnvChannelRow(
                title = "内置 Termux / BusyBox 引擎",
                ok = termuxReady,
                statusText = when {
                    termuxReady && bashReady -> "已就绪（BusyBox + Bash）"
                    termuxReady -> "BusyBox 已就绪（Bash 缺失，基础命令可用）"
                    else -> "未初始化（点击右侧初始化）"
                },
                actionLabel = if (termuxReady) "打开终端" else "初始化",
                actionEnabled = !envBusy,
                onAction = {
                    if (termuxReady) {
                        vm.navRequest.value = "terminal"
                    } else {
                        envBusy = true
                        vm.toast.value = "正在初始化 Termux / BusyBox 引擎…"
                        scope.launch(Dispatchers.IO) {
                            val okNow = runCatching { cn.adgry.maling.shell.TermuxRuntime.ensure(context) }.getOrDefault(false)
                            val bNow = java.io.File(context.filesDir, "termux/usr/bin/bash").isFile
                            val modeNow = ShellAccess.availableMode(context)
                            withContext(Dispatchers.Main) {
                                termuxReady = okNow
                                bashReady = bNow
                                activeMode = modeNow
                                envBusy = false
                                vm.toast.value = if (okNow) "Termux / BusyBox 引擎已就绪" else "初始化失败：${cn.adgry.maling.shell.TermuxRuntime.lastError.ifBlank { "请检查存储空间" }}"
                            }
                        }
                    }
                },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            EnvChannelRow(
                title = "无障碍读屏与截屏服务",
                ok = a11yEnabled,
                statusText = when {
                    a11yEnabled && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R ->
                        "已开启（支持读屏、点击滑动与免提权截屏）"
                    a11yEnabled ->
                        "已开启（支持读屏与手势；截屏需 Android 11+）"
                    else ->
                        "未开启（读屏、界面操作与无障碍截屏需开启此服务）"
                },
                actionLabel = if (a11yEnabled) "管理" else "去开启",
                onAction = { openAccessibilitySettings() },
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))

            val remoteConfigured = settings.sshHost.isNotBlank() || settings.axsUrl.isNotBlank()
            val remoteStatus = buildList {
                if (settings.sshHost.isNotBlank()) {
                    val userPrefix = settings.sshUser.takeIf { it.isNotBlank() }?.let { "$it@" } ?: ""
                    add("SSH: $userPrefix${settings.sshHost}:${settings.sshPort}")
                }
                if (settings.axsUrl.isNotBlank()) add("AXS: ${settings.axsUrl}")
            }.joinToString(" · ").ifBlank { "未配置（可选，按需在下方填写远程主机或桥接地址）" }
            EnvChannelRow(
                title = "SSH 远程主机 / 可选 AXS 桥接",
                ok = remoteConfigured,
                statusText = remoteStatus,
                actionLabel = when {
                    sshTesting || axsTesting -> "测试中"
                    settings.sshHost.isNotBlank() -> "测 SSH"
                    settings.axsUrl.isNotBlank() -> "测 AXS"
                    else -> "下方配置"
                },
                actionEnabled = !sshTesting && !axsTesting,
                onAction = {
                    when {
                        settings.sshHost.isNotBlank() -> runSshTest()
                        settings.axsUrl.isNotBlank() -> runAxsTest(axsInput.trim().ifBlank { settings.axsUrl })
                        else -> vm.toast.value = "请在下方「SSH 远程主机」或「可选 AXS 桥接」中填写连接信息"
                    }
                },
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f), modifier = Modifier.padding(vertical = 2.dp))
            Text(
                "工作区: " + cn.adgry.maling.tools.BuiltinTools.workspaceRoot().absolutePath,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = LocalCodeFontFamily.current,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                "免提权说明：系统若限制 ptrace，PRoot Ubuntu 会自动降级内嵌 Termux/BusyBox 或本地应用沙箱，工作区文件与常规工具可正常使用。",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
            )
        }
        Spacer(Modifier.padding(10.dp))

        // ============ 可选 AXS / Termux HTTP 桥接 ============
        Text("可选 AXS / Termux 桥接", style = MaterialTheme.typography.titleMedium)
        Text("仅在外部 Termux 启动了本地 HTTP shell 桥接时填写，未配置时默认使用内置免提权沙箱链。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = axsInput, onValueChange = { axsInput = it },
            label = { Text("服务地址（如 http://127.0.0.1:8912）") },
            singleLine = true, textStyle = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val trimmed = axsInput.trim()
                vm.saveSettings { it.copy(axsUrl = trimmed) }
                ShellAccess.axsUrl = trimmed
                axsStatusMsg = null
                scope.launch(Dispatchers.IO) {
                    val modeNow = ShellAccess.availableMode(context)
                    withContext(Dispatchers.Main) { activeMode = modeNow }
                }
                vm.toast.value = if (trimmed.isBlank()) "已清除 AXS 桥接地址" else "AXS 桥接地址已应用"
            }) { Text("应用") }
            TextButton(enabled = !axsTesting, onClick = { runAxsTest(axsInput) }) {
                Text(if (axsTesting) "测试中…" else "测试(id)")
            }
        }
        axsStatusMsg?.let { msg ->
            Text(
                msg,
                style = MaterialTheme.typography.labelSmall,
                color = if (msg.startsWith("ERROR") || msg.contains("失败") || msg.contains("请先")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.padding(10.dp))

        // ============ SSH 远程主机 ============
        Text("SSH 远程主机", style = MaterialTheme.typography.titleMedium)
        Text("连接远程服务器：AI 可通过 ssh_exec 远程执行命令、ssh_forward 建立本地端口转发隧道。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(value = sshHost, onValueChange = { sshHost = it }, label = { Text("主机") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(value = sshPort, onValueChange = { v -> sshPort = v.filter { it.isDigit() }.take(5) }, label = { Text("端口") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.3f))
            OutlinedTextField(value = sshUser, onValueChange = { sshUser = it }, label = { Text("用户名") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(0.7f))
        }
        OutlinedTextField(
            value = sshPass,
            onValueChange = { sshPass = it },
            label = { Text("密码（或留空用私钥）") },
            singleLine = true,
            visualTransformation = if (sshPassVisible) VisualTransformation.None else PasswordVisualTransformation(),
            trailingIcon = {
                TextButton(onClick = { sshPassVisible = !sshPassVisible }) {
                    Text(if (sshPassVisible) "隐藏" else "显示", style = MaterialTheme.typography.labelSmall)
                }
            },
            textStyle = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        OutlinedTextField(value = sshKey, onValueChange = { sshKey = it }, label = { Text("私钥路径（可选，如工作区或 /sdcard/id_rsa）") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                val host = sshHost.trim()
                val port = (sshPort.toIntOrNull() ?: 22).coerceIn(1, 65535)
                val user = sshUser.trim()
                val key = sshKey.trim()
                vm.saveSettings { it.copy(sshHost = host, sshPort = port, sshUser = user, sshPassword = sshPass, sshKeyPath = key) }
                cn.adgry.maling.shell.SshClient.config = if (host.isNotBlank()) cn.adgry.maling.shell.SshClient.SshConfig(host, port, user, sshPass, key) else null
                sshStatusMsg = null
                vm.toast.value = if (host.isBlank()) "已清除 SSH 配置" else "SSH 配置已保存"
            }) { Text("保存") }
            TextButton(enabled = !sshTesting, onClick = { runSshTest() }) { Text(if (sshTesting) "测试中…" else "测试连接") }
        }
        sshStatusMsg?.let { msg ->
            Text(
                msg,
                style = MaterialTheme.typography.labelSmall,
                color = if (msg.startsWith("ERROR") || msg.contains("失败") || msg.contains("请先")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        Spacer(Modifier.padding(10.dp))

        // ============ 后台保护 ============
        Text("后台保护", style = MaterialTheme.typography.titleMedium)
        ListItem(
            headlineContent = { Text("电池优化豁免") },
            supportingContent = { Text("长对话/后台任务不被系统杀（跳系统设置，需手动允许）") },
            modifier = Modifier.clickable {
                runCatching {
                    context.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            android.net.Uri.parse("package:${context.packageName}"),
                        ),
                    )
                }.onFailure { vm.toast.value = "当前系统不支持直接跳转电池优化设置" }
            },
        )
        Spacer(Modifier.padding(10.dp))

        // ============ Agent 任务限制（软熔断） ============
        Text("Agent 任务限制", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))
        var stepsText by remember(settings.maxAgentSteps) { mutableStateOf(if (settings.maxAgentSteps <= 0) "" else settings.maxAgentSteps.toString()) }
        OutlinedTextField(
            value = stepsText,
            onValueChange = { v ->
                val filtered = v.filter { it.isDigit() }.take(4)
                stepsText = filtered
                vm.saveSettings { s2 -> s2.copy(maxAgentSteps = filtered.toIntOrNull() ?: 0) }
            },
            label = { Text("最大步数") },
            supportingText = { Text("留空 = 不限步（长任务不被腰斩，死循环由软熔断兜底）") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        var wallText by remember(settings.agentWallClockMin) { mutableStateOf(if (settings.agentWallClockMin <= 0) "" else settings.agentWallClockMin.toString()) }
        OutlinedTextField(
            value = wallText,
            onValueChange = { v ->
                val filtered = v.filter { it.isDigit() }.take(4)
                wallText = filtered
                filtered.toIntOrNull()?.let { parsed ->
                    vm.saveSettings { s2 -> s2.copy(agentWallClockMin = parsed.coerceAtLeast(1)) }
                }
            },
            label = { Text("单任务超时（分钟）") },
            supportingText = { Text("不限步模式下的墙钟上限（最小 1 分钟），超时自动停止") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(14.dp))

        // ============ 工具权限（全局默认） ============
        Text("工具权限", style = MaterialTheme.typography.titleMedium)
        Text("允许：全部直接执行 · 询问（默认）：低风险直接执行，其余执行前询问 · 禁止：全部不执行。单工具的设置优先于全局默认。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val curLevel = cn.adgry.maling.agent.PermissionLevel.parse(settings.permissionDefault).name
        ClaudeCardSurface(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Column(Modifier.padding(12.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("ALLOW" to "允许", "ASK" to "询问", "FORBID" to "禁止").forEach { (v, label) ->
                        ClaudeFilterChip(
                            selected = curLevel == v,
                            onClick = { vm.saveSettings { s -> s.copy(permissionDefault = v) } },
                            label = label,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Spacer(Modifier.padding(4.dp))
                Text(
                    when (curLevel) {
                        "ALLOW" -> "当前：所有工具直接执行，不再弹出审批。"
                        "FORBID" -> "当前：所有工具一律不执行，除非单工具另行允许。"
                        else -> "当前：低风险工具直接执行，其余在执行前询问。"
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        // ============ 工作区（自定义目录） ============
        Text("工作区", style = MaterialTheme.typography.titleMedium)
        val curWs = settings.workspaceDir.ifBlank {
            "应用私有目录（${context.filesDir.absolutePath}/workspace）"
        }
        Text("当前: $curWs", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        var wsInput by remember(settings.workspaceDir) { mutableStateOf(settings.workspaceDir) }
        OutlinedTextField(
            value = wsInput, onValueChange = { wsInput = it },
            label = { Text("自定义工作区绝对路径（留空=应用私有）") },
            singleLine = true,
            textStyle = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        )
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            listOf("" to "私有目录", AppConfig.DEFAULT_EXTERNAL_WORKSPACE to "MaLing", "/sdcard/Documents" to "Documents", "/sdcard/Download" to "Download").forEach { (v, label) ->
                ClaudeFilterChip(selected = wsInput == v, onClick = { wsInput = v }, label = label)
            }
        }
        var wsMsg by remember { mutableStateOf<String?>(null) }
        var wsChecking by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                enabled = !wsChecking,
                onClick = {
                    val dir = wsInput.trim()
                    wsChecking = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            if (dir.isBlank()) true else runCatching {
                                val f = java.io.File(dir)
                                (f.exists() && f.isDirectory && f.canWrite()) || (f.mkdirs() && f.canWrite())
                            }.getOrDefault(false)
                        }
                        wsChecking = false
                        wsMsg = when {
                            dir.isBlank() -> "已恢复应用私有工作区"
                            ok -> "目录可写，已应用"
                            else -> "目录不可写（需存储权限或改用应用私有/已授权目录）"
                        }
                        if (ok) {
                            vm.saveSettings { it.copy(workspaceDir = dir) }
                            cn.adgry.maling.data.WorkspaceConfig.dir = dir
                        }
                    }
                },
            ) { Text(if (wsChecking) "检查中…" else "应用") }
            wsMsg?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (it.contains("不可写")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
            }
        }
        Spacer(Modifier.padding(10.dp))

        // ============ 无障碍服务（读屏与免提权截屏） ============
        Text("无障碍与系统能力", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.padding(6.dp))

        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.Accessibility, null)
                    Spacer(Modifier.padding(6.dp))
                    Column {
                        Text("无障碍服务（读屏、操作与截屏）", style = MaterialTheme.typography.titleSmall)
                        Text(
                            if (a11yEnabled) "已启用" else "未启用",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (a11yEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.padding(4.dp))
                Text(
                    "启用后智能体可读取当前屏幕节点、执行点击与滑动，并在 Android 11+ 免提权截取当前屏幕（ui_snapshot / ui_tap / screenshot_take）。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TextButton(onClick = { openAccessibilitySettings() }) {
                    Text(if (a11yEnabled) "去系统设置管理" else "去系统设置开启")
                }
            }
        }
        Spacer(Modifier.padding(16.dp))

        // ============ 思考推理等级 ============
        Text("思考推理等级", style = MaterialTheme.typography.titleMedium)
        Text("控制模型的思考深度（支持 OpenAI o/gpt-5 系与 Claude 3.7+）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val efforts = listOf("", "low", "medium", "high", "xhigh", "max", "ultra")
        val eLabels = listOf("Off", "Low", "Medium", "High", "xHigh", "Max", "Ultra")
        val eCur = efforts.indexOf(settings.reasoningEffort).coerceAtLeast(0)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
            Text("Faster", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            androidx.compose.material3.Slider(
                value = eCur.toFloat(),
                onValueChange = { v ->
                    val idx = (v + 0.5f).toInt().coerceIn(0, 6)
                    if (idx != eCur) vm.saveSettings { it.copy(reasoningEffort = efforts[idx]) }
                },
                valueRange = 0f..6f,
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text("Smarter", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text(
            "当前：${eLabels[eCur]}（Faster 响应快 · Smarter 思考深）",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.padding(8.dp))

        // ============ MCP 服务器 ============
        val toolsCodeFont = LocalCodeFontFamily.current
        var inspectingMcpServer by remember { mutableStateOf<cn.adgry.maling.provider.McpClient.McpServerConfig?>(null) }
        var editingCustomTool by remember { mutableStateOf<cn.adgry.maling.data.CustomToolDef?>(null) }

        Text("MCP 服务器", style = MaterialTheme.typography.titleMedium)
        Text("连接 Streamable HTTP / SSE 协议的 MCP 服务，支持在线检测与工具试跑", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            settings.mcpServers.forEach { m ->
                ClaudeCardSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = m.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val protoBadge = when (m.protocol.lowercase()) {
                                        "sse" -> "SSE"
                                        "streamable" -> "Streamable"
                                        else -> "AUTO"
                                    }
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                        shape = RoundedCornerShape(4.dp),
                                    ) {
                                        Text(
                                            text = protoBadge,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = toolsCodeFont,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        )
                                    }
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = m.url,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = toolsCodeFont,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (m.headers.isNotEmpty()) {
                                    Text(
                                        text = "已配置 ${m.headers.size} 个自定义请求头",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = m.enabled,
                                onCheckedChange = { on ->
                                    vm.saveSettings { s -> s.copy(mcpServers = s.mcpServers.map { if (it.id == m.id) it.copy(enabled = on) else it }) }
                                },
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            OutlinedButton(
                                onClick = { inspectingMcpServer = m },
                                shape = RoundedCornerShape(999.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Icon(Icons.Filled.Build, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("检测与工具", style = MaterialTheme.typography.labelMedium)
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    vm.saveSettings { s -> s.copy(mcpServers = s.mcpServers.filter { it.id != m.id }) }
                                },
                            ) {
                                Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        var newMcpName by remember { mutableStateOf("") }
        var newMcpUrl by remember { mutableStateOf("") }
        var newMcpProto by remember { mutableStateOf("auto") }
        var newMcpHeaders by remember { mutableStateOf("") }
        val trimmedMcpUrl = newMcpUrl.trim()
        val isMcpUrlValid = remember(trimmedMcpUrl) {
            if (trimmedMcpUrl.isEmpty()) return@remember false
            val lower = trimmedMcpUrl.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) return@remember false
            val host = runCatching { java.net.URI(trimmedMcpUrl).host }.getOrNull()?.trim().orEmpty()
            host.isNotBlank() && !host.any { it.isWhitespace() }
        }
        val showMcpUrlError = trimmedMcpUrl.isNotEmpty() && !isMcpUrlValid
        OutlinedTextField(value = newMcpName, onValueChange = { newMcpName = it }, label = { Text("名称") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        OutlinedTextField(
            value = newMcpUrl,
            onValueChange = { newMcpUrl = it },
            label = { Text("MCP URL（streamable 填完整端点 / SSE 填 /sse 端点）") },
            singleLine = true,
            isError = showMcpUrlError,
            supportingText = if (showMcpUrlError) {
                { Text("请输入以 http:// 或 https:// 开头的有效 MCP 端点 URL", style = MaterialTheme.typography.labelSmall) }
            } else null,
            textStyle = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 2.dp)) {
            Text("协议", style = MaterialTheme.typography.labelSmall)
            listOf("auto" to "自动", "streamable" to "Streamable", "sse" to "SSE").forEach { (v, label) ->
                ClaudeFilterChip(selected = newMcpProto == v, onClick = { newMcpProto = v }, label = label)
            }
        }
        OutlinedTextField(value = newMcpHeaders, onValueChange = { newMcpHeaders = it }, label = { Text("自定义头（可选，每行 Key: Value，如 Authorization: Bearer xxx）") }, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        TextButton(
            enabled = isMcpUrlValid,
            onClick = {
                if (!isMcpUrlValid) {
                    vm.toast.value = "请输入以 http:// 或 https:// 开头的有效 MCP 端点 URL"
                    return@TextButton
                }
                val id = java.util.UUID.randomUUID().toString().take(8)
                val hdrs = newMcpHeaders.lines().mapNotNull { l ->
                    val i = l.indexOf(':')
                    if (i > 0) l.take(i).trim() to l.substring(i + 1).trim() else null
                }.toMap()
                vm.saveSettings { s -> s.copy(mcpServers = s.mcpServers + cn.adgry.maling.provider.McpClient.McpServerConfig(id, newMcpName.trim().ifBlank { "MCP-" + id }, trimmedMcpUrl, protocol = newMcpProto, headers = hdrs)) }
                newMcpName = ""; newMcpUrl = ""; newMcpHeaders = ""
            },
        ) { Icon(Icons.Filled.Add, null, Modifier.size(16.dp)); Spacer(Modifier.padding(4.dp)); Text("添加 MCP 服务器") }
        Spacer(Modifier.padding(10.dp))

        // ============ 自定义工具 ============
        Text("自定义工具", style = MaterialTheme.typography.titleMedium)
        Text("shell 命令模板，{{参数名}} 会被 AI 填的参数替换，在沙箱或已配置的桥接通道执行", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            settings.customTools.forEach { ct ->
                ClaudeCardSurface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = ct.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontFamily = toolsCodeFont,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (ct.description.isNotBlank()) {
                                    Text(
                                        text = ct.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = ct.command,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = toolsCodeFont,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Switch(
                                checked = ct.enabled,
                                onCheckedChange = { on ->
                                    vm.saveSettings { s -> s.copy(customTools = s.customTools.map { if (it.name == ct.name) it.copy(enabled = on) else it }) }
                                },
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.End,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            IconButton(onClick = { editingCustomTool = ct }) {
                                Icon(Icons.Filled.Edit, contentDescription = "编辑", modifier = Modifier.size(18.dp))
                            }
                            IconButton(
                                onClick = {
                                    vm.saveSettings { s -> s.copy(customTools = s.customTools.filter { it.name != ct.name }) }
                                },
                            ) {
                                Icon(Icons.Filled.Delete, contentDescription = "删除", modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        var ctName by remember { mutableStateOf("") }
        var ctDesc by remember { mutableStateOf("") }
        var ctCmd by remember { mutableStateOf("") }
        OutlinedTextField(value = ctName, onValueChange = { ctName = it }, label = { Text("工具名（英文）") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        OutlinedTextField(value = ctDesc, onValueChange = { ctDesc = it }, label = { Text("描述（AI 靠它判断何时用）") }, singleLine = true, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        OutlinedTextField(value = ctCmd, onValueChange = { ctCmd = it }, label = { Text("命令模板，如 pm list packages | grep {{keyword}}") }, textStyle = MaterialTheme.typography.bodySmall, modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp))
        TextButton(onClick = {
            if (ctName.isNotBlank() && ctCmd.isNotBlank()) {
                vm.saveSettings { s -> s.copy(customTools = s.customTools + cn.adgry.maling.data.CustomToolDef(ctName.trim(), ctDesc.trim(), "{}", ctCmd.trim())) }
                ctName = ""; ctDesc = ""; ctCmd = ""
            }
        }) { Icon(Icons.Filled.Add, null, Modifier.size(16.dp)); Spacer(Modifier.padding(4.dp)); Text("添加自定义工具") }
        Spacer(Modifier.padding(12.dp))

        // MCP 在线健康检测与工具试跑 Sheet
        inspectingMcpServer?.let { srv ->
            McpInspectorSheet(
                server = srv,
                globalProxyUrl = settings.globalProxyUrl,
                onDismiss = { inspectingMcpServer = null },
            )
        }

        // 自定义工具编辑弹窗
        editingCustomTool?.let { original ->
            var editName by remember(original.name) { mutableStateOf(original.name) }
            var editDesc by remember(original.name) { mutableStateOf(original.description) }
            var editCmd by remember(original.name) { mutableStateOf(original.command) }
            var editParams by remember(original.name) { mutableStateOf(original.parameters.ifBlank { "{}" }) }
            val trimmedName = editName.trim()
            val duplicateName = trimmedName.isNotEmpty() &&
                !trimmedName.equals(original.name, ignoreCase = true) &&
                settings.customTools.any { it.name.equals(trimmedName, ignoreCase = true) }
            val paramsError = remember(editParams) {
                val p = editParams.trim()
                if (p.isEmpty()) null
                else {
                    val el = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(p) }.getOrNull()
                    if (el !is kotlinx.serialization.json.JsonObject) "参数 Schema 必须为合法 JSON 对象" else null
                }
            }
            val canSave = trimmedName.isNotEmpty() && editCmd.trim().isNotEmpty() && !duplicateName && paramsError == null

            AlertDialog(
                onDismissRequest = { editingCustomTool = null },
                title = { ClaudeDialogTitle("编辑自定义工具") },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 460.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        OutlinedTextField(
                            value = editName,
                            onValueChange = { editName = it },
                            label = { Text("工具名（英文）") },
                            singleLine = true,
                            isError = duplicateName,
                            supportingText = if (duplicateName) {
                                { Text("已存在同名自定义工具") }
                            } else null,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = toolsCodeFont),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = editDesc,
                            onValueChange = { editDesc = it },
                            label = { Text("描述（AI 靠它判断何时用）") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = editCmd,
                            onValueChange = { editCmd = it },
                            label = { Text("命令模板（支持 {{参数名}}）") },
                            minLines = 2,
                            maxLines = 4,
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = toolsCodeFont),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = editParams,
                            onValueChange = { editParams = it },
                            label = { Text("参数 JSON Schema（可选）") },
                            minLines = 2,
                            maxLines = 5,
                            isError = paramsError != null,
                            supportingText = paramsError?.let { err -> { Text(err) } },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = toolsCodeFont),
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                },
                confirmButton = {
                    Button(
                        enabled = canSave,
                        onClick = {
                            val updated = original.copy(
                                name = trimmedName,
                                description = editDesc.trim(),
                                command = editCmd.trim(),
                                parameters = editParams.trim().ifEmpty { "{}" },
                            )
                            vm.saveSettings { s ->
                                s.copy(
                                    customTools = s.customTools.map {
                                        if (it.name == original.name) updated else it
                                    },
                                )
                            }
                            editingCustomTool = null
                        },
                    ) {
                        Text("保存")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { editingCustomTool = null }) {
                        Text("取消")
                    }
                },
            )
        }

        // ============ 内置工具开关 ============
        val allBuiltinTools = remember {
            cn.adgry.maling.tools.BuiltinTools.all +
                cn.adgry.maling.tools.AdvancedFsTools.all +
                cn.adgry.maling.tools.ExtraTools.all +
                cn.adgry.maling.tools.MediaTools.all
        }
        var toolQuery by remember { mutableStateOf("") }
        var riskFilter by remember { mutableStateOf<ToolDef.Risk?>(null) }
        val filteredTools = remember(allBuiltinTools, toolQuery, riskFilter) {
            val q = toolQuery.trim()
            allBuiltinTools.filter { tool ->
                (riskFilter == null || tool.risk == riskFilter) &&
                    (q.isEmpty() || tool.name.contains(q, ignoreCase = true) || tool.description.contains(q, ignoreCase = true))
            }
        }
        Text("内置工具", style = MaterialTheme.typography.titleMedium)
        Text("共 ${allBuiltinTools.size} 项内置能力，关闭后智能体将看不到对应工具", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(6.dp))
        ClaudeSearchPill(
            value = toolQuery,
            onValueChange = { toolQuery = it },
            placeholder = "搜索工具名或用途…",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 6.dp)) {
            ClaudeFilterChip(selected = riskFilter == null, onClick = { riskFilter = null }, label = "全部")
            ClaudeFilterChip(selected = riskFilter == ToolDef.Risk.LOW, onClick = { riskFilter = ToolDef.Risk.LOW }, label = "低风险")
            ClaudeFilterChip(selected = riskFilter == ToolDef.Risk.MEDIUM, onClick = { riskFilter = ToolDef.Risk.MEDIUM }, label = "中风险")
            ClaudeFilterChip(selected = riskFilter == ToolDef.Risk.HIGH, onClick = { riskFilter = ToolDef.Risk.HIGH }, label = "高危")
        }
        filteredTools.forEach { tool ->
            val enabled = settings.enabledTools.contains(tool.name)
            val toolLevel = settings.toolPermissions[tool.name]?.let { cn.adgry.maling.agent.PermissionLevel.parse(it).name }
            val (riskLabel, riskBg, riskFg) = when (tool.risk) {
                ToolDef.Risk.HIGH -> Triple("高危", MaterialTheme.colorScheme.errorContainer, MaterialTheme.colorScheme.onErrorContainer)
                ToolDef.Risk.MEDIUM -> Triple("中风险", MaterialTheme.colorScheme.tertiaryContainer, MaterialTheme.colorScheme.onTertiaryContainer)
                ToolDef.Risk.LOW -> Triple("低风险", MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ListItem(
                headlineContent = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(tool.name, style = MaterialTheme.typography.labelLarge, fontFamily = toolsCodeFont)
                        Surface(color = riskBg, shape = RoundedCornerShape(4.dp)) {
                            Text(riskLabel, style = MaterialTheme.typography.labelSmall, color = riskFg, modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp))
                        }
                    }
                },
                supportingContent = { Text(tool.description, maxLines = 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall) },
                trailingContent = {
                    Column(horizontalAlignment = Alignment.End) {
                        Switch(
                            checked = enabled,
                            onCheckedChange = { on ->
                                vm.saveSettings { s ->
                                    s.copy(enabledTools = if (on) s.enabledTools + tool.name else s.enabledTools - tool.name)
                                }
                            },
                        )
                    }
                },
            )
            if (enabled) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 4.dp),
                ) {
                    Text("权限：", style = MaterialTheme.typography.labelSmall)
                    var menuOpen by remember { mutableStateOf(false) }
                    val options = listOf<Pair<String?, String>>(null to "跟随全局", "ALLOW" to "允许", "ASK" to "询问", "FORBID" to "禁止")
                    Box {
                        OutlinedButton(
                            onClick = { menuOpen = true },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                        ) {
                            Text(options.firstOrNull { it.first == toolLevel }?.second ?: "跟随全局", style = MaterialTheme.typography.labelSmall)
                            Icon(Icons.Filled.ArrowDropDown, null, Modifier.size(16.dp))
                        }
                        DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            options.forEach { (v, label) ->
                                DropdownMenuItem(
                                    text = { Text(label) },
                                    onClick = {
                                        menuOpen = false
                                        vm.saveSettings { s ->
                                            s.copy(toolPermissions = if (v == null) s.toolPermissions - tool.name else s.toolPermissions + (tool.name to v))
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.padding(32.dp))
    }
}

private fun privacyPolicyMarkdown(): String = """
# ${AppConfig.APP_NAME} 隐私政策

## 数据收集
${AppConfig.APP_NAME} **不收集任何用户数据**。所有会话、角色卡、设置与工作区文件均存储在设备本地（应用私有目录或你主动指定的工作区）。

## 网络传输
仅当你配置了 AI 提供商、MCP 服务、SSH 远程主机或调用联网搜索/请求工具时，相关数据会直接发送到**你配置的**目标端点。${AppConfig.APP_NAME} 不经过任何第三方中转服务器。

## 权限使用
- **工作区与存储**：仅用于读写你指定的本地工作区文件及导出调试日志
- **网络权限**：仅用于调用你配置的 AI API、插件、MCP、SSH 或联网工具
- **无障碍服务（可选）**：仅在你主动前往系统设置启用后，用于读取当前屏幕内容、执行界面自动化与 Android 11+ 无障碍截屏
- **日历与通知（可选）**：仅在你调用相关日程或提醒工具时使用

## 删除数据
卸载应用或清理应用数据即删除全部本地记录与配置。
""".trim()

/** 技能管理页：列表/搜索/预览/开关/删除确认/从文件与 GitHub 安装（后台 IO + 底部留白防 FAB 遮挡） */
@Composable
private fun SkillsPage(
    vm: AppViewModel,
    codeTheme: String = "github",
    globalProxyUrl: String = "",
    modifier: Modifier = Modifier,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val repo = remember(context) { cn.adgry.maling.data.SkillRepo(context) }
    var skills by remember { mutableStateOf(listOf<cn.adgry.maling.data.SkillRepo.Skill>()) }
    var msg by remember { mutableStateOf<String?>(null) }
    var msgIsError by remember { mutableStateOf(false) }
    var ghUrl by remember { mutableStateOf("") }
    var ghBusy by remember { mutableStateOf(false) }
    var skillSearchQuery by remember { mutableStateOf("") }
    var deletingSkill by remember { mutableStateOf<cn.adgry.maling.data.SkillRepo.Skill?>(null) }
    var previewingSkill by remember { mutableStateOf<cn.adgry.maling.data.SkillRepo.Skill?>(null) }
    val scope = rememberCoroutineScope()

    suspend fun reloadAsync() {
        skills = withContext(Dispatchers.IO) { repo.list() }
    }
    LaunchedEffect(Unit) { reloadAsync() }

    val picker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    runCatching {
                        val displayName = runCatching {
                            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                                val idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (idx >= 0 && c.moveToFirst()) c.getString(idx) else null
                            }
                        }.getOrNull() ?: uri.lastPathSegment.orEmpty()
                        val maxSkillBytes = 50L * 1024L * 1024L
                        val maxSkillMdBytes = 2L * 1024L * 1024L
                        val tmp = java.io.File(
                            context.cacheDir,
                            "import_skill_${System.currentTimeMillis()}_${java.util.UUID.randomUUID().toString().take(8)}.tmp",
                        )
                        try {
                            var totalRead = 0L
                            val header = ByteArray(4)
                            var headerLen = 0
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                tmp.outputStream().buffered().use { output ->
                                    val buf = ByteArray(16 * 1024)
                                    while (true) {
                                        if (Thread.currentThread().isInterrupted) {
                                            throw InterruptedException("导入已取消")
                                        }
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        totalRead += n
                                        if (totalRead > maxSkillBytes) {
                                            throw SecurityException("技能文件体积超过 50 MB 限制")
                                        }
                                        if (headerLen < 4) {
                                            val copy = minOf(4 - headerLen, n)
                                            System.arraycopy(buf, 0, header, headerLen, copy)
                                            headerLen += copy
                                        }
                                        output.write(buf, 0, n)
                                    }
                                }
                            } ?: throw IllegalStateException("读取失败")
                            val isZipMagic = headerLen >= 4 &&
                                header[0] == 0x50.toByte() &&
                                header[1] == 0x4B.toByte() &&
                                header[2] == 0x03.toByte() &&
                                header[3] == 0x04.toByte()
                            val lower = displayName.lowercase()
                            if (isZipMagic || lower.endsWith(".zip") || lower.endsWith(".skill")) {
                                val installed = repo.installFromZipFile(tmp).getOrThrow()
                                "已安装技能（含附属文件）：${installed.name}"
                            } else {
                                if (totalRead > maxSkillMdBytes) {
                                    throw SecurityException("SKILL.md 文件体积过大（最大 2 MB）")
                                }
                                val installed = repo.install(tmp.readText(Charsets.UTF_8)).getOrThrow()
                                "已安装技能：${installed.name}"
                            }
                        } finally {
                            tmp.delete()
                        }
                    }
                }
                res.fold(
                    onSuccess = {
                        reloadAsync()
                        msg = it
                        msgIsError = false
                    },
                    onFailure = {
                        msg = "安装失败：${it.message}"
                        msgIsError = true
                    },
                )
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        floatingActionButton = {
            androidx.compose.material3.ExtendedFloatingActionButton(
                onClick = { picker.launch("*/*") },
                icon = { Icon(Icons.Filled.School, null) },
                text = { Text("导入技能包/文件") },
            )
        },
    ) { pad ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 96.dp),
        ) {
            // 说明卡
            ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    Text("技能 = AI 的说明书", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                    Text(
                        "SKILL.md 格式：简介常驻提示词，正文由 AI 按需读取（skill_read）。\n兼容 agentskills.io 标准，Claude Code / android-skills 生态的技能直接装。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // GitHub 导入卡
            ClaudeCardSurface(modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("从 GitHub 导入", style = MaterialTheme.typography.titleSmall)
                    Text("支持 owner/repo、/tree/分支、子目录路径（取该目录 SKILL.md + 附属文件）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                        OutlinedTextField(
                            value = ghUrl, onValueChange = { ghUrl = it },
                            placeholder = { Text("github.com/user/repo/tree/main/skills/foo") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = {
                                ghBusy = true
                                val targetUrl = ghUrl
                                val proxy = globalProxyUrl
                                scope.launch {
                                    try {
                                        val res = repo.installFromGithubCancellable(targetUrl, proxyUrl = proxy)
                                        res.fold(
                                            onSuccess = {
                                                reloadAsync()
                                                msg = "已从 GitHub 安装：${it.name}"
                                                msgIsError = false
                                            },
                                            onFailure = {
                                                msg = "GitHub 导入失败：${it.message}"
                                                msgIsError = true
                                            },
                                        )
                                    } finally {
                                        ghBusy = false
                                    }
                                }
                            },
                            enabled = ghUrl.isNotBlank() && !ghBusy,
                        ) { Text("导入") }
                    }
                    if (ghBusy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            msg?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (msgIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
            }
            if (skills.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(top = 48.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        Icons.Filled.School, null,
                        Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.4f),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("还没有技能", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "点右下角安装 SKILL.md，或去 GitHub 搜\nagentskills / android-skills 下载技能文件",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            } else {
                Spacer(Modifier.height(8.dp))
                ClaudeSearchPill(
                    value = skillSearchQuery,
                    onValueChange = { skillSearchQuery = it },
                    placeholder = "搜索技能名称或简介…",
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                val filteredSkills = remember(skills, skillSearchQuery) {
                    val q = skillSearchQuery.trim().lowercase()
                    if (q.isEmpty()) skills
                    else skills.filter {
                        it.name.lowercase().contains(q) || it.description.lowercase().contains(q)
                    }
                }
                Text(
                    if (skillSearchQuery.isBlank()) "已安装 ${skills.size} 个 · 点击卡片预览 SKILL.md"
                    else "匹配 ${filteredSkills.size} / ${skills.size} 个技能",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(4.dp))
                if (filteredSkills.isEmpty()) {
                    Text(
                        "未找到与「${skillSearchQuery.trim()}」匹配的技能",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp),
                    )
                }
                filteredSkills.forEach { sk ->
                    ClaudeCardSurface(
                        selected = sk.enabled,
                        onClick = { previewingSkill = sk },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp),
                    ) {
                        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(sk.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                Text(
                                    if (sk.enabled) "已启用" else "已停用",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (sk.enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(end = 6.dp),
                                )
                                Switch(checked = sk.enabled, onCheckedChange = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) { repo.toggle(sk.name) }
                                        reloadAsync()
                                    }
                                })
                                IconButton(onClick = { deletingSkill = sk }) {
                                    Icon(Icons.Filled.Delete, "删除技能", Modifier.size(18.dp))
                                }
                            }
                            Text(
                                sk.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    // Wave 12：点击技能卡片直接预览完整 SKILL.md 文档
    previewingSkill?.let { sk ->
        val md = remember(sk) {
            buildString {
                append("# ").append(sk.name).append("\n\n")
                if (sk.description.isNotBlank()) {
                    append("> ").append(sk.description.trim()).append("\n\n---\n\n")
                }
                append(sk.content.ifBlank { "（该技能 SKILL.md 暂无正文内容）" })
            }
        }
        cn.adgry.maling.ui.components.DocViewerDialog(
            title = "技能详情 · ${sk.name}",
            markdown = md,
            codeTheme = codeTheme,
            onClose = { previewingSkill = null },
        )
    }

    // Wave 12：删除技能二次确认弹窗，防误点立即删除
    deletingSkill?.let { target ->
        AlertDialog(
            onDismissRequest = { deletingSkill = null },
            title = { Text("确认删除技能") },
            text = { Text("确定删除技能「${target.name}」吗？删除后需重新导入或从扩展源重新安装。") },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        val nameToDelete = target.name
                        deletingSkill = null
                        if (previewingSkill?.name == nameToDelete) previewingSkill = null
                        scope.launch {
                            withContext(Dispatchers.IO) { repo.delete(nameToDelete) }
                            reloadAsync()
                            msg = "已删除技能：$nameToDelete"
                            msgIsError = false
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { deletingSkill = null }) { Text("取消") }
            },
        )
    }
}

/** 关于页：版本/检查更新/更新线路与代理/仓库/文档/反馈/隐私政策 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutPage(
    modifier: Modifier = Modifier,
    vm: AppViewModel = androidx.lifecycle.viewmodel.compose.viewModel(factory = AppViewModel.FACTORY),
    onBack: () -> Unit,
) {
    val scroll = rememberScrollState()
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val updateConfig = remember(settings.updateProxyUrl, settings.updateMirrorUrl, settings.updateSourceMode, settings.globalProxyUrl) {
        AppUpdate.UpdateConfig(
            proxyUrl = settings.updateProxyUrl,
            customMirrorUrl = settings.updateMirrorUrl,
            sourceMode = settings.updateSourceMode,
            globalProxyUrl = settings.globalProxyUrl,
        )
    }
    val networkSummary = remember(settings.updateProxyUrl, settings.updateMirrorUrl, settings.updateSourceMode) {
        formatUpdateNetworkSummary(settings)
    }
    fun openUri(u: String) = runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(u)))
    }.onFailure {
        android.widget.Toast.makeText(context, "未找到可用于打开链接的应用", android.widget.Toast.LENGTH_SHORT).show()
    }
    var showPrivacyDoc by remember { mutableStateOf(false) }
    var showPluginDoc by remember { mutableStateOf(false) }
    var showReleaseNotes by remember { mutableStateOf(false) }
    var showNetworkSettings by remember { mutableStateOf(false) }
    var showSourcePicker by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateStatus by remember { mutableStateOf<String?>(null) }
    var availableRelease by remember { mutableStateOf<AppUpdate.ReleaseInfo?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var downloadState by remember { mutableStateOf<AppUpdate.DownloadProgress?>(null) }
    var latestProbeStats by remember(availableRelease?.tagName) { mutableStateOf<List<SourceProbeStat>>(emptyList()) }
    var downloadError by remember { mutableStateOf<String?>(null) }
    var pendingInstallApk by remember { mutableStateOf<java.io.File?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }

    LaunchedEffect(availableRelease?.tagName) {
        pendingInstallApk = null
    }

    val hasDownloadedApk by androidx.compose.runtime.produceState(
        initialValue = false,
        pendingInstallApk,
        availableRelease?.tagName,
        availableRelease?.apkName,
    ) {
        val apk = pendingInstallApk
        val rel = availableRelease
        value = if (apk == null || rel == null) {
            false
        } else {
            val expectedName = AppUpdate.sanitizeApkFileName(rel.apkName, rel.tagName)
            withContext(Dispatchers.IO) {
                apk.isFile && apk.name == expectedName
            }
        }
    }

    fun launchApkInstaller(apkFile: java.io.File) {
        runCatching {
            context.startActivity(AppUpdate.createInstallIntent(context, apkFile))
        }.onFailure { err ->
            downloadError = "无法拉起系统安装器（${err.message ?: "容器限制"}），请点击「浏览器打开 Release」下载安装"
        }
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(),
    ) {
        val apk = pendingInstallApk ?: return@rememberLauncherForActivityResult
        scope.launch {
            val exists = withContext(Dispatchers.IO) { apk.isFile }
            if (!exists) {
                downloadError = "安装包缓存已失效，请重新下载"
                pendingInstallApk = null
                return@launch
            }
            val canInstall = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.O ||
                context.packageManager.canRequestPackageInstalls()
            if (canInstall) {
                downloadError = null
                launchApkInstaller(apk)
            } else {
                downloadError = "尚未授予「安装未知应用」权限，请授权后重试或点击「浏览器打开 Release」"
            }
        }
    }

    fun tryInstallApk(apkFile: java.io.File) {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            pendingInstallApk = apkFile
            downloadError = "请先在系统设置中允许“${AppConfig.APP_NAME}”安装未知应用，授权后返回即可继续安装"
            runCatching {
                unknownSourcesLauncher.launch(
                    Intent(
                        android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        android.net.Uri.parse("package:${context.packageName}"),
                    ),
                )
            }.onFailure { err ->
                downloadError = "无法打开未知应用安装设置（${err.message ?: "容器限制"}），请手动授权或使用浏览器打开 Release"
            }
            return
        }
        downloadError = null
        launchApkInstaller(apkFile)
    }

    fun startDownload(
        release: AppUpdate.ReleaseInfo,
        config: AppUpdate.UpdateConfig,
        forceRestart: Boolean = false,
    ) {
        val expectedApkName = AppUpdate.sanitizeApkFileName(release.apkName, release.tagName)
        if (forceRestart) {
            pendingInstallApk = null
        } else {
            val existingApk = pendingInstallApk
            if (existingApk != null && hasDownloadedApk && existingApk.name == expectedApkName) {
                tryInstallApk(existingApk)
                return
            }
        }
        if (release.apkUrl.isNullOrBlank()) {
            openUri(release.htmlUrl.ifBlank { "${AppConfig.REPO_URL}/releases" })
            return
        }
        if (!forceRestart && (downloading || downloadJob?.isActive == true)) return
        if (forceRestart) {
            downloadJob?.cancel()
            downloadJob = null
        }
        downloading = true
        downloadError = null
        downloadState = AppUpdate.DownloadProgress(
            percent = 0,
            downloadedBytes = 0L,
            totalBytes = release.apkSizeBytes,
            speedBytesPerSec = 0L,
            sourceLabel = "",
            concurrency = 1,
            phase = "准备下载…",
        )
        val newJob = scope.launch(Dispatchers.Main, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            val selfJob = kotlin.coroutines.coroutineContext[Job]
            try {
                val res = AppUpdate.downloadApk(context, release, config = config) { progress ->
                    withContext(Dispatchers.Main) {
                        if (downloadJob === selfJob) {
                            downloadState = progress
                            if (progress.probeStats.isNotEmpty()) {
                                latestProbeStats = progress.probeStats
                            }
                        }
                    }
                }
                withContext(Dispatchers.Main) {
                    if (downloadJob === selfJob) {
                        res.onSuccess { file ->
                            pendingInstallApk = file
                            tryInstallApk(file)
                        }.onFailure { err ->
                            downloadError = err.message ?: "安装包下载或校验失败，请使用浏览器下载"
                        }
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (downloadJob === selfJob) {
                    downloadError = t.message ?: "安装包下载或校验失败，请使用浏览器下载"
                }
            } finally {
                if (downloadJob === selfJob) {
                    downloading = false
                    downloadJob = null
                }
            }
        }
        downloadJob = newJob
        newJob.start()
    }

    val privacyDocText = privacyPolicyMarkdown()
    if (showPrivacyDoc) {
        cn.adgry.maling.ui.components.DocViewerDialog(
            title = "隐私政策",
            markdown = privacyDocText,
            codeTheme = settings.theme.codeTheme,
        ) { showPrivacyDoc = false }
    }
    if (showPluginDoc) {
        cn.adgry.maling.ui.components.DocViewerDialog(
            title = "插件开发文档",
            markdown = PLUGIN_DOC_MD,
            codeTheme = settings.theme.codeTheme,
        ) { showPluginDoc = false }
    }
    if (showReleaseNotes) {
        cn.adgry.maling.ui.components.DocViewerDialog(
            title = "更新日志 · v${ReleaseNotes.CURRENT_VERSION}",
            markdown = ReleaseNotes.CHANGELOG_MD,
            codeTheme = settings.theme.codeTheme,
            onClose = { showReleaseNotes = false },
        )
    }
    val activeRelease = availableRelease
    if (activeRelease != null && !showSourcePicker && !showNetworkSettings) {
        val release = activeRelease
        UpdateAvailableDialog(
            release = release,
            downloading = downloading,
            downloadState = downloadState,
            downloadError = downloadError,
            hasDownloadedApk = hasDownloadedApk,
            networkSummary = networkSummary,
            onDownloadAndInstall = {
                startDownload(release, updateConfig)
            },
            onOpenSourcePicker = { showSourcePicker = true },
            onOpenNetworkSettings = { showNetworkSettings = true },
            onOpenBrowser = {
                openUri(release.htmlUrl.ifBlank { "${AppConfig.REPO_URL}/releases" })
            },
            onDismiss = {
                downloadJob?.cancel()
                downloadJob = null
                downloading = false
                downloadState = null
                downloadError = null
                pendingInstallApk = null
                showSourcePicker = false
                availableRelease = null
            },
        )
    }
    if (showSourcePicker && availableRelease != null) {
        val release = availableRelease!!
        UpdateSourcePickerDialog(
            currentMode = settings.updateSourceMode,
            customMirrorUrl = settings.updateMirrorUrl,
            probeStats = latestProbeStats,
            onSelect = { option ->
                showSourcePicker = false
                val options = AppUpdate.availableSourceOptions(settings.updateMirrorUrl)
                val currentMode = normalizeSourceMode(settings.updateSourceMode, options)
                val isRunning = downloading || downloadJob?.isActive == true
                if (option.modeKey == currentMode && isRunning) {
                    return@UpdateSourcePickerDialog
                }
                val newConfig = updateConfig.copy(sourceMode = option.modeKey)
                vm.saveSettings { it.copy(updateSourceMode = option.modeKey) }
                val shouldRestart = !release.apkUrl.isNullOrBlank() &&
                    !hasDownloadedApk &&
                    (isRunning || !downloadError.isNullOrBlank() || downloadState != null)
                if (shouldRestart) {
                    startDownload(release, newConfig, forceRestart = true)
                } else {
                    android.widget.Toast.makeText(
                        context,
                        "已切换更新线路：${option.label}",
                        android.widget.Toast.LENGTH_SHORT,
                    ).show()
                }
            },
            onDismiss = { showSourcePicker = false },
        )
    }
    if (showNetworkSettings) {
        UpdateNetworkSettingsDialog(
            initialProxyUrl = settings.updateProxyUrl,
            initialMirrorUrl = settings.updateMirrorUrl,
            initialSourceMode = settings.updateSourceMode,
            onSave = { proxyUrl, mirrorUrl, sourceMode ->
                val newConfig = AppUpdate.UpdateConfig(
                    proxyUrl = proxyUrl,
                    customMirrorUrl = mirrorUrl,
                    sourceMode = sourceMode,
                    globalProxyUrl = settings.globalProxyUrl,
                )
                val configChanged = newConfig != updateConfig
                vm.saveSettings {
                    it.copy(
                        updateProxyUrl = proxyUrl,
                        updateMirrorUrl = mirrorUrl,
                        updateSourceMode = sourceMode,
                    )
                }
                showNetworkSettings = false
                if (configChanged) {
                    latestProbeStats = emptyList()
                }
                android.widget.Toast.makeText(context, "更新网络设置已保存", android.widget.Toast.LENGTH_SHORT).show()
                val release = availableRelease
                if (release != null && configChanged) {
                    if (downloading || downloadJob?.isActive == true) {
                        startDownload(release, newConfig, forceRestart = true)
                    } else if (!hasDownloadedApk) {
                        downloadError = null
                    }
                }
            },
            onDismiss = { showNetworkSettings = false },
        )
    }

    Column(modifier.fillMaxSize()) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(scroll).padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 优先读取 assets/maling-logo.png，缺失时回退应用启动图标
                androidx.compose.foundation.layout.Box(
                    Modifier.size(136.dp).background(
                        MaterialTheme.colorScheme.primaryContainer,
                        androidx.compose.foundation.shape.RoundedCornerShape(30.dp),
                    ),
                    contentAlignment = Alignment.Center,
                ) {
                    val logoBmp by androidx.compose.runtime.produceState<android.graphics.Bitmap?>(
                        initialValue = null,
                        context,
                    ) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                context.assets.open("maling-logo.png").use { android.graphics.BitmapFactory.decodeStream(it) }
                            }.getOrNull() ?: runCatching {
                                context.packageManager.getApplicationIcon(context.packageName).let { d ->
                                    val s = 256
                                    val b = android.graphics.Bitmap.createBitmap(s, s, android.graphics.Bitmap.Config.ARGB_8888)
                                    val c = android.graphics.Canvas(b)
                                    d.setBounds(0, 0, s, s)
                                    d.draw(c)
                                    b
                                }
                            }.getOrNull()
                        }
                    }
                    val bmp = logoBmp
                    if (bmp != null) Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = AppConfig.APP_NAME,
                        modifier = Modifier.size(120.dp).clip(MaterialTheme.shapes.extraLarge),
                    ) else Icon(Icons.Filled.Build, null, Modifier.size(64.dp), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                }
                Text(
                    AppConfig.APP_NAME,
                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Black),
                )
                Text("免提权 Android AI 智能体助手", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.material3.Surface(
                    shape = MaterialTheme.shapes.extraSmall,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.extraSmall)
                        .clickable { showReleaseNotes = true },
                ) {
                    Text(
                        "${AppConfig.APP_NAME} v${cn.adgry.maling.BuildConfig.VERSION_NAME} · 更新日志",
                        Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }
            Text("应用信息", Modifier.fillMaxWidth().padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val c1 = MaterialTheme.colorScheme.primaryContainer
            val t1 = MaterialTheme.colorScheme.onPrimaryContainer
            ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                Column {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showReleaseNotes = true }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(38.dp).background(c1, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Code, null, Modifier.size(20.dp), tint = t1) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("版本", style = MaterialTheme.typography.bodyLarge)
                            Text(cn.adgry.maling.BuildConfig.VERSION_NAME + " / " + cn.adgry.maling.BuildConfig.VERSION_CODE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c1, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Smartphone, null, Modifier.size(20.dp), tint = t1) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("系统", style = MaterialTheme.typography.bodyLarge)
                            Text(android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + " / Android " + android.os.Build.VERSION.RELEASE, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showReleaseNotes = true }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(38.dp).background(c1, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Notes, null, Modifier.size(20.dp), tint = t1)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("更新日志 (What's New · v${ReleaseNotes.CURRENT_VERSION})", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "查看 v${ReleaseNotes.CURRENT_VERSION} 旗舰演进版新特性与历史变更（离线可读）",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(enabled = !checkingUpdate) {
                                checkingUpdate = true
                                updateStatus = null
                                scope.launch {
                                    try {
                                        when (val res = AppUpdate.checkLatest(currentVersion = cn.adgry.maling.BuildConfig.VERSION_NAME, config = updateConfig)) {
                                            is AppUpdate.CheckResult.UpToDate -> {
                                                val msg = "当前已是最新版本 (v${cn.adgry.maling.BuildConfig.VERSION_NAME})"
                                                updateStatus = msg
                                                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                            is AppUpdate.CheckResult.Available -> {
                                                updateStatus = "发现新版本 ${res.info.tagName}"
                                                pendingInstallApk = null
                                                downloadError = null
                                                downloadState = null
                                                showSourcePicker = false
                                                availableRelease = res.info
                                            }
                                            is AppUpdate.CheckResult.Error -> {
                                                updateStatus = res.message
                                                android.widget.Toast.makeText(context, res.message, android.widget.Toast.LENGTH_LONG).show()
                                            }
                                        }
                                    } finally {
                                        checkingUpdate = false
                                    }
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(38.dp).background(c1, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            if (checkingUpdate) {
                                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = t1)
                            } else {
                                Icon(Icons.Filled.SystemUpdate, null, Modifier.size(20.dp), tint = t1)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("检查更新", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = when {
                                    checkingUpdate -> "正在检查 GitHub Releases…"
                                    updateStatus != null -> updateStatus!!
                                    else -> "当前版本 v${cn.adgry.maling.BuildConfig.VERSION_NAME} · 点击检查更新"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showNetworkSettings = true }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(Modifier.size(38.dp).background(c1, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            Icon(Icons.Filled.Public, null, Modifier.size(20.dp), tint = t1)
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("更新线路与代理设置", style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = networkSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Text("资源与支持", Modifier.fillMaxWidth().padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            val c2 = MaterialTheme.colorScheme.tertiaryContainer
            val t2 = MaterialTheme.colorScheme.onTertiaryContainer
            ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                Column {
                    Row(Modifier.fillMaxWidth().clickable { openUri(AppConfig.REPO_URL) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(GitHubIcon, null, Modifier.size(22.dp), tint = t2) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("GitHub 仓库", style = MaterialTheme.typography.bodyLarge)
                            Text(AppConfig.REPO_URL.removePrefix("https://"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable { openUri(AppConfig.DOCS_URL) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.MenuBook, null, Modifier.size(20.dp), tint = t2) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("使用文档", style = MaterialTheme.typography.bodyLarge)
                            Text(AppConfig.DOCS_URL.removePrefix("https://"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable { openUri(AppConfig.ISSUES_URL) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.BugReport, null, Modifier.size(20.dp), tint = t2) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("问题反馈", style = MaterialTheme.typography.bodyLarge)
                            Text(AppConfig.ISSUES_URL.removePrefix("https://"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable { showPluginDoc = true }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.Extension, null, Modifier.size(20.dp), tint = t2) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("插件与技能开发文档", style = MaterialTheme.typography.bodyLarge)
                            Text("点击查看（应用内展示）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Row(Modifier.fillMaxWidth().clickable { showPrivacyDoc = true }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(38.dp).background(c2, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) { Icon(Icons.Filled.PrivacyTip, null, Modifier.size(20.dp), tint = t2) }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text("隐私政策", style = MaterialTheme.typography.bodyLarge)
                            Text("点击查看（应用内展示）", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            val exportLauncher = rememberLauncherForActivityResult(
                androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/zip"),
            ) { uri ->
                if (uri != null) scope.launch {
                    val r = withContext(Dispatchers.IO) {
                        runCatching {
                            val os = context.contentResolver.openOutputStream(uri) ?: error("无法写入所选位置")
                            os.use { cn.adgry.maling.util.DebugLog.exportZip(context, it) }
                        }
                    }
                    android.widget.Toast.makeText(
                        context,
                        if (r.isSuccess) "调试日志已导出" else "导出失败：" + (r.exceptionOrNull()?.message ?: "未知错误"),
                        android.widget.Toast.LENGTH_LONG,
                    ).show()
                }
            }
            // Wave 12：一键复制脱敏诊断信息（仅含系统 API / 版本 / 数量统计，绝不含密钥、URL 或本地路径）
            val localViewAbout = LocalView.current
            var diagBusy by remember { mutableStateOf(false) }
            OutlinedButton(
                enabled = !diagBusy,
                onClick = {
                    if (diagBusy) return@OutlinedButton
                    diagBusy = true
                    scope.launch {
                        try {
                            val diag = withContext(Dispatchers.IO) {
                                val sessionCount = runCatching { vm.sessionRepo.list().size }.getOrDefault(0)
                                val memoryCount = runCatching { cn.adgry.maling.data.MemoryRepo(context).list().size }.getOrDefault(0)
                                val skillCount = runCatching { cn.adgry.maling.data.SkillRepo(context).list().size }.getOrDefault(0)
                                val activeProviders = settings.providers.count { it.enabled }
                                val totalProviders = settings.providers.size
                                val abi = android.os.Build.SUPPORTED_ABIS?.firstOrNull() ?: "unknown"
                                buildString {
                                    appendLine("${AppConfig.APP_NAME} 脱敏诊断信息")
                                    appendLine("- 应用版本: v${cn.adgry.maling.BuildConfig.VERSION_NAME} (${cn.adgry.maling.BuildConfig.VERSION_CODE})")
                                    appendLine("- 系统环境: Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}, $abi)")
                                    appendLine("- 提供商: 已启用 $activeProviders / 总计 $totalProviders · 备用线路 ${settings.fallbackRoutes.size}")
                                    appendLine("- 数据规模: 会话 $sessionCount · 长期记忆 $memoryCount · 技能 $skillCount · 启用工具 ${settings.enabledTools.size}")
                                    appendLine("- 网络代理: ${if (settings.globalProxyUrl.isNotBlank()) "已启用（地址已隐藏）" else "未启用"}")
                                    append("- 主题外观: ${settings.theme.colorMode}${if (settings.theme.amoled) " / AMOLED" else ""} · 缩放 ${settings.theme.uiScale}x")
                                }
                            }
                            val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                            cm?.setPrimaryClip(android.content.ClipData.newPlainText("maling_diag", diag))
                            Haptics.tick(localViewAbout)
                            vm.toast.value = "已复制脱敏诊断信息"
                        } finally {
                            diagBusy = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                shape = MaterialTheme.shapes.medium,
            ) {
                Icon(Icons.Filled.ContentCopy, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(if (diagBusy) "生成诊断信息…" else "复制脱敏诊断信息", style = MaterialTheme.typography.labelLarge)
            }
            // 导出命名：maling_log_设备型号_时间.zip（型号取 Build 去空格，时间 yyyyMMdd-HHmmss）
            OutlinedButton(onClick = {
                val model = android.os.Build.MODEL?.replace(Regex("[\\s/]+"), "-")?.take(20)?.ifBlank { "device" } ?: "device"
                val ts = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())
                exportLauncher.launch("maling_log_${model}_$ts.zip")
            }, modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
                Icon(Icons.Filled.FileDownload, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("导出调试日志（zip）", style = MaterialTheme.typography.labelLarge)
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

@Composable
private fun UpdateAvailableDialog(
    release: AppUpdate.ReleaseInfo,
    downloading: Boolean,
    downloadState: AppUpdate.DownloadProgress?,
    downloadError: String?,
    hasDownloadedApk: Boolean,
    networkSummary: String,
    onDownloadAndInstall: () -> Unit,
    onOpenSourcePicker: () -> Unit,
    onOpenNetworkSettings: () -> Unit,
    onOpenBrowser: () -> Unit,
    onDismiss: () -> Unit,
) {
    val hasApk = !release.apkUrl.isNullOrBlank()
    AlertDialog(
        onDismissRequest = { if (!downloading) onDismiss() },
        title = {
            Text(
                text = "发现新版本 ${release.tagName}",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = LocalEditorialFontFamily.current,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "当前版本：v${cn.adgry.maling.BuildConfig.VERSION_NAME}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (release.apkSizeBytes > 0L) {
                    Text(
                        "安装包大小：${formatApkSize(release.apkSizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!release.apkName.isNullOrBlank()) {
                    Text(
                        "安装包：${release.apkName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (hasApk) {
                    Text(
                        "下载策略：$networkSummary",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = if (downloading) 96.dp else 180.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = release.notes.ifBlank { "暂无更新说明。" },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (!hasApk) {
                    Text(
                        "当前 Release 未附带直接安装包，请使用浏览器前往 Release 页面查看。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (downloading) {
                    Spacer(Modifier.height(4.dp))
                    val progress = downloadState
                    val isPreparingOrProbing = progress == null ||
                        progress.phase.contains("测速") ||
                        progress.phase.contains("准备")
                    if (isPreparingOrProbing || progress.totalBytes <= 0L) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else {
                        LinearProgressIndicator(
                            progress = { progress.percent.coerceIn(0, 100) / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Text(
                        text = formatDownloadStatusLine(progress),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = LocalCodeFontFamily.current,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (!isPreparingOrProbing && progress.sourceLabel.isNotBlank()) {
                        val threadLabel = if (progress.concurrency > 1) "${progress.concurrency} 线程并发" else "单线程"
                        Text(
                            text = "线路：${progress.sourceLabel}（$threadLabel）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                if (!downloadError.isNullOrBlank()) {
                    Text(
                        downloadError,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (hasApk) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = onOpenSourcePicker,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("切换线路", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        OutlinedButton(
                            onClick = onOpenNetworkSettings,
                            modifier = Modifier.weight(1f),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp),
                        ) {
                            Text("代理设置", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenBrowser,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("浏览器打开 Release")
                    }
                }
            }
        },
        confirmButton = {
            if (hasApk) {
                Button(
                    onClick = onDownloadAndInstall,
                    enabled = !downloading,
                ) {
                    Text(
                        when {
                            downloading -> "下载中…"
                            hasDownloadedApk -> "继续安装"
                            !downloadError.isNullOrBlank() -> "继续下载"
                            else -> "下载并安装"
                        },
                    )
                }
            } else {
                Button(onClick = onOpenBrowser) {
                    Text("浏览器打开 Release")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(if (downloading) "取消" else "稍后再说")
            }
        },
    )
}

@Composable
private fun UpdateSourcePickerDialog(
    currentMode: String,
    customMirrorUrl: String,
    probeStats: List<SourceProbeStat> = emptyList(),
    onSelect: (AppUpdate.SourceOption) -> Unit,
    onDismiss: () -> Unit,
) {
    val options = remember(customMirrorUrl) { AppUpdate.availableSourceOptions(customMirrorUrl) }
    val activeMode = normalizeSourceMode(currentMode, options)
    val fastestProbe = remember(probeStats) {
        probeStats.filter { it.ok }.minByOrNull { it.ttfbMs.coerceAtLeast(0L) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "切换下载线路",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = LocalEditorialFontFamily.current,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    "切换后将保留已完成的断点分片，立即改用所选线路继续下载。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
                options.forEach { option ->
                    val selected = activeMode == option.modeKey
                    val matchedStat = remember(probeStats, option.modeKey, option.label) {
                        val keyNorm = option.modeKey.trimEnd('/')
                        probeStats.firstOrNull { stat ->
                            stat.sourceId.trimEnd('/').equals(keyNorm, ignoreCase = true) ||
                                stat.label.equals(option.label, ignoreCase = true)
                        }
                    }
                    val badgeText = when {
                        option.modeKey == "auto" && fastestProbe != null ->
                            "最快 ${fastestProbe.ttfbMs} ms"
                        matchedStat != null && matchedStat.ok ->
                            if (matchedStat.bytesPerSec > 0L) {
                                "${matchedStat.ttfbMs} ms · ${formatTransferSpeed(matchedStat.bytesPerSec)}"
                            } else {
                                "${matchedStat.ttfbMs} ms"
                            }
                        matchedStat != null && !matchedStat.ok -> "超时/不可用"
                        else -> null
                    }
                    val badgeOk = (option.modeKey == "auto" && fastestProbe != null) || (matchedStat?.ok == true)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onSelect(option) },
                            )
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = selected,
                            onClick = null,
                        )
                        Spacer(Modifier.width(8.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (badgeText != null) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontFamily = LocalCodeFontFamily.current,
                                        fontSize = 11.sp,
                                    ),
                                    color = if (badgeOk) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
                                    } else {
                                        MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun UpdateNetworkSettingsDialog(
    initialProxyUrl: String,
    initialMirrorUrl: String,
    initialSourceMode: String,
    onSave: (proxyUrl: String, mirrorUrl: String, sourceMode: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var proxyInput by remember(initialProxyUrl) { mutableStateOf(initialProxyUrl) }
    var mirrorInput by remember(initialMirrorUrl) { mutableStateOf(initialMirrorUrl) }
    val initialCustomNorm = remember(initialMirrorUrl) { AppUpdate.validateMirrorPrefix(initialMirrorUrl).getOrNull() }
    val initialOptions = remember(initialMirrorUrl) { AppUpdate.availableSourceOptions(initialMirrorUrl) }
    val initialNormalizedMode = remember(initialSourceMode, initialOptions) {
        normalizeSourceMode(initialSourceMode, initialOptions)
    }
    var sourceModeInput by remember(initialSourceMode, initialMirrorUrl) {
        mutableStateOf(initialNormalizedMode)
    }
    var selectedCustomMirror by remember(initialSourceMode, initialMirrorUrl) {
        mutableStateOf(initialCustomNorm != null && initialNormalizedMode == initialCustomNorm)
    }
    var proxyError by remember { mutableStateOf<String?>(null) }
    var mirrorError by remember { mutableStateOf<String?>(null) }

    val sourceOptions = remember(mirrorInput) { AppUpdate.availableSourceOptions(mirrorInput) }
    val currentCustomNorm = remember(mirrorInput) { AppUpdate.validateMirrorPrefix(mirrorInput).getOrNull() }
    val effectiveSourceMode = if (selectedCustomMirror) {
        currentCustomNorm
    } else {
        normalizeSourceMode(sourceModeInput, sourceOptions)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "更新线路与代理设置",
                style = MaterialTheme.typography.titleLarge.copy(
                    fontFamily = LocalEditorialFontFamily.current,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Normal,
                ),
            )
        },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("下载线路", style = MaterialTheme.typography.labelLarge)
                    androidx.compose.foundation.layout.FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        sourceOptions.forEach { option ->
                            ClaudeFilterChip(
                                selected = effectiveSourceMode == option.modeKey,
                                onClick = {
                                    selectedCustomMirror = currentCustomNorm != null && option.modeKey == currentCustomNorm
                                    sourceModeInput = option.modeKey
                                },
                                label = option.label,
                            )
                        }
                    }
                    Text(
                        text = when {
                            effectiveSourceMode == null -> "自定义镜像格式有效后将自动保持选中，若清空留空则保存为自动竞速。"
                            effectiveSourceMode == "auto" -> "自动竞速将在下载前并发测速并优先选择最快线路，低速时自动熔断切换。"
                            else -> "已固定优先使用所选线路（同时影响弹窗快速重试与断点续传）。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                OutlinedTextField(
                    value = proxyInput,
                    onValueChange = {
                        proxyInput = it
                        proxyError = null
                    },
                    label = { Text("应用内代理（可选）") },
                    placeholder = { Text("http://127.0.0.1:7890 或 socks5://127.0.0.1:7891") },
                    singleLine = true,
                    isError = proxyError != null,
                    supportingText = {
                        Text(
                            proxyError ?: "支持 http://host:port 或 socks5://host:port；华为鸿蒙 7.0 卓易通容器无法自动走系统 VPN/代理时可在此填写。",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = mirrorInput,
                    onValueChange = {
                        mirrorInput = it
                        mirrorError = null
                    },
                    label = { Text("自定义镜像前缀（可选）") },
                    placeholder = { Text("https://gh-proxy.com/") },
                    singleLine = true,
                    isError = mirrorError != null,
                    supportingText = {
                        Text(
                            mirrorError ?: "可选 HTTPS 镜像前缀，如 https://gh-proxy.com/，留空则仅使用内置加速源。",
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val proxyRes = AppUpdate.validateProxyUrl(proxyInput)
                    val mirrorRes = AppUpdate.validateMirrorPrefix(mirrorInput)
                    proxyError = proxyRes.exceptionOrNull()?.message
                    mirrorError = mirrorRes.exceptionOrNull()?.message
                    if (proxyRes.isFailure || mirrorRes.isFailure) return@Button
                    val cleanProxy = proxyInput.trim()
                    val cleanMirror = mirrorRes.getOrNull().orEmpty()
                    val finalOptions = AppUpdate.availableSourceOptions(cleanMirror)
                    val rawMode = if (selectedCustomMirror) cleanMirror else sourceModeInput
                    val cleanMode = normalizeSourceMode(rawMode, finalOptions)
                    onSave(cleanProxy, cleanMirror, cleanMode)
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

private fun normalizeSourceMode(rawMode: String, options: List<AppUpdate.SourceOption>): String {
    val trimmed = rawMode.trim()
    if (trimmed.isEmpty() || trimmed.equals("auto", ignoreCase = true)) return "auto"
    if (trimmed.equals("direct", ignoreCase = true)) return "direct"
    val normalizedMirror = AppUpdate.validateMirrorPrefix(trimmed).getOrNull()
    if (normalizedMirror != null && options.any { it.modeKey == normalizedMirror }) {
        return normalizedMirror
    }
    return options.firstOrNull { it.modeKey == trimmed }?.modeKey ?: "auto"
}

private fun formatUpdateNetworkSummary(settings: AppSettings): String {
    val options = AppUpdate.availableSourceOptions(settings.updateMirrorUrl)
    val mode = normalizeSourceMode(settings.updateSourceMode, options)
    val sourceLabel = when (mode) {
        "auto" -> "自动竞速"
        "direct" -> "GitHub 直连"
        else -> options.firstOrNull { it.modeKey == mode }?.label ?: "自动竞速"
    }
    val proxyLabel = if (settings.updateProxyUrl.isNotBlank()) "代理已启用" else "未设代理"
    val hasCustomMirror = AppUpdate.validateMirrorPrefix(settings.updateMirrorUrl).getOrNull() != null
    return if (hasCustomMirror && !sourceLabel.startsWith("自定义镜像")) {
        "$sourceLabel · 自定义镜像 · $proxyLabel"
    } else {
        "$sourceLabel · $proxyLabel"
    }
}

private fun formatApkSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun formatTransferSpeed(bytesPerSec: Long): String {
    val safe = bytesPerSec.coerceAtLeast(0L)
    return when {
        safe >= 1024L * 1024L -> String.format(java.util.Locale.US, "%.1f MB/s", safe / (1024.0 * 1024.0))
        safe >= 1024L -> String.format(java.util.Locale.US, "%.1f KB/s", safe / 1024.0)
        else -> "$safe B/s"
    }
}

private fun formatEtaSeconds(etaSeconds: Long): String {
    if (etaSeconds <= 0L) return ""
    val mins = etaSeconds / 60L
    val secs = etaSeconds % 60L
    return if (mins > 0L) "剩余约 ${mins}分${secs}秒" else "剩余约 ${secs}s"
}

private fun formatDownloadStatusLine(progress: AppUpdate.DownloadProgress?): String {
    if (progress == null) return "正在准备下载…"
    if (progress.phase.contains("测速") || progress.phase.contains("准备")) {
        return progress.phase
    }
    if (progress.phase.contains("校验") || progress.phase.contains("完成")) {
        return if (progress.totalBytes > 0L) {
            "${progress.phase} (${formatApkSize(progress.totalBytes)})"
        } else {
            progress.phase
        }
    }
    val downloaded = formatApkSize(progress.downloadedBytes.coerceAtLeast(0L))
    val speed = formatTransferSpeed(progress.speedBytesPerSec)
    val etaPart = if (progress.etaSeconds > 0L) " · ${formatEtaSeconds(progress.etaSeconds)}" else ""
    return if (progress.totalBytes > 0L) {
        val total = formatApkSize(progress.totalBytes)
        "$downloaded / $total · $speed · ${progress.percent.coerceIn(0, 100)}%$etaPart"
    } else {
        "已下载 $downloaded · $speed"
    }
}



// GitHub octicon mark（rikkahub HugeIcons.Github 同款视觉）
private val GitHubIcon: androidx.compose.ui.graphics.vector.ImageVector by lazy {
    androidx.compose.ui.graphics.vector.ImageVector.Builder(
        name = "GitHubMark", defaultWidth = 24.dp, defaultHeight = 24.dp,
        viewportWidth = 16f, viewportHeight = 16f,
    ).apply {
        path(
            fill = androidx.compose.ui.graphics.SolidColor(androidx.compose.ui.graphics.Color.Black),
            pathFillType = androidx.compose.ui.graphics.PathFillType.NonZero,
        ) {
            // octicon mark-github v16 官方路径
            moveTo(8f, 0.0f)
            curveTo(3.58f, 0.0f, 0.0f, 3.58f, 0.0f, 8.0f)
            curveTo(0.0f, 11.54f, 2.29f, 14.53f, 5.47f, 15.59f)
            curveTo(5.87f, 15.67f, 6.02f, 15.42f, 6.02f, 15.21f)
            curveTo(6.02f, 15.02f, 6.01f, 14.42f, 6.01f, 13.79f)
            curveTo(4.0f, 14.23f, 3.52f, 12.9f, 3.52f, 12.9f)
            curveTo(3.15f, 11.96f, 2.61f, 11.72f, 2.61f, 11.72f)
            curveTo(1.86f, 11.21f, 2.67f, 11.22f, 2.67f, 11.22f)
            curveTo(3.5f, 11.28f, 3.94f, 12.07f, 3.94f, 12.07f)
            curveTo(4.68f, 13.33f, 5.89f, 12.97f, 6.04f, 12.76f)
            curveTo(6.07f, 12.25f, 6.28f, 11.9f, 6.51f, 11.71f)
            curveTo(4.74f, 11.51f, 2.87f, 10.83f, 2.87f, 7.94f)
            curveTo(2.87f, 7.12f, 3.16f, 6.45f, 3.95f, 5.92f)
            curveTo(3.9f, 5.73f, 3.65f, 4.96f, 4.01f, 3.94f)
            curveTo(4.01f, 3.94f, 4.65f, 3.74f, 6.0f, 4.69f)
            curveTo(6.6f, 4.52f, 7.24f, 4.44f, 7.88f, 4.43f)
            curveTo(8.52f, 4.44f, 9.16f, 4.52f, 9.76f, 4.69f)
            curveTo(11.11f, 3.74f, 11.75f, 3.94f, 11.75f, 3.94f)
            curveTo(12.11f, 4.96f, 11.86f, 5.73f, 11.81f, 5.92f)
            curveTo(12.6f, 6.45f, 12.89f, 7.12f, 12.89f, 7.94f)
            curveTo(12.89f, 10.84f, 11.02f, 11.51f, 9.24f, 11.7f)
            curveTo(9.53f, 11.95f, 9.79f, 12.45f, 9.79f, 13.22f)
            curveTo(9.79f, 14.31f, 9.78f, 15.19f, 9.78f, 15.47f)
            curveTo(9.78f, 15.68f, 9.93f, 15.93f, 10.33f, 15.85f)
            curveTo(13.51f, 14.53f, 15.8f, 11.54f, 15.8f, 8.0f)
            curveTo(15.8f, 3.58f, 12.42f, 0.0f, 8.0f, 0.0f)
            close()
        }
    }.build()
}

// ============ 系统提示词页：自定义注入（txt/md/json 导入）+ 安全边界开关 ============
@Composable
private fun PromptPage(vm: AppViewModel, settings: AppSettings, modifier: Modifier) {
    var text by remember(settings.customSystemPrompt) { mutableStateOf(settings.customSystemPrompt) }
    var showDefault by remember { mutableStateOf(false) }
    val promptCtx = LocalContext.current
    val promptScope = rememberCoroutineScope()

    // 文件导入（后台 IO 读取）：txt/md 原文；json 提取 system_prompt 等字段
    val promptPicker = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri: android.net.Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        promptScope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val raw = promptCtx.contentResolver.openInputStream(uri)?.use { it.bufferedReader().readText() }
                        ?: error("无法读取所选文件")
                    val parsed = parsePromptFile(uri, raw)
                        ?: throw IllegalStateException("JSON 未找到 system_prompt / system / prompt / instructions / content 字段")
                    parsed.trim()
                }
            }
            res.fold(
                onSuccess = { clean ->
                    text = clean
                    vm.saveSettings { it.copy(customSystemPrompt = clean) }
                    vm.toast.value = "已导入并保存（${clean.length} 字）"
                },
                onFailure = { vm.toast.value = "导入失败：${it.message?.take(60)}" },
            )
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)
    ) {
        Text("系统提示词", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "优先级：会话角色卡设定 > 全局自定义 > 内置默认。安全边界（若开启）始终附加在最末尾。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(12.dp))

        ListItem(
            headlineContent = { Text("工具调用安全边界") },
            supportingContent = { Text("在系统提示词末尾附加高危约束：禁破坏性命令、禁隐私外传、高影响操作先确认。建议保持开启") },
            trailingContent = {
                Switch(checked = settings.safetyBoundary, onCheckedChange = { on ->
                    vm.saveSettings { it.copy(safetyBoundary = on) }
                })
            },
        )
        Spacer(Modifier.height(12.dp))

        Text("自定义提示词", style = MaterialTheme.typography.titleSmall)
        Text(
            "留空使用${if (settings.jianshangMode) "内置破甲" else "内置默认"}提示词。支持导入 .txt / .md / .json 文件",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp),
            label = { Text(if (text.isBlank()) (if (settings.jianshangMode) "（当前：内置破甲）" else "（当前：内置默认）") else "自定义系统提示词") },
            placeholder = { Text("粘贴或从文件导入提示词内容…") },
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = {
                vm.saveSettings { it.copy(customSystemPrompt = text.trim()) }
                vm.toast.value = if (text.isBlank()) "已保存：恢复使用内置默认" else "系统提示词已保存（${text.trim().length} 字）"
            }) { Text("保存") }
            OutlinedButton(onClick = { promptPicker.launch("*/*") }) { Text("导入文件") }
            TextButton(onClick = {
                text = ""
                vm.saveSettings { it.copy(customSystemPrompt = "") }
                vm.toast.value = "已恢复内置默认"
            }) { Text("恢复默认") }
        }

        Spacer(Modifier.height(16.dp))
        TextButton(onClick = { showDefault = !showDefault }) {
            Text(if (showDefault) "收起内置默认提示词" else if (settings.jianshangMode) "查看内置破甲提示词" else "查看内置默认提示词")
        }
        if (showDefault) {
            ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                Text(
                    cn.adgry.maling.agent.builtinSystemPrompt(settings.jianshangMode) + "\n\n" + cn.adgry.maling.agent.SAFETY_BOUNDARY,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
    }
}

/** json 取 system_prompt 等字段（含嵌套 data 兜底，兼容角色卡）；txt/md 原文返回 */
private fun parsePromptFile(uri: android.net.Uri, raw: String): String? {
    val trimmed = raw.trim()
    val looksJson = trimmed.startsWith("{") || (uri.lastPathSegment ?: "").endsWith(".json", ignoreCase = true)
    if (!looksJson) return raw
    return runCatching {
        val obj = org.json.JSONObject(trimmed)
        val candidates = listOf(obj, obj.optJSONObject("data") ?: obj)
        candidates.firstNotNullOfOrNull { o ->
            sequenceOf("system_prompt", "systemPrompt", "system", "prompt", "instructions", "content", "description")
                .mapNotNull { k -> o.optString(k).takeIf { it.isNotBlank() } }
                .firstOrNull()
        }
    }.getOrNull()
}

