package cn.adgry.maling.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.provider.McpClient
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull

private val mcpInspectorJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    prettyPrint = true
}

private sealed interface McpProbeState {
    data object Loading : McpProbeState
    data class Connected(
        val elapsedMs: Long,
        val sessionId: String?,
        val tools: List<McpClient.McpToolInfo>,
    ) : McpProbeState
    data class Error(
        val elapsedMs: Long,
        val message: String,
        val hint: String,
    ) : McpProbeState
}

private data class ToolRunResult(
    val output: String,
    val elapsedMs: Long,
    val isError: Boolean,
)

/** 根据 MCP 工具的 inputSchema 自动生成可编辑的合法 JSON 参数骨架 */
internal fun buildArgsSkeletonFromSchema(inputSchema: String): String {
    val root = runCatching { mcpInspectorJson.parseToJsonElement(inputSchema) as? JsonObject }.getOrNull()
        ?: return "{}"
    val props = root["properties"] as? JsonObject ?: return "{}"
    if (props.isEmpty()) return "{}"
    val requiredKeys = (root["required"] as? JsonArray)
        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        ?.filter { it in props }
        .orEmpty()
    val chosenKeys = if (requiredKeys.isNotEmpty()) requiredKeys else props.keys.take(4)
    val skeleton = buildJsonObject {
        for (key in chosenKeys) {
            val propObj = props[key] as? JsonObject
            val enumArr = propObj?.get("enum") as? JsonArray
            val firstEnum = enumArr?.firstOrNull()
            val defaultVal = propObj?.get("default")
            val typeStr = (propObj?.get("type") as? JsonPrimitive)?.contentOrNull?.lowercase()
            val value = when {
                defaultVal != null -> defaultVal
                firstEnum != null -> firstEnum
                typeStr == "integer" || typeStr == "number" -> JsonPrimitive(0)
                typeStr == "boolean" -> JsonPrimitive(false)
                typeStr == "array" -> buildJsonArray {}
                typeStr == "object" -> buildJsonObject {}
                else -> JsonPrimitive("")
            }
            put(key, value)
        }
    }
    return runCatching { mcpInspectorJson.encodeToString(JsonObject.serializer(), skeleton) }
        .getOrDefault("{}")
}

private fun prettyFormatJsonSchema(raw: String): String {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return "{}"
    return runCatching {
        val el = mcpInspectorJson.parseToJsonElement(trimmed)
        mcpInspectorJson.encodeToString(kotlinx.serialization.json.JsonElement.serializer(), el)
    }.getOrDefault(trimmed)
}

private fun diagnosticHintForMcpError(rawMessage: String, protocol: String): String {
    val lower = rawMessage.lowercase()
    return when {
        "401" in lower || "403" in lower || "unauthorized" in lower ->
            "服务端拒绝鉴权：请检查自定义头（如 Authorization: Bearer ...）是否完整有效。"
        "404" in lower || "405" in lower ->
            "端点路径或传输协议不匹配：可尝试切换 Streamable / SSE 协议模式，或核对完整路径。"
        "timeout" in lower || "超时" in rawMessage || "failed to connect" in lower || "refused" in lower ->
            "网络连接超时或被拒绝：请确认服务已启动、地址可达，或检查「全局代理」配置。"
        "sse" in lower || protocol.equals("sse", ignoreCase = true) ->
            "SSE 握手异常：请确认端点支持标准 MCP /sse 事件流并返回同源消息端点。"
        else ->
            "请核对 MCP 端点 URL、协议模式（自动 / Streamable / SSE）及自定义鉴权头。"
    }
}

/**
 * 交互式 MCP 服务器健康检测与工具在线试跑面板（Claude Mobile 1:1 暖纸/暖炭/AMOLED 风格）。
 * 打开即自动执行 `initialize` + `listTools`（全部在 Dispatchers.IO 执行并支持取消），
 * 展示延迟与工具数、可展开 JSON Schema，并支持直接填写 JSON 参数在线调用 `McpClient.callTool`。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun McpInspectorSheet(
    server: McpClient.McpServerConfig,
    globalProxyUrl: String = "",
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val codeFont = LocalCodeFontFamily.current
    val editorialFont = LocalEditorialFontFamily.current
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var probeTrigger by remember(server.id) { mutableIntStateOf(0) }
    var probeState by remember(server.id) { mutableStateOf<McpProbeState>(McpProbeState.Loading) }
    var toolQuery by remember(server.id) { mutableStateOf("") }

    val runningJobs = remember(server.id) { mutableStateMapOf<String, Job>() }
    val runResults = remember(server.id) { mutableStateMapOf<String, ToolRunResult>() }

    // 面板关闭时立即取消所有在途试跑任务
    DisposableEffect(server.id) {
        onDispose {
            runningJobs.values.forEach { it.cancel() }
            runningJobs.clear()
        }
    }

    // 自动探测：打开面板或点击「重新检测」时先取消/清理旧任务，再在 25s 超时预算内执行 initialize + listTools
    LaunchedEffect(server.id, server.url, server.protocol, server.headers, globalProxyUrl, probeTrigger) {
        runningJobs.values.forEach { it.cancel() }
        runningJobs.clear()
        runResults.clear()
        probeState = McpProbeState.Loading
        val startNs = System.nanoTime()
        try {
            val outcome = withTimeout(25_000L) {
                withContext(Dispatchers.IO) {
                    if (probeTrigger > 0) {
                        McpClient.closeSession(server.id)
                    }
                    val initRes = McpClient.initialize(server, proxyUrl = globalProxyUrl)
                    if (initRes.isFailure) {
                        val err = initRes.exceptionOrNull()
                        if (err is CancellationException) throw err
                        val msg = err?.message?.takeIf { it.isNotBlank() } ?: "握手初始化失败"
                        val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                        return@withContext McpProbeState.Error(
                            elapsedMs = ms,
                            message = msg,
                            hint = diagnosticHintForMcpError(msg, server.protocol),
                        )
                    }
                    val sid = initRes.getOrNull()
                    val listRes = McpClient.listTools(server, sessionId = sid, proxyUrl = globalProxyUrl)
                    val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                    listRes.fold(
                        onSuccess = { tools ->
                            McpProbeState.Connected(
                                elapsedMs = ms,
                                sessionId = sid,
                                tools = tools.distinctBy { it.name },
                            )
                        },
                        onFailure = { err ->
                            if (err is CancellationException) throw err
                            val msg = err.message?.takeIf { it.isNotBlank() } ?: "拉取工具清单失败"
                            McpProbeState.Error(
                                elapsedMs = ms,
                                message = msg,
                                hint = diagnosticHintForMcpError(msg, server.protocol),
                            )
                        },
                    )
                }
            }
            probeState = outcome
        } catch (_: TimeoutCancellationException) {
            val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            probeState = McpProbeState.Error(
                elapsedMs = ms,
                message = "连接检测超时（25s）",
                hint = diagnosticHintForMcpError("timeout", server.protocol),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Throwable) {
            val ms = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
            val msg = e.message?.takeIf { it.isNotBlank() } ?: "连接检测异常"
            probeState = McpProbeState.Error(
                elapsedMs = ms,
                message = msg,
                hint = diagnosticHintForMcpError(msg, server.protocol),
            )
        }
    }

    fun copyTextSync(label: String, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java)
        cm?.setPrimaryClip(ClipData.newPlainText(label, text))
        Haptics.tick(view)
        Toast.makeText(context, "已复制$label", Toast.LENGTH_SHORT).show()
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            // ============ 顶部标题 + 重新检测 + 关闭 ============
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = server.name.ifBlank { "MCP 服务器" },
                        fontFamily = editorialFont,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    val protoLabel = when (server.protocol.lowercase()) {
                        "sse" -> "SSE"
                        "streamable" -> "Streamable"
                        else -> "自动"
                    }
                    Text(
                        text = "[$protoLabel] ${server.url}",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = codeFont,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(
                    onClick = {
                        Haptics.tick(view)
                        probeTrigger++
                    },
                    enabled = probeState !is McpProbeState.Loading,
                    shape = RoundedCornerShape(999.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("重新检测", style = MaterialTheme.typography.labelMedium)
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Filled.Close, contentDescription = "关闭", modifier = Modifier.size(20.dp))
                }
            }

            Spacer(Modifier.height(10.dp))

            // ============ 实时健康状态卡 ============
            ClaudeCardSurface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
            ) {
                when (val st = probeState) {
                    is McpProbeState.Loading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp),
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "正在握手并拉取 MCP 工具清单…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    is McpProbeState.Connected -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(14.dp),
                        ) {
                            Icon(
                                Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已连接 · ${st.elapsedMs} ms · ${st.tools.size} 个工具",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontFamily = codeFont,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                if (!st.sessionId.isNullOrBlank()) {
                                    Text(
                                        text = "Session: ${st.sessionId.take(28)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = codeFont,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }

                    is McpProbeState.Error -> {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(14.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Filled.ErrorOutline,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "连接失败 · ${st.elapsedMs} ms",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontFamily = codeFont,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            Text(
                                text = st.message,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = codeFont,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = st.hint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            // ============ 工具列表 + 在线试跑 ============
            val connected = probeState as? McpProbeState.Connected
            if (connected != null) {
                if (connected.tools.size >= 5) {
                    ClaudeSearchPill(
                        value = toolQuery,
                        onValueChange = { toolQuery = it },
                        placeholder = "筛选 ${connected.tools.size} 个 MCP 工具…",
                    )
                    Spacer(Modifier.height(8.dp))
                }

                val filteredTools = remember(connected.tools, toolQuery) {
                    val q = toolQuery.trim()
                    if (q.isEmpty()) connected.tools
                    else connected.tools.filter {
                        it.name.contains(q, ignoreCase = true) || it.description.contains(q, ignoreCase = true)
                    }
                }

                if (filteredTools.isEmpty()) {
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp),
                    ) {
                        Text(
                            text = if (connected.tools.isEmpty()) "该服务器当前未暴露任何工具" else "未找到匹配的 MCP 工具",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 520.dp),
                    ) {
                        itemsIndexed(filteredTools, key = { idx, t -> "$idx:${t.name}" }) { _, tool ->
                            McpToolPlaygroundCard(
                                tool = tool,
                                isAmoled = isAmoled,
                                isRunning = runningJobs[tool.name]?.isActive == true,
                                lastResult = runResults[tool.name],
                                onCopy = { label, text -> copyTextSync(label, text) },
                                onRun = { argsJson ->
                                    Haptics.tick(view)
                                    runningJobs[tool.name]?.cancel()
                                    lateinit var job: Job
                                    job = scope.launch(start = CoroutineStart.LAZY) {
                                        val t0 = System.nanoTime()
                                        try {
                                            val rawOut = withContext(Dispatchers.IO) {
                                                McpClient.callTool(
                                                    cfg = server,
                                                    toolName = tool.name,
                                                    argsJson = argsJson,
                                                    sessionId = connected.sessionId,
                                                    proxyUrl = globalProxyUrl,
                                                )
                                            }
                                            val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                                            val isErr = rawOut.startsWith("ERROR", ignoreCase = true)
                                            runResults[tool.name] = ToolRunResult(
                                                output = rawOut.ifBlank { "(空输出)" },
                                                elapsedMs = ms,
                                                isError = isErr,
                                            )
                                            if (isErr) Haptics.reject(view) else Haptics.confirm(view)
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (e: Throwable) {
                                            val ms = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
                                            runResults[tool.name] = ToolRunResult(
                                                output = "ERROR: ${e.message ?: "调用异常"}",
                                                elapsedMs = ms,
                                                isError = true,
                                            )
                                            Haptics.reject(view)
                                        } finally {
                                            if (runningJobs[tool.name] === job) {
                                                runningJobs.remove(tool.name)
                                            }
                                        }
                                    }
                                    runningJobs[tool.name] = job
                                    job.start()
                                },
                            )
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun McpToolPlaygroundCard(
    tool: McpClient.McpToolInfo,
    isAmoled: Boolean,
    isRunning: Boolean,
    lastResult: ToolRunResult?,
    onCopy: (label: String, text: String) -> Unit,
    onRun: (argsJson: String) -> Unit,
) {
    val codeFont = LocalCodeFontFamily.current
    val prettySchema = remember(tool.inputSchema) { prettyFormatJsonSchema(tool.inputSchema) }
    val defaultSkeleton = remember(tool.inputSchema) { buildArgsSkeletonFromSchema(tool.inputSchema) }

    var showSchema by remember(tool.name) { mutableStateOf(false) }
    var expandFullSchema by remember(tool.name) { mutableStateOf(false) }
    var showPlayground by remember(tool.name) { mutableStateOf(false) }
    var expandFullOutput by remember(tool.name, lastResult) { mutableStateOf(false) }
    var argsText by remember(tool.name, defaultSkeleton) { mutableStateOf(defaultSkeleton) }
    val schemaLineCount = remember(prettySchema) { prettySchema.count { it == '\n' } + 1 }

    val jsonSyntaxError = remember(argsText) {
        val t = argsText.trim()
        if (t.isEmpty()) null
        else {
            val parsed = runCatching { mcpInspectorJson.parseToJsonElement(t) }.getOrNull()
            when {
                parsed == null -> "JSON 语法错误，请检查括号与引号"
                parsed !is JsonObject -> "参数必须为 JSON 对象（例如 {\"key\": \"value\"}）"
                else -> null
            }
        }
    }

    val codeBg = if (isAmoled) Color(0xFF1A1A18) else MaterialTheme.colorScheme.surfaceContainerHigh

    ClaudeCardSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        selected = showPlayground,
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = tool.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = codeFont,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (tool.description.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = tool.description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (showSchema || showPlayground) 12 else 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ClaudeFilterChip(
                    selected = showSchema,
                    onClick = { showSchema = !showSchema },
                    label = "Schema",
                    leadingIcon = {
                        Icon(
                            if (showSchema) Icons.Filled.ExpandLess else Icons.Filled.Code,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                )
                ClaudeFilterChip(
                    selected = showPlayground,
                    onClick = { showPlayground = !showPlayground },
                    label = "在线试跑",
                    leadingIcon = {
                        Icon(
                            if (showPlayground) Icons.Filled.ExpandLess else Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                    },
                )
            }

            // ============ 可展开 JSON Schema ============
            AnimatedVisibility(visible = showSchema) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "Input JSON Schema",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = { onCopy("Schema", prettySchema) },
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("复制", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    Surface(
                        color = codeBg,
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SelectionContainer {
                                Text(
                                    text = prettySchema,
                                    fontFamily = codeFont,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = if (expandFullSchema) Int.MAX_VALUE else 10,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .horizontalScroll(rememberScrollState())
                                        .padding(10.dp),
                                )
                            }
                            if (schemaLineCount > 10) {
                                TextButton(
                                    onClick = { expandFullSchema = !expandFullSchema },
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp),
                                    modifier = Modifier.align(Alignment.End),
                                ) {
                                    Text(
                                        text = if (expandFullSchema) "收起" else "展开全部（$schemaLineCount 行）",
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // ============ 在线试跑面板 ============
            AnimatedVisibility(visible = showPlayground) {
                Column(modifier = Modifier.padding(top = 10.dp)) {
                    HorizontalDivider(
                        thickness = 0.5.dp,
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = "调用参数（JSON）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedTextField(
                        value = argsText,
                        onValueChange = { argsText = it },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = codeFont, fontSize = 12.sp),
                        isError = jsonSyntaxError != null,
                        supportingText = jsonSyntaxError?.let { err ->
                            { Text(err, style = MaterialTheme.typography.labelSmall) }
                        },
                        minLines = 2,
                        maxLines = 8,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        TextButton(
                            onClick = { argsText = defaultSkeleton },
                            enabled = !isRunning && argsText != defaultSkeleton,
                        ) {
                            Text("重置模板", style = MaterialTheme.typography.labelMedium)
                        }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { onRun(argsText.trim().ifEmpty { "{}" }) },
                            enabled = !isRunning && jsonSyntaxError == null,
                            shape = RoundedCornerShape(999.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary,
                            ),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                        ) {
                            if (isRunning) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(14.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                                Spacer(Modifier.width(6.dp))
                                Text("运行中…", style = MaterialTheme.typography.labelMedium)
                            } else {
                                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("运行", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }

                    // ============ 试跑结果展示 ============
                    if (lastResult != null) {
                        Spacer(Modifier.height(10.dp))
                        val statusColor = if (lastResult.isError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(
                                if (lastResult.isError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                                contentDescription = null,
                                tint = statusColor,
                                modifier = Modifier.size(15.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = (if (lastResult.isError) "调用失败" else "调用成功") + " · ${lastResult.elapsedMs} ms",
                                style = MaterialTheme.typography.labelMedium,
                                fontFamily = codeFont,
                                color = statusColor,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onCopy("结果", lastResult.output) },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("复制结果", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        val outputLineCount = remember(lastResult.output) { lastResult.output.count { it == '\n' } + 1 }
                        val outputNeedsExpand = outputLineCount > 12 || lastResult.output.length > 600
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(codeBg, RoundedCornerShape(10.dp))
                                .padding(10.dp),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                SelectionContainer {
                                    Text(
                                        text = lastResult.output,
                                        fontFamily = codeFont,
                                        fontSize = 11.5.sp,
                                        lineHeight = 17.sp,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = if (expandFullOutput) Int.MAX_VALUE else 12,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                if (outputNeedsExpand) {
                                    TextButton(
                                        onClick = { expandFullOutput = !expandFullOutput },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                                        modifier = Modifier.align(Alignment.End),
                                    ) {
                                        Text(
                                            text = if (expandFullOutput) "收起" else "展开全部",
                                            style = MaterialTheme.typography.labelSmall,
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
}
