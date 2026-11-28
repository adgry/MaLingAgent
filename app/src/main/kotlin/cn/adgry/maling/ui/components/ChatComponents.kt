package cn.adgry.maling.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.WorkspaceFileDetector
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private val Mono = FontFamily.Monospace

/** 输入栏已选附件项（工作区文件或导入图片） */
data class ChatAttachment(
    val label: String,
    val relPath: String,
    val file: File? = null,
    val isImage: Boolean = false,
)

// ============ 用户消息：rikkahub 式右侧主色气泡 ============
@Composable
fun UserBubble(
    msg: Message,
    nick: String = "我",
    onLongClick: () -> Unit = {},
    onPreviewFile: ((File) -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            // 随消息发送的图片缩略图（IO 线程解析路径，仅显示工作区内真实存在的文件）
            if (msg.imagePaths.isNotEmpty()) {
                val files by produceState<List<File>>(initialValue = emptyList(), msg.imagePaths) {
                    value = withContext(Dispatchers.IO) {
                        val root = runCatching { cn.adgry.maling.tools.BuiltinTools.workspaceRoot().canonicalFile }.getOrNull()
                        if (root == null) emptyList()
                        else msg.imagePaths.mapNotNull { rel ->
                            runCatching { File(root, rel).canonicalFile }.getOrNull()
                        }.filter { it.path.startsWith(root.path + File.separator) && it.isFile }
                    }
                }
                if (files.isNotEmpty()) {
                    Row(
                        Modifier.widthIn(max = 340.dp).horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        files.forEach { f ->
                            AsyncImage(
                                model = f,
                                contentDescription = f.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(120.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .then(
                                        if (onPreviewFile != null) Modifier.clickable { onPreviewFile(f) }
                                        else Modifier,
                                    ),
                            )
                        }
                    }
                }
            }
            DynamicBubble(
                text = msg.content,
                backgroundColor = MaterialTheme.colorScheme.primaryContainer,
                textColor = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 2000,
                modifier = Modifier.widthIn(max = 340.dp),
                onLongClick = onLongClick,
            )
        }
    }
}

// ============ AI 消息：全宽 + 头像 + 流式光标（rikkahub 布局） ============
@Composable
fun AssistantMessage(msg: Message, showAvatar: Boolean = true) {
    Row(Modifier.fillMaxWidth()) {
        if (showAvatar) {
            Box(
                Modifier
                    .padding(end = 10.dp, top = 2.dp)
                    .size(30.dp)
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Filled.AutoAwesome,
                    null,
                    Modifier.size(17.dp),
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
        }
        Column(Modifier.weight(1f)) {
            if (!msg.thinking.isNullOrBlank()) ThinkingBlock(msg.thinking!!)
            if (msg.content.isBlank() && msg.toolCalls.isEmpty() && msg.thinking.isNullOrBlank()) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClaudeSpark(sparkSize = 18.dp, animate = true)
                    Text("思考中…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else if (msg.content.isNotBlank()) {
                Text(
                    msg.content + if (msg.toolStatus == ToolStatus.RUNNING) " ▍" else "",
                    Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
        }
    }
}

// ============ 思考块（rikkahub 式细边框折叠） ============
/** Claude 风格星芒：12 根陶土橙放射线逐根伸缩（思考中动画 / 静态星标两用，自绘无外部素材） */
@Composable
fun ClaudeSpark(modifier: Modifier = Modifier, sparkSize: androidx.compose.ui.unit.Dp = 20.dp, animate: Boolean = true) {
    val progress = if (animate) {
        rememberInfiniteTransition(label = "spark")
            .animateFloat(
                initialValue = 0f,
                targetValue = 1f,
                animationSpec = infiniteRepeatable(
                    animation = tween(2400, easing = LinearEasing),
                    repeatMode = RepeatMode.Restart,
                ),
                label = "sparkPhase",
            ).value
    } else 0f
    androidx.compose.foundation.Canvas(modifier.size(sparkSize)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val rOuter = size.minDimension / 2f
        val rInner = rOuter * 0.22f
        val twoPi = (2.0 * Math.PI).toFloat()
        val stroke = 1.6.dp.toPx()
        for (i in 0 until 12) {
            val phase = (progress + i / 12f) % 1f
            val pulse = 0.5f + 0.5f * kotlin.math.sin(phase * twoPi)
            val r = rInner + (rOuter - rInner) * (0.55f + 0.45f * pulse)
            val a = i * (twoPi / 12f)
            drawLine(
                color = Color(0xFFD97757).copy(alpha = 0.35f + 0.65f * pulse),
                start = androidx.compose.ui.geometry.Offset(cx + kotlin.math.cos(a) * rInner, cy + kotlin.math.sin(a) * rInner),
                end = androidx.compose.ui.geometry.Offset(cx + kotlin.math.cos(a) * r, cy + kotlin.math.sin(a) * r),
                strokeWidth = stroke,
                cap = androidx.compose.ui.graphics.StrokeCap.Round,
            )
        }
    }
}

@Composable
fun ThinkingBlock(text: String) {
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier.fillMaxWidth().animateContentSize().padding(bottom = 6.dp),
    ) {
        Column(Modifier.clickable { expanded = !expanded }.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(
                    Icons.Filled.Psychology,
                    null,
                    Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.tertiary,
                )
                Text(
                    if (expanded) "思考过程" else "已深度思考",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    null,
                    Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ============ 工具卡片（Operit 式：专属图标 + 名称 + 参数摘要 + 状态） ============
private fun toolIconOf(name: String): ImageVector = when {
    name.startsWith("fs_") -> Icons.Filled.Description
    name == "python_run" || name == "node_run" -> Icons.Filled.Code
    name == "http_request" -> Icons.Filled.Public
    name == "web_search" -> Icons.Filled.Search
    name.contains("image_generate") -> Icons.Filled.Image
    name.contains("video") -> Icons.Filled.PlayArrow
    name.startsWith("clipboard") -> Icons.Filled.ContentCopy
    name.startsWith("app_") -> Icons.Filled.Apps
    name == "screenshot_take" -> Icons.Filled.CameraAlt
    name.startsWith("calendar") -> Icons.Filled.DateRange
    name == "notify_post" || name == "alarm_set" -> Icons.Filled.Notifications
    name == "wifi_state" -> Icons.Filled.Wifi
    else -> Icons.Filled.Terminal
}

@Composable
fun ToolCard(
    msg: Message,
    argsJson: String = "",
    live: Boolean = true,
    workspaceRoot: File? = null,
    onPreviewFile: ((File) -> Unit)? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    val status = msg.toolStatus
    val result = msg.toolResult
    // 仅在会话活跃且工具执行中才启动流光无限动画（已完成卡片零帧率/电量消耗）
    val running = live && status == ToolStatus.RUNNING
    val tc1 = MaterialTheme.colorScheme.primary
    val tc2 = MaterialTheme.colorScheme.tertiary
    val cardBorder = if (running) {
        val breath = rememberInfiniteTransition(label = "tool")
        val toff by breath.animateFloat(
            initialValue = 0f,
            targetValue = 400f,
            animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
            label = "toff",
        )
        val toolBrush = androidx.compose.ui.graphics.Brush.linearGradient(
            colors = listOf(tc1, tc2, tc1),
            start = androidx.compose.ui.geometry.Offset(toff - 400f, 0f),
            end = androidx.compose.ui.geometry.Offset(toff, 0f),
        )
        BorderStroke(1.dp, toolBrush)
    } else {
        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        ),
        border = cardBorder,
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier.fillMaxWidth().animateContentSize().padding(vertical = 2.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
            ) {
                Icon(
                    toolIconOf(msg.toolName ?: ""),
                    null,
                    Modifier.size(16.dp),
                    tint = when (status) {
                        ToolStatus.ERROR -> MaterialTheme.colorScheme.error
                        ToolStatus.DENIED -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.primary
                    },
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        msg.toolName ?: "tool",
                        style = MaterialTheme.typography.labelLarge,
                        fontFamily = Mono,
                    )
                    if (!expanded && argsJson.isNotBlank() && argsJson != "{}") {
                        Text(
                            argsJson.replace(Regex("\\s+"), " ").let { if (it.length > 48) it.take(48) + "…" else it },
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = Mono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            maxLines = 1,
                        )
                    }
                }
                when (status) {
                    ToolStatus.RUNNING ->
                        if (live) ClaudeSpark(Modifier.size(14.dp), sparkSize = 14.dp, animate = true)
                        else Icon(Icons.Filled.Close, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> {
                        if (msg.toolMs > 0) {
                            val sec = msg.toolMs / 1000.0
                            Text(
                                if (sec >= 60) String.format("%.1fm", sec / 60) else String.format("%.1fs", sec),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = Mono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                            )
                            Spacer(Modifier.width(4.dp))
                        }
                        when (status) {
                            ToolStatus.PENDING ->
                                Icon(Icons.Filled.Schedule, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            ToolStatus.AWAITING_APPROVAL ->
                                Icon(Icons.Filled.Warning, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.tertiary)
                            ToolStatus.DONE -> Icon(Icons.Filled.CheckCircle, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.primary)
                            ToolStatus.ERROR -> Icon(Icons.Filled.ErrorOutline, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.error)
                            ToolStatus.DENIED -> Icon(Icons.Filled.Block, null, Modifier.size(13.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            else -> {}
                        }
                    }
                }
                if (expanded) Icon(Icons.Filled.ExpandLess, "收起", Modifier.size(14.dp))
                else Icon(Icons.Filled.ExpandMore, "展开", Modifier.size(14.dp))
            }
            if (!expanded && !result.isNullOrBlank()) {
                Text(
                    run {
                        val lines = result.lineSequence().filter { it.isNotBlank() }.toList()
                        val first = lines.firstOrNull() ?: ""
                        if (first.length > 56 || lines.size > 1) first.take(56) + "…" else first
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = Mono,
                    color = if (status == ToolStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            if (status == ToolStatus.DONE) {
                MediaPreview(result)
                if (onPreviewFile != null) {
                    val effectiveRoot = remember(workspaceRoot) {
                        workspaceRoot ?: runCatching { cn.adgry.maling.tools.BuiltinTools.workspaceRoot() }.getOrNull()
                    }
                    val detectedFiles by produceState<List<File>>(
                        initialValue = emptyList(),
                        msg.toolName,
                        argsJson,
                        result,
                        effectiveRoot,
                    ) {
                        value = if (effectiveRoot != null) {
                            withContext(Dispatchers.IO) {
                                WorkspaceFileDetector.detectInToolCall(
                                    toolName = msg.toolName ?: "",
                                    argsJson = argsJson,
                                    result = result,
                                    workspaceRoot = effectiveRoot,
                                )
                            }
                        } else {
                            emptyList()
                        }
                    }
                    if (effectiveRoot != null && detectedFiles.isNotEmpty()) {
                        WorkspaceFileChips(
                            files = detectedFiles,
                            workspaceRoot = effectiveRoot,
                            onPreview = onPreviewFile,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                }
            }
            if (expanded) {
                if (argsJson.isNotBlank() && argsJson != "{}") {
                    Text(
                        "参数",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(top = 6.dp),
                    )
                    Text(
                        argsJson.take(1200),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                result?.let {
                    Text(
                        it.take(3000),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = Mono,
                        fontSize = 11.sp,
                        color = if (status == ToolStatus.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

// ============ 审批卡片 ============
@Composable
fun ApprovalCard(
    reason: String,
    toolName: String,
    argsJson: String = "",
    onAllow: () -> Unit,
    onAlwaysAllow: () -> Unit,
    onDeny: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Warning, null, Modifier.size(16.dp))
                Text("权限确认 · $toolName", style = MaterialTheme.typography.titleSmall)
            }
            Spacer(Modifier.padding(3.dp))
            Text(reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
            if (argsJson.isNotBlank()) {
                Spacer(Modifier.padding(2.dp))
                var showArgs by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (showArgs) "▾ 参数" else "▸ 参数",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.clickable { showArgs = !showArgs },
                    )
                }
                if (showArgs) {
                    Text(
                        argsJson.take(400),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth().background(
                            MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f),
                            RoundedCornerShape(6.dp),
                        ).padding(6.dp),
                    )
                }
            }
            Spacer(Modifier.padding(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp), modifier = Modifier.align(Alignment.End)) {
                TextButton(onClick = onDeny) { Text("拒绝") }
                TextButton(onClick = onAlwaysAllow) { Text("总是允许") }
                FilledIconButton(onClick = onAllow, modifier = Modifier.heightIn(min = 36.dp)) {
                    Icon(Icons.Filled.PlayArrow, "允许一次")
                }
            }
        }
    }
}

// ============ 输入栏（智能工具条 + 附件胶囊 + 联网搜索 + 模板 + 推理档位） ============
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InputBar(
    value: String,
    onValueChange: (String) -> Unit,
    onSend: () -> Unit,
    onStop: () -> Unit,
    running: Boolean,
    modelId: String,
    modelLabel: String?,
    curCtx: Int,
    effort: String,
    modelMaxCtx: Int,
    onCtx: (Int) -> Unit,
    onEffort: (String) -> Unit,
    onCompact: () -> Unit = {},
    ctxUsedPct: Int = 0,
    usageOutTokens: Int = 0,
    onPickModel: () -> Unit,
    onAttach: () -> Unit = {},
    webSearch: Boolean = false,
    onToggleWebSearch: () -> Unit = {},
    attachments: List<ChatAttachment> = emptyList(),
    onRemoveAttachment: (String) -> Unit = {},
    onOpenTemplates: () -> Unit = {},
    reasoningExpanded: Boolean = false,
    onToggleReasoning: () -> Unit = {},
) {
    val effortLevels = remember {
        listOf(
            "" to "关闭",
            "low" to "Low",
            "medium" to "Medium",
            "high" to "High",
            "xhigh" to "xHigh",
            "max" to "Max",
            "ultra" to "Ultra",
        )
    }
    val effortShort = remember(effort) {
        when (effort.lowercase()) {
            "" -> "推理"
            "low" -> "推理·Low"
            "medium" -> "推理·Med"
            "high" -> "推理·High"
            "xhigh" -> "推理·xHigh"
            "max" -> "推理·Max"
            "ultra" -> "推理·Ultra"
            else -> "推理·$effort"
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shape = MaterialTheme.shapes.extraLarge,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 8.dp)
            .padding(bottom = 6.dp),
    ) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            // 上下文占用条（仅 >=20% 显示；下限 1f 杜绝 weight(0f) 闪退）
            if (ctxUsedPct >= 20) {
                val outPct = (usageOutTokens * 100 / 4000).coerceIn(0, 30)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 3.dp),
                ) {
                    Text("上下文", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight((ctxUsedPct - outPct).coerceAtLeast(1).toFloat()).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                            if (outPct > 0) {
                                Box(Modifier.weight(outPct.coerceAtLeast(1).toFloat()).fillMaxHeight().background(MaterialTheme.colorScheme.tertiary))
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Text("$ctxUsedPct%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = onCompact, contentPadding = PaddingValues(horizontal = 8.dp)) {
                        Text("压缩", style = MaterialTheme.typography.labelSmall)
                    }
                }
            }

            // 第一行：模型选择 chip（局部可点击） + 上下文档位胶囊
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .clip(RoundedCornerShape(50))
                        .clickable { onPickModel() }
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    ModelLogo(modelId.ifBlank { modelLabel ?: "默认模型" }, 18.dp)
                    Spacer(Modifier.width(5.dp))
                    Text(
                        modelLabel?.substringAfterLast('/') ?: "选择模型",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 152.dp),
                    )
                    Icon(
                        Icons.Filled.ArrowDropDown,
                        "切换模型",
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Spacer(Modifier.weight(1f))
                // 上下文档位胶囊（不可用档位明显置灰）
                Row(
                    Modifier
                        .background(MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f), RoundedCornerShape(50))
                        .padding(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    listOf(0 to "默认", 262144 to "256k", 1048576 to "1M").forEach { (opt, label) ->
                        val support = opt == 0 || opt <= modelMaxCtx
                        val selected = curCtx == opt && support
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .alpha(if (support) 1f else 0.35f)
                                .background(if (selected) MaterialTheme.colorScheme.primary else Color.Transparent)
                                .clickable(enabled = support) { onCtx(opt) }
                                .padding(horizontal = 8.dp, vertical = 3.dp),
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }

            // 第二行：功能快捷条（联网搜索开关 / 提示词模板 / 推理档位展开）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
                // 联网搜索开关（接入 vm.toggleSessionFlag("webSearch")）
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (webSearch) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (webSearch) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)) else null,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onToggleWebSearch() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            Icons.Filled.Public,
                            "联网搜索",
                            Modifier.size(14.dp),
                            tint = if (webSearch) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (webSearch) "联网已开" else "联网",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (webSearch) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // 提示词模板快捷入口
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenTemplates() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            Icons.Filled.AutoAwesome,
                            "提示词模板",
                            Modifier.size(14.dp),
                            tint = MaterialTheme.colorScheme.tertiary,
                        )
                        Text(
                            "模板",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // 推理档位切换按钮（语义清晰，含当前档位与折叠箭头）
                val effortActive = effort.isNotBlank() || reasoningExpanded
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (effortActive) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (effort.isNotBlank()) BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)) else null,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onToggleReasoning() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            Icons.Filled.Psychology,
                            if (reasoningExpanded) "收起推理档位" else "展开推理档位",
                            Modifier.size(14.dp),
                            tint = if (effortActive) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            effortShort,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (effortActive) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Icon(
                            if (reasoningExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                            if (reasoningExpanded) "收起推理档位" else "展开推理档位",
                            Modifier.size(15.dp),
                            tint = if (effortActive) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // 展开的推理档位区：使用 FlowRow 自动折行，绝不裁切 Max/Ultra
            if (reasoningExpanded) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    effortLevels.forEach { (lv, label) ->
                        val sel = effort.equals(lv, ignoreCase = true)
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(50))
                                .background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                                .clickable { onEffort(lv) }
                                .padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text(
                                label,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            // 已选可视化附件条（支持图片缩略图与工作区文件移除）
            if (attachments.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    attachments.forEach { att ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                if (att.isImage && att.file != null) {
                                    AsyncImage(
                                        model = att.file,
                                        contentDescription = att.label,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)),
                                    )
                                } else {
                                    Icon(
                                        Icons.Filled.Description,
                                        null,
                                        Modifier.size(16.dp),
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                }
                                Text(
                                    att.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.widthIn(max = 120.dp),
                                )
                                Icon(
                                    Icons.Filled.Close,
                                    "移除附件",
                                    Modifier
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .clickable { onRemoveAttachment(att.relPath) },
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            // 输入框 + 发送/停止按钮
            val canSend = running || value.isNotBlank() || attachments.isNotEmpty()
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .padding(bottom = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                OutlinedTextField(
                    value = value,
                    onValueChange = onValueChange,
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("输入消息、/ 命令或 @ 引用文件…") },
                    maxLines = 6,
                    shape = MaterialTheme.shapes.extraLarge,
                    leadingIcon = {
                        Box(
                            Modifier
                                .size(32.dp)
                                .clip(CircleShape)
                                .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                                .clickable { onAttach() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Add,
                                "添加附件",
                                Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                FilledIconButton(
                    onClick = { if (running) onStop() else if (canSend) onSend() },
                    enabled = canSend,
                    modifier = Modifier.size(50.dp),
                    shape = CircleShape,
                    colors = if (running) {
                        IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        )
                    } else {
                        IconButtonDefaults.filledIconButtonColors()
                    },
                ) {
                    if (running) Icon(Icons.Filled.Stop, "停止生成")
                    else Icon(Icons.AutoMirrored.Filled.Send, "发送消息")
                }
            }
        }
    }
}
