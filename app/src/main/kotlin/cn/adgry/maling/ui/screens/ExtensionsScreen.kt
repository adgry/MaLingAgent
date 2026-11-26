package cn.adgry.maling.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.SkillRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 扩展页（cccodroid devkit 式）：在线扩展清单 → 下载安装到技能/插件目录 → AI 可调用
 * 扩展源 JSON 规范：[{ "name", "type": "skill|plugin", "desc", "url", "size" }]
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExtensionsScreen(vm: AppViewModel) {
    var entries by remember { mutableStateOf<List<ExtEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var sourceUrl by remember { mutableStateOf(cn.adgry.maling.util.AppConfig.EXTENSIONS_INDEX_URL) }
    val scope = rememberCoroutineScope()
    fun scopeLaunch(block: suspend () -> Unit) { scope.launch { block() } }

    suspend fun load(src: String) {
        loading = true; message = null
        val loadResult = withContext(Dispatchers.IO) {
            runCatching {
                val req = okhttp3.Request.Builder().url(src.trim()).build()
                okhttp3.OkHttpClient.Builder().callTimeout(15, java.util.concurrent.TimeUnit.SECONDS).build()
                    .newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) error("HTTP ${resp.code}")
                        val body = resp.body?.string() ?: error("空响应")
                        val arr = kotlinx.serialization.json.Json.parseToJsonElement(body) as? kotlinx.serialization.json.JsonArray
                            ?: return@use emptyList()
                        arr.mapNotNull { e ->
                            val o = e as? kotlinx.serialization.json.JsonObject ?: return@mapNotNull null
                            ExtEntry(
                                name = (o["name"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "?",
                                type = (o["type"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "skill",
                                desc = (o["desc"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "",
                                url = (o["url"] as? kotlinx.serialization.json.JsonPrimitive)?.content ?: "",
                                size = (o["size"] as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: 0,
                            )
                        }
                    }
            }
        }
        loadResult.onSuccess { entries = it }
            .onFailure { message = "清单加载失败：${it.message?.take(120)}" }
        loading = false
    }

    suspend fun install(entry: ExtEntry) {
        loading = true
        val appCtx = vm.getApplication<android.app.Application>()
        val installResult = withContext(Dispatchers.IO) {
            runCatching {
                val req = okhttp3.Request.Builder().url(entry.url.trim()).build()
                okhttp3.OkHttpClient.Builder().callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
                    .newCall(req).execute().use { resp ->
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
            }
            message = "✓ 已安装「$installedName」（AI 已可调用，插件/技能页可管理）"
        }.onFailure { err ->
            message = "安装失败：${err.message?.take(120) ?: "未知错误"}"
        }
        loading = false
    }

    LaunchedEffect(Unit) { load(sourceUrl) }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("扩展") },
            actions = {
                IconButton(onClick = { scopeLaunch { load(sourceUrl) } }) { Icon(Icons.Filled.Refresh, "刷新") }
            },
        )
    }) { pad ->
        Column(Modifier.fillMaxSize().padding(pad).padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = sourceUrl, onValueChange = { sourceUrl = it },
                    label = { Text("扩展源 URL") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(6.dp))
                FilledTonalButton(onClick = { scopeLaunch { load(sourceUrl) } }) { Text("加载") }
            }
            Spacer(Modifier.height(8.dp))
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary) }
            Spacer(Modifier.height(6.dp))

            if (loading) Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(6.dp))
                Text("加载中…", style = MaterialTheme.typography.bodySmall)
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

            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(entries) { e ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (e.type == "plugin") Icons.Filled.Extension else Icons.Filled.School,
                                        null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(e.name, style = MaterialTheme.typography.titleSmall)
                                    Spacer(Modifier.width(6.dp))
                                    Text(e.type, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.tertiary)
                                }
                                if (e.desc.isNotBlank()) Text(
                                    e.desc, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                                )
                                if (e.size > 0) Text(
                                    "${e.size / 1024}KB · ${e.url.take(60)}",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.outline, maxLines = 1,
                                )
                            }
                            FilledTonalButton(onClick = { scopeLaunch { install(e) } }, enabled = !loading) {
                                Text("安装")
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
