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
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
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
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.ApprovalRequest
import cn.adgry.maling.data.ToolStatus
import cn.adgry.maling.preview.WorkspaceFileDetector
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.tools.BuiltinTools
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

private val RailColumnWidth = 16.dp
private val RailLineWidth = 1.5.dp
private const val LIVE_PEEK_TAIL_CHARS = 4_000
private const val MAX_THOUGHT_DISPLAY_CHARS = 20_000

/**
 * Claude 标志性 12 射线星芒（纯 Canvas 绘制，零位图依赖，默认随当前主题 `primary` 联动）。
 * - `animate = true` 时启用轻柔慢速旋转与有机呼吸缩放；
 * - `animate = false` 时不创建任何无限动画，零空闲功耗。
 */
@Composable
fun ClaudeStarburstMark(
    size: Dp = 20.dp,
    animate: Boolean = false,
    color: Color = Color.Unspecified,
    modifier: Modifier = Modifier,
) {
    val resolvedColor = if (color == Color.Unspecified) MaterialTheme.colorScheme.primary else color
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
                    color = resolvedColor,
                    start = Offset(cx + dx * innerR, cy + dy * innerR),
                    end = Offset(cx + dx * outerR, cy + dy * outerR),
                    strokeWidth = strokeW,
                    cap = StrokeCap.Round,
                )
            }
            drawCircle(
                color = resolvedColor,
                radius = baseR * 0.22f,
                center = Offset(cx, cy),
            )
        }
    }
}

/**
 * 1:1 Claude Mobile 风格统一思考与任务步骤时间线：
 *
 * - **无边框内联折叠头**：15dp 主题星芒 + 柔和 Sans 摘要（如「正在阅读 README.md…」「思考了 5 秒 · 完成 3 个步骤」）+ 轻柔箭头，
 *   无笨重卡片外框与彩虹渐变；
 * - **自动展开 / 流畅自动折叠 / 一次性搜索展开**：思考与工具运行期间自动展开；正文开始流式输出时按 [autoCollapse] 自动轻柔折叠；
 *   [forceExpanded] 为一次性触发，展开后立即回调 [onConsumeForceExpanded] 避免后续卡死无法手动收起；待审批时忽略头部点击防止静默排队收起；
 * - **左侧 `1.5.dp` 竖向细线轨道**：按时间顺序交错排布思考段落、过渡说明与自然中文工具步骤节点，
 *   行内保持极简清爽，点击任意工具节点后在 `10.dp` 细边框详情面板中展示已美化解码的参数、输出与工作区文件胶囊，并在轨道内联展示权限审批卡片。
 */
@Composable
fun ClaudeThoughtTimeline(
    turn: ChatRenderItem.AssistantTurn,
    isActiveRun: Boolean,
    liveElapsedSec: Int,
    autoCollapse: Boolean,
    pendingApproval: ApprovalRequest?,
    forceExpanded: Boolean = false,
    onConsumeForceExpanded: () -> Unit = {},
    onApproveOnce: () -> Unit,
    onApproveSession: () -> Unit,
    onDeny: () -> Unit,
    onOpenWorkspaceFile: ((String) -> Unit)? = null,
    modifier: Modifier = Modifier,
    onOpenCheckpointDiff: ((relativePath: String) -> Unit)? = null,
) {
    val matchingApproval = pendingApproval?.takeIf { req ->
        turn.allToolCalls.any { it.id == req.toolCall.id }
    }
    val awaitingApproval = matchingApproval != null
    if (turn.processSteps.isEmpty() && !awaitingApproval) return

    val accentColor = MaterialTheme.colorScheme.primary
    val isProcessingPhase = isActiveRun && !turn.hasFinalProse
    var userExpanded by remember(turn.leadMessageId) { mutableStateOf<Boolean?>(null) }

    // 一次性展开消费（如搜索命中/目录跳转）：展开后立即通知宿主清空标志，避免后续用户无法收起
    LaunchedEffect(forceExpanded) {
        if (forceExpanded) {
            userExpanded = true
            onConsumeForceExpanded()
        }
    }

    val defaultExpanded = if (autoCollapse) isProcessingPhase else true
    val expanded = awaitingApproval || (userExpanded ?: defaultExpanded)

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
        // 1. 无边框内联折叠头（待审批时禁用点击切换，杜绝静默排队收起）
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(enabled = !awaitingApproval) { userExpanded = !expanded }
                .padding(vertical = 6.dp),
        ) {
            when {
                awaitingApproval -> Icon(
                    imageVector = Icons.Filled.Warning,
                    contentDescription = null,
                    tint = accentColor,
                    modifier = Modifier.size(16.dp),
                )
                isProcessingPhase -> ClaudeStarburstMark(
                    size = 15.dp,
                    animate = true,
                    color = accentColor,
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
                    accentColor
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
                                onOpenCheckpointDiff = onOpenCheckpointDiff,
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
    val accentColor = MaterialTheme.colorScheme.primary
    val codeFont = LocalCodeFontFamily.current
    val boldColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHigh
    val codeFg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f)
    val dotColor = if (step.isStreaming) {
        accentColor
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
            topOffset = if (step.isStreaming) 5.dp else 8.dp,
        ) {
            if (step.isStreaming) {
                val pulseTransition = rememberInfiniteTransition(label = "thought_rail_pulse")
                val pulseAlpha by pulseTransition.animateFloat(
                    initialValue = 0.35f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "thought_dot_alpha",
                )
                val haloFraction by pulseTransition.animateFloat(
                    initialValue = 0.55f,
                    targetValue = 1.0f,
                    animationSpec = infiniteRepeatable(
                        animation = tween(durationMillis = 900, easing = FastOutSlowInEasing),
                        repeatMode = RepeatMode.Reverse,
                    ),
                    label = "thought_halo_scale",
                )
                Box(
                    contentAlignment = Alignment.Center,
                    modifier = Modifier.size(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .graphicsLayer {
                                scaleX = haloFraction
                                scaleY = haloFraction
                                alpha = 0.24f * pulseAlpha
                            }
                            .clip(CircleShape)
                            .background(accentColor),
                    )
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .graphicsLayer {
                                alpha = 0.55f + 0.45f * pulseAlpha
                            }
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                }
            } else {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(bottom = if (isLast) 2.dp else 10.dp),
        ) {
            if (step.isStreaming) {
                val liveScroll = rememberScrollState()
                var followPeekBottom by remember(step.msgId) { mutableStateOf(true) }
                LaunchedEffect(liveScroll) {
                    snapshotFlow { liveScroll.isScrollInProgress to (liveScroll.maxValue - liveScroll.value) }
                        .collect { (scrolling, delta) ->
                            if (scrolling && delta > 24) {
                                followPeekBottom = false
                            } else if (delta <= 16) {
                                followPeekBottom = true
                            }
                        }
                }
                val liveDisplayText = remember(step.text) {
                    sliceTailSafe(step.text, LIVE_PEEK_TAIL_CHARS)
                }
                val styledLiveText = remember(liveDisplayText, boldColor, codeBg, codeFg, codeFont) {
                    formatThoughtInlineMarkdown(liveDisplayText, boldColor, codeBg, codeFg, codeFont)
                }
                // 以完整 step.text.length 作为触发键，确保超过 4,000 字截窗后仍能持续自动滚动到底部
                LaunchedEffect(step.text.length, followPeekBottom) {
                    if (followPeekBottom && !liveScroll.isScrollInProgress) {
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
                        text = styledLiveText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 21.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                var showFullThought by remember(step.msgId) { mutableStateOf(false) }
                val isOverCap = step.text.length > MAX_THOUGHT_DISPLAY_CHARS
                val displayText = remember(step.text, showFullThought) {
                    if (!isOverCap || showFullThought) {
                        step.text
                    } else {
                        sliceHeadSafe(step.text, MAX_THOUGHT_DISPLAY_CHARS)
                    }
                }
                val styledThought = remember(displayText, boldColor, codeBg, codeFg, codeFont) {
                    formatThoughtInlineMarkdown(displayText, boldColor, codeBg, codeFg, codeFont)
                }
                SelectionContainer {
                    Text(
                        text = styledThought,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontSize = 13.5.sp,
                            lineHeight = 21.sp,
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (isOverCap) {
                    Text(
                        text = if (showFullThought) "收起长思考" else "展开全部（共 ${step.text.length} 字）",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Medium,
                        color = accentColor,
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { showFullThought = !showFullThought }
                            .padding(vertical = 2.dp),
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
    onOpenCheckpointDiff: ((relativePath: String) -> Unit)?,
) {
    var detailExpanded by remember(step.call.id) { mutableStateOf(false) }
    val railColor = MaterialTheme.colorScheme.outlineVariant
    val accentColor = MaterialTheme.colorScheme.primary
    val codeFont = LocalCodeFontFamily.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val resultText = step.resultMsg?.toolResult
    val toolStatus = step.resultMsg?.toolStatus
    val durationMs = step.resultMsg?.toolMs ?: 0L
    val hasDetail = step.call.argsJson.let { it.isNotBlank() && it.trim() != "{}" } || !resultText.isNullOrBlank()
    val inlineDiff = remember(step.call.id, step.call.name, step.call.argsJson, resultText, step.isRunning, step.isError, step.isAborted) {
        if (!step.isRunning && !step.isError && !step.isAborted) {
            buildInlineToolDiffPreview(step.call.name, step.call.argsJson, resultText.orEmpty())
        } else {
            null
        }
    }

    // 仅在展开详情面板时异步探测工作区文件：既保持收起态竖向轨道极简清爽，又避免收起步骤做多余磁盘扫描
    val workspaceFiles by produceState<List<Pair<String, String>>>(
        initialValue = emptyList(),
        detailExpanded,
        step.call.id,
        step.call.name,
        step.call.argsJson,
        resultText,
        toolStatus,
        onOpenWorkspaceFile != null,
    ) {
        if (!detailExpanded || onOpenWorkspaceFile == null || toolStatus != ToolStatus.DONE) {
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

    val argSections = remember(detailExpanded, step.call.argsJson) {
        if (detailExpanded) formatToolArgsForDisplay(step.call.argsJson) else emptyList()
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
                    tint = accentColor,
                    modifier = Modifier.size(13.dp),
                )
                step.isRunning -> ClaudeStarburstMark(
                    size = 14.dp,
                    animate = true,
                )
                step.isError -> Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = "执行失败",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(13.dp),
                )
                step.isAborted -> Icon(
                    imageVector = Icons.Outlined.StopCircle,
                    contentDescription = "已中断",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
            // 极简单行自然语言工具步骤摘要（无多余外部文件芯片，还原 Claude Mobile 清爽轨道）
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
                    text = when {
                        step.isRunning -> step.verbActive
                        step.isAborted -> step.verbDone.removePrefix("已").ifBlank { step.verbDone }
                        else -> step.verbDone
                    },
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontSize = 13.5.sp,
                        lineHeight = 18.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = when {
                        step.isError -> MaterialTheme.colorScheme.error
                        step.isAborted -> MaterialTheme.colorScheme.onSurfaceVariant
                        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.88f)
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
                val webSourceCount = remember(step.call.name, resultText, step.isRunning, step.isError, step.isAborted) {
                    if (!step.isRunning && !step.isError && !step.isAborted &&
                        step.call.name.trim().equals("web_search", ignoreCase = true) &&
                        !resultText.isNullOrBlank()
                    ) {
                        countWebSourcesInResult(resultText)
                    } else {
                        0
                    }
                }
                if (webSourceCount > 0) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "找到 $webSourceCount 条来源",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                }
                if (inlineDiff != null && (inlineDiff.addedLines > 0 || inlineDiff.removedLines > 0)) {
                    val addColor = if (isDark) Color(0xFF7EE787) else Color(0xFF1A7F37)
                    val delColor = if (isDark) Color(0xFFFF7B72) else Color(0xFFCF222E)
                    Spacer(Modifier.width(6.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        if (inlineDiff.addedLines > 0) {
                            Text(
                                text = "+${inlineDiff.addedLines}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = codeFont,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = addColor,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                        if (inlineDiff.removedLines > 0) {
                            Text(
                                text = "-${inlineDiff.removedLines}",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = codeFont,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                color = delColor,
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                }
                if (step.isAborted) {
                    Spacer(Modifier.width(6.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "已中断",
                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                        )
                    }
                } else if (!step.isRunning && durationMs > 0L) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = formatStepDuration(durationMs),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontFamily = codeFont,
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

            // 展开后的干净细边框详情面板（含美化解码后的多行参数、执行输出与可点击工作区文件胶囊）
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
                                fontFamily = codeFont,
                                fontSize = 11.sp,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (inlineDiff != null) {
                            val addBg = if (isDark) Color(0xFF143D21) else Color(0xFFDFF6DD)
                            val addFg = if (isDark) Color(0xFF7EE787) else Color(0xFF116329)
                            val delBg = if (isDark) Color(0xFF521818) else Color(0xFFFFEBE9)
                            val delFg = if (isDark) Color(0xFFFF7B72) else Color(0xFF82071E)
                            if (inlineDiff.previewLines.isNotEmpty()) {
                                val density = LocalDensity.current
                                var diffViewportWidthPx by remember(step.call.id) { mutableIntStateOf(0) }
                                val diffViewportMinWidth = with(density) { diffViewportWidthPx.toDp() }
                                Surface(
                                    color = MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .onSizeChanged { diffViewportWidthPx = it.width },
                                ) {
                                    // 用 onSizeChanged + horizontalScroll + IntrinsicSize.Max 代替 BoxWithConstraints，
                                    // 既支持长代码行水平滚动与全宽绿/红高亮，又完全兼容外层时间线 Row(IntrinsicSize.Min)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                    ) {
                                        SelectionContainer {
                                            Column(
                                                modifier = Modifier
                                                    .width(IntrinsicSize.Max)
                                                    .defaultMinSize(minWidth = diffViewportMinWidth)
                                                    .padding(vertical = 4.dp),
                                            ) {
                                                inlineDiff.previewLines.forEach { diffLine ->
                                                    val (bg, fg) = when {
                                                        diffLine.startsWith("+") -> addBg to addFg
                                                        diffLine.startsWith("-") -> delBg to delFg
                                                        else -> Color.Transparent to MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                    Text(
                                                        text = diffLine.ifEmpty { " " },
                                                        style = MaterialTheme.typography.bodySmall.copy(
                                                            fontFamily = codeFont,
                                                            fontSize = 11.sp,
                                                            lineHeight = 16.sp,
                                                        ),
                                                        color = fg,
                                                        softWrap = false,
                                                        maxLines = 1,
                                                        modifier = Modifier
                                                            .fillMaxWidth()
                                                            .background(bg)
                                                            .padding(horizontal = 8.dp, vertical = 1.dp),
                                                    )
                                                }
                                                if (inlineDiff.truncated) {
                                                    Text(
                                                        text = "… 仅展示前 ${inlineDiff.previewLines.size} 行变更",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.5.sp),
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                        softWrap = false,
                                                        maxLines = 1,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            if (onOpenCheckpointDiff != null && inlineDiff.relativePath.isNotBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant),
                                    shape = RoundedCornerShape(8.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable { onOpenCheckpointDiff(inlineDiff.relativePath) },
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                                            contentDescription = null,
                                            tint = accentColor,
                                            modifier = Modifier.size(14.dp),
                                        )
                                        Text(
                                            text = "查看完整 Diff / 撤回",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    }
                                }
                            }
                        }
                        if (argSections.isNotEmpty() && inlineDiff == null) {
                            Text(
                                text = "输入参数",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                argSections.forEach { section ->
                                    Column(
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.55f),
                                                RoundedCornerShape(7.dp),
                                            )
                                            .padding(horizontal = 8.dp, vertical = 6.dp),
                                    ) {
                                        Text(
                                            text = section.key,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                fontFamily = codeFont,
                                                fontSize = 10.5.sp,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                            color = accentColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        SelectionContainer {
                                            Text(
                                                text = section.value,
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = codeFont,
                                                    fontSize = 11.5.sp,
                                                    lineHeight = 17.sp,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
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
                                        fontFamily = codeFont,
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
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
                                                tint = accentColor,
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

            // 轨道内联主题细边框权限确认卡片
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

@OptIn(ExperimentalLayoutApi::class)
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
    val accentColor = MaterialTheme.colorScheme.primary
    val codeFont = LocalCodeFontFamily.current
    val argSections = remember(showArgs, approval.toolCall.argsJson) {
        if (showArgs) formatToolArgsForDisplay(approval.toolCall.argsJson, maxValueChars = 800) else emptyList()
    }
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
        border = BorderStroke(1.2.dp, accentColor.copy(alpha = 0.78f)),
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
                    tint = accentColor,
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
                    color = accentColor,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .clickable { showArgs = !showArgs }
                        .padding(vertical = 2.dp),
                )
                if (showArgs && argSections.isNotEmpty()) {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                MaterialTheme.colorScheme.surfaceContainerHigh,
                                RoundedCornerShape(8.dp),
                            )
                            .padding(8.dp),
                    ) {
                        argSections.forEach { section ->
                            Text(
                                text = "${section.key}: ${section.value}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    fontFamily = codeFont,
                                    fontSize = 11.sp,
                                    lineHeight = 16.sp,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp),
            ) {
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
                        containerColor = accentColor,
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

/**
 * 轻量 O(N) 思考段落内联 Markdown 渲染：解析 `**加粗小标题**` 与 `` `行内代码` ``，未闭合符号按原文保留，零回溯风险。
 */
internal fun formatThoughtInlineMarkdown(
    text: String,
    boldColor: Color,
    codeBg: Color,
    codeFg: Color,
    codeFont: FontFamily,
): AnnotatedString {
    if (text.isEmpty() || (!text.contains("**") && !text.contains('`'))) {
        return AnnotatedString(text)
    }
    return buildAnnotatedString {
        val n = text.length
        var i = 0
        while (i < n) {
            if (text[i] == '`') {
                val endTick = text.indexOf('`', startIndex = i + 1)
                if (endTick > i + 1 && !text.substring(i + 1, endTick).contains('\n')) {
                    val codeSpan = text.substring(i + 1, endTick)
                    val s = length
                    append(codeSpan)
                    addStyle(
                        SpanStyle(
                            fontFamily = codeFont,
                            background = codeBg,
                            color = codeFg,
                            fontSize = 12.5.sp,
                        ),
                        s,
                        length,
                    )
                    i = endTick + 1
                    continue
                }
            }
            if (i + 1 < n && text[i] == '*' && text[i + 1] == '*') {
                val endBold = text.indexOf("**", startIndex = i + 2)
                if (endBold > i + 2 && (endBold - i) <= 240 && !text.substring(i + 2, endBold).contains('\n')) {
                    val boldSpan = text.substring(i + 2, endBold)
                    val s = length
                    append(boldSpan)
                    addStyle(
                        SpanStyle(
                            fontWeight = FontWeight.SemiBold,
                            color = boldColor,
                        ),
                        s,
                        length,
                    )
                    i = endBold + 2
                    continue
                }
            }
            append(text[i])
            i++
        }
    }
}

private fun sliceTailSafe(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    var start = (text.length - maxChars).coerceAtLeast(0)
    if (start < text.length && Character.isLowSurrogate(text[start])) start++
    return "…\n" + text.substring(start)
}

private fun sliceHeadSafe(text: String, maxChars: Int): String {
    if (text.length <= maxChars) return text
    var end = maxChars.coerceAtLeast(0)
    if (end > 0 && Character.isHighSurrogate(text[end - 1])) end--
    return text.substring(0, end) + "\n…"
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
