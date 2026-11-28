package cn.adgry.maling.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.PluginManifest
import cn.adgry.maling.ui.components.DocViewerDialog
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MAX_PLUGIN_MANIFEST_BYTES = 512 * 1024 // 512 KB cap for plugin manifests
private const val MAX_MARKETPLACE_BYTES = 2 * 1024 * 1024 // 2 MB cap for marketplace catalog

private val pluginPreviewJson = Json { ignoreUnknownKeys = true }

private data class MarketPluginItem(
    val id: String,
    val name: String,
    val desc: String,
    val author: String,
    val version: String,
    val manifestText: String,
)

private val pluginMarketBaseClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .dns(SafePublicDns)
        .addNetworkInterceptor(SafeRemoteHostInterceptor)
        .build()
}

private fun buildPluginHttpClient(proxyUrl: String): OkHttpClient =
    buildSafeRemoteHttpClient(pluginMarketBaseClient, proxyUrl)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PluginsScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val plugins by vm.plugins.collectAsState()
    val settings by vm.settings.collectAsState(initial = AppSettings())
    var showInstall by remember { mutableStateOf(false) }
    var showGuide by remember { mutableStateOf(false) }
    var detail by remember { mutableStateOf<PluginManifest?>(null) }
    var inspectingMarket by remember { mutableStateOf<MarketPluginItem?>(null) }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var marketQuery by rememberSaveable { mutableStateOf("") }
    var marketItems by remember { mutableStateOf<List<MarketPluginItem>>(emptyList()) }
    var marketLoading by remember { mutableStateOf(false) }
    var marketErr by remember { mutableStateOf<String?>(null) }
    var installingMarketId by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    fun installMarketItem(
        target: MarketPluginItem,
        wasInstalled: Boolean,
        onSuccess: (() -> Unit)? = null,
    ) {
        if (installingMarketId != null) return
        val busyKey = target.id.ifBlank { target.name }
        installingMarketId = busyKey
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    vm.pluginRepo.installFromText(target.manifestText)
                }
                res.fold(
                    onSuccess = {
                        vm.reloadPlugins()
                        vm.toast.value = if (wasInstalled) "已更新 ${it.name}" else "已安装 ${it.name}"
                        onSuccess?.invoke()
                    },
                    onFailure = { vm.toast.value = "安装失败：${it.message?.take(60)}" },
                )
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                installingMarketId = null
            }
        }
    }

    fun loadMarket() {
        if (marketLoading) return
        marketLoading = true
        marketErr = null
        scope.launch {
            try {
                val curSettings = vm.settings.first()
                val proxyUrl = ProxySupport.resolveProxyUrl(curSettings.updateProxyUrl, curSettings.globalProxyUrl)
                val parsedUrl = AppConfig.MARKETPLACE_URL.toHttpUrlOrNull()
                    ?: throw IllegalArgumentException("插件市场 URL 格式无效")
                val result = try {
                    val client = buildPluginHttpClient(proxyUrl)
                    val txt = executeBoundedGet(client, parsedUrl, MAX_MARKETPLACE_BYTES)
                    val items = withContext(Dispatchers.Default) {
                        val root = Json.parseToJsonElement(txt) as? JsonObject ?: error("清单格式错误")
                        val arr = root["items"] as? JsonArray ?: JsonArray(emptyList())
                        val seenIds = HashSet<String>()
                        arr.mapNotNull { e ->
                            val o = e as? JsonObject ?: return@mapNotNull null
                            fun s(k: String) = (o[k] as? JsonPrimitive)?.content?.trim().orEmpty()
                            val id = s("id")
                            val manifestText = (o["manifestText"] as? JsonPrimitive)?.content.orEmpty()
                            if (id.isEmpty() && manifestText.isBlank()) return@mapNotNull null
                            if (id.isNotEmpty() && !seenIds.add(id)) return@mapNotNull null
                            MarketPluginItem(id, s("name").ifBlank { id.ifBlank { "未命名插件" } }, s("desc"), s("author"), s("version"), manifestText)
                        }
                    }
                    Result.success(items)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
                result.fold(
                    onSuccess = { marketItems = it },
                    onFailure = { marketErr = it.message ?: "网络异常" },
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                marketErr = t.message ?: "网络异常"
            } finally {
                marketLoading = false
            }
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && marketItems.isEmpty() && !marketLoading) loadMarket()
    }

    val filteredMarketItems = remember(marketItems, marketQuery) {
        val q = marketQuery.trim().lowercase(Locale.US)
        if (q.isEmpty()) marketItems
        else marketItems.filter { m ->
            m.name.lowercase(Locale.US).contains(q) ||
                m.desc.lowercase(Locale.US).contains(q) ||
                m.author.lowercase(Locale.US).contains(q) ||
                m.id.lowercase(Locale.US).contains(q) ||
                m.manifestText.lowercase(Locale.US).contains(q)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("插件") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    }
                },
                actions = {
                    if (tab == 1) {
                        IconButton(
                            onClick = { loadMarket() },
                            enabled = !marketLoading,
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = "刷新插件市场")
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (tab == 0) {
                FloatingActionButton(onClick = { showInstall = true }) {
                    Icon(Icons.Filled.Extension, "安装插件")
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(selected = tab == 0, onClick = { tab = 0 }, label = { Text("已安装 (${plugins.size})") })
                FilterChip(selected = tab == 1, onClick = { tab = 1 }, label = { Text("插件市场") })
            }

            if (tab == 1) {
                when {
                    marketLoading -> Box(Modifier.fillMaxSize()) {
                        CircularProgressIndicator(Modifier.align(Alignment.Center))
                    }
                    marketErr != null -> Column(Modifier.fillMaxSize().padding(24.dp)) {
                        Text("市场加载失败：${marketErr?.take(100)}", color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(12.dp))
                        Button(onClick = { loadMarket() }) { Text("重试") }
                    }
                    else -> Column(Modifier.fillMaxSize()) {
                        OutlinedTextField(
                            value = marketQuery,
                            onValueChange = { marketQuery = it },
                            placeholder = { Text("搜索市场插件名称、作者或工具…", style = MaterialTheme.typography.bodySmall) },
                            leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                            trailingIcon = if (marketQuery.isNotEmpty()) {
                                {
                                    IconButton(onClick = { marketQuery = "" }) {
                                        Icon(Icons.Filled.Close, "清空搜索", Modifier.size(18.dp))
                                    }
                                }
                            } else null,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                        )
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            if (filteredMarketItems.isEmpty()) {
                                item {
                                    Text(
                                        if (marketQuery.isBlank()) "市场暂无可用插件。"
                                        else "未找到匹配「${marketQuery.trim()}」的插件。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(vertical = 12.dp),
                                    )
                                }
                            }
                            itemsIndexed(filteredMarketItems, key = { idx, m -> "$idx:${m.id}" }) { _, m ->
                                val installed = plugins.any { it.id == m.id }
                                val isThisInstalling = installingMarketId == m.id.ifBlank { m.name }
                                // Match secondary text contrast to the card's container surface (#176 #5)
                                val cardSubtleColor = if (installed) {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.8f)
                                }
                                val cardIconTint = if (installed) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                }
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (installed) MaterialTheme.colorScheme.surfaceContainerLowest
                                        else MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = if (installed) MaterialTheme.colorScheme.onSurface
                                        else MaterialTheme.colorScheme.onSecondaryContainer,
                                    ),
                                    shape = RoundedCornerShape(16.dp),
                                    onClick = { inspectingMarket = m },
                                ) {
                                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Filled.Extension, null, Modifier.size(22.dp), tint = cardIconTint)
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                m.name,
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                "v${m.version}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cardSubtleColor,
                                            )
                                        }
                                        if (m.desc.isNotBlank()) {
                                            Text(
                                                m.desc,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = cardSubtleColor,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(top = 4.dp),
                                            )
                                        }
                                        if (m.author.isNotBlank()) {
                                            Text(
                                                m.author,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cardSubtleColor,
                                                modifier = Modifier.padding(top = 2.dp),
                                            )
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.padding(top = 8.dp),
                                        ) {
                                            if (!installed) {
                                                Button(
                                                    enabled = installingMarketId == null,
                                                    onClick = { installMarketItem(m, wasInstalled = false) },
                                                ) {
                                                    if (isThisInstalling) {
                                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                                        Spacer(Modifier.width(6.dp))
                                                        Text("安装中…")
                                                    } else {
                                                        Text("安装")
                                                    }
                                                }
                                            } else {
                                                Text(
                                                    "✓ 已安装",
                                                    style = MaterialTheme.typography.labelMedium,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                            TextButton(onClick = { inspectingMarket = m }) {
                                                Text(
                                                    "查看端点",
                                                    color = cardIconTint,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            item {
                                Text(
                                    "市场源：${AppConfig.GITHUB_OWNER}/${AppConfig.GITHUB_REPO} marketplace.json · 欢迎提 PR 上架插件",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 6.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                // Column / LazyColumn layout: doc banner NEVER overlaps the installed plugin list.
                Column(Modifier.fillMaxSize()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        onClick = { showGuide = true },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(16.dp),
                        ) {
                            Icon(
                                Icons.Filled.MenuBook,
                                null,
                                Modifier.size(32.dp),
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "插件开发文档",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    "是什么 · JSON 字段说明 · 参数写法 · 模板语法 · 五条铁律 · 最小示例 · 调试流程",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            Text("→", style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }

                    if (plugins.isEmpty()) {
                        Column(
                            Modifier
                                .fillMaxSize()
                                .verticalScroll(rememberScrollState())
                                .padding(horizontal = 24.dp, vertical = 12.dp),
                        ) {
                            Text("暂无插件", style = MaterialTheme.typography.titleMedium)
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "插件 = JSON 工具包：声明工具名、参数 Schema 和 HTTP 端点模板，" +
                                    "智能体即可调用你自己的服务（Home Assistant、n8n、自建 API 等）。\n" +
                                    "支持从本地文件 / URL / 粘贴 JSON 三种方式安装。",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    } else {
                        LazyColumn(
                            Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 88.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            items(plugins, key = { it.id }) { p ->
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (p.enabled) MaterialTheme.colorScheme.surfaceContainerLow
                                        else MaterialTheme.colorScheme.surfaceContainer,
                                    ),
                                    shape = RoundedCornerShape(14.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                    onClick = { detail = p },
                                ) {
                                    ListItem(
                                        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                                        overlineContent = {
                                            Text(
                                                "v${p.version} · ${p.author.ifBlank { "未知作者" }}",
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        headlineContent = {
                                            Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        },
                                        supportingContent = {
                                            Text(
                                                "工具 ×${p.tools.size} · ${p.description}",
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingContent = {
                                            Icon(Icons.Filled.Extension, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                                        },
                                        trailingContent = {
                                            Switch(
                                                checked = p.enabled,
                                                onCheckedChange = { on ->
                                                    scope.launch {
                                                        withContext(Dispatchers.IO) {
                                                            vm.pluginRepo.save(p.copy(enabled = on))
                                                        }
                                                        vm.reloadPlugins()
                                                    }
                                                },
                                            )
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showInstall) {
        val proxyUrl = ProxySupport.resolveProxyUrl(settings.updateProxyUrl, settings.globalProxyUrl)
        InstallPluginDialog(vm = vm, proxyUrl = proxyUrl) { showInstall = false }
    }
    if (showGuide) {
        DocViewerDialog(
            title = "插件开发指南",
            markdown = PLUGIN_DOC_MD,
            codeTheme = settings.theme.codeTheme,
        ) { showGuide = false }
    }

    // Marketplace inspect-before-install preview dialog (tools, endpoints, raw manifest)
    inspectingMarket?.let { item ->
        val installed = plugins.any { it.id == item.id }
        val isThisInstalling = installingMarketId == item.id.ifBlank { item.name }
        val parsedManifest = remember(item.manifestText) {
            runCatching {
                pluginPreviewJson.decodeFromString(PluginManifest.serializer(), item.manifestText)
            }.getOrNull()
        }
        var showRawJson by remember(item.id) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (installingMarketId == null) inspectingMarket = null },
            title = {
                Text(
                    "${item.name} v${item.version}",
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isThisInstalling) {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (item.author.isNotBlank()) {
                        Text(
                            "作者：${item.author}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (item.desc.isNotBlank()) {
                        Text(item.desc, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (parsedManifest != null && parsedManifest.tools.isNotEmpty()) {
                        Text(
                            "声明工具与端点（${parsedManifest.tools.size}）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        parsedManifest.tools.forEach { t ->
                            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                                Column(
                                    Modifier.fillMaxWidth().padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Text(t.name, style = MaterialTheme.typography.labelLarge)
                                    if (t.description.isNotBlank()) {
                                        Text(
                                            t.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Text(
                                        "${t.endpoint.method} ${t.endpoint.url}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    } else if (parsedManifest == null) {
                        Text(
                            "清单 JSON 预览解析受限，可展开原始 JSON 核对端点。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    TextButton(
                        onClick = { showRawJson = !showRawJson },
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 2.dp),
                    ) {
                        Text(if (showRawJson) "收起原始清单 JSON" else "展开原始清单 JSON")
                    }
                    if (showRawJson) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (item.manifestText.length > 4000) {
                                    item.manifestText.take(4000) + "\n…（已截断）"
                                } else {
                                    item.manifestText
                                },
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(10.dp),
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = installingMarketId == null,
                    onClick = {
                        val target = item
                        installMarketItem(target, wasInstalled = installed) {
                            if (inspectingMarket === target) inspectingMarket = null
                        }
                    },
                ) {
                    Text(
                        when {
                            isThisInstalling -> "安装中…"
                            installed -> "重装/更新"
                            else -> "安装"
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = installingMarketId == null,
                    onClick = { inspectingMarket = null },
                ) { Text("关闭") }
            },
        )
    }

    detail?.let { p ->
        var confirmDelete by remember(p.id) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { detail = null },
            title = { Text("${p.name} v${p.version}", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (p.description.isNotBlank()) Text(p.description, style = MaterialTheme.typography.bodyMedium)
                    p.tools.forEach { t ->
                        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) {
                            Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                Text(t.name, style = MaterialTheme.typography.labelLarge)
                                Text(
                                    "${t.endpoint.method} ${t.endpoint.url}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                    if (confirmDelete) {
                        Text(
                            "再次点击「确认删除」以永久移除此插件。",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    if (!confirmDelete) {
                        confirmDelete = true
                    } else {
                        scope.launch {
                            withContext(Dispatchers.IO) { vm.pluginRepo.delete(p.id) }
                            vm.reloadPlugins()
                            detail = null
                        }
                    }
                }) { Text(if (confirmDelete) "确认删除" else "删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { detail = null }) { Text("关闭") } },
        )
    }
}

@Composable
private fun InstallPluginDialog(
    vm: AppViewModel,
    proxyUrl: String,
    onDone: () -> Unit,
) {
    var url by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    suspend fun installAsync(content: String): Boolean {
        val res = withContext(Dispatchers.IO) { vm.pluginRepo.installFromText(content) }
        return res.fold(
            onSuccess = {
                vm.reloadPlugins()
                vm.toast.value = "已安装插件：${it.name}"
                true
            },
            onFailure = {
                error = "安装失败: ${it.message}"
                false
            },
        )
    }

    val filePicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null && !busy) {
            scope.launch {
                busy = true
                error = null
                var ok = false
                try {
                    val content = withContext(Dispatchers.IO) {
                        try {
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                val out = ByteArrayOutputStream()
                                val buf = ByteArray(8192)
                                var total = 0
                                while (true) {
                                    if (Thread.currentThread().isInterrupted) throw CancellationException("读取已取消")
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    total += n
                                    if (total > MAX_PLUGIN_MANIFEST_BYTES) error("文件超过 ${MAX_PLUGIN_MANIFEST_BYTES / 1024}KB 上限")
                                    out.write(buf, 0, n)
                                }
                                out.toByteArray().decodeToString()
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    ok = if (content == null) {
                        error = "读取文件失败或文件过大"
                        false
                    } else {
                        installAsync(content)
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } finally {
                    busy = false
                }
                if (ok) onDone()
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!busy) onDone() },
        title = { Text("安装插件") },
        text = {
            Column(
                Modifier
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(onClick = { filePicker.launch("*/*") }, enabled = !busy) {
                    Icon(Icons.Filled.FileOpen, null, Modifier.padding(end = 6.dp))
                    Text("从文件安装")
                }
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it },
                    enabled = !busy,
                    label = { Text("从 URL 安装") },
                    placeholder = { Text("https://example.com/plugin.json") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = {
                        val parsed = url.trim().toHttpUrlOrNull()
                        if (parsed == null) {
                            error = "URL 无效：仅支持 http:// 或 https://"
                            return@TextButton
                        }
                        val urlCheck = runCatching { validateRemoteFetchUrl(parsed) }
                        if (urlCheck.isFailure) {
                            error = urlCheck.exceptionOrNull()?.message ?: "URL 被安全策略拦截"
                            return@TextButton
                        }
                        scope.launch {
                            busy = true
                            error = null
                            var ok = false
                            try {
                                val curSettings = vm.settings.first()
                                val liveProxy = ProxySupport.resolveProxyUrl(
                                    curSettings.updateProxyUrl,
                                    curSettings.globalProxyUrl,
                                ).ifEmpty { proxyUrl }
                                val client = buildPluginHttpClient(liveProxy)
                                val body = executeBoundedGet(client, parsed, MAX_PLUGIN_MANIFEST_BYTES)
                                ok = installAsync(body)
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Exception) {
                                error = e.message?.take(150) ?: "下载失败"
                            } finally {
                                busy = false
                            }
                            if (ok) onDone()
                        }
                    },
                    enabled = !busy && url.isNotBlank(),
                ) {
                    Icon(Icons.Filled.Link, null, Modifier.padding(end = 6.dp))
                    Text("下载并安装")
                }

                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    enabled = !busy,
                    label = { Text("或粘贴插件 JSON") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
                TextButton(
                    onClick = {
                        scope.launch {
                            busy = true
                            error = null
                            var ok = false
                            try {
                                ok = installAsync(text)
                            } catch (ce: CancellationException) {
                                throw ce
                            } finally {
                                busy = false
                            }
                            if (ok) onDone()
                        }
                    },
                    enabled = !busy && text.isNotBlank(),
                ) {
                    Icon(Icons.Filled.EditNote, null, Modifier.padding(end = 6.dp))
                    Text("安装 JSON")
                }

                error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = onDone) { Text("关闭") }
        },
    )
}
