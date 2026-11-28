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
import androidx.compose.foundation.layout.IntrinsicSize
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Brush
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
import androidx.compose.material.icons.filled.Memory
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.WorkspaceFileDetector
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val Mono = FontFamily.Monospace

/** 输入栏已选附件项（工作区文件或导入图片） */
data class ChatAttachment(
    val label: String,
    val relPath: String,
    val file: File? = null,
    val isImage: Boolean = false,
)

/** W6-4 单条消息的上下文钉选/排除状态胶囊（UserBubble 与 Assistant 通用） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MessageContextBadges(
    msg: Message,
    modifier: Modifier = Modifier,
) {
    if (!msg.pinnedInContext && !msg.excludedFromContext) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier,
    ) {
        if (msg.pinnedInContext) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.88f),
                shape = RoundedCornerShape(50),
            ) {
                Text(
                    text = "📌 钉选上下文",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        if (msg.excludedFromContext) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Text(
                    text = "🚫 已排除出上下文",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
}

// ============ 用户消息：rikkahub 式右侧主色气泡 ============
@Composable
fun UserBubble(
    msg: Message,
    nick: String = "我",
    onLongClick: () -> Unit = {},
    onPreviewFile: ((File) -> Unit)? = null,
) {
    val contentAlpha = if (msg.excludedFromContext) 0.55f else 1f
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            MessageContextBadges(msg)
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
                        Modifier.widthIn(max = 340.dp).horizontalScroll(rememberScrollState()).alpha(contentAlpha),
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
                modifier = Modifier.widthIn(max = 340.dp).alpha(contentAlpha),
                onLongClick = onLongClick,
            )
        }
    }
}

// ============ AI 消息：全宽 + 头像 + 流式占位（严格门控思考动画，停止后显示「已停止生成」） ============
@Composable
fun AssistantMessage(
    msg: Message,
    showAvatar: Boolean = true,
    isRunning: Boolean = false,
    isLastAssistant: Boolean = false,
) {
    val contentAlpha = if (msg.excludedFromContext) 0.55f else 1f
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
            MessageContextBadges(msg, modifier = Modifier.padding(bottom = 4.dp))
            Column(Modifier.fillMaxWidth().alpha(contentAlpha)) {
                if (!msg.thinking.isNullOrBlank()) ThinkingBlock(msg.thinking!!)
                if (msg.content.isBlank() && msg.toolCalls.isEmpty() && msg.thinking.isNullOrBlank()) {
                    if (isRunning && isLastAssistant) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ClaudeSpark(sparkSize = 18.dp, animate = true)
                            Text("思考中…", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    } else {
                        Text(
                            "（已停止生成）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        )
                    }
                } else if (msg.content.isNotBlank()) {
                    Text(
                        msg.content + if (isRunning && isLastAssistant && msg.toolStatus == ToolStatus.RUNNING) " ▍" else "",
                        Modifier.fillMaxWidth(),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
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

// ============ W4-1 可折叠多工具执行时间线卡片（>=2 个工具自动收拢，运行中/待审批自动展开） ============
private fun formatToolDuration(ms: Long): String {
    val sec = ms / 1000.0
    return if (sec >= 60.0) String.format(Locale.US, "%.1fm", sec / 60.0)
    else String.format(Locale.US, "%.1fs", sec)
}

@Composable
fun ToolExecutionTimelineCard(
    toolCalls: List<ToolCall>,
    toolResults: Map<String, Message>,
    live: Boolean,
    workspaceRoot: File? = null,
    pendingApproval: Pair<ApprovalRequest, String>? = null,
    onAllowApproval: (always: Boolean) -> Unit = {},
    onDenyApproval: () -> Unit = {},
    onPreviewFile: ((File) -> Unit)? = null,
) {
    val statuses = toolCalls.map { tc ->
        val msg = toolResults[tc.id]
        val isPendingApp = pendingApproval?.first?.toolCall?.id == tc.id
        when {
            isPendingApp -> ToolStatus.AWAITING_APPROVAL
            msg != null -> msg.toolStatus
            live -> ToolStatus.PENDING
            else -> ToolStatus.DONE
        }
    }
    val hasActiveApproval = pendingApproval != null && toolCalls.any { it.id == pendingApproval.first.toolCall.id }
    val hasRunning = live && statuses.any { it == ToolStatus.RUNNING || it == ToolStatus.PENDING || it == ToolStatus.AWAITING_APPROVAL }
    val doneCount = statuses.count { it == ToolStatus.DONE || it == ToolStatus.ERROR || it == ToolStatus.DENIED }
    val errorCount = statuses.count { it == ToolStatus.ERROR }
    val totalMs = toolCalls.sumOf { toolResults[it.id]?.toolMs ?: 0L }

    var userExpanded by remember(toolCalls.firstOrNull()?.id) { mutableStateOf<Boolean?>(null) }
    var prevActive by remember(toolCalls.firstOrNull()?.id) { mutableStateOf(hasRunning || hasActiveApproval) }
    LaunchedEffect(hasRunning, hasActiveApproval) {
        val nowActive = hasRunning || hasActiveApproval
        if (prevActive && !nowActive) {
            // 全部完成后自动收起，保持对话流清爽
            userExpanded = null
        }
        prevActive = nowActive
    }
    val expanded = hasActiveApproval || (userExpanded ?: hasRunning)

    val summaryNames = remember(toolCalls) {
        val counts = LinkedHashMap<String, Int>()
        toolCalls.forEach { tc -> counts[tc.name] = (counts[tc.name] ?: 0) + 1 }
        counts.entries.joinToString(" → ") { (name, count) -> if (count > 1) "$name ×$count" else name }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
        border = BorderStroke(
            1.dp,
            if (hasRunning || hasActiveApproval) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
        ),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth().animateContentSize().padding(vertical = 3.dp),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { userExpanded = !expanded }
                    .padding(vertical = 2.dp),
            ) {
                when {
                    hasActiveApproval -> Icon(
                        Icons.Filled.Warning,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.tertiary,
                    )
                    hasRunning -> ClaudeSpark(Modifier.size(15.dp), sparkSize = 15.dp, animate = true)
                    errorCount > 0 -> Icon(
                        Icons.Filled.ErrorOutline,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                    else -> Icon(
                        Icons.Filled.CheckCircle,
                        null,
                        Modifier.size(16.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        buildString {
                            if (hasActiveApproval) append("等待权限审批 · ${pendingApproval?.first?.toolCall?.name.orEmpty()}")
                            else if (hasRunning) append("正在执行工具（$doneCount/${toolCalls.size}）")
                            else append("已执行 ${toolCalls.size} 个工具")
                            if (!hasRunning && totalMs > 0L) append(" · ${formatToolDuration(totalMs)}")
                            if (errorCount > 0) append(" · $errorCount 项失败")
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!expanded) {
                        Text(
                            summaryNames,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = Mono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(Modifier.width(6.dp))
                // 紧凑状态点条
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    statuses.take(8).forEach { st ->
                        val dotColor = when (st) {
                            ToolStatus.DONE -> MaterialTheme.colorScheme.primary
                            ToolStatus.ERROR -> MaterialTheme.colorScheme.error
                            ToolStatus.RUNNING -> MaterialTheme.colorScheme.tertiary
                            ToolStatus.AWAITING_APPROVAL -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.outlineVariant
                        }
                        Box(Modifier.size(6.dp).clip(CircleShape).background(dotColor))
                    }
                }
                Spacer(Modifier.width(4.dp))
                Icon(
                    if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                    if (expanded) "收起工具时间线" else "展开工具时间线",
                    Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (expanded) {
                Spacer(Modifier.height(6.dp))
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    toolCalls.forEachIndexed { index, tc ->
                        val toolMsg = toolResults[tc.id]
                        val st = statuses[index]
                        val dotColor = when (st) {
                            ToolStatus.DONE -> MaterialTheme.colorScheme.primary
                            ToolStatus.ERROR -> MaterialTheme.colorScheme.error
                            ToolStatus.RUNNING, ToolStatus.AWAITING_APPROVAL -> MaterialTheme.colorScheme.tertiary
                            else -> MaterialTheme.colorScheme.outlineVariant
                        }
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                            // 左侧竖向时间线轨道
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.width(14.dp).fillMaxHeight(),
                            ) {
                                Spacer(Modifier.height(14.dp))
                                Box(Modifier.size(7.dp).clip(CircleShape).background(dotColor))
                                if (index < toolCalls.lastIndex) {
                                    Box(
                                        Modifier
                                            .width(1.5.dp)
                                            .weight(1f)
                                            .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                                    )
                                }
                            }
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f)) {
                                ToolCard(
                                    msg = toolMsg ?: Message(
                                        id = tc.id,
                                        role = "tool",
                                        toolCallId = tc.id,
                                        toolName = tc.name,
                                        toolStatus = ToolStatus.PENDING,
                                    ),
                                    argsJson = tc.argsJson,
                                    live = live,
                                    workspaceRoot = workspaceRoot,
                                    onPreviewFile = onPreviewFile,
                                )
                                if (pendingApproval != null && pendingApproval.first.toolCall.id == tc.id) {
                                    Spacer(Modifier.height(4.dp))
                                    ApprovalCard(
                                        reason = pendingApproval.first.reason,
                                        toolName = tc.name,
                                        argsJson = tc.argsJson,
                                        onAllow = { onAllowApproval(false) },
                                        onAlwaysAllow = { onAllowApproval(true) },
                                        onDeny = onDenyApproval,
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                // 收起状态下仍直出媒体结果（生图/视频）与工作区文件 chips，方便一触预览
                toolCalls.forEach { tc ->
                    val tm = toolResults[tc.id]
                    if (tm != null && tm.toolStatus == ToolStatus.DONE) {
                        MediaPreview(tm.toolResult)
                    }
                }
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
                        val argsPreview = remember(argsJson) {
                            val collapsed = argsJson.replace(Regex("\\s+"), " ")
                            if (collapsed.length > 48) collapsed.take(48) + "…" else collapsed
                        }
                        Text(
                            argsPreview,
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
                            Text(
                                formatToolDuration(msg.toolMs),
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
                val previewLine = remember(result) {
                    val head = result.lineSequence().filter { it.isNotBlank() }.take(2).toList()
                    val first = head.firstOrNull().orEmpty()
                    if (first.length > 56 || head.size > 1) first.take(56) + "…" else first
                }
                Text(
                    previewLine,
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

// ============ 审批卡片（清晰带文字主按钮 + 多行省略防断词） ============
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
                Icon(Icons.Filled.Warning, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
                Text(
                    "权限确认 · $toolName",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (argsJson.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                var showArgs by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        if (showArgs) "▾ 查看参数" else "▸ 查看参数",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.clickable { showArgs = !showArgs },
                    )
                }
                if (showArgs) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        argsJson.take(400),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = Mono),
                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.25f),
                                RoundedCornerShape(8.dp),
                            )
                            .padding(8.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onDeny,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text("拒绝", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(
                    onClick = onAlwaysAllow,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text("总是允许", style = MaterialTheme.typography.labelMedium)
                }
                Button(
                    onClick = onAllow,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    modifier = Modifier.heightIn(min = 34.dp),
                ) {
                    Text("允许一次", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

// ============ 输入栏（智能工具条 + 附件胶囊 + 长粘贴转附件 + 联网搜索 + 模板 + 推理档位） ============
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
    showSavePasteChip: Boolean = false,
    pasteSuggestedName: String = "",
    onSavePasteAsAttachment: () -> Unit = {},
    onOpenContextInspector: () -> Unit = {},
    onAnnotateAttachment: (ChatAttachment) -> Unit = {},
    onStartArena: (() -> Unit)? = null,
    workspaceRagEnabled: Boolean = false,
    onOpenKnowledgeBase: (() -> Unit)? = null,
    sessionEffortOverride: String? = null,
    thinkingBudgetOverride: Int? = null,
    onSessionEffortOverride: ((String?) -> Unit)? = null,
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
    val sessionEffortLevels = remember {
        listOf<Pair<String?, String>>(
            null to "跟随全局",
            "off" to "关",
            "minimal" to "极简",
            "low" to "低",
            "medium" to "中",
            "high" to "高",
            "xhigh" to "极高",
            "max" to "极限",
        )
    }
    fun shortEffortLabel(level: String): String = when (level.lowercase()) {
        "off" -> "关"
        "minimal" -> "极简"
        "low" -> "低"
        "medium" -> "中"
        "high" -> "高"
        "xhigh" -> "极高"
        "max" -> "极限"
        "ultra" -> "Ultra"
        else -> level
    }
    val effortShort = remember(effort, sessionEffortOverride, thinkingBudgetOverride, onSessionEffortOverride != null) {
        if (onSessionEffortOverride != null) {
            val budgetTag = thinkingBudgetOverride?.takeIf { it > 0 }?.let { b ->
                if (!sessionEffortOverride.equals("off", ignoreCase = true)) {
                    if (b >= 1024 && b % 1024 == 0) "·${b / 1024}k" else "·$b"
                } else {
                    ""
                }
            }.orEmpty()
            when {
                sessionEffortOverride == null -> {
                    val g = effort.trim().lowercase()
                    if (g.isEmpty() || g == "off") "推理$budgetTag" else "推理·${shortEffortLabel(g)}$budgetTag"
                }
                sessionEffortOverride.equals("off", ignoreCase = true) -> "推理·关"
                else -> "推理·${shortEffortLabel(sessionEffortOverride)}$budgetTag"
            }
        } else {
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
            if (ctxUsedPct >= 20) {
                val totalUsed = ctxUsedPct.coerceIn(1, 100)
                val outPct = (usageOutTokens * 100 / 4000).coerceIn(0, (totalUsed / 2).coerceAtMost(30))
                val inPct = (totalUsed - outPct).coerceAtLeast(1)
                val remainPct = (100 - inPct - outPct).coerceAtLeast(0)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenContextInspector() }
                        .padding(horizontal = 16.dp, vertical = 3.dp),
                ) {
                    Text("上下文", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.weight(1f).height(5.dp).clip(RoundedCornerShape(3.dp)).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                        Row(Modifier.fillMaxSize()) {
                            Box(Modifier.weight(inPct.toFloat()).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
                            if (outPct > 0) {
                                Box(Modifier.weight(outPct.toFloat()).fillMaxHeight().background(MaterialTheme.colorScheme.tertiary))
                            }
                            if (remainPct > 0) {
                                Spacer(Modifier.weight(remainPct.toFloat()))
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

            // 第一行：模型选择 chip + 上下文档位胶囊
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

            // 第二行：功能快捷条（联网搜索开关 / @知识库 / 提示词模板 / 推理档位展开 / 上下文 / 对比）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
            ) {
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

                // W10-2 离线工作区知识库快捷入口（高亮表示当前会话已开启本地 BM25 检索）
                if (onOpenKnowledgeBase != null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = if (workspaceRagEnabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = if (workspaceRagEnabled) BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)) else null,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable { onOpenKnowledgeBase() },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                Icons.Filled.Description,
                                "工作区知识库",
                                Modifier.size(14.dp),
                                tint = if (workspaceRagEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                if (workspaceRagEnabled) "@知识库已开" else "@知识库",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (workspaceRagEnabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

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

                val effectiveEffort = if (onSessionEffortOverride != null) {
                    sessionEffortOverride ?: effort
                } else {
                    effort
                }
                val effortEnabled = effectiveEffort.isNotBlank() && !effectiveEffort.equals("off", ignoreCase = true)
                val effortActive = effortEnabled || reasoningExpanded
                val effortBordered = effortEnabled || (onSessionEffortOverride != null && (sessionEffortOverride != null || thinkingBudgetOverride != null))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (effortActive) MaterialTheme.colorScheme.tertiaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (effortBordered) BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f)) else null,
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
                            tint = if (effortActive) MaterialTheme.colorScheme.onTertiaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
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

                // W4-3 上下文预算检查器快捷徽章（点击随时展开堆叠 Token 构成）
                val ctxWarn = ctxUsedPct >= 70
                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (ctxWarn) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .clickable { onOpenContextInspector() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            Icons.Filled.Memory,
                            "上下文占用",
                            Modifier.size(14.dp),
                            tint = if (ctxWarn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            if (ctxUsedPct > 0) "占用 $ctxUsedPct%" else "上下文",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (ctxWarn) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                // W6-1 双模型同屏对比快捷入口（存在 >=2 个启用模型时展示）
                if (onStartArena != null) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .alpha(if (running) 0.45f else 1f)
                            .clickable(enabled = !running) { onStartArena() },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.CompareArrows,
                                "双模型对比",
                                Modifier.size(14.dp),
                                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                            Text(
                                "对比",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        }
                    }
                }
            }

            if (reasoningExpanded) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 5.dp),
                ) {
                    if (onSessionEffortOverride != null) {
                        sessionEffortLevels.forEach { (lv, label) ->
                            val sel = if (lv == null) {
                                sessionEffortOverride == null
                            } else {
                                sessionEffortOverride.equals(lv, ignoreCase = true)
                            }
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .clickable { onSessionEffortOverride(lv) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (sel) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    } else {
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
            }

            // W4-5 长文本智能粘贴防护：超 2000 字一键转为工作区附件
            if (showSavePasteChip && value.length > 2000) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.85f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .padding(horizontal = 12.dp, vertical = 4.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSavePasteAsAttachment() },
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            Icons.Filled.Description,
                            null,
                            Modifier.size(15.dp),
                            tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        )
                        Text(
                            "存为附件 (${pasteSuggestedName.ifBlank { "paste.txt" }}) · ${value.length} 字",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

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
                        val canAnnotate = att.isImage && att.file != null
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(12.dp))
                                .then(if (canAnnotate) Modifier.clickable { onAnnotateAttachment(att) } else Modifier),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                if (canAnnotate) {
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
                                    modifier = Modifier.widthIn(max = 110.dp),
                                )
                                if (canAnnotate) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(50),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .clickable { onAnnotateAttachment(att) },
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.Brush,
                                                "标注图片",
                                                Modifier.size(11.dp),
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                            Text(
                                                "标注",
                                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            )
                                        }
                                    }
                                }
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
