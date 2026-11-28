package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.AgentEngine
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.util.Locale

data class TurnFileChange(
    val relativePath: String,
    val op: String,
    val addedLines: Int,
    val removedLines: Int,
    val checkpointId: String? = null,
)

data class TurnFileDigest(
    val files: List<TurnFileChange>,
    val totalAdded: Int,
    val totalRemoved: Int,
)

private val DIGEST_WS_PREFIX_REGEX = Regex("""^/(?:root|home/user)/workspace/""")
private val FILE_MUTATION_TOOLS = setOf("fs_edit", "fs_patch", "fs_write", "fs_delete")
private const val TURN_CHECKPOINT_LOWER_SLACK_MS = 2_000L
private const val TURN_CHECKPOINT_UPPER_SLACK_MS = 5_000L

private class MutableFileAggregate(
    val relativePath: String,
    var firstOp: String,
    var lastOp: String,
    var addedLines: Int = 0,
    var removedLines: Int = 0,
    var checkpointMutationCount: Int = 0,
    var maxResultTimestamp: Long = 0L,
)

private fun normalizeTurnRelPath(raw: String): String =
    DIGEST_WS_PREFIX_REGEX
        .replace(raw.trim().replace('\\', '/'), "")
        .trimStart('/')

/**
 * 聚合单轮 [ChatRenderItem.AssistantTurn] 中所有已完成且未出错/未中止的文件写入类工具调用
 * (`fs_edit` / `fs_patch` / `fs_write` / `fs_delete`)，并严格按本轮时间窗口关联
 * 属于 [AgentEngine.CHECKPOINT_MUTATING_TOOLS] 的首次修改前 [FileCheckpoint]。
 */
fun buildTurnFileDigest(
    turn: ChatRenderItem.AssistantTurn,
    sessionCheckpoints: List<FileCheckpoint> = emptyList(),
): TurnFileDigest {
    val byPath = LinkedHashMap<String, MutableFileAggregate>()
    var earliestTurnTs = Long.MAX_VALUE
    if (turn.anchorMessage.timestamp > 0L) {
        earliestTurnTs = minOf(earliestTurnTs, turn.anchorMessage.timestamp)
    }

    for (step in turn.processSteps) {
        if (step !is ProcessStep.ToolStep) continue
        val stepTs = step.resultMsg?.timestamp ?: 0L
        if (stepTs > 0L) {
            earliestTurnTs = minOf(earliestTurnTs, stepTs)
        }
        if (step.isRunning || step.isError || step.isAborted) continue
        val normTool = step.call.name.trim().lowercase(Locale.ROOT)
        if (normTool !in FILE_MUTATION_TOOLS) continue

        val resultContent = step.resultMsg?.toolResult?.takeIf { it.isNotBlank() }
            ?: step.resultMsg?.content.orEmpty()
        val preview = buildInlineToolDiffPreview(step.call.name, step.call.argsJson, resultContent)
        val relPath = preview?.relativePath?.takeIf { it.isNotBlank() } ?: run {
            val args = parseClaudeToolArgs(step.call.argsJson)
            val raw = args["path"] ?: args["file"] ?: args["file_path"] ?: args["target"] ?: args["out"] ?: ""
            normalizeTurnRelPath(raw)
        }
        if (relPath.isBlank()) continue

        val key = relPath.lowercase(Locale.ROOT)
        val agg = byPath.getOrPut(key) {
            MutableFileAggregate(
                relativePath = relPath,
                firstOp = normTool,
                lastOp = normTool,
            )
        }
        agg.lastOp = normTool
        if (normTool in AgentEngine.CHECKPOINT_MUTATING_TOOLS) {
            agg.checkpointMutationCount += 1
        }
        agg.addedLines += (preview?.addedLines ?: 0).coerceAtLeast(0)
        agg.removedLines += (preview?.removedLines ?: 0).coerceAtLeast(0)
        if (stepTs > agg.maxResultTimestamp) {
            agg.maxResultTimestamp = stepTs
        }
    }

    if (byPath.isEmpty()) {
        return TurnFileDigest(files = emptyList(), totalAdded = 0, totalRemoved = 0)
    }

    val hasTurnLowerBound = earliestTurnTs != Long.MAX_VALUE
    val turnLowerBoundMs = if (hasTurnLowerBound) {
        (earliestTurnTs - TURN_CHECKPOINT_LOWER_SLACK_MS).coerceAtLeast(0L)
    } else {
        0L
    }

    val checkpointsByPath = sessionCheckpoints.groupBy { normalizeTurnRelPath(it.relPath).lowercase(Locale.ROOT) }
    val changes = ArrayList<TurnFileChange>(byPath.size)
    var totalAdded = 0
    var totalRemoved = 0

    for ((key, agg) in byPath) {
        val sortedAsc = checkpointsByPath[key].orEmpty().sortedBy { it.timestamp }
        val earliestForTurn = if (sortedAsc.isEmpty() || agg.checkpointMutationCount <= 0) {
            null
        } else {
            val upperBoundMs = when {
                agg.maxResultTimestamp > 0L -> agg.maxResultTimestamp + TURN_CHECKPOINT_UPPER_SLACK_MS
                hasTurnLowerBound -> earliestTurnTs + TURN_CHECKPOINT_UPPER_SLACK_MS
                else -> -1L
            }
            val eligible = if (upperBoundMs >= 0L) {
                sortedAsc.filter { it.timestamp in turnLowerBoundMs..upperBoundMs }
            } else {
                emptyList()
            }
            if (eligible.isEmpty()) {
                null
            } else {
                val idx = (eligible.size - agg.checkpointMutationCount).coerceAtLeast(0)
                eligible[idx]
            }
        }

        val opLabel = when {
            agg.lastOp == "fs_delete" -> "删除"
            earliestForTurn != null && !earliestForTurn.existedBefore -> "新建"
            earliestForTurn == null && agg.firstOp == "fs_write" && agg.removedLines == 0 -> "新建"
            else -> "修改"
        }

        totalAdded += agg.addedLines
        totalRemoved += agg.removedLines
        changes.add(
            TurnFileChange(
                relativePath = agg.relativePath,
                op = opLabel,
                addedLines = agg.addedLines,
                removedLines = agg.removedLines,
                checkpointId = earliestForTurn?.id,
            ),
        )
    }

    return TurnFileDigest(
        files = changes,
        totalAdded = totalAdded,
        totalRemoved = totalRemoved,
    )
}

/**
 * Claude 风格的回合底部文件变更摘要胶囊；点击弹出底部抽屉查看全部修改文件并支持一键回滚本轮全部修改。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ClaudeTurnFileDigestBar(
    digest: TurnFileDigest,
    onOpenDiff: (relativePath: String, checkpointId: String?) -> Unit,
    onBatchRollback: (suspend (List<String>) -> Result<String>)? = null,
    modifier: Modifier = Modifier,
) {
    if (digest.files.isEmpty()) return

    val view = LocalView.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val codeFont = LocalCodeFontFamily.current
    val addColor = if (isDark) Color(0xFF7EE787) else Color(0xFF1A7F37)
    val delColor = if (isDark) Color(0xFFFF7B72) else Color(0xFFCF222E)
    val containerColor = if (isAmoled) Color(0xFF10100F) else MaterialTheme.colorScheme.surfaceContainerLow

    var showSheet by remember { mutableStateOf(false) }

    Surface(
        color = containerColor,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
        tonalElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable {
                Haptics.tick(view)
                showSheet = true
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.EditNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(17.dp),
            )
            Text(
                text = "本轮修改了 ${digest.files.size} 个文件",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (digest.totalAdded > 0 || digest.totalRemoved > 0) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (digest.totalAdded > 0) {
                        Text(
                            text = "+${digest.totalAdded}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = codeFont,
                            fontWeight = FontWeight.SemiBold,
                            color = addColor,
                        )
                    }
                    if (digest.totalRemoved > 0) {
                        Text(
                            text = "-${digest.totalRemoved}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = codeFont,
                            fontWeight = FontWeight.SemiBold,
                            color = delColor,
                        )
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(1.dp),
            ) {
                Text(
                    text = "查看变更",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false,
                )
                Icon(
                    imageVector = Icons.Filled.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }

    if (showSheet) {
        TurnChangesSheet(
            digest = digest,
            onOpenDiff = onOpenDiff,
            onBatchRollback = onBatchRollback,
            onDismiss = { showSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TurnChangesSheet(
    digest: TurnFileDigest,
    onOpenDiff: (relativePath: String, checkpointId: String?) -> Unit,
    onBatchRollback: (suspend (List<String>) -> Result<String>)?,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val editorialFont = LocalEditorialFontFamily.current
    val codeFont = LocalCodeFontFamily.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val addColor = if (isDark) Color(0xFF7EE787) else Color(0xFF1A7F37)
    val delColor = if (isDark) Color(0xFFFF7B72) else Color(0xFFCF222E)
    val rowSurfaceColor = if (isAmoled) Color(0xFF1A1A18) else MaterialTheme.colorScheme.surfaceContainer

    val rollbackIds = remember(digest) {
        digest.files.mapNotNull { it.checkpointId }.distinct()
    }
    var confirmingRollback by remember { mutableStateOf(false) }
    var isRollingBack by remember { mutableStateOf(false) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var feedbackIsError by remember { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = { if (!isRollingBack) onDismiss() },
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = "本轮文件变更",
                    fontFamily = editorialFont,
                    fontSize = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = buildString {
                        append("共 ${digest.files.size} 个文件")
                        if (digest.totalAdded > 0 || digest.totalRemoved > 0) {
                            append(" · +${digest.totalAdded} / -${digest.totalRemoved}")
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = codeFont,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
            )

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp),
            ) {
                items(
                    items = digest.files,
                    key = { it.relativePath.lowercase(Locale.ROOT) },
                ) { change ->
                    val opBg = when (change.op) {
                        "新建" -> addColor.copy(alpha = 0.14f)
                        "删除" -> delColor.copy(alpha = 0.14f)
                        else -> MaterialTheme.colorScheme.primaryContainer
                    }
                    val opFg = when (change.op) {
                        "新建" -> addColor
                        "删除" -> delColor
                        else -> MaterialTheme.colorScheme.onPrimaryContainer
                    }
                    Surface(
                        color = rowSurfaceColor,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(enabled = !isRollingBack) {
                                Haptics.tick(view)
                                scope.launch {
                                    try {
                                        sheetState.hide()
                                    } finally {
                                        onDismiss()
                                    }
                                    onOpenDiff(change.relativePath, change.checkpointId)
                                }
                            },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            Surface(
                                color = opBg,
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(
                                    text = change.op,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = opFg,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = change.relativePath,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = codeFont,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            if (change.addedLines > 0 || change.removedLines > 0) {
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (change.addedLines > 0) {
                                        Text(
                                            text = "+${change.addedLines}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = codeFont,
                                            fontWeight = FontWeight.SemiBold,
                                            color = addColor,
                                        )
                                    }
                                    if (change.removedLines > 0) {
                                        Text(
                                            text = "-${change.removedLines}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = codeFont,
                                            fontWeight = FontWeight.SemiBold,
                                            color = delColor,
                                        )
                                    }
                                }
                            }
                            Icon(
                                imageVector = Icons.Filled.ChevronRight,
                                contentDescription = "查看 Diff",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    }
                }
            }

            if (feedbackMessage != null) {
                Surface(
                    color = if (feedbackIsError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.primaryContainer
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                    ) {
                        Icon(
                            imageVector = if (feedbackIsError) Icons.Filled.ErrorOutline else Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = if (feedbackIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = feedbackMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = if (feedbackIsError) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onPrimaryContainer
                            },
                        )
                    }
                }
            }

            if (onBatchRollback != null && rollbackIds.isNotEmpty()) {
                HorizontalDivider(
                    thickness = 0.5.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                )
                if (confirmingRollback) {
                    // 内联两步确认条：严禁在 ModalBottomSheet 上再叠 AlertDialog（Android 16 窗口安全）
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(17.dp),
                                )
                                Text(
                                    text = "将这 ${rollbackIds.size} 个文件恢复到本轮修改前状态？此操作会覆盖当前工作区内容。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                TextButton(
                                    enabled = !isRollingBack,
                                    onClick = { confirmingRollback = false },
                                ) {
                                    Text("取消")
                                }
                                Spacer(Modifier.width(8.dp))
                                Button(
                                    enabled = !isRollingBack,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MaterialTheme.colorScheme.error,
                                        contentColor = MaterialTheme.colorScheme.onError,
                                    ),
                                    onClick = {
                                        Haptics.confirm(view)
                                        isRollingBack = true
                                        feedbackMessage = null
                                        scope.launch {
                                            try {
                                                val res = onBatchRollback(rollbackIds)
                                                res.fold(
                                                    onSuccess = { msg ->
                                                        feedbackIsError = false
                                                        feedbackMessage = msg.ifBlank { "已回滚 ${rollbackIds.size} 个文件" }
                                                        confirmingRollback = false
                                                    },
                                                    onFailure = { err ->
                                                        feedbackIsError = true
                                                        feedbackMessage = err.message?.ifBlank { "回滚失败" } ?: "回滚失败"
                                                        confirmingRollback = false
                                                    },
                                                )
                                            } catch (ce: CancellationException) {
                                                throw ce
                                            } catch (t: Throwable) {
                                                feedbackIsError = true
                                                feedbackMessage = t.message?.ifBlank { "回滚失败" } ?: "回滚失败"
                                                confirmingRollback = false
                                            } finally {
                                                isRollingBack = false
                                            }
                                        }
                                    },
                                ) {
                                    if (isRollingBack) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.onError,
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text("回滚中…")
                                    } else {
                                        Text("确认回滚")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    OutlinedButton(
                        enabled = !isRollingBack,
                        onClick = {
                            Haptics.tick(view)
                            confirmingRollback = true
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Restore,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("撤销本轮全部修改 (${rollbackIds.size})")
                    }
                }
            } else {
                Spacer(Modifier.height(2.dp))
            }
        }
    }
}
