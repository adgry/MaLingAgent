package cn.adgry.maling.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.QueuedPrompt
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.agent.PromptEnhanceMode
import cn.adgry.maling.data.Message
import cn.adgry.maling.data.ToolCall
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.ArtifactKind
import cn.adgry.maling.preview.WorkspaceFileDetector
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private val Mono: FontFamily
    @Composable get() = LocalCodeFontFamily.current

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

// ============ 用户消息：Claude Mobile 暖中性石色柔和胶囊（无尖角尾翼、长消息默认 6 行自动折叠 + 渐隐展开） ============
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun UserBubble(
    msg: Message,
    nick: String = "我",
    onLongClick: () -> Unit = {},
    onPreviewFile: ((File) -> Unit)? = null,
    searchQuery: String = "",
) {
    val view = LocalView.current
    val contentAlpha = if (msg.excludedFromContext) 0.55f else 1f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val bubbleBg = if (isAmoled) Color(0xFF1A1A18) else MaterialTheme.colorScheme.surfaceContainerHigh
    val bubbleFg = MaterialTheme.colorScheme.onSurface
    val totalLines = remember(msg.id, msg.content) {
        if (msg.content.isEmpty()) 0 else msg.content.count { it == '\n' } + 1
    }
    val maybeCollapsible = remember(msg.id, msg.content) {
        msg.content.length > 180 || msg.content.count { it == '\n' } >= 6
    }
    var userExpanded by remember(msg.id) { mutableStateOf(false) }
    var hasVisualOverflow by remember(msg.id, msg.content) { mutableStateOf(false) }
    val searchForceExpand = searchQuery.isNotBlank() && msg.content.contains(searchQuery, ignoreCase = true)
    val shouldLimitLines = maybeCollapsible && !userExpanded && !searchForceExpand
    val showCollapseControl = maybeCollapsible && !searchForceExpand && (userExpanded || hasVisualOverflow)
    val isCollapsed = shouldLimitLines && hasVisualOverflow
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
                                    .clip(RoundedCornerShape(14.dp))
                                    .then(
                                        if (onPreviewFile != null) Modifier.clickable { onPreviewFile(f) }
                                        else Modifier,
                                    ),
                            )
                        }
                    }
                }
            }
            if (!maybeCollapsible) {
                DynamicBubble(
                    text = msg.content,
                    backgroundColor = bubbleBg,
                    textColor = bubbleFg,
                    maxLines = 2000,
                    modifier = Modifier.widthIn(max = 340.dp).alpha(contentAlpha),
                    onLongClick = onLongClick,
                )
            } else {
                Surface(
                    color = bubbleBg,
                    contentColor = bubbleFg,
                    shape = RoundedCornerShape(20.dp),
                    tonalElevation = 0.dp,
                    modifier = Modifier
                        .widthIn(max = 340.dp)
                        .alpha(contentAlpha)
                        .clip(RoundedCornerShape(20.dp))
                        .combinedClickable(
                            onClick = {},
                            onLongClick = onLongClick,
                        )
                        .animateContentSize(),
                ) {
                    Column {
                        Box {
                            Text(
                                text = msg.content,
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 15.5.sp,
                                    lineHeight = 23.sp,
                                ),
                                color = bubbleFg,
                                maxLines = if (shouldLimitLines) 6 else Int.MAX_VALUE,
                                overflow = TextOverflow.Ellipsis,
                                onTextLayout = { layout ->
                                    if (shouldLimitLines) {
                                        hasVisualOverflow = layout.hasVisualOverflow
                                    }
                                },
                                modifier = Modifier.padding(
                                    start = 15.dp,
                                    end = 15.dp,
                                    top = 10.dp,
                                    bottom = if (isCollapsed) 14.dp else if (showCollapseControl) 8.dp else 10.dp,
                                ),
                            )
                            if (isCollapsed) {
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(28.dp)
                                        .background(
                                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                                colors = listOf(Color.Transparent, bubbleBg),
                                            ),
                                        ),
                                )
                            }
                        }
                        if (showCollapseControl) {
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        Haptics.tick(view)
                                        userExpanded = !userExpanded
                                    }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                val expandLabel = if (totalLines >= 6) {
                                    "展开全文 · $totalLines 行"
                                } else {
                                    "展开全文 · ${msg.content.length} 字"
                                }
                                Text(
                                    text = if (isCollapsed) expandLabel else "收起",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                Spacer(Modifier.width(3.dp))
                                Icon(
                                    imageVector = if (isCollapsed) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                                    contentDescription = if (isCollapsed) "展开全文" else "收起",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============ W22 Claude Mobile 用户提问分支切换条（< 2 / 2 >） ============
@Composable
fun ClaudeUserBranchBar(
    currentIndex: Int,
    totalCount: Int,
    enabled: Boolean,
    onSwitch: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (totalCount <= 1) return
    val view = LocalView.current
    val codeFont = LocalCodeFontFamily.current
    val clampedIndex = currentIndex.coerceIn(0, totalCount - 1)
    val canPrev = enabled && clampedIndex > 0
    val canNext = enabled && clampedIndex < totalCount - 1
    val activeTint = MaterialTheme.colorScheme.onSurfaceVariant
    val disabledTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        modifier = modifier,
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 36.dp, height = 32.dp)
                .clip(CircleShape)
                .clickable(enabled = canPrev) {
                    Haptics.tick(view)
                    onSwitch(-1)
                },
        ) {
            Icon(
                imageVector = Icons.Filled.ChevronLeft,
                contentDescription = "上一个分支",
                tint = if (canPrev) activeTint else disabledTint,
                modifier = Modifier.size(16.dp),
            )
        }
        Text(
            text = "${clampedIndex + 1} / $totalCount",
            style = MaterialTheme.typography.labelSmall.copy(
                fontFamily = codeFont,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Medium,
            ),
            color = if (enabled) activeTint else disabledTint,
            maxLines = 1,
            softWrap = false,
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(width = 36.dp, height = 32.dp)
                .clip(CircleShape)
                .clickable(enabled = canNext) {
                    Haptics.tick(view)
                    onSwitch(1)
                },
        ) {
            Icon(
                imageVector = Icons.Filled.ChevronRight,
                contentDescription = "下一个分支",
                tint = if (canNext) activeTint else disabledTint,
                modifier = Modifier.size(16.dp),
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
    val sparkAccent = MaterialTheme.colorScheme.primary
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
                color = sparkAccent.copy(alpha = 0.35f + 0.65f * pulse),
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

    ClaudeCardSurface(
        selected = hasRunning || hasActiveApproval,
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

    ClaudeCardSurface(
        selected = running,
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
    ClaudeCardSurface(
        selected = true,
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Filled.Warning, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                Text(
                    "权限确认 · $toolName",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                reason,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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

// ============ W18/W20 Claude Mobile 类型感知内联成品卡片 v2（类型图标 + 行数元数据 + 复制源码 + 预览微胶囊） ============
@Composable
fun ClaudeArtifactCard(
    title: String,
    kindLabel: String,
    versionLabel: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ArtifactKind = ArtifactKind.CODE,
    lineCount: Int = 0,
    onCopySource: (() -> Unit)? = null,
) {
    val kindIcon = when (kind) {
        ArtifactKind.HTML -> Icons.Filled.Language
        ArtifactKind.MERMAID -> Icons.Filled.AccountTree
        ArtifactKind.SVG -> Icons.Filled.Brush
        ArtifactKind.MARKDOWN -> Icons.Filled.Description
        ArtifactKind.CODE -> Icons.Filled.Code
    }
    val isVisualKind = kind == ArtifactKind.HTML || kind == ArtifactKind.SVG || kind == ArtifactKind.MERMAID
    val subtitle = remember(kindLabel, versionLabel, lineCount) {
        listOf(
            kindLabel.trim(),
            versionLabel.trim(),
            if (lineCount > 0) "$lineCount 行" else "",
        )
            .filter { it.isNotEmpty() }
            .joinToString(" · ")
            .ifBlank { "点击打开成品画布" }
    }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 10.dp, top = 10.dp, bottom = 10.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            ) {
                Icon(
                    imageVector = kindIcon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title.ifBlank { "未命名成品" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onCopySource != null) {
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(36.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onCopySource),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "复制源码",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (isVisualKind) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                    tonalElevation = 0.dp,
                ) {
                    Text(
                        text = "预览",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 11.sp,
                            fontWeight = FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = "打开成品",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

// ============ W20 Claude Mobile 暖石色工作区文件附件胶囊（替代偏冷淡紫徽章，零主线程 stat I/O） ============
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClaudeWorkspaceFileChips(
    files: List<File>,
    workspaceRoot: File,
    onPreview: (File) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (files.isEmpty()) return
    val codeFont = LocalCodeFontFamily.current
    val duplicateNames = remember(files) {
        files.groupingBy { it.name }.eachCount().filterValues { it > 1 }.keys
    }
    val displayNames by produceState<Map<String, String>>(
        initialValue = emptyMap(),
        files,
        duplicateNames,
        workspaceRoot.absolutePath,
    ) {
        value = if (duplicateNames.isEmpty()) {
            emptyMap()
        } else {
            withContext(Dispatchers.IO) {
                val rootCanon = runCatching { workspaceRoot.canonicalFile }.getOrNull() ?: return@withContext emptyMap()
                files.filter { it.name in duplicateNames }.associate { f ->
                    val label = runCatching { f.canonicalFile.relativeTo(rootCanon).invariantSeparatorsPath }
                        .getOrElse { f.name }
                    f.absolutePath to label
                }
            }
        }
    }

    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        files.forEach { file ->
            val extBadge = remember(file.name) {
                file.extension.trim().uppercase(Locale.ROOT).take(5).ifBlank { "FILE" }
            }
            val displayName = displayNames[file.absolutePath] ?: file.name
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                tonalElevation = 0.dp,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onPreview(file) },
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(5.dp))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                    ) {
                        Text(
                            text = extBadge,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = codeFont,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 200.dp),
                    )
                }
            }
        }
    }
}

// ============ W18 Claude Mobile 极简单色图标操作栏（Copy / Regen / Star / TTS / More + 版本切换 + 静默统计） ============
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClaudeAssistantActionBar(
    isBookmarked: Boolean,
    isSpeaking: Boolean,
    canRegen: Boolean,
    statsCaption: String,
    onCopy: () -> Unit,
    onRegenerate: () -> Unit,
    onToggleBookmark: () -> Unit,
    onToggleSpeak: () -> Unit,
    onMore: () -> Unit,
    versionBar: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val mutedIconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
    val disabledIconTint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.32f)
    val activeTint = MaterialTheme.colorScheme.primary

    @Composable
    fun MinimalIconBtn(
        icon: ImageVector,
        contentDescription: String,
        enabled: Boolean = true,
        highlighted: Boolean = false,
        onClick: () -> Unit,
    ) {
        val tint = when {
            !enabled -> disabledIconTint
            highlighted -> activeTint
            else -> mutedIconTint
        }
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = tint,
                modifier = Modifier.size(18.dp),
            )
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth(),
        ) {
            MinimalIconBtn(
                icon = Icons.Filled.ContentCopy,
                contentDescription = "复制",
                onClick = onCopy,
            )
            MinimalIconBtn(
                icon = Icons.Filled.Refresh,
                contentDescription = "重新生成",
                enabled = canRegen,
                onClick = onRegenerate,
            )
            MinimalIconBtn(
                icon = if (isBookmarked) Icons.Filled.Star else Icons.Filled.StarBorder,
                contentDescription = if (isBookmarked) "取消收藏" else "收藏",
                highlighted = isBookmarked,
                onClick = onToggleBookmark,
            )
            MinimalIconBtn(
                icon = if (isSpeaking) Icons.Filled.StopCircle else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = if (isSpeaking) "停止朗读" else "朗读",
                highlighted = isSpeaking,
                onClick = onToggleSpeak,
            )
            MinimalIconBtn(
                icon = Icons.Filled.MoreHoriz,
                contentDescription = "更多操作",
                onClick = onMore,
            )
            if (versionBar != null) {
                versionBar()
            }
        }
        if (statsCaption.isNotBlank()) {
            Text(
                text = statsCaption,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

// ============ W18 Claude Mobile 统一悬浮输入卡片（无边框 BasicTextField + 单行底栏 + 「+」工具与附件抽屉） ============
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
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
    modelDisplayName: String = "",
    onModelClick: (() -> Unit)? = null,
    onOpenWorkflows: (() -> Unit)? = null,
    onOpenToolProfile: (() -> Unit)? = null,
    activeToolProfileLabel: String = "",
    onPickGallery: (() -> Unit)? = null,
    onTakePhoto: (() -> Unit)? = null,
    onPickWorkspaceFile: (() -> Unit)? = null,
    onSendHighReasoning: (() -> Unit)? = null,
    onEnqueue: (() -> Unit)? = null,
    isEnhancing: Boolean = false,
    selectedEnhanceMode: PromptEnhanceMode = PromptEnhanceMode.POLISH,
    onSelectEnhanceMode: ((PromptEnhanceMode) -> Unit)? = null,
    onEnhancePrompt: (() -> Unit)? = null,
    onCancelEnhance: (() -> Unit)? = null,
) {
    var showToolsSheet by remember { mutableStateOf(false) }
    var showSendMenu by remember { mutableStateOf(false) }
    var showEnhanceMenu by remember { mutableStateOf(false) }
    val sendView = LocalView.current
    val toolsSheetScope = rememberCoroutineScope()
    val codeFont = LocalCodeFontFamily.current
    val accentColor = MaterialTheme.colorScheme.primary

    val effortLevels = remember {
        listOf(
            "" to "关闭",
            "low" to "低",
            "medium" to "中",
            "high" to "高",
            "xhigh" to "极高",
            "max" to "极限",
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

    val effectiveEffort = if (onSessionEffortOverride != null) {
        sessionEffortOverride ?: effort
    } else {
        effort
    }
    val effortEnabled = effectiveEffort.isNotBlank() && !effectiveEffort.equals("off", ignoreCase = true)
    val effortHighlighted = effortEnabled || reasoningExpanded

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val cardBg = when {
        isAmoled -> Color(0xFF141412)
        isDark -> Color(0xFF30302E)
        else -> Color(0xFFFFFFFF)
    }
    val cardBorderColor = MaterialTheme.colorScheme.outlineVariant

    val resolvedModelName = remember(modelDisplayName, modelLabel) {
        modelDisplayName.trim().ifBlank {
            modelLabel?.substringAfterLast('/').orEmpty().trim()
        }.ifBlank { "选择模型" }
    }
    val resolvedModelClick = onModelClick ?: onPickModel

    Surface(
        color = cardBg,
        shape = RoundedCornerShape(26.dp),
        tonalElevation = 0.dp,
        shadowElevation = if (isDark) 0.dp else 2.dp,
        border = BorderStroke(1.dp, cardBorderColor),
        modifier = Modifier
            .fillMaxWidth()
            .imePadding()
            .padding(horizontal = 12.dp)
            .padding(bottom = 8.dp),
    ) {
        Column(Modifier.fillMaxWidth().animateContentSize()) {
            // 仅上下文占用 >= 50% 时显示极细进度条（保持平时 100% 干净）
            if (ctxUsedPct >= 50) {
                val totalUsed = ctxUsedPct.coerceIn(1, 100)
                val outPct = (usageOutTokens * 100 / 4000).coerceIn(0, (totalUsed / 2).coerceAtMost(30))
                val inPct = (totalUsed - outPct).coerceAtLeast(1)
                val remainPct = (100 - inPct - outPct).coerceAtLeast(0)
                val warn = ctxUsedPct >= 75
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onOpenContextInspector() }
                        .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 2.dp),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Box(
                            Modifier
                                .weight(1f)
                                .height(2.dp)
                                .clip(RoundedCornerShape(1.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        ) {
                            Row(Modifier.fillMaxSize()) {
                                Box(
                                    Modifier
                                        .weight(inPct.toFloat())
                                        .fillMaxHeight()
                                        .background(if (warn) MaterialTheme.colorScheme.error else accentColor),
                                )
                                if (outPct > 0) {
                                    Box(
                                        Modifier
                                            .weight(outPct.toFloat())
                                            .fillMaxHeight()
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                                    )
                                }
                                if (remainPct > 0) {
                                    Spacer(Modifier.weight(remainPct.toFloat()))
                                }
                            }
                        }
                        Text(
                            text = "上下文 $ctxUsedPct%",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                            color = if (warn) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                        )
                        if (warn) {
                            Text(
                                text = "压缩",
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp, fontWeight = FontWeight.Medium),
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { onCompact() }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            // 长文本智能粘贴防护（超 2000 字一键转为工作区附件）
            if (showSavePasteChip && value.length > 2000) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .padding(start = 14.dp, end = 14.dp, top = 8.dp)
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
                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        Text(
                            "存为附件 (${pasteSuggestedName.ifBlank { "paste.txt" }}) · ${value.length} 字",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // 已选图片与工作区文件附件胶囊（仅非空时显示）
            if (attachments.isNotEmpty()) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, top = 10.dp, bottom = 2.dp),
                ) {
                    attachments.forEach { att ->
                        val canAnnotate = att.isImage && att.file != null
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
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
                                    color = MaterialTheme.colorScheme.onSurface,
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

            // 无边框极简输入区（padding 内置于 decorationBox，确保整张输入框卡片均可点击聚焦）
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 16.sp,
                    lineHeight = 23.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(accentColor),
                minLines = 1,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                    ) {
                        if (value.isEmpty()) {
                            Text(
                                text = "向码灵提问…",
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontSize = 16.sp,
                                    lineHeight = 23.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        innerTextField()
                    }
                },
            )

            // 静默激活能力微胶囊条（仅开启联网/@知识库/工具方案时浮现，避免 360dp 窄屏在底栏内被挤压）
            val hasActiveMicroChips = webSearch || (workspaceRagEnabled && onOpenKnowledgeBase != null) || activeToolProfileLabel.isNotBlank()
            if (hasActiveMicroChips) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(start = 14.dp, end = 14.dp, bottom = 4.dp),
                ) {
                    if (webSearch) {
                        ComposerActiveMicroChip(
                            label = "联网搜索",
                            accent = true,
                            onClick = onToggleWebSearch,
                        )
                    }
                    if (workspaceRagEnabled && onOpenKnowledgeBase != null) {
                        ComposerActiveMicroChip(
                            label = "@知识库",
                            accent = true,
                            onClick = onOpenKnowledgeBase,
                        )
                    }
                    if (activeToolProfileLabel.isNotBlank()) {
                        ComposerActiveMicroChip(
                            label = activeToolProfileLabel,
                            accent = false,
                            onClick = { onOpenToolProfile?.invoke() ?: run { showToolsSheet = true } },
                        )
                    }
                }
            }

            // 推理档位内联单行展开条（点击思考图标时平滑展开）
            if (reasoningExpanded) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 12.dp, vertical = 4.dp),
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
                                    .background(
                                        if (sel) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    )
                                    .border(
                                        width = if (sel) 1.dp else 0.dp,
                                        color = if (sel) accentColor.copy(alpha = 0.55f) else Color.Transparent,
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable { onSessionEffortOverride(lv) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    } else {
                        effortLevels.forEach { (lv, label) ->
                            val sel = effort.equals(lv, ignoreCase = true)
                            Box(
                                Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(
                                        if (sel) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    )
                                    .border(
                                        width = if (sel) 1.dp else 0.dp,
                                        color = if (sel) accentColor.copy(alpha = 0.55f) else Color.Transparent,
                                        shape = RoundedCornerShape(50),
                                    )
                                    .clickable { onEffort(lv) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (sel) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }
                    thinkingBudgetOverride?.takeIf { it > 0 && !sessionEffortOverride.equals("off", ignoreCase = true) }?.let { b ->
                        val budgetText = if (b >= 1024 && b % 1024 == 0) "${b / 1024}k" else "$b"
                        Text(
                            text = "预算 $budgetText",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = codeFont,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }

            // 单行精简底栏（44dp）：左「+」「深度思考」；右「模型名 ⌄」+ 34dp 圆形主色发送/停止按钮
            val canSend = running || value.isNotBlank() || attachments.isNotEmpty()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(start = 8.dp, end = 8.dp, top = 2.dp, bottom = 8.dp),
            ) {
                // 左侧控制区
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    // 「+」打开 Claude 风格工具与附件抽屉
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable { showToolsSheet = true },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = "工具与附件",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(21.dp),
                        )
                    }

                    // 思考/推理开关图标（激活态使用 onPrimaryContainer 确保 Light/Dark 双主题 >= 7:1 AA 对比度）
                    Box(
                        contentAlignment = Alignment.Center,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .background(
                                if (effortHighlighted) MaterialTheme.colorScheme.primaryContainer
                                else Color.Transparent,
                            )
                            .clickable { onToggleReasoning() },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.AutoAwesome,
                            contentDescription = if (reasoningExpanded) "收起推理档位" else "展开推理档位",
                            tint = if (effortHighlighted) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }

                    // W30 一键提示词润色（输入 >=4 字符且非斜杠命令且空闲时显示；润色中切换为动画 Starburst，点击可取消）
                    val showEnhanceBtn = (isEnhancing && onCancelEnhance != null) ||
                        (onEnhancePrompt != null && !running && value.trim().length >= 4 && !value.trimStart().startsWith("/"))
                    if (showEnhanceBtn) {
                        Box {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isEnhancing) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.72f)
                                        else Color.Transparent,
                                    )
                                    .combinedClickable(
                                        onClick = {
                                            Haptics.tick(sendView)
                                            if (isEnhancing) onCancelEnhance?.invoke() else onEnhancePrompt?.invoke()
                                        },
                                        onLongClick = if (!isEnhancing && onSelectEnhanceMode != null) {
                                            {
                                                Haptics.longPress(sendView)
                                                showEnhanceMenu = true
                                            }
                                        } else {
                                            null
                                        },
                                    ),
                            ) {
                                if (isEnhancing) {
                                    ClaudeStarburstMark(size = 14.dp, animate = true)
                                } else {
                                    Icon(
                                        imageVector = Icons.Outlined.AutoFixHigh,
                                        contentDescription = "一键润色提示词（长按切换模式）",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                            DropdownMenu(
                                expanded = showEnhanceMenu,
                                onDismissRequest = { showEnhanceMenu = false },
                            ) {
                                PromptEnhanceMode.entries.forEach { mode ->
                                    val chosen = mode == selectedEnhanceMode
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                text = if (chosen) "${mode.label} · 当前" else mode.label,
                                                fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal,
                                                color = if (chosen) accentColor else MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                imageVector = Icons.Outlined.AutoFixHigh,
                                                contentDescription = null,
                                                tint = if (chosen) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        onClick = {
                                            showEnhanceMenu = false
                                            onSelectEnhanceMode?.invoke(mode)
                                            onEnhancePrompt?.invoke()
                                        },
                                    )
                                }
                            }
                        }
                    }
                }

                // 右侧：紧凑模型选择器 +（运行中非空草稿时）「↑ 排队」胶囊 + 34dp 圆形主色发送 / 停止按钮
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { resolvedModelClick() }
                            .padding(horizontal = 6.dp, vertical = 6.dp),
                    ) {
                        Text(
                            text = resolvedModelName,
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = if (running && value.isNotBlank()) 96.dp else 148.dp),
                        )
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = "切换模型",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(16.dp),
                        )
                    }

                    if (running && (value.isNotBlank() || attachments.isNotEmpty()) && onEnqueue != null) {
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = accentColor,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                            tonalElevation = 0.dp,
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .clip(RoundedCornerShape(50))
                                .clickable {
                                    Haptics.tick(sendView)
                                    onEnqueue()
                                },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ArrowUpward,
                                    contentDescription = "加入排队",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = "排队",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        }
                    }

                    val sendBg = when {
                        running -> accentColor
                        canSend -> accentColor
                        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.72f)
                    }
                    val sendFg = if (running || canSend) {
                        MaterialTheme.colorScheme.onPrimary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                    }
                    val canLongPressSend = !running && value.isNotBlank() &&
                        (onSendHighReasoning != null || onStartArena != null)
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = sendBg,
                            tonalElevation = 0.dp,
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .combinedClickable(
                                    enabled = canSend,
                                    onClick = { if (running) onStop() else onSend() },
                                    onLongClick = if (canLongPressSend) {
                                        {
                                            Haptics.longPress(sendView)
                                            showSendMenu = true
                                        }
                                    } else {
                                        null
                                    },
                                ),
                        ) {
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.fillMaxSize()) {
                                Icon(
                                    imageVector = if (running) Icons.Filled.Stop else Icons.Filled.ArrowUpward,
                                    contentDescription = if (running) "停止生成" else "发送消息",
                                    tint = sendFg,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                        DropdownMenu(
                            expanded = showSendMenu,
                            onDismissRequest = { showSendMenu = false },
                        ) {
                            if (onSendHighReasoning != null) {
                                DropdownMenuItem(
                                    text = { Text("高推理深度发送") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Filled.AutoAwesome,
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        showSendMenu = false
                                        onSendHighReasoning()
                                    },
                                )
                            }
                            if (onStartArena != null) {
                                DropdownMenuItem(
                                    text = { Text("双模型盲测对比 (Arena)") },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    },
                                    onClick = {
                                        showSendMenu = false
                                        onStartArena()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Claude 风格「+」工具与附件统一抽屉（先 await hide() 再弹出次级弹层，杜绝 Android 16 叠窗竞态）
    if (showToolsSheet) {
        val toolsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        fun dismissThen(action: () -> Unit) {
            toolsSheetScope.launch {
                try {
                    toolsSheetState.hide()
                } finally {
                    showToolsSheet = false
                }
                action()
            }
        }
        ModalBottomSheet(
            onDismissRequest = { showToolsSheet = false },
            sheetState = toolsSheetState,
            containerColor = claudeSheetContainerColor(),
            tonalElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "工具与附件",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontFamily = LocalEditorialFontFamily.current,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )

                // 1. 附件入口（相册 / 拍照 / 工作区文件）
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    ComposerSheetTile(
                        icon = Icons.Filled.Image,
                        label = "相册",
                        onClick = { dismissThen { (onPickGallery ?: onAttach)() } },
                        modifier = Modifier.weight(1f),
                    )
                    ComposerSheetTile(
                        icon = Icons.Filled.CameraAlt,
                        label = "拍照",
                        onClick = { dismissThen { (onTakePhoto ?: onAttach)() } },
                        modifier = Modifier.weight(1f),
                    )
                    ComposerSheetTile(
                        icon = Icons.Filled.Folder,
                        label = "工作区文件",
                        onClick = { dismissThen { (onPickWorkspaceFile ?: onAttach)() } },
                        modifier = Modifier.weight(1f),
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))

                // 2. 会话开关与上下文控制
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onToggleWebSearch() }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            Icons.Filled.Public,
                            null,
                            Modifier.size(20.dp),
                            tint = if (webSearch) accentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(Modifier.weight(1f)) {
                            Text("联网搜索", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface)
                            Text(
                                "允许实时检索网页信息",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Switch(checked = webSearch, onCheckedChange = { onToggleWebSearch() })
                    }

                    if (onOpenKnowledgeBase != null) {
                        ComposerSheetRow(
                            icon = Icons.Filled.Description,
                            title = "@知识库（离线工作区检索）",
                            subtitle = if (workspaceRagEnabled) "当前会话已自动注入相关文档片段" else "本地 BM25 索引工作区 PDF / Office / 代码",
                            trailingBadge = if (workspaceRagEnabled) "已开" else null,
                            accent = workspaceRagEnabled,
                            onClick = { dismissThen(onOpenKnowledgeBase) },
                        )
                    }

                    if (onOpenToolProfile != null) {
                        ComposerSheetRow(
                            icon = Icons.Filled.Tune,
                            title = "工具集方案",
                            subtitle = "切换纯对话 / 轻办公 / 编程开发等权限档位",
                            trailingBadge = activeToolProfileLabel.ifBlank { "跟随全局" },
                            accent = activeToolProfileLabel.isNotBlank(),
                            onClick = { dismissThen(onOpenToolProfile) },
                        )
                    }

                    // 上下文档位快速切换 + 占用检查器
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            Icons.Filled.Memory,
                            null,
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = "上下文窗口",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        Row(
                            modifier = Modifier
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(50))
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
                                        .padding(horizontal = 9.dp, vertical = 4.dp),
                                ) {
                                    Text(
                                        text = label,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }

                    ComposerSheetRow(
                        icon = Icons.Filled.Memory,
                        title = "上下文占用详情",
                        subtitle = if (ctxUsedPct > 0) "当前估算已占 $ctxUsedPct% · 查看钉选/压缩" else "查看消息 Token 占比与钉选文件",
                        trailingBadge = if (ctxUsedPct > 0) "$ctxUsedPct%" else null,
                        accent = ctxUsedPct >= 75,
                        onClick = { dismissThen(onOpenContextInspector) },
                    )
                }

                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f))

                // 3. 效率工具（提示词模板 / 多步工作流 / 双模型竞技）
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ComposerSheetRow(
                        icon = Icons.Filled.AutoAwesome,
                        title = "提示词模板",
                        subtitle = "一键套用常用分析、翻译与代码审查模板",
                        onClick = { dismissThen(onOpenTemplates) },
                    )
                    if (onOpenWorkflows != null) {
                        ComposerSheetRow(
                            icon = Icons.Filled.Bolt,
                            title = "多步工作流",
                            subtitle = "自动串联多轮智能体步骤与产物接力",
                            onClick = { dismissThen(onOpenWorkflows) },
                        )
                    }
                    if (onStartArena != null) {
                        ComposerSheetRow(
                            icon = Icons.AutoMirrored.Filled.CompareArrows,
                            title = "双模型竞技对比",
                            subtitle = if (running) "当前生成中，完成后可发起对比" else "同屏并行对比两款模型回复与耗时",
                            enabled = !running,
                            onClick = { dismissThen(onStartArena) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposerActiveMicroChip(
    label: String,
    accent: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(50),
        color = if (accent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
            color = if (accent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ComposerSheetTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 14.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun ComposerSheetRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    trailingBadge: String? = null,
    accent: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (accent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (!trailingBadge.isNullOrBlank()) {
            Surface(
                shape = RoundedCornerShape(50),
                color = if (accent) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Text(
                    text = trailingBadge,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (accent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
        Icon(
            imageVector = Icons.Filled.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            modifier = Modifier.size(18.dp),
        )
    }
}

// ============ W30 运行中消息排队与实时引导条（最多 5 条；支持立即实时引导 / 退回编辑 / 移除） ============
@Composable
fun QueuedPromptStrip(
    queuedPrompts: List<QueuedPrompt>,
    isRunning: Boolean,
    onSteer: (String) -> Unit,
    onEdit: (String) -> Unit,
    onRemove: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (queuedPrompts.isEmpty()) return
    val view = LocalView.current
    val codeFont = LocalCodeFontFamily.current
    val accentColor = MaterialTheme.colorScheme.primary
    val visibleItems = queuedPrompts.take(5)

    ClaudeCardSurface(
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .animateContentSize(),
    ) {
        visibleItems.forEachIndexed { idx, item ->
            if (idx > 0) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                )
            }
            val preview = remember(item.id, item.text, item.attachments.size) {
                val flat = item.text.replace(Regex("\\s+"), " ").trim()
                val core = when {
                    flat.isNotEmpty() -> "\"$flat\""
                    item.attachments.isNotEmpty() -> "（${item.attachments.size} 个附件）"
                    else -> "（空消息）"
                }
                if (flat.isNotEmpty() && item.attachments.isNotEmpty()) "$core +${item.attachments.size}附件" else core
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            ) {
                Text(
                    text = "排队 ${idx + 1}/${visibleItems.size}",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontFamily = codeFont,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = accentColor,
                    maxLines = 1,
                    softWrap = false,
                )
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (isRunning) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.78f),
                        tonalElevation = 0.dp,
                        modifier = Modifier
                            .clip(RoundedCornerShape(50))
                            .clickable {
                                Haptics.tick(view)
                                onSteer(item.id)
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.NearMe,
                                contentDescription = "实时引导",
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.size(12.dp),
                            )
                            Text(
                                text = "引导",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable {
                            Haptics.tick(view)
                            onEdit(item.id)
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "编辑排队消息",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                }
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .clickable {
                            Haptics.tick(view)
                            onRemove(item.id)
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "移除排队消息",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp),
                    )
                }
            }
        }
    }
}

// ============ W30 提示词润色撤销还原胶囊（单点立即还原原始草稿） ============
@Composable
fun PromptEnhanceUndoChip(
    modeLabel: String,
    onUndo: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    Row(
        horizontalArrangement = Arrangement.Start,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 3.dp),
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
            tonalElevation = 0.dp,
            modifier = Modifier.clip(RoundedCornerShape(50)),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier
                    .clickable {
                        Haptics.tick(view)
                        onUndo()
                    }
                    .padding(start = 10.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AutoFixHigh,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "已润色（$modeLabel）",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Undo,
                    contentDescription = "撤销还原",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(13.dp),
                )
                Text(
                    text = "撤销还原",
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .clickable {
                            Haptics.tick(view)
                            onDismiss()
                        },
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "隐藏提示",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
        }
    }
}

// ============ W30 会话内多选消息批量操作底栏（合并复制 / 导出选定 / 排除或纳入上下文 / 删除） ============
@Composable
fun MessageSelectionBatchBar(
    selectedCount: Int,
    allSelectedExcluded: Boolean,
    onCopyMerged: () -> Unit,
    onExportSelected: () -> Unit,
    onToggleExclude: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val view = LocalView.current
    val enabled = selectedCount > 0
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)

    @Composable
    fun BatchActionBtn(
        icon: ImageVector,
        label: String,
        tint: Color,
        onClick: () -> Unit,
        btnModifier: Modifier = Modifier,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp),
            modifier = btnModifier
                .clip(RoundedCornerShape(12.dp))
                .clickable(enabled = enabled) {
                    Haptics.tick(view)
                    onClick()
                }
                .padding(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (enabled) tint else mutedColor,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) tint else mutedColor,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .imePadding()
            .navigationBarsPadding(),
    ) {
        Column(Modifier.fillMaxWidth()) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceEvenly,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                BatchActionBtn(
                    icon = Icons.Filled.ContentCopy,
                    label = "合并复制",
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onCopyMerged,
                    btnModifier = Modifier.weight(1f),
                )
                BatchActionBtn(
                    icon = Icons.Filled.Share,
                    label = "导出选定",
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onExportSelected,
                    btnModifier = Modifier.weight(1f),
                )
                BatchActionBtn(
                    icon = Icons.Filled.Block,
                    label = if (allSelectedExcluded) "纳入上下文" else "排除上下文",
                    tint = MaterialTheme.colorScheme.onSurface,
                    onClick = onToggleExclude,
                    btnModifier = Modifier.weight(1f),
                )
                BatchActionBtn(
                    icon = Icons.Filled.Delete,
                    label = "删除",
                    tint = MaterialTheme.colorScheme.error,
                    onClick = onDelete,
                    btnModifier = Modifier.weight(1f),
                )
            }
        }
    }
}
