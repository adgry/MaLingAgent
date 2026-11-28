package cn.adgry.maling.ui.screens

import android.app.Application
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MAX_EXT_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MB hard cap

private val extensionsBaseClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
}

private fun readBoundedText(body: ResponseBody?, maxBytes: Int): String {
    val stream = body?.byteStream() ?: error("空响应")
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    stream.use { input ->
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) error("响应体超过大小上限（${maxBytes / 1024}KB）")
            out.write(buf, 0, n)
        }
    }
    return out.toByteArray().decodeToString()
}

private fun formatExtSize(bytes: Long): String? = when {
    bytes <= 0L -> null
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> "${(bytes + 512L) / 1024L}KB"
    else -> String.format(Locale.US, "%.1fMB", bytes / (1024.0 * 1024.0))
}

private fun normalizeExtKey(raw: String): String =
    raw.trim().lowercase(Locale.US).replace('_', '-')

/**
 * 扩展页：在线扩展清单 → 搜索/筛选/详情预览 → 下载安装到技能/插件目录 → AI 可调用
 * 扩展源 JSON 规范：[{ "name", "type": "skill|plugin", "desc", "url", "size" }]
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionsScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val installedPlugins by vm.plugins.collectAsState()
    var installedSkillKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var entries by remember { mutableStateOf<List<ExtEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var messageIsError by remember { mutableStateOf(false) }
    var sourceUrl by rememberSaveable { mutableStateOf(AppConfig.EXTENSIONS_INDEX_URL) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var filterType by rememberSaveable { mutableStateOf("all") } // all | skill | plugin | installed
    var inspecting by remember { mutableStateOf<ExtEntry?>(null) }
    val scope = rememberCoroutineScope()

    fun isEntryInstalled(e: ExtEntry): Boolean {
        val normName = normalizeExtKey(e.name)
        val urlStem = normalizeExtKey(e.url.substringAfterLast('/').substringBeforeLast('.'))
        return when (e.type) {
            "plugin" -> installedPlugins.any {
                normalizeExtKey(it.id) == normName || normalizeExtKey(it.name) == normName
            }
            "skill" -> normName in installedSkillKeys || (urlStem.isNotEmpty() && urlStem in installedSkillKeys)
            else -> false
        }
    }

    suspend fun refreshInstalledSkills() {
        val appCtx = vm.getApplication<Application>()
        installedSkillKeys = withContext(Dispatchers.IO) {
            runCatching {
                SkillRepo(appCtx).list().flatMap { skill ->
                    listOf(normalizeExtKey(skill.name), normalizeExtKey(skill.dir.name))
                }.toSet()
            }.getOrDefault(emptySet())
        }
    }

    fun clientForProxy(): OkHttpClient {
        val proxyUrl = ProxySupport.resolveProxyUrl(settings.updateProxyUrl, settings.globalProxyUrl)
        return if (proxyUrl.isNotEmpty()) {
            ProxySupport.applyProxy(extensionsBaseClient.newBuilder(), proxyUrl).build()
        } else {
            extensionsBaseClient
        }
    }

    suspend fun load(src: String) {
        if (loading) return
        val trimmedUrl = src.trim()
        val parsed = trimmedUrl.toHttpUrlOrNull()
        if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
            message = "扩展源 URL 格式无效，请使用 http:// 或 https://"
            messageIsError = true
            return
        }
        loading = true
        message = null
        messageIsError = false
        val client = clientForProxy()
        val loadResult = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(parsed).get().build()
                val list = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = readBoundedText(resp.body, MAX_EXT_RESPONSE_BYTES)
                    val arr = Json.parseToJsonElement(body) as? JsonArray ?: return@use emptyList()
                    arr.mapNotNull { e ->
                        val o = e as? JsonObject ?: return@mapNotNull null
                        ExtEntry(
                            name = (o["name"] as? JsonPrimitive)?.content?.trim().orEmpty().ifBlank { "?" },
                            type = (o["type"] as? JsonPrimitive)?.content?.trim()?.lowercase(Locale.US) ?: "skill",
                            desc = (o["desc"] as? JsonPrimitive)?.content?.trim().orEmpty(),
                            url = (o["url"] as? JsonPrimitive)?.content?.trim().orEmpty(),
                            size = (o["size"] as? JsonPrimitive)?.content?.toLongOrNull() ?: 0L,
                        )
                    }
                }
                Result.success(list)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
        loadResult.onSuccess { entries = it }
            .onFailure {
                message = "清单加载失败：${it.message?.take(120)}"
                messageIsError = true
            }
        refreshInstalledSkills()
        loading = false
    }

    suspend fun install(entry: ExtEntry) {
        if (loading) return
        val targetUrl = entry.url.trim().toHttpUrlOrNull()
        if (targetUrl == null || (targetUrl.scheme != "http" && targetUrl.scheme != "https")) {
            message = "扩展下载地址无效：仅支持 http/https"
            messageIsError = true
            return
        }
        val wasInstalled = isEntryInstalled(entry)
        loading = true
        message = null
        messageIsError = false
        val appCtx = vm.getApplication<Application>()
        val client = clientForProxy()
        val installResult = withContext(Dispatchers.IO) {
            try {
                val req = Request.Builder().url(targetUrl).get().build()
                val installedName = client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val text = readBoundedText(resp.body, MAX_EXT_RESPONSE_BYTES)
                    when (entry.type) {
                        "plugin" -> vm.pluginRepo.installFromText(text).getOrThrow().name
                        "skill" -> SkillRepo(appCtx).install(text).getOrThrow().name
                        else -> error("不支持的扩展类型: ${entry.type}")
                    }
                }
                Result.success(installedName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
        installResult.onSuccess { installedName ->
            if (entry.type == "plugin") {
                vm.reloadPlugins()
            } else {
                refreshInstalledSkills()
            }
            val verb = if (wasInstalled) "已更新" else "已安装"
            message = "✓ $verb「$installedName」（AI 已可调用，插件/技能页可管理）"
            messageIsError = false
        }.onFailure { err ->
            message = "安装失败：${err.message?.take(120) ?: "未知错误"}"
            messageIsError = true
        }
        loading = false
    }

    LaunchedEffect(Unit) {
        refreshInstalledSkills()
        load(sourceUrl)
    }

    val skillCount = remember(entries) { entries.count { it.type == "skill" } }
    val pluginCount = remember(entries) { entries.count { it.type == "plugin" } }
    val installedCount = remember(entries, installedPlugins, installedSkillKeys) {
        entries.count { isEntryInstalled(it) }
    }
    val filteredEntries = remember(entries, searchQuery, filterType, installedPlugins, installedSkillKeys) {
        val q = searchQuery.trim().lowercase(Locale.US)
        entries.filter { e ->
            val typeOk = when (filterType) {
                "skill" -> e.type == "skill"
                "plugin" -> e.type == "plugin"
                "installed" -> isEntryInstalled(e)
                else -> true
            }
            if (!typeOk) return@filter false
            if (q.isEmpty()) return@filter true
            e.name.lowercase(Locale.US).contains(q) ||
                e.desc.lowercase(Locale.US).contains(q) ||
                e.url.lowercase(Locale.US).contains(q) ||
                e.type.lowercase(Locale.US).contains(q)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("扩展") },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
                        }
                    }
                },
                actions = {
                    IconButton(onClick = { scope.launch { load(sourceUrl) } }, enabled = !loading) {
                        Icon(Icons.Filled.Refresh, "刷新")
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sourceUrl,
                    onValueChange = { sourceUrl = it },
                    label = { Text("扩展源 URL") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                FilledTonalButton(
                    onClick = { scope.launch { load(sourceUrl) } },
                    enabled = !loading && sourceUrl.isNotBlank(),
                ) { Text("加载") }
            }
            Spacer(Modifier.height(8.dp))

            // Compact search box + type/installed filter chips
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索扩展名称、简介或来源…", style = MaterialTheme.typography.bodySmall) },
                leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                trailingIcon = if (searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, "清空搜索", Modifier.size(18.dp))
                        }
                    }
                } else null,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodySmall,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filterType == "all",
                    onClick = { filterType = "all" },
                    label = { Text("全部 (${entries.size})", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = filterType == "skill",
                    onClick = { filterType = "skill" },
                    label = { Text("技能 ($skillCount)", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = filterType == "plugin",
                    onClick = { filterType = "plugin" },
                    label = { Text("插件 ($pluginCount)", style = MaterialTheme.typography.labelSmall) },
                )
                FilterChip(
                    selected = filterType == "installed",
                    onClick = { filterType = "installed" },
                    label = { Text("已安装 ($installedCount)", style = MaterialTheme.typography.labelSmall) },
                )
            }
            Spacer(Modifier.height(6.dp))

            message?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(6.dp))
            }

            if (loading) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(6.dp))
                    Text("加载中…", style = MaterialTheme.typography.bodySmall)
                }
            }

            if (entries.isEmpty() && !loading) {
                Text(
                    "暂无扩展。规范：扩展源部署 index.json（[{name,type,desc,url,size}]），" +
                        "type=skill 装技能 Markdown（AI 技能），type=plugin 装插件 JSON（http 工具）。" +
                        "装好后 AI 对话即可调用，也可在「插件 / 技能」页管理。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else if (filteredEntries.isEmpty() && !loading) {
                Text(
                    "未找到匹配当前筛选条件的扩展，可调整关键词或切换到「全部」。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(filteredEntries, key = { "${it.type}:${it.name}:${it.url}" }) { e ->
                    val isInstalled = isEntryInstalled(e)
                    val metaParts = buildList {
                        formatExtSize(e.size)?.let { add(it) }
                        val hostPath = e.url.removePrefix("https://").removePrefix("http://").trim()
                        if (hostPath.isNotEmpty()) add(hostPath)
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                        onClick = { inspecting = e },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (e.type == "plugin") Icons.Filled.Extension else Icons.Filled.School,
                                        null,
                                        Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        e.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        if (e.type == "plugin") "插件" else if (e.type == "skill") "技能" else e.type,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                    if (isInstalled) {
                                        Spacer(Modifier.width(6.dp))
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(MaterialTheme.colorScheme.primaryContainer)
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Filled.Check,
                                                    null,
                                                    Modifier.size(11.dp),
                                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                )
                                                Spacer(Modifier.width(2.dp))
                                                Text(
                                                    "已装",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                )
                                            }
                                        }
                                    }
                                }
                                if (e.desc.isNotBlank()) {
                                    Text(
                                        e.desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        metaParts.joinToString(" · "),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(top = 2.dp),
                                    )
                                }
                            }
                            Spacer(Modifier.width(10.dp))
                            if (isInstalled) {
                                OutlinedButton(
                                    onClick = { scope.launch { install(e) } },
                                    enabled = !loading,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.Refresh, null, Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("重装/更新", style = MaterialTheme.typography.labelMedium)
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { scope.launch { install(e) } },
                                    enabled = !loading,
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                ) {
                                    Text("安装", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    inspecting?.let { item ->
        val itemInstalled = isEntryInstalled(item)
        var previewText by remember(item.url) { mutableStateOf<String?>(null) }
        var previewError by remember(item.url) { mutableStateOf<String?>(null) }
        var previewLoading by remember(item.url) { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { inspecting = null },
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        if (item.type == "plugin") Icons.Filled.Extension else Icons.Filled.School,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        item.name,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = when (item.type) {
                                    "plugin" -> "类型：插件（HTTP JSON）"
                                    "skill" -> "类型：技能（SKILL.md）"
                                    else -> "类型：${item.type}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        if (itemInstalled) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    "已安装",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                        formatExtSize(item.size)?.let { sz ->
                            Text(
                                sz,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (item.desc.isNotBlank()) {
                        Text(
                            item.desc,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    } else {
                        Text(
                            "暂无详细简介。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "来源地址",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                item.url.ifBlank { "（未提供链接）" },
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(8.dp),
                            )
                        }
                    }

                    if (previewText == null && !previewLoading) {
                        OutlinedButton(
                            onClick = {
                                val parsed = item.url.trim().toHttpUrlOrNull()
                                if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
                                    previewError = "无效的下载地址"
                                    return@OutlinedButton
                                }
                                previewLoading = true
                                previewError = null
                                val client = clientForProxy()
                                scope.launch {
                                    val res = withContext(Dispatchers.IO) {
                                        try {
                                            val req = Request.Builder().url(parsed).get().build()
                                            val raw = client.newCall(req).execute().use { resp ->
                                                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                                                readBoundedText(resp.body, MAX_EXT_RESPONSE_BYTES)
                                            }
                                            Result.success(raw)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (t: Throwable) {
                                            Result.failure(t)
                                        }
                                    }
                                    res.fold(
                                        onSuccess = { previewText = it },
                                        onFailure = { previewError = "预览加载失败：${it.message?.take(100)}" },
                                    )
                                    previewLoading = false
                                }
                            },
                            enabled = item.url.isNotBlank(),
                        ) {
                            Text("查看远程源码预览", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    if (previewLoading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                            Text("正在拉取源码预览…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    previewError?.let { err ->
                        Text(err, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                    }
                    previewText?.let { raw ->
                        Text(
                            "源码预览",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (raw.length > 4000) raw.take(4000) + "\n…（已截断，共 ${raw.length} 字符）" else raw,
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
                    enabled = !loading,
                    onClick = {
                        val target = item
                        inspecting = null
                        scope.launch { install(target) }
                    },
                ) {
                    Text(if (itemInstalled) "重装/更新" else "安装")
                }
            },
            dismissButton = {
                TextButton(onClick = { inspecting = null }) { Text("关闭") }
            },
        )
    }
}

private data class ExtEntry(
    val name: String,
    val type: String,
    val desc: String,
    val url: String,
    val size: Long,
)
