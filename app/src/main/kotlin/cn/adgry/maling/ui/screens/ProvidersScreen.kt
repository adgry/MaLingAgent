package cn.adgry.maling.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.KeyEntry
import cn.adgry.maling.data.KeyRotator
import cn.adgry.maling.data.ModelTestResult
import cn.adgry.maling.data.ProviderConfig
import cn.adgry.maling.data.ProviderPreset
import cn.adgry.maling.data.ProviderPresets
import cn.adgry.maling.data.ProviderType
import cn.adgry.maling.provider.ModelKind
import cn.adgry.maling.provider.ModelRegistry
import cn.adgry.maling.provider.ProviderGateway
import cn.adgry.maling.provider.ProviderHealthResult
import cn.adgry.maling.provider.ProviderHealthStatus
import cn.adgry.maling.ui.components.FallbackRouteSheet
import cn.adgry.maling.ui.components.ModelLogo
import cn.adgry.maling.util.ModelPricing
import cn.adgry.maling.util.ProxySupport
import cn.adgry.maling.util.describe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProvidersScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val providerHealthMap by vm.providerHealthMap.collectAsState()
    val providerHealthChecking by vm.providerHealthChecking.collectAsState()
    val checkingProviderIds by vm.checkingProviderIds.collectAsState()
    val isDarkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    var editing by remember { mutableStateOf<ProviderConfig?>(null) }
    var creating by remember { mutableStateOf(false) }
    var capsEditing by remember { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ProviderConfig?>(null) }
    var showFallbackSheet by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = "API 提供商",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    }
                },
                actions = {
                    TextButton(
                        enabled = !providerHealthChecking && settings.providers.isNotEmpty(),
                        onClick = { vm.checkAllProvidersHealth() },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        if (providerHealthChecking) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(14.dp),
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "体检中",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        } else {
                            Icon(Icons.Filled.Speed, contentDescription = "一键体检", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text(
                                text = "体检",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    TextButton(
                        onClick = { showFallbackSheet = true },
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                    ) {
                        Icon(Icons.Filled.SwapHoriz, contentDescription = "备用线路", modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(
                            text = "容灾",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (settings.fallbackRoutes.isNotEmpty()) {
                            Spacer(Modifier.width(3.dp))
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = settings.fallbackRoutes.size.toString(),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                                )
                            }
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { creating = true }) {
                Icon(Icons.Filled.Add, "添加提供商")
            }
        },
    ) { padding ->
        if (settings.providers.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text("还没有配置提供商", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "支持 OpenAI 兼容协议（GLM/DeepSeek/Kimi/OpenAI/OpenRouter）、Anthropic、Ollama。\n点击右下角 + 添加，填入 Base URL 和 API Key 后可自动识别模型。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 88.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(settings.providers, key = { it.id }) { p ->
                    val cardContentColor = if (p.isDefault) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    }
                    val cardSubtleColor = if (p.isDefault) {
                        MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (p.isDefault) MaterialTheme.colorScheme.primaryContainer
                            else MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = cardContentColor,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { editing = p },
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ModelLogo(p.name.ifBlank { "?" }, 42.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            p.name.ifBlank { "未命名" },
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (p.isDefault) {
                                            Spacer(Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(6.dp),
                                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                            ) {
                                                Text(
                                                    "默认",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = cardContentColor,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        p.baseUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cardSubtleColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val extras = buildList {
                                        add(typeName(p.type))
                                        if (p.proxyUrl.isNotBlank()) add("独立代理")
                                        if (p.customHeaders.isNotEmpty()) add("${p.customHeaders.size} 请求头")
                                    }
                                    Text(
                                        extras.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cardSubtleColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                val isSingleChecking = p.id in checkingProviderIds
                                val isCardProbing = providerHealthChecking || isSingleChecking
                                Column(horizontalAlignment = Alignment.End) {
                                    Text(
                                        "${p.enabledModels.size}/${p.models.size}",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = if (p.isDefault) cardContentColor else MaterialTheme.colorScheme.primary,
                                    )
                                    Text("模型", style = MaterialTheme.typography.labelSmall, color = cardSubtleColor)
                                    Row {
                                        IconButton(
                                            enabled = !isCardProbing,
                                            onClick = { vm.checkSingleProviderHealth(p.id) },
                                            modifier = Modifier.size(32.dp),
                                        ) {
                                            if (isSingleChecking) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(16.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                            } else {
                                                Icon(Icons.Filled.Speed, "探测连通性", Modifier.size(18.dp))
                                            }
                                        }
                                        IconButton(onClick = { vm.setDefaultProvider(p.id) }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Filled.CheckCircle, "设为默认", Modifier.size(18.dp))
                                        }
                                        IconButton(onClick = { deleting = p }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                            val health = providerHealthMap[p.id]
                            if (health != null) {
                                val isSingleChecking = p.id in checkingProviderIds
                                Spacer(Modifier.height(8.dp))
                                ProviderHealthBadgeRow(
                                    result = health,
                                    isDarkTheme = isDarkTheme,
                                    detailColor = cardSubtleColor,
                                    enabled = !providerHealthChecking && !isSingleChecking,
                                    onPing = { vm.checkSingleProviderHealth(p.id) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("删除提供商") },
            text = { Text("确定要删除「${target.name.ifBlank { target.baseUrl }}」吗？此操作无法撤销。") },
            confirmButton = {
                TextButton(onClick = {
                    vm.deleteProvider(target.id)
                    deleting = null
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("取消") }
            },
        )
    }

    if (creating) {
        var presetChosen by remember { mutableStateOf<ProviderPreset?>(null) }
        if (presetChosen == null) {
            ProviderPresetPickerDialog(
                onSelect = { presetChosen = it },
                onDismiss = { creating = false },
            )
        } else {
            val chosen = presetChosen!!
            ProviderEditDialog(
                initial = ProviderConfig(
                    id = java.util.UUID.randomUUID().toString(),
                    name = if (chosen.name == "自定义") "" else chosen.name,
                    type = chosen.type,
                    baseUrl = chosen.baseUrl,
                ),
                isNew = true,
                globalProxyUrl = settings.globalProxyUrl,
                onDismiss = { creating = false },
                onSave = { vm.upsertProvider(it); creating = false },
                onEditCaps = { capsEditing = it },
            )
        }
    }

    editing?.let { p ->
        ProviderEditDialog(
            initial = p,
            isNew = false,
            globalProxyUrl = settings.globalProxyUrl,
            onDismiss = { editing = null },
            onSave = { vm.upsertProvider(it); editing = null },
            onEditCaps = { capsEditing = it },
        )
    }

    capsEditing?.let { m ->
        ModelCapsDialog(model = m, vm = vm, onDismiss = { capsEditing = null })
    }

    if (showFallbackSheet) {
        FallbackRouteSheet(
            providers = settings.providers,
            fallbackRoutes = settings.fallbackRoutes,
            onSaveRoutes = { vm.updateFallbackRoutes(it) },
            onDismiss = { showFallbackSheet = false },
        )
    }
}

@Composable
private fun ProviderHealthBadgeRow(
    result: ProviderHealthResult,
    isDarkTheme: Boolean,
    detailColor: Color,
    enabled: Boolean,
    onPing: () -> Unit,
) {
    val label = when (result.status) {
        ProviderHealthStatus.OK -> "✓ ${result.latencyMs ?: 0}ms"
        ProviderHealthStatus.SLOW -> "慢 ${result.latencyMs ?: 0}ms"
        ProviderHealthStatus.AUTH_ERROR -> "密钥异常"
        ProviderHealthStatus.UNREACHABLE -> "不可达"
        ProviderHealthStatus.DISABLED -> "已停用"
    }
    val (bg, fg) = when (result.status) {
        ProviderHealthStatus.OK -> if (isDarkTheme) {
            Color(0xFF14532D) to Color(0xFF86EFAC)
        } else {
            Color(0xFFDCFCE7) to Color(0xFF166534)
        }
        ProviderHealthStatus.SLOW -> if (isDarkTheme) {
            Color(0xFF78350F) to Color(0xFFFDE68A)
        } else {
            Color(0xFFFEF3C7) to Color(0xFF92400E)
        }
        ProviderHealthStatus.AUTH_ERROR, ProviderHealthStatus.UNREACHABLE ->
            MaterialTheme.colorScheme.errorContainer to MaterialTheme.colorScheme.onErrorContainer
        ProviderHealthStatus.DISABLED ->
            MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    }
    val showInlineDetail = (result.status == ProviderHealthStatus.AUTH_ERROR ||
        result.status == ProviderHealthStatus.UNREACHABLE) && result.detail.isNotBlank()

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = bg,
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(enabled = enabled, onClick = onPing),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }
        if (showInlineDetail) {
            Text(
                text = result.detail,
                style = MaterialTheme.typography.labelSmall,
                color = detailColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
        }
    }
}

@Composable
private fun ProviderPresetPickerDialog(
    onSelect: (ProviderPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .heightIn(max = 640.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp)) {
                    Text("选择提供商预设", style = MaterialTheme.typography.titleLarge)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "选择一个快速开始（Base URL 已预填，只需填 Key）；或拉到底选「自定义」",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                HorizontalDivider()
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    contentPadding = PaddingValues(14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(ProviderPresets.size) { i ->
                        val preset = ProviderPresets[i]
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(preset) },
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                            ),
                            shape = RoundedCornerShape(14.dp),
                        ) {
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 14.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                ModelLogo(preset.name, 42.dp)
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    preset.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    preset.desc,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                }
            }
        }
    }
}

@Composable
private fun ProviderEditDialog(
    initial: ProviderConfig,
    isNew: Boolean,
    globalProxyUrl: String = "",
    onDismiss: () -> Unit,
    onSave: (ProviderConfig) -> Unit,
    onEditCaps: (String) -> Unit = {},
) {
    var name by remember { mutableStateOf(initial.name) }
    var type by remember { mutableStateOf(initial.type) }
    var baseUrl by remember { mutableStateOf(initial.baseUrl) }
    var apiKey by remember { mutableStateOf(initial.apiKey) }
    var keyPool by remember { mutableStateOf(initial.apiKeys) }
    var proxyUrl by remember { mutableStateOf(initial.proxyUrl) }
    var headerRows by remember {
        mutableStateOf(initial.customHeaders.entries.map { it.key to it.value })
    }
    var models by remember { mutableStateOf(initial.models) }
    var enabledModels by remember { mutableStateOf(initial.enabledModels) }
    var modelSearch by remember { mutableStateOf("") }
    var imageModel by remember { mutableStateOf(initial.imageModel) }
    var videoModel by remember { mutableStateOf(initial.videoModel) }
    var imageEndpoint by remember { mutableStateOf(initial.imageEndpoint) }
    var videoSubmitUrl by remember { mutableStateOf(initial.videoSubmitUrl) }
    var videoStatusUrl by remember { mutableStateOf(initial.videoStatusUrl) }
    var videoTaskIdPath by remember { mutableStateOf(initial.videoTaskIdPath) }
    var videoStatusPath by remember { mutableStateOf(initial.videoStatusPath) }
    var videoResultPath by remember { mutableStateOf(initial.videoResultPath) }
    var videoSuccess by remember { mutableStateOf(initial.videoSuccessValues.joinToString(",")) }
    var videoFail by remember { mutableStateOf(initial.videoFailValues.joinToString(",")) }
    var fetching by remember { mutableStateOf(false) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf<String?>(null) }
    var connTestResult by remember { mutableStateOf<String?>(null) }
    var modelTestResult by remember { mutableStateOf<Pair<String, ModelTestResult>?>(null) }
    var manualModel by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    val proxyErr = ProxySupport.validateProxyUrl(proxyUrl)

    fun buildHeadersMap(): Map<String, String> =
        headerRows.mapNotNull { (k, v) ->
            val cleanKey = k.trim()
            if (cleanKey.isEmpty()) null else cleanKey to v.trim()
        }.toMap()

    fun buildDraftConfig(cleanedUrl: String = normalizeBaseUrl(baseUrl)): ProviderConfig =
        initial.copy(
            name = name.ifBlank { hostOf(cleanedUrl) },
            type = type,
            baseUrl = cleanedUrl,
            apiKey = apiKey,
            apiKeys = keyPool.filter { it.key.isNotBlank() },
            models = models,
            enabledModels = enabledModels,
            imageModel = imageModel.trim(),
            videoModel = videoModel.trim(),
            imageEndpoint = imageEndpoint.trim(),
            videoSubmitUrl = videoSubmitUrl.trim(),
            videoStatusUrl = videoStatusUrl.trim(),
            videoTaskIdPath = videoTaskIdPath.trim().ifBlank { "id" },
            videoStatusPath = videoStatusPath.trim().ifBlank { "status" },
            videoResultPath = videoResultPath.trim().ifBlank { "video_url" },
            videoSuccessValues = videoSuccess.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { initial.videoSuccessValues },
            videoFailValues = videoFail.split(',').map { it.trim() }.filter { it.isNotEmpty() }.ifEmpty { initial.videoFailValues },
            proxyUrl = proxyUrl.trim(),
            customHeaders = buildHeadersMap(),
            enabled = true,
        )

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 14.dp, vertical = 20.dp)
                .heightIn(max = 680.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (isNew) "添加提供商" else "编辑提供商",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Filled.Close, "关闭")
                    }
                }
                HorizontalDivider()

                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = type == ProviderType.OPENAI_COMPAT,
                            onClick = { type = ProviderType.OPENAI_COMPAT; baseUrl = baseUrl.ifBlank { "https://api.openai.com/v1" } },
                            label = { Text("OpenAI 兼容") },
                        )
                        FilterChip(
                            selected = type == ProviderType.ANTHROPIC,
                            onClick = { type = ProviderType.ANTHROPIC; baseUrl = baseUrl.ifBlank { "https://api.anthropic.com" } },
                            label = { Text("Anthropic") },
                        )
                        FilterChip(
                            selected = type == ProviderType.OLLAMA,
                            onClick = { type = ProviderType.OLLAMA; baseUrl = baseUrl.ifBlank { "http://127.0.0.1:11434" } },
                            label = { Text("Ollama") },
                        )
                    }

                    Text(
                        "本地模型：LM Studio / PocketPal / Layla 选 OpenAI 兼容，填 http://127.0.0.1:1234/v1；Ollama 选 Ollama，填 http://127.0.0.1:11434；局域网主机填 http://192.168.x.x:端口",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("提供商名称") },
                        placeholder = { Text("如 GLM / DeepSeek / OpenAI") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )

                    // 接入信息卡片
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ModelLogo(name.ifBlank { "openai" }, 24.dp)
                                Spacer(Modifier.width(8.dp))
                                Text("接入信息", style = MaterialTheme.typography.titleSmall)
                            }
                            var keyVisible by remember { mutableStateOf(false) }
                            OutlinedTextField(
                                value = apiKey,
                                onValueChange = { apiKey = it },
                                label = { Text("API Key") },
                                placeholder = { Text("sk-…") },
                                maxLines = if (keyVisible) 3 else 1,
                                visualTransformation = if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                trailingIcon = {
                                    IconButton(onClick = { keyVisible = !keyVisible }) {
                                        Icon(
                                            if (keyVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                            if (keyVisible) "隐藏" else "显示",
                                            Modifier.size(18.dp),
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            OutlinedTextField(
                                value = baseUrl,
                                onValueChange = { baseUrl = it },
                                label = { Text("Base URL") },
                                placeholder = { Text("如 https://api.xxx.com/v1") },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )

                            Text(
                                "Key 轮转池（可选）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "同一供应商多个 Key 自动轮转：按限速负载均衡，429/超限自动冷却 60s 切换。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            keyPool.forEachIndexed { ki, ke ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    OutlinedTextField(
                                        value = ke.key,
                                        onValueChange = { t ->
                                            keyPool = keyPool.toMutableList().also { it[ki] = it[ki].copy(key = t) }
                                        },
                                        placeholder = { Text("Key ${ki + 1}") },
                                        singleLine = true,
                                        visualTransformation = PasswordVisualTransformation(),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    OutlinedTextField(
                                        value = if (ke.rpm > 0) ke.rpm.toString() else "",
                                        onValueChange = { t ->
                                            keyPool = keyPool.toMutableList().also { it[ki] = it[ki].copy(rpm = t.filter(Char::isDigit).toIntOrNull() ?: 0) }
                                        },
                                        placeholder = { Text("限速/分") },
                                        singleLine = true,
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.width(86.dp),
                                    )
                                    IconButton(onClick = { keyPool = keyPool.toMutableList().also { it.removeAt(ki) } }) {
                                        Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp))
                                    }
                                }
                            }
                            TextButton(onClick = { keyPool = keyPool + KeyEntry("") }) {
                                Icon(Icons.Filled.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("添加 Key")
                            }

                            if (keyPool.isNotEmpty()) {
                                val snap = KeyRotator.snapshot(initial.copy(apiKeys = keyPool))
                                snap.forEach { (ke, st) ->
                                    if (ke.key.isNotBlank()) {
                                        Text(
                                            "· ${ke.key.take(10)}… : $st",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.tertiary,
                                        )
                                    }
                                }
                                var concTesting by remember { mutableStateOf(false) }
                                var concResult by remember { mutableStateOf<String?>(null) }
                                OutlinedButton(
                                    onClick = {
                                        concTesting = true; concResult = null
                                        val cfg = buildDraftConfig()
                                        scope.launch {
                                            val t0 = System.currentTimeMillis()
                                            val results = (1..5).map {
                                                async(Dispatchers.IO) {
                                                    val key = KeyRotator.acquire(cfg)
                                                    val r = runCatching {
                                                        ProviderGateway.testModel(cfg, cfg.enabledModels.firstOrNull() ?: "gpt-3.5-turbo", globalProxyUrl)
                                                    }.getOrElse { ModelTestResult(error = it.describe()) }
                                                    "${key.take(8)}… ${if (r.error == null) "✓" else "✗"}${r.latencyMs}ms"
                                                }
                                            }.awaitAll()
                                            concResult = "并发 5 路 ${System.currentTimeMillis() - t0}ms 总耗时\n" +
                                                results.joinToString("\n") { "· $it" } +
                                                "\n当前池状态：\n" +
                                                KeyRotator.snapshot(cfg).joinToString("\n") { (ke, st) -> "· ${ke.key.take(8)}…: $st" }
                                            concTesting = false
                                        }
                                    },
                                    enabled = !concTesting && proxyErr == null,
                                ) {
                                    if (concTesting) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    else Icon(Icons.Filled.Speed, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("并发测试（5 路轮转）", style = MaterialTheme.typography.labelMedium)
                                }
                                concResult?.let {
                                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                        Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
                                    }
                                }
                            }

                            // 连接测试：走协议感知的 ProviderGateway.testConnection（兼容 OpenAI / Anthropic / Ollama + 代理 + 自定义请求头）
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                OutlinedButton(
                                    onClick = {
                                        testing = "__conn__"
                                        connTestResult = null
                                        val cleaned = normalizeBaseUrl(baseUrl)
                                        baseUrl = cleaned
                                        val cfg = buildDraftConfig(cleaned)
                                        scope.launch {
                                            connTestResult = ProviderGateway.testConnection(cfg, globalProxyUrl).fold(
                                                onSuccess = { detail -> "✓ $detail" },
                                                onFailure = { err -> "✗ ${err.describe().take(80)}" },
                                            )
                                            testing = null
                                        }
                                    },
                                    enabled = baseUrl.isNotBlank() && testing == null && proxyErr == null,
                                ) { Text(if (testing == "__conn__") "测试中…" else "测试连接") }
                                Spacer(Modifier.width(8.dp))
                                connTestResult?.let {
                                    Text(
                                        it,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (it.startsWith("✓")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    // S5: 独立代理与自定义请求头（可选）
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("代理与自定义请求头（可选）", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "留空则自动沿用「设置 → 全局代理」。支持 http://host:port 或 socks5://host:port。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = proxyUrl,
                                onValueChange = { proxyUrl = it },
                                label = { Text("独立代理 URL") },
                                placeholder = { Text("如 http://127.0.0.1:7890 或 socks5://127.0.0.1:1080") },
                                singleLine = true,
                                isError = proxyErr != null,
                                supportingText = proxyErr?.let { err -> { Text(err) } },
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                "自定义 HTTP 请求头（如 OpenRouter HTTP-Referer / 网关鉴权头）",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            headerRows.forEachIndexed { hi, (hk, hv) ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                    OutlinedTextField(
                                        value = hk,
                                        onValueChange = { t ->
                                            headerRows = headerRows.toMutableList().also { it[hi] = t to hv }
                                        },
                                        placeholder = { Text("Header 名") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodySmall,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(0.45f),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    OutlinedTextField(
                                        value = hv,
                                        onValueChange = { t ->
                                            headerRows = headerRows.toMutableList().also { it[hi] = hk to t }
                                        },
                                        placeholder = { Text("Header 值") },
                                        singleLine = true,
                                        textStyle = MaterialTheme.typography.bodySmall,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(0.55f),
                                    )
                                    IconButton(
                                        onClick = { headerRows = headerRows.toMutableList().also { it.removeAt(hi) } },
                                        modifier = Modifier.size(32.dp),
                                    ) {
                                        Icon(Icons.Filled.Delete, "删除请求头", Modifier.size(16.dp))
                                    }
                                }
                            }
                            TextButton(onClick = { headerRows = headerRows + ("" to "") }) {
                                Icon(Icons.Filled.Add, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("添加请求头")
                            }
                        }
                    }

                    // 模型识别与管理
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            onClick = {
                                fetching = true; fetchError = null
                                scope.launch {
                                    try {
                                        val cleaned = normalizeBaseUrl(baseUrl)
                                        baseUrl = cleaned
                                        val list = ProviderGateway.listModels(buildDraftConfig(cleaned), globalProxyUrl)
                                        if (list.isEmpty()) {
                                            fetchError = "接口返回空列表，可手动添加模型"
                                        } else {
                                            models = list
                                            enabledModels = list
                                        }
                                    } catch (e: Exception) {
                                        fetchError = "识别失败: ${e.describe().take(200)} —— 可手动在下方添加"
                                    }
                                    fetching = false
                                }
                            },
                            enabled = !fetching && baseUrl.isNotBlank() && proxyErr == null,
                        ) {
                            if (fetching) CircularProgressIndicator(Modifier.size(16.dp).padding(end = 6.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Filled.Refresh, null, Modifier.padding(end = 6.dp))
                            Text("自动识别模型")
                        }
                        if (models.isNotEmpty()) {
                            TextButton(onClick = { enabledModels = models }) { Text("全选") }
                            TextButton(onClick = { enabledModels = emptyList() }) { Text("全不选") }
                        }
                    }
                    fetchError?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }

                    Text(
                        "模型（勾选启用，可手动添加）—— 共 ${models.size} 个，已启用 ${enabledModels.size} 个",
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = manualModel,
                            onValueChange = { manualModel = it },
                            placeholder = { Text("手动输入模型名，点 + 添加") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                        )
                        IconButton(onClick = {
                            val m = manualModel.trim()
                            if (m.isNotBlank() && models.none { it.equals(m, ignoreCase = true) }) {
                                models = models + m
                                enabledModels = enabledModels + m
                            }
                            manualModel = ""
                        }) { Icon(Icons.Filled.Add, "添加") }
                    }

                    if (models.size > 6) {
                        OutlinedTextField(
                            value = modelSearch,
                            onValueChange = { modelSearch = it },
                            placeholder = { Text("筛选模型…") },
                            leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                        )
                    }

                    val filteredModels = remember(models, modelSearch) {
                        val q = modelSearch.trim()
                        if (q.isEmpty()) models else models.filter { it.contains(q, ignoreCase = true) }
                    }
                    if (models.isEmpty()) {
                        Text(
                            "尚未识别到模型 —— 点上方「自动识别模型」拉取，或手动输入添加",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        val visibleModels = filteredModels.take(60)
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            visibleModels.forEach { m ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Checkbox(
                                        checked = enabledModels.contains(m),
                                        onCheckedChange = { on ->
                                            enabledModels = if (on) enabledModels + m else enabledModels - m
                                        },
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(m, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        val meta = ModelRegistry.lookup(m)
                                        val tags = buildList {
                                            when (meta.kind) {
                                                ModelKind.IMAGE -> add("生图")
                                                ModelKind.VIDEO -> add("视频")
                                                ModelKind.OTHER -> add("非对话")
                                                else -> meta.tools?.let { add(if (it) "工具" else "无工具") }
                                            }
                                            if (meta.vision) add("视觉")
                                            if (meta.reasoning) add("推理")
                                            meta.contextLength?.let { add("${it / 1000}k上下文") }
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            if (tags.isNotEmpty()) {
                                                Text(
                                                    tags.joinToString(" · "),
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    modifier = Modifier.weight(1f, fill = false),
                                                )
                                            }
                                            TextButton(
                                                onClick = { onEditCaps(m) },
                                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp),
                                            ) {
                                                Icon(Icons.Filled.Settings, "能力设置", Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                                                Spacer(Modifier.width(3.dp))
                                                Text("能力", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                            }
                                        }
                                    }
                                    IconButton(
                                        onClick = {
                                            testing = m
                                            val cfg = buildDraftConfig()
                                            scope.launch {
                                                val r = runCatching { ProviderGateway.testModel(cfg, m, globalProxyUrl) }
                                                    .getOrElse { ModelTestResult(error = it.describe()) }
                                                modelTestResult = m to r
                                                testing = null
                                            }
                                        },
                                        enabled = testing == null && proxyErr == null,
                                    ) {
                                        if (testing == m) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                                        else Icon(Icons.Filled.Speed, "测试", Modifier.size(18.dp))
                                    }
                                    IconButton(onClick = {
                                        models = models - m
                                        enabledModels = enabledModels - m
                                    }) { Icon(Icons.Filled.Close, "移除", Modifier.size(16.dp)) }
                                }
                            }
                            if (filteredModels.size > visibleModels.size) {
                                Text(
                                    "仅显示前 ${visibleModels.size} / ${filteredModels.size} 个模型，请使用上方搜索框缩小范围",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            }
                        }
                    }

                    modelTestResult?.let { (m, r) ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                            Column(Modifier.padding(10.dp)) {
                                Text(m, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    buildString {
                                        append(if (r.latencyMs >= 0) "延迟 ${r.latencyMs}ms " else "未连通 ")
                                        append(if (r.streamOk) "· 流式✓ " else "· 流式✗ ")
                                        append(if (r.toolsOk) "· 工具✓" else "· 工具✗")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                r.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, maxLines = 2) }
                            }
                        }
                    }

                    // 媒体模型：生图与视频
                    Card(
                        Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("媒体模型（生图与视频）", style = MaterialTheme.typography.titleSmall)
                            Text(
                                "生图默认请求 Base URL 加 /images/generations（OpenAI 兼容）；视频按「提交、轮询、下载」流程，查询地址可用 {{task_id}} 占位。留空表示不启用。",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            MediaField("生图模型 ID", imageModel, { imageModel = it }, "如 gpt-image-1 / cogview-4")
                            MediaField("图片接口地址（可选）", imageEndpoint, { imageEndpoint = it }, "留空则用 Base URL/images/generations")
                            MediaField("视频模型 ID", videoModel, { videoModel = it }, "如 cogvideox-3")
                            MediaField("视频提交地址", videoSubmitUrl, { videoSubmitUrl = it }, "POST，完整 URL")
                            MediaField("视频查询地址", videoStatusUrl, { videoStatusUrl = it }, "GET，含 {{task_id}}")
                            MediaField("任务 ID 路径", videoTaskIdPath, { videoTaskIdPath = it }, "默认 id，嵌套用 data.id")
                            MediaField("状态字段路径", videoStatusPath, { videoStatusPath = it }, "默认 status")
                            MediaField("视频地址路径", videoResultPath, { videoResultPath = it }, "默认 video_url，数组用下标如 data.0.url")
                            MediaField("成功状态值（逗号分隔）", videoSuccess, { videoSuccess = it }, "succeeded,success,completed")
                            MediaField("失败状态值（逗号分隔）", videoFail, { videoFail = it }, "failed,error,cancelled")
                        }
                    }
                }

                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = proxyErr == null,
                        onClick = { onSave(buildDraftConfig()) },
                    ) { Text("保存") }
                }
            }
        }
    }
}

@Composable
private fun MediaField(label: String, value: String, onChange: (String) -> Unit, hint: String) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        placeholder = { Text(hint, style = MaterialTheme.typography.bodySmall) },
        singleLine = true,
        textStyle = MaterialTheme.typography.bodySmall,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun typeName(t: ProviderType): String = when (t) {
    ProviderType.OPENAI_COMPAT -> "OpenAI 兼容"
    ProviderType.ANTHROPIC -> "Anthropic"
    ProviderType.OLLAMA -> "Ollama"
}

/** URL 清洗：补协议、去尾斜杠、去掉误粘贴的端点后缀 */
private fun normalizeBaseUrl(raw: String): String {
    var u = raw.trim()
    if (u.isBlank()) return u
    if (!u.startsWith("http://") && !u.startsWith("https://")) u = "https://$u"
    u = u.trimEnd('/')
    u = u.removeSuffix("/chat/completions").removeSuffix("/messages").removeSuffix("/models")
    return u
}

/** 从 URL 提取可读的提供商名 */
private fun hostOf(url: String): String = runCatching {
    java.net.URI(url).host?.removePrefix("www.")?.replaceFirstChar { it.uppercase() } ?: url
}.getOrDefault(url.ifBlank { "提供商" })

// ============ 模型能力与自定义单价编辑（Wave 15：大小写不敏感查找 + 推理/思考 + 上下文快捷档 + 自定义 $/1M 单价） ============
private fun parseOptionalNonNegPrice(raw: String): Pair<Double?, Boolean> {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null to true
    val parsed = trimmed.toDoubleOrNull()
    return if (parsed != null && parsed.isFinite() && parsed >= 0.0) {
        parsed to true
    } else {
        null to false
    }
}

private fun sanitizePriceInput(raw: String): String {
    var dotSeen = false
    val sb = StringBuilder(raw.length)
    for (ch in raw) {
        when {
            ch.isDigit() -> sb.append(ch)
            ch == '.' && !dotSeen -> {
                dotSeen = true
                sb.append(ch)
            }
        }
        if (sb.length >= 10) break
    }
    return sb.toString()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelCapsDialog(
    model: String,
    vm: AppViewModel,
    onDismiss: () -> Unit,
) {
    val t by vm.settings.collectAsState(initial = AppSettings())
    val cur = remember(model, t.modelCaps) { ModelRegistry.findOverride(t.modelCaps, model) }
    var toolsSel by remember(model, cur) { mutableStateOf(cur?.tools) }
    var visionSel by remember(model, cur) { mutableStateOf(cur?.vision) }
    var reasoningSel by remember(model, cur) { mutableStateOf(cur?.reasoning) }
    var ctxText by remember(model, cur) { mutableStateOf(cur?.contextLength?.toString() ?: "") }
    var outText by remember(model, cur) { mutableStateOf(cur?.maxOutput?.toString() ?: "") }
    var inPriceText by remember(model, cur) {
        mutableStateOf(cur?.inputPricePerM?.let { ModelPricing.formatRateHint(it) } ?: "")
    }
    var cachedPriceText by remember(model, cur) {
        mutableStateOf(cur?.cachedInputPricePerM?.let { ModelPricing.formatRateHint(it) } ?: "")
    }
    var outPriceText by remember(model, cur) {
        mutableStateOf(cur?.outputPricePerM?.let { ModelPricing.formatRateHint(it) } ?: "")
    }

    val auto = remember(model) { ModelRegistry.lookupDefault(model) }
    val defaultRate = remember(model) { ModelPricing.lookupDefaultRate(model) }

    val (parsedInPrice, inPriceOk) = parseOptionalNonNegPrice(inPriceText)
    val (parsedCachedPrice, cachedPriceOk) = parseOptionalNonNegPrice(cachedPriceText)
    val (parsedOutPrice, outPriceOk) = parseOptionalNonNegPrice(outPriceText)
    val ctxIsZero = ctxText.isNotBlank() && ctxText.toIntOrNull() == 0
    val outIsZero = outText.isNotBlank() && outText.toIntOrNull() == 0
    val allPricesValid = inPriceOk && cachedPriceOk && outPriceOk
    val hasAnyDraftOverride = toolsSel != null ||
        visionSel != null ||
        reasoningSel != null ||
        ctxText.isNotBlank() ||
        outText.isNotBlank() ||
        inPriceText.isNotBlank() ||
        cachedPriceText.isNotBlank() ||
        outPriceText.isNotBlank()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("模型参数与单价 · $model", style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
            ) {
                Text(
                    "留空/自动 = 跟随内置识别（工具${if (auto.tools == true) "✓" else if (auto.tools == false) "✗" else "?"} · 视觉${if (auto.vision) "✓" else "✗"} · 推理${if (auto.reasoning) "✓" else "✗"} · ${auto.contextLength?.let { "${it / 1000}k 上下文" } ?: "上下文未知"}）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(10.dp))
                Text("工具调用", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(null to "自动", true to "开启", false to "关闭").forEach { (v, l) ->
                        FilterChip(
                            selected = toolsSel == v,
                            onClick = { toolsSel = v },
                            label = { Text(l, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("图片输入", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(null to "自动", true to "开启", false to "关闭").forEach { (v, l) ->
                        FilterChip(
                            selected = visionSel == v,
                            onClick = { visionSel = v },
                            label = { Text(l, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("推理 / 思考", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(null to "自动", true to "开启", false to "关闭").forEach { (v, l) ->
                        FilterChip(
                            selected = reasoningSel == v,
                            onClick = { reasoningSel = v },
                            label = { Text(l, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = ctxText,
                    onValueChange = { ctxText = it.filter { c -> c.isDigit() }.take(8) },
                    label = { Text("上下文窗口（tokens）") },
                    placeholder = { Text(auto.contextLength?.toString() ?: "自动") },
                    supportingText = if (ctxIsZero) {
                        { Text("填写 0 或留空将恢复自动/默认上下文识别") }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(128_000 to "128k", 256_000 to "256k", 1_048_576 to "1M").forEach { (presetVal, label) ->
                        FilterChip(
                            selected = ctxText.toIntOrNull() == presetVal,
                            onClick = { ctxText = presetVal.toString() },
                            label = { Text(label, maxLines = 1, softWrap = false) },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = outText,
                    onValueChange = { outText = it.filter { c -> c.isDigit() }.take(7) },
                    label = { Text("最大输出（tokens）") },
                    placeholder = { Text(auto.maxOutput?.toString() ?: "自动") },
                    supportingText = if (outIsZero) {
                        { Text("填写 0 或留空将恢复自动/默认输出上限") }
                    } else null,
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(10.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                Spacer(Modifier.height(8.dp))
                Text("参考单价（USD / 1M tokens，可选）", style = MaterialTheme.typography.labelLarge)
                Text(
                    defaultRate?.let {
                        "内置参考：输入 \$${ModelPricing.formatRateHint(it.inputPerM)} · 缓存 \$${ModelPricing.formatRateHint(it.cachedInputPerM)} · 输出 \$${ModelPricing.formatRateHint(it.outputPerM)}"
                    } ?: "未命中内置参考单价，填写后将自动计入统计页与费用预算。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = inPriceText,
                    onValueChange = { inPriceText = sanitizePriceInput(it) },
                    label = { Text("输入单价 ($/1M)") },
                    placeholder = { Text(defaultRate?.let { ModelPricing.formatRateHint(it.inputPerM) } ?: "自动") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = !inPriceOk,
                    supportingText = if (!inPriceOk) {
                        { Text("请输入 ≥ 0 的有效数字") }
                    } else null,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = cachedPriceText,
                    onValueChange = { cachedPriceText = sanitizePriceInput(it) },
                    label = { Text("缓存命中单价 ($/1M)") },
                    placeholder = { Text(defaultRate?.let { ModelPricing.formatRateHint(it.cachedInputPerM) } ?: "自动") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = !cachedPriceOk,
                    supportingText = if (!cachedPriceOk) {
                        { Text("请输入 ≥ 0 的有效数字") }
                    } else null,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = outPriceText,
                    onValueChange = { outPriceText = sanitizePriceInput(it) },
                    label = { Text("输出单价 ($/1M)") },
                    placeholder = { Text(defaultRate?.let { ModelPricing.formatRateHint(it.outputPerM) } ?: "自动") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    isError = !outPriceOk,
                    supportingText = if (!outPriceOk) {
                        { Text("请输入 ≥ 0 的有效数字") }
                    } else null,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (hasAnyDraftOverride) {
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        onClick = {
                            toolsSel = null
                            visionSel = null
                            reasoningSel = null
                            ctxText = ""
                            outText = ""
                            inPriceText = ""
                            cachedPriceText = ""
                            outPriceText = ""
                        },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text("清空覆盖（全部恢复自动）")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = allPricesValid,
                onClick = {
                    val o = ModelRegistry.ModelCapsOverride(
                        tools = toolsSel,
                        vision = visionSel,
                        contextLength = ctxText.toIntOrNull()?.takeIf { it > 0 },
                        maxOutput = outText.toIntOrNull()?.takeIf { it > 0 },
                        reasoning = reasoningSel,
                        inputPricePerM = parsedInPrice,
                        cachedInputPricePerM = parsedCachedPrice,
                        outputPricePerM = parsedOutPrice,
                    )
                    val normKey = model.trim().lowercase(java.util.Locale.ROOT)
                    vm.saveSettings { s2 ->
                        val caps = s2.modelCaps.toMutableMap()
                        // 清理可能残留的不同大小写重复键，统一归一化存储
                        caps.keys.removeAll { it.trim().lowercase(java.util.Locale.ROOT) == normKey }
                        if (!o.isEmpty() && normKey.isNotEmpty()) {
                            caps[normKey] = o
                        }
                        s2.copy(modelCaps = caps)
                    }
                    onDismiss()
                },
            ) { Text("保存") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}
