package cn.adgry.maling.ui.screens

import android.app.Application
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

private val extensionsBaseClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .build()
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
 * 扩展页：在线扩展清单 → 下载安装到技能/插件目录 → AI 可调用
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
    var sourceUrl by remember { mutableStateOf(AppConfig.EXTENSIONS_INDEX_URL) }
    val scope = rememberCoroutineScope()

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
        loading = true
        message = null
        messageIsError = false
        val client = clientForProxy()
        val loadResult = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(src.trim()).get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val body = resp.body?.string() ?: error("空响应")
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
        loading = true
        message = null
        messageIsError = false
        val appCtx = vm.getApplication<Application>()
        val client = clientForProxy()
        val installResult = withContext(Dispatchers.IO) {
            runCatching {
                val req = Request.Builder().url(entry.url.trim()).get().build()
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val text = resp.body?.bytes()?.decodeToString() ?: error("空内容")
                    when (entry.type) {
                        "plugin" -> vm.pluginRepo.installFromText(text).getOrThrow().name
                        "skill" -> SkillRepo(appCtx).install(text).getOrThrow().name
                        else -> error("不支持的扩展类型: ${entry.type}")
                    }
                }
            }
        }
        installResult.onSuccess { installedName ->
            if (entry.type == "plugin") {
                vm.reloadPlugins()
            } else {
                refreshInstalledSkills()
            }
            message = "✓ 已安装「$installedName」（AI 已可调用，插件/技能页可管理）"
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
            }

            LazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(entries, key = { "${it.type}:${it.name}:${it.url}" }) { e ->
                    val normName = normalizeExtKey(e.name)
                    val urlStem = normalizeExtKey(e.url.substringAfterLast('/').substringBeforeLast('.'))
                    val isInstalled = when (e.type) {
                        "plugin" -> installedPlugins.any {
                            normalizeExtKey(it.id) == normName || normalizeExtKey(it.name) == normName
                        }
                        "skill" -> normName in installedSkillKeys || (urlStem.isNotEmpty() && urlStem in installedSkillKeys)
                        else -> false
                    }
                    val metaParts = buildList {
                        formatExtSize(e.size)?.let { add(it) }
                        val hostPath = e.url.removePrefix("https://").removePrefix("http://").trim()
                        if (hostPath.isNotEmpty()) add(hostPath)
                    }

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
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
                                    Text(e.type, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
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
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Icon(Icons.Filled.Check, null, Modifier.size(15.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("已安装", style = MaterialTheme.typography.labelMedium)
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
}

private data class ExtEntry(
    val name: String,
    val type: String,
    val desc: String,
    val url: String,
    val size: Long,
)
