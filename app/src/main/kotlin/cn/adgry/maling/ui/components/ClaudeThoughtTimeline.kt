package cn.adgry.maling.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.WorkspaceFileDetector
import cn.adgry.maling.tools.BuiltinTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val TerracottaMarkColor = Color(0xFFD97757)
private val RailColumnWidth = 16.dp
private val RailLineWidth = 1.5.dp

/**
 * Claude 标志性 12 射线赤陶星芒（纯 Canvas 绘制，零位图依赖）。
 * - `animate = true` 时启用轻柔慢速旋转与有机呼吸缩放；
 * - `animate = false` 时不创建任何无限动画，零空闲功耗。
 */
@Composable
fun ClaudeStarburstMark(
    size: Dp = 20.dp,
    animate: Boolean = false,
    color: Color = TerracottaMarkColor,
    modifier: Modifier = Modifier,
) {
    val rotationDeg: Float
    val pulseScale: Float
    if (animate) {
        val transition = rememberInfiniteTransition(label = "claude_starburst")
        val rot by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 9600, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "starburst_rot",
        )
        val scale by transition.animateFloat(
            initialValue = 0.90f,
            targetValue = 1.05f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1500, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "starburst_scale",
        )
        rotationDeg = rot
        pulseScale = scale
    } else {
        rotationDeg = 0f
        pulseScale = 1f
    }

    Canvas(modifier = modifier.size(size)) {
        val cx = this.size.width / 2f
        val cy = this.size.height / 2f
        val baseR = (this.size.minDimension / 2f) * pulseScale
        val innerR = baseR * 0.24f
        val strokeBase = (this.size.minDimension * 0.095f).coerceAtLeast(1.3f)

        rotate(degrees = rotationDeg, pivot = Offset(cx, cy)) {
            val rayCount = 12
            for (i in 0 until rayCount) {
                val angleRad = (i * (2.0 * PI / rayCount)) - (PI / 2.0)
                // 奇偶射线做轻微长短错落，还原 Anthropic 标志的有机手绘星芒质感
                val outerR = baseR * if (i % 2 == 0) 0.94f else 0.78f
                val strokeW = strokeBase * if (i % 2 == 0) 1.06f else 0.88f
                val dx = cos(angleRad).toFloat()
                val dy = sin(angleRad).toFloat()
                drawLine(
                    color = color,
                    start = Offset(cx + dx * innerR, cy + dy * innerR),
                    end = Offset(cx + dx * outerR, cy + dy * outerR),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(
                color = color,
                radius = baseR * 0.22f,
                center = Offset(cx, cy),
            )
        }
    }
}

/**
 * 1:1 Claude Mobile 风格统一思考与任务步骤时间线：
 *
 * - **无边框内联折叠头**：15dp 赤陶星芒 + 柔和 Sans 摘要（如「正在阅读 README.md…」「思考了 5 秒 · 完成 3 个步骤」）+ 轻柔箭头，
 *   无笨重卡片外框与彩虹渐变；
 * - **自动展开 / 流畅自动折叠**：思考与工具运行期间自动展开；正文开始流式输出时按 [autoCollapse] 自动轻柔折叠，
 *   用户点击可手动固定展开/收起；待审批或 [forceExpanded] 时强制展开；
 * - **左侧 `1.5.dp` 竖向细线轨道**：按时间顺序交错排布思考段落、过渡说明与自然中文工具步骤节点，
 *   点击任意工具节点展开干净的 `10.dp` 细边框详情面板（参数、输出与可点击工作区文件胶囊），并在轨道内联展示权限审批卡片。
 */
@Composable
fun ClaudeThoughtTimeline(
    turn: ChatRenderItem.AssistantTurn,
    isActiveRun: Boolean,
    liveElapsedSec: Int,
    autoCollapse: Boolean,
    pendingApproval: ApprovalRequest?,
    forceExpanded: Boolean = false,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onOpenWorkspaceFile: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val matchingApproval = pendingApproval?.takeIf { req ->
        turn.allToolCalls.any { it.id == req.toolCall.id }
    }
    val awaitingApproval = matchingApproval != null
    if (turn.processSteps.isEmpty() && !awaitingApproval) return

    val isProcessingPhase = isActiveRun && !turn.hasFinalProse
    var userExpanded by remember(turn.leadMessageId) { mutableStateOf<Boolean?>(null) }

    // 若之前因工具活跃处于运行态，当正文开始流式输出且用户未手动固定时，自然收起为静谧单行折叠头
    val defaultExpanded = if (autoCollapse) isProcessingPhase else true
    val expanded = awaitingApproval || forceExpanded || (userExpanded ?: defaultExpanded)

    val headerText = buildTimelineHeaderSummary(
        turn = turn,
        isActiveRun = isActiveRun,
        liveElapsedSec = liveElapsedSec,
        awaitingApproval = awaitingApproval,
    )

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    ) {
        // 1. 无边框内联折叠头
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { userExpanded = !expanded }
                .padding(vertical = 6.dp),
        ) {
            when {
                awaitingApproval -> Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = TerracottaMarkColor,
                    modifier = Modifier.size(16.dp),
                )
                isProcessingPhase -> ClaudeStarburstMark(
                    size = 15.dp,
                    animate = true,
                    color = TerracottaMarkColor,
                )
                else -> ClaudeStarburstMark(
                    size = 14.dp,
                    animate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                )
            }
            Spacer(Modifier.width(8.dp))
            Text(
                text = headerText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                ),
                color = if (awaitingApproval) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            Icon(
                imageVector = if (expanded) {
                    Icons.Filled.KeyboardArrowDown
                } else {
                    Icons.AutoMirrored.Filled.KeyboardArrowRight
                },
                contentDescription = if (expanded) "收起思考与步骤" else "展开思考与步骤",
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(18.dp),
            )
        }

        // 2. 展开后的竖向细线时间线轨道
        AnimatedVisibility(
            visible = expanded,
            enter = fadeIn(tween(160)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(180)),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 6.dp),
            ) {
                val steps = turn.processSteps
                steps.forEachIndexed { idx, step ->
                    val isLast = idx == steps.lastIndex
                    when (step) {
                        is ProcessStep.Thought -> ThoughtTimelineRow(
                            step = step,
                            isLast = isLast,
                        )
                        is ProcessStep.TransitionNote -> TransitionNoteRow(
                            step = step,
                            isLast = isLast,
                        )
                        is ProcessStep.ToolStep -> {
                            val stepApproval = matchingApproval?.takeIf { it.toolCall.id == step.call.id }
                            ToolStepTimelineRow(
                                step = step,
                                isLast = isLast,
                                approval = stepApproval,
                                onApproveOnce = onApproveOnce,
                                onApproveSession = onApproveSession,
                                onDeny = onDeny,
                                onOpenWorkspaceFile = onOpenWorkspaceFile,
                            )
                        }
                    }
                }
            }
        }

        // 3. 折叠状态下仍直出生图/视频等视觉媒体结果，避免生成图片被隐藏在折叠步骤内
        if (!expanded) {
            turn.processSteps.forEach { step ->
                if (step is ProcessStep.ToolStep && step.resultMsg?.toolStatus == ToolStatus.DONE) {
                    MediaPreview(step.resultMsg.toolResult)
                }
            }
        }
    }
}

@Composable
private fun ThoughtTimelineRow(
    step: ProcessStep.Thought,
    isLast: Boolean,
) {
    val railColor = MaterialTheme.colorScheme.outlineVariant
    val dotColor = if (step.isStreaming) {
        TerracottaMarkColor
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
    ) {
        TimelineRailNode(
            showConnectorBelow = !isLast,
            railColor = railColor,
            topOffset = 8.dp,
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 2.dp else 10.dp),
        ) {
            if (step.isStreaming) {
                val liveScroll = rememberScrollState()
                LaunchedEffect(step.text.length) {
                    if (!liveScroll.isScrollInProgress) {
                        liveScroll.scrollTo(liveScroll.maxValue)
                    }
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(liveScroll),
                ) {
                    Text(
                        text = step.text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 21.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                SelectionContainer {
                    Text(
                        text = step.text,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 21.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransitionNoteRow(
    step: ProcessStep.TransitionNote,
    isLast: Boolean,
) {
    val railColor = MaterialTheme.colorScheme.outlineVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
    ) {
        TimelineRailNode(
            showConnectorBelow = !isLast,
            railColor = railColor,
            topOffset = 8.dp,
        ) {
            Box(
                modifier = Modifier
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)),
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            text = step.text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
            ),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 2.dp else 8.dp),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ToolStepTimelineRow(
    step: ProcessStep.ToolStep,
    isLast: Boolean,
    approval: ApprovalRequest?,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onOpenWorkspaceFile: ((String) -> Unit)?,
) {
    var detailExpanded by remember(step.call.id) { mutableStateOf(false) }
    val railColor = MaterialTheme.colorScheme.outlineVariant
    val resultText = step.resultMsg?.toolResult
    val toolStatus = step.resultMsg?.toolStatus
    val durationMs = step.resultMsg?.toolMs ?: 0L
    val hasDetail = step.call.argsJson.let { it.isNotBlank() && it.trim() != "{}" } || !resultText.isNullOrBlank()

    // 异步探测工作区文件（零主线程磁盘 IO）
    val workspaceFiles by produceState<List<Pair<String, String>>>(
        initialValue = emptyList(),
        step.call.id,
        step.call.name,
        step.call.argsJson,
        resultText,
        toolStatus,
        onOpenWorkspaceFile != null,
    ) {
        if (onOpenWorkspaceFile == null || toolStatus != ToolStatus.DONE) {
            value = emptyList()
            return@produceState
        }
        value = try {
            withContext(Dispatchers.IO) {
                val root = runCatching { BuiltinTools.workspaceRoot() }.getOrNull() ?: return@withContext emptyList()
                val rootCanon = runCatching { root.canonicalFile }.getOrNull() ?: return@withContext emptyList()
                val files: List<File> = WorkspaceFileDetector.detectInToolCall(
                    toolName = step.call.name,
                    argsJson = step.call.argsJson,
                    result = resultText,
                    workspaceRoot = root,
                )
                files.mapNotNull { f ->
                    val rel = runCatching {
                        f.canonicalFile.relativeTo(rootCanon).invariantSeparatorsPath
                    }.getOrNull() ?: return@mapNotNull null
                    rel to f.name
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
    ) {
        TimelineRailNode(
            showConnectorBelow = !isLast,
            railColor = railColor,
            topOffset = 5.dp,
        ) {
            when {
                approval != null -> Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = "等待确认",
                    tint = TerracottaMarkColor,
                    modifier = Modifier.size(13.dp),
                )
                step.isRunning -> CircularProgressIndicator(
                    modifier = Modifier.size(12.dp),
                    strokeWidth = 1.6.dp,
                    color = TerracottaMarkColor,
                )
                step.isError -> Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "执行失败",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(13.dp),
                )
                else -> Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "已完成",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .animateContentSize()
                .padding(bottom = if (isLast) 2.dp else 8.dp),
        ) {
            // 单行自然语言工具步骤摘要
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .then(
                        if (hasDetail) Modifier.clickable { detailExpanded = !detailExpanded } else Modifier,
                    )
                    .padding(vertical = 2.dp),
            ) {
                Icon(
                    imageVector = timelineToolIcon(step.call.name),
                    contentDescription = null,
                    tint = if (step.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                    },
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (step.isRunning) step.verbActive else step.verbDone,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = if (step.isError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
                    },
                    maxLines = 1,
                    softWrap = false,
                )
                if (step.targetSummary.isNotBlank()) {
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = step.targetSummary,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.sp,
                            lineHeight = 18.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    Spacer(Modifier.weight(1f))
                }
                if (!step.isRunning && durationMs > 0L) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = formatStepDuration(durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                if (hasDetail) {
                    Spacer(Modifier.width(2.dp))
                    Icon(
                        imageVector = if (detailExpanded) {
                            Icons.Filled.KeyboardArrowDown
                        } else {
                            Icons.AutoMirrored.Filled.KeyboardArrowRight
                        },
                        contentDescription = if (detailExpanded) "收起详情" else "展开详情",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                        modifier = Modifier.size(15.dp),
                    )
                }
            }

            // 已完成视觉媒体直出
            if (toolStatus == ToolStatus.DONE) {
                MediaPreview(resultText)
            }

            // 展开后的干净细边框详情面板
            if (detailExpanded && hasDetail) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                ) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = step.call.name,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 11.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (step.call.argsJson.isNotBlank() && step.call.argsJson.trim() != "{}") {
                            Text(
                                text = "输入参数",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            SelectionContainer {
                                Text(
                                    text = step.call.argsJson.take(1200),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.5.sp,
                                    ),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        if (!resultText.isNullOrBlank()) {
                            Text(
                                text = "执行输出",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = if (step.isError) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            )
                            SelectionContainer {
                                Text(
                                    text = resultText.take(3000),
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.5.sp,
                                        lineHeight = 16.5.sp,
                                    ),
                                    color = if (step.isError) {
                                        MaterialTheme.colorScheme.error
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                        }
                        if (onOpenWorkspaceFile != null && workspaceFiles.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                workspaceFiles.forEach { (relPath, displayName) ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        shape = RoundedCornerShape(8.dp),
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable { onOpenWorkspaceFile(relPath) },
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Description,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = displayName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 若当前步骤有工作区文件但未展开详情，也在下方展示轻量可点击文件芯片方便一触预览
            if (!detailExpanded && onOpenWorkspaceFile != null && workspaceFiles.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                ) {
                    workspaceFiles.forEach { (relPath, displayName) ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .clickable { onOpenWorkspaceFile(relPath) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Description,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(12.dp),
                                )
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }

            // 轨道内联赤陶细边框权限确认卡片
            if (approval != null) {
                InlineTimelineApprovalCard(
                    step = step,
                    approval = approval,
                    onApproveOnce = onApproveOnce,
                    onApproveSession = onApproveSession,
                    onDeny = onDeny,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun TimelineRailNode(
    showConnectorBelow: Boolean,
    railColor: Color,
    topOffset: Dp,
    indicator: @Composable () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(RailColumnWidth)
            .fillMaxHeight(),
    ) {
        Spacer(Modifier.height(topOffset))
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(14.dp),
        ) {
            indicator()
        }
        if (showConnectorBelow) {
            Spacer(Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .width(RailLineWidth)
                    .weight(1f)
                    .background(railColor),
            )
        }
    }
}

@Composable
private fun InlineTimelineApprovalCard(
    step: ProcessStep.ToolStep,
    approval: ApprovalRequest,
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showArgs by remember(approval.toolCall.id) { mutableStateOf(false) }
    val actionTitle = buildString {
        append("需要确认 · ")
        append(step.verbDone.removePrefix("已").ifBlank { approval.toolCall.name })
        if (step.targetSummary.isNotBlank()) {
            append(" ")
            append(step.targetSummary)
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.2.dp, TerracottaMarkColor.copy(alpha = 0.78f)),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = TerracottaMarkColor,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = actionTitle,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            if (approval.reason.isNotBlank()) {
                Text(
                    text = approval.reason,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (approval.toolCall.argsJson.isNotBlank() && approval.toolCall.argsJson.trim() != "{}") {
                Text(
                    text = if (showArgs) "▾ 收起参数 (${approval.toolCall.name})" else "▸ 查看参数 (${approval.toolCall.name})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { showArgs = !showArgs }
                        .padding(vertical = 2.dp),
                )
                if (showArgs) {
                    Text(
                        text = approval.toolCall.argsJson.take(500),
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                RoundedCornerShape(8.dp),
                            )
                            .padding(8.dp),
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            ) {
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onDeny,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "拒绝",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                OutlinedButton(
                    onClick = onApproveSession,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "本会话允许",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                Button(
                    onClick = onApproveOnce,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Text(
                        text = "允许一次",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}

private fun timelineToolIcon(toolName: String): ImageVector {
    val norm = toolName.trim().lowercase(Locale.ROOT)
    return when {
        norm == "web_search" || norm == "fs_grep" || norm == "fs_find" -> Icons.Filled.Search
        norm == "browser_render" || norm == "http_request" || norm == "open_url" -> Icons.Filled.Public
        norm == "fs_write" || norm == "fs_edit" || norm == "fs_patch" -> Icons.Filled.Edit
        norm == "fs_list" -> Icons.Filled.FolderOpen
        norm.startsWith("fs_") -> Icons.Filled.Description
        norm == "python_run" || norm == "node_run" -> Icons.Filled.Code
        norm == "linux_exec" || norm == "shell_exec" || norm == "ssh_exec" || norm == "pipeline_run" -> Icons.Filled.Terminal
        norm == "workspace_rag_search" || norm.startsWith("skill_") -> Icons.Filled.MenuBook
        norm.startsWith("memory_") -> Icons.Filled.Psychology
        norm.startsWith("image_") -> Icons.Filled.Image
        norm.startsWith("video_") -> Icons.Filled.PlayArrow
        norm == "screenshot_take" || norm.startsWith("ui_") || norm.startsWith("app_") -> Icons.Filled.Smartphone
        else -> Icons.Filled.Build
    }
}

private fun formatStepDuration(ms: Long): String {
    if (ms < 1000L) return "${ms}ms"
    val sec = ms / 1000.0
    return if (sec >= 60.0) {
        String.format(Locale.US, "%.1fm", sec / 60.0)
    } else {
        String.format(Locale.US, "%.1fs", sec)
    }
}
