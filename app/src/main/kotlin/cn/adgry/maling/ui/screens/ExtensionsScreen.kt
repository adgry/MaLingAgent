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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.DisposableEffect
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
import cn.adgry.maling.data.SkillRepo
import cn.adgry.maling.provider.await
import cn.adgry.maling.util.AppConfig
import cn.adgry.maling.util.ProxySupport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.TimeUnit

private const val MAX_EXT_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MB hard cap

private val IPV4_OR_NUMERIC_HOST_REGEX = Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){1,3}|0x[0-9a-f]+|\\d+)$", RegexOption.IGNORE_CASE)

private fun isBlockedIpv4Bytes(b0: Int, b1: Int, b2: Int): Boolean =
    b0 == 0 || // 0.0.0.0/8 (this network)
        b0 == 10 || // 10.0.0.0/8 (RFC1918)
        (b0 == 100 && b1 in 64..127) || // 100.64.0.0/10 (CGNAT)
        b0 == 127 || // 127.0.0.0/8 (loopback)
        (b0 == 169 && b1 == 254) || // 169.254.0.0/16 (link-local / cloud metadata)
        (b0 == 172 && b1 in 16..31) || // 172.16.0.0/12 (RFC1918)
        (b0 == 192 && b1 == 168) || // 192.168.0.0/16 (RFC1918)
        (b0 == 192 && b1 == 0 && (b2 == 0 || b2 == 2)) || // IETF protocol / TEST-NET-1
        (b0 == 198 && (b1 == 18 || b1 == 19)) || // 198.18.0.0/15 (benchmarking / raw IP literal blocked)
        b0 >= 224 // multicast & reserved/broadcast

/** 识别 RFC 2544 Fake-IP 段（198.18.0.0/15，Clash/Mihomo/Sing-box/Surge 透明 TUN 代理常用） */
internal fun isBenchmarkFakeIpAddress(addr: InetAddress): Boolean {
    val bytes = addr.address
    return when (bytes.size) {
        4 -> {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            b0 == 198 && (b1 == 18 || b1 == 19)
        }
        16 -> {
            val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
            val isMapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
            if (isMapped) {
                val b0 = bytes[12].toInt() and 0xFF
                val b1 = bytes[13].toInt() and 0xFF
                b0 == 198 && (b1 == 18 || b1 == 19)
            } else {
                false
            }
        }
        else -> false
    }
}

/** 判断主机名是否为合法公网域名（排除 IP 字面量、单段内网主机名、localhost/.local/.internal/.arpa） */
internal fun isValidPublicDomainName(rawHost: String): Boolean {
    val host = rawHost.trim().trim('[', ']').trimEnd('.').lowercase(Locale.US)
    if (host.isEmpty() || !host.contains('.')) return false
    if (host == "localhost" ||
        host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".internal") ||
        host.endsWith(".arpa")
    ) {
        return false
    }
    if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) return false
    return true
}

/**
 * 校验 DNS 解析得到的目标 IP 是否应拦截：
 * - 对合法公网域名，放行透明 TUN VPN（Clash/Mihomo/Surge）分配的 `198.18.0.0/15` Fake-IP；
 * - 其余全部私网/回环/链路本地/CGNAT/元数据/多播保留地址一律严格拦截，防 DNS 重绑定 SSRF。
 */
internal fun isBlockedResolvedAddressForHost(hostname: String, addr: InetAddress): Boolean {
    if (isValidPublicDomainName(hostname) && isBenchmarkFakeIpAddress(addr)) {
        return false
    }
    return isBlockedPrivateAddress(addr)
}

internal fun isBlockedPrivateAddress(addr: InetAddress): Boolean {
    if (addr.isAnyLocalAddress ||
        addr.isLoopbackAddress ||
        addr.isLinkLocalAddress ||
        addr.isSiteLocalAddress ||
        addr.isMulticastAddress
    ) {
        return true
    }
    val bytes = addr.address
    return when (bytes.size) {
        4 -> isBlockedIpv4Bytes(
            bytes[0].toInt() and 0xFF,
            bytes[1].toInt() and 0xFF,
            bytes[2].toInt() and 0xFF,
        )
        16 -> {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // IPv6 ULA (fc00::/7) or link-local (fe80::/10)
            if ((b0 and 0xFE) == 0xFC || (b0 == 0xFE && (b1 and 0xC0) == 0x80)) {
                return true
            }
            // IPv4-mapped (::ffff:a.b.c.d) or IPv4-compatible (::a.b.c.d) IPv6
            val prefixZero = (0..9).all { bytes[it].toInt() == 0 }
            val isMapped = prefixZero && (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
            val isCompat = prefixZero && bytes[10].toInt() == 0 && bytes[11].toInt() == 0
            if (isMapped || isCompat) {
                isBlockedIpv4Bytes(
                    bytes[12].toInt() and 0xFF,
                    bytes[13].toInt() and 0xFF,
                    bytes[14].toInt() and 0xFF,
                )
            } else {
                false
            }
        }
        else -> false
    }
}

internal fun validateRemoteFetchUrl(url: HttpUrl) {
    if (url.scheme != "http" && url.scheme != "https") {
        throw IllegalArgumentException("仅支持 http:// 或 https:// 地址")
    }
    val host = url.host.trim().trim('[', ']').trimEnd('.').lowercase(Locale.US)
    if (host.isEmpty() ||
        host == "localhost" ||
        host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".internal") ||
        host.endsWith(".arpa")
    ) {
        throw IllegalArgumentException("安全策略禁止访问本地或内网地址（$host）")
    }
    if (host.contains(':') || IPV4_OR_NUMERIC_HOST_REGEX.matches(host)) {
        val parsedAddr = runCatching { InetAddress.getByName(host) }.getOrNull()
        if (parsedAddr == null || isBlockedPrivateAddress(parsedAddr)) {
            throw IllegalArgumentException("安全策略禁止访问本地或内网 IP（$host）")
        }
    }
}

internal val SafeRemoteHostInterceptor = Interceptor { chain ->
    val req = chain.request()
    try {
        validateRemoteFetchUrl(req.url)
    } catch (e: IllegalArgumentException) {
        throw IOException(e.message ?: "安全策略拦截非法目标地址", e)
    }
    chain.proceed(req)
}

internal val SafePublicDns = object : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val addresses = Dns.SYSTEM.lookup(hostname)
        if (addresses.any { isBlockedResolvedAddressForHost(hostname, it) }) {
            throw IOException("安全策略禁止访问解析至本地或内网的地址（$hostname）")
        }
        return addresses
    }
}

internal fun buildSafeRemoteHttpClient(baseClient: OkHttpClient, proxyUrl: String): OkHttpClient =
    if (proxyUrl.isNotEmpty()) {
        // Restore Dns.SYSTEM when a user proxy is configured so local proxies (e.g. 127.0.0.1:7890) remain reachable,
        // while followSslRedirects(false) + SafeRemoteHostInterceptor still guard every target hop.
        ProxySupport.applyProxy(baseClient.newBuilder().dns(Dns.SYSTEM), proxyUrl).build()
    } else {
        baseClient
    }

private val extensionsBaseClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(60, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .dns(SafePublicDns)
        .addNetworkInterceptor(SafeRemoteHostInterceptor)
        .build()
}

private fun readBoundedText(body: ResponseBody?, maxBytes: Int): String {
    val stream = body?.byteStream() ?: error("空响应")
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8192)
    var total = 0
    stream.use { input ->
        while (true) {
            if (Thread.currentThread().isInterrupted) throw CancellationException("请求已取消")
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) error("响应体超过大小上限（${maxBytes / 1024}KB）")
            out.write(buf, 0, n)
        }
    }
    return out.toByteArray().decodeToString()
}

internal suspend fun executeBoundedGet(
    client: OkHttpClient,
    url: HttpUrl,
    maxBytes: Int,
): String {
    validateRemoteFetchUrl(url)
    return withContext(Dispatchers.IO) {
        val req = Request.Builder().url(url).get().build()
        val call = client.newCall(req)
        val resp = call.await()
        val cancelHandle = coroutineContext[Job]?.invokeOnCompletion { cause ->
            if (cause != null) {
                runCatching { call.cancel() }
                runCatching { resp.close() }
            }
        }
        try {
            resp.use { r ->
                coroutineContext.ensureActive()
                if (!r.isSuccessful) error("HTTP ${r.code}")
                readBoundedText(r.body, maxBytes)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            coroutineContext.ensureActive()
            if (call.isCanceled()) throw CancellationException("请求已取消")
            throw t
        } finally {
            cancelHandle?.dispose()
        }
    }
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
    val installedPlugins by vm.plugins.collectAsState()
    var installedSkillKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var entries by remember { mutableStateOf<List<ExtEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var installingUrl by remember { mutableStateOf<String?>(null) }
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

    suspend fun clientForLiveProxy(): OkHttpClient {
        val curSettings = vm.settings.first()
        val proxyUrl = ProxySupport.resolveProxyUrl(curSettings.updateProxyUrl, curSettings.globalProxyUrl)
        return buildSafeRemoteHttpClient(extensionsBaseClient, proxyUrl)
    }

    suspend fun load(src: String) {
        if (loading) return
        val trimmedUrl = src.trim()
        val parsed = trimmedUrl.toHttpUrlOrNull()
        if (parsed == null) {
            message = "扩展源 URL 格式无效，请使用 http:// 或 https://"
            messageIsError = true
            return
        }
        val urlCheck = runCatching { validateRemoteFetchUrl(parsed) }
        if (urlCheck.isFailure) {
            message = urlCheck.exceptionOrNull()?.message ?: "扩展源 URL 无效"
            messageIsError = true
            return
        }
        loading = true
        message = null
        messageIsError = false
        try {
            val client = clientForLiveProxy()
            val loadResult = try {
                val body = executeBoundedGet(client, parsed, MAX_EXT_RESPONSE_BYTES)
                val list = withContext(Dispatchers.Default) {
                    val arr = Json.parseToJsonElement(body) as? JsonArray ?: return@withContext emptyList()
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
            loadResult.onSuccess { entries = it }
                .onFailure {
                    message = "清单加载失败：${it.message?.take(120)}"
                    messageIsError = true
                }
            refreshInstalledSkills()
        } finally {
            loading = false
        }
    }

    suspend fun install(entry: ExtEntry) {
        if (loading || installingUrl != null) return
        val targetUrl = entry.url.trim().toHttpUrlOrNull()
        if (targetUrl == null) {
            message = "扩展下载地址无效：仅支持 http/https"
            messageIsError = true
            return
        }
        val urlCheck = runCatching { validateRemoteFetchUrl(targetUrl) }
        if (urlCheck.isFailure) {
            message = urlCheck.exceptionOrNull()?.message ?: "扩展下载地址被安全策略拦截"
            messageIsError = true
            return
        }
        val wasInstalled = isEntryInstalled(entry)
        installingUrl = entry.url
        message = null
        messageIsError = false
        try {
            val appCtx = vm.getApplication<Application>()
            val client = clientForLiveProxy()
            val installResult = try {
                val text = executeBoundedGet(client, targetUrl, MAX_EXT_RESPONSE_BYTES)
                val installedName = withContext(Dispatchers.IO) {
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
        } finally {
            installingUrl = null
        }
    }

    LaunchedEffect(Unit) {
        refreshInstalledSkills()
        // Wait for DataStore settings hydration before first network request so user proxy is applied.
        vm.settings.first()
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
                itemsIndexed(filteredEntries, key = { idx, it -> "$idx:${it.type}:${it.name}:${it.url}" }) { _, e ->
                    val isInstalled = isEntryInstalled(e)
                    val isInstallingThis = installingUrl == e.url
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
                            Spacer(Modifier.width(8.dp))
                            if (isInstalled) {
                                OutlinedButton(
                                    onClick = { scope.launch { install(e) } },
                                    enabled = !loading && installingUrl == null,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                ) {
                                    if (isInstallingThis) {
                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Icon(Icons.Filled.Refresh, null, Modifier.size(14.dp))
                                        Spacer(Modifier.width(3.dp))
                                        Text(
                                            "重装",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            } else {
                                FilledTonalButton(
                                    onClick = { scope.launch { install(e) } },
                                    enabled = !loading && installingUrl == null,
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    if (isInstallingThis) {
                                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                    } else {
                                        Text(
                                            "安装",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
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
        var previewJob by remember(item.url) { mutableStateOf<Job?>(null) }

        DisposableEffect(item.url) {
            onDispose {
                previewJob?.cancel()
                previewJob = null
            }
        }

        AlertDialog(
            onDismissRequest = {
                previewJob?.cancel()
                previewJob = null
                inspecting = null
            },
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
                                if (parsed == null) {
                                    previewError = "无效的下载地址"
                                    return@OutlinedButton
                                }
                                val urlCheck = runCatching { validateRemoteFetchUrl(parsed) }
                                if (urlCheck.isFailure) {
                                    previewError = urlCheck.exceptionOrNull()?.message ?: "下载地址被安全策略拦截"
                                    return@OutlinedButton
                                }
                                previewJob?.cancel()
                                previewLoading = true
                                previewError = null
                                previewJob = scope.launch {
                                    try {
                                        val client = clientForLiveProxy()
                                        val res = try {
                                            Result.success(executeBoundedGet(client, parsed, MAX_EXT_RESPONSE_BYTES))
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (t: Throwable) {
                                            Result.failure(t)
                                        }
                                        if (inspecting === item) {
                                            res.fold(
                                                onSuccess = { previewText = it },
                                                onFailure = { previewError = "预览加载失败：${it.message?.take(100)}" },
                                            )
                                        }
                                    } finally {
                                        if (inspecting === item) {
                                            previewLoading = false
                                        }
                                    }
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
                    enabled = !loading && installingUrl == null,
                    onClick = {
                        val target = item
                        previewJob?.cancel()
                        previewJob = null
                        inspecting = null
                        scope.launch { install(target) }
                    },
                ) {
                    Text(if (itemInstalled) "重装/更新" else "安装")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        previewJob?.cancel()
                        previewJob = null
                        inspecting = null
                    },
                ) { Text("关闭") }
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
