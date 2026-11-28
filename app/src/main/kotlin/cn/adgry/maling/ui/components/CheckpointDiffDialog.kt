package cn.adgry.maling.ui.components

import android.content.ClipData
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.WrapText
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.data.DiffLine
import cn.adgry.maling.data.DiffSummary
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.data.FileCheckpointRepo
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A5 全屏文件变更 Diff 审查与一键回滚弹窗。
 *
 * - 彩色统一 Diff（`+` 绿、`-` 红、双栏行号、代码块水平滚动/自动换行切换、高对比浅/深/AMOLED 配色）；
 * - 顶部摘要徽章（`+N` / `-M`）与变更元数据；
 * - 回滚前强制弹出二次确认对话框，区分「恢复原文件」与「删除新建文件」。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckpointDiffDialog(
    checkpoint: FileCheckpoint,
    beforeText: String,
    afterText: String,
    onRollback: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val codeFont = LocalCodeFontFamily.current

    var softWrap by remember { mutableStateOf(false) }
    var confirmRollback by remember { mutableStateOf(false) }

    val diffState by produceState<DiffSummary?>(
        initialValue = null,
        checkpoint.id,
        checkpoint.snapshotSkipped,
        beforeText,
        afterText,
    ) {
        if (checkpoint.snapshotSkipped) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            FileCheckpointRepo.computeUnifiedDiff(beforeText, afterText)
        }
    }

    val addBg = if (darkTheme) Color(0xFF143D21) else Color(0xFFDFF6DD)
    val addFg = if (darkTheme) Color(0xFF7EE787) else Color(0xFF116329)
    val delBg = if (darkTheme) Color(0xFF521818) else Color(0xFFFFEBE9)
    val delFg = if (darkTheme) Color(0xFFFF7B72) else Color(0xFF82071E)
    val hunkBg = if (darkTheme) Color(0xFF12304D) else Color(0xFFDDF4FF)
    val hunkFg = if (darkTheme) Color(0xFF79C0FF) else Color(0xFF0969DA)

    val canRollback = !checkpoint.snapshotSkipped

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        val dialogView = LocalView.current
        SideEffect {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0f)
                val controller = WindowCompat.getInsetsController(dialogWindow, dialogView)
                controller.isAppearanceLightStatusBars = !darkTheme
                controller.isAppearanceLightNavigationBars = !darkTheme
            }
        }

        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            Scaffold(
                containerColor = Color.Transparent,
                topBar = {
                    ClaudeTopBar(
                        title = checkpoint.relPath.substringAfterLast('/'),
                        subtitle = "${checkpoint.toolName} · ${formatCheckpointTime(checkpoint.timestamp)}",
                        onBack = onDismiss,
                        actions = {
                            IconButton(
                                onClick = { softWrap = !softWrap },
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.WrapText,
                                    contentDescription = if (softWrap) "关闭自动换行" else "开启自动换行",
                                    tint = if (softWrap) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            IconButton(
                                onClick = {
                                    val summary = diffState ?: return@IconButton
                                    val path = checkpoint.relPath
                                    scope.launch {
                                        val diffText = try {
                                            withContext(Dispatchers.Default) {
                                                formatUnifiedDiffText(path, summary)
                                            }
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        }
                                        clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("diff", diffText)))
                                        Toast.makeText(context, "已复制 Diff", Toast.LENGTH_SHORT).show()
                                    }
                                },
                                enabled = diffState != null && diffState?.lines?.isNotEmpty() == true,
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = "复制 Diff")
                            }
                            TextButton(
                                onClick = { confirmRollback = true },
                                enabled = canRollback,
                                contentPadding = PaddingValues(horizontal = 6.dp),
                            ) {
                                Icon(Icons.Filled.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(3.dp))
                                Text(
                                    text = "回滚",
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    // 文件路径与 +/- 统计摘要栏
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = checkpoint.relPath,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = codeFont,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = if (checkpoint.existedBefore) {
                                        "原文件大小 ${formatBytesCompact(checkpoint.sizeBefore)}"
                                    } else {
                                        "本次操作新建文件"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            val summary = diffState
                            if (!checkpoint.snapshotSkipped && summary != null) {
                                Spacer(Modifier.width(8.dp))
                                DiffCountBadge(
                                    text = "+${summary.added}",
                                    bg = addBg,
                                    fg = addFg,
                                )
                                Spacer(Modifier.width(6.dp))
                                DiffCountBadge(
                                    text = "-${summary.removed}",
                                    bg = delBg,
                                    fg = delFg,
                                )
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    val summary = diffState
                    when {
                        checkpoint.snapshotSkipped -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(16.dp),
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 24.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Warning,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(40.dp),
                                        )
                                        Spacer(Modifier.height(12.dp))
                                        Text(
                                            text = "文件过大或为二进制，未保存文本快照",
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            textAlign = TextAlign.Center,
                                        )
                                        Spacer(Modifier.height(6.dp))
                                        Text(
                                            text = checkpoint.note.ifBlank { "此文件未保存变更前内容快照，因此无法展示文本 Diff 或执行自动回滚。" },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            textAlign = TextAlign.Center,
                                        )
                                    }
                                }
                            }
                        }
                        summary == null -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator()
                            }
                        }
                        summary.lines.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                        modifier = Modifier.size(44.dp),
                                    )
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = "当前文件内容与变更前一致",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                        }
                        else -> {
                            if (summary.truncated) {
                                Surface(
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Info,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "差异行数较多，仅展示前 ${summary.lines.size} 行（完整变更仍可安全回滚）",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }

                            val density = LocalDensity.current
                            val textMeasurer = rememberTextMeasurer()
                            val hScroll = rememberScrollState()
                            LaunchedEffect(checkpoint.id, summary.lines) {
                                hScroll.scrollTo(0)
                            }
                            val normalFg = MaterialTheme.colorScheme.onSurface
                            val gutterFg = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f)
                            val gutterStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = codeFont,
                                fontSize = 11.sp,
                            )
                            val prefixStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = codeFont,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            val codeStyle = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = codeFont,
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )

                            val maxDigits = remember(summary.lines) {
                                val maxLineNo = summary.lines.maxOfOrNull { maxOf(it.oldLineNo ?: 0, it.newLineNo ?: 0) } ?: 0
                                maxOf(4, maxLineNo.toString().length)
                            }
                            val lineNoColWidth: Dp = remember(maxDigits, gutterStyle, density) {
                                val sample = "8".repeat(maxDigits)
                                val px = textMeasurer.measure(AnnotatedString(sample), style = gutterStyle, maxLines = 1).size.width
                                with(density) { px.toDp() } + 10.dp
                            }
                            val prefixColWidth: Dp = remember(prefixStyle, density) {
                                val px = textMeasurer.measure(AnnotatedString("+"), style = prefixStyle, maxLines = 1).size.width
                                with(density) { px.toDp() } + 8.dp
                            }
                            val maxCodeLineWidth: Dp = remember(summary.lines, codeStyle, density) {
                                val longestSamples = summary.lines
                                    .asSequence()
                                    .map { it.text }
                                    .sortedByDescending { line ->
                                        line.sumOf { ch ->
                                            when {
                                                ch == '\t' -> 8
                                                ch.code > 0x2E7F -> 2
                                                else -> 1
                                            }
                                        }
                                    }
                                    .take(8)
                                    .toList()
                                val maxPx = longestSamples.maxOfOrNull { sample ->
                                    val expanded = if ('\t' in sample) sample.replace("\t", "        ") else sample
                                    textMeasurer.measure(
                                        text = AnnotatedString(expanded.ifEmpty { " " }),
                                        style = codeStyle,
                                        softWrap = false,
                                        maxLines = 1,
                                    ).size.width
                                } ?: 0
                                with(density) { maxPx.toDp() } + 24.dp
                            }

                            BoxWithConstraints(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.surface),
                            ) {
                                val minContentWidth = (lineNoColWidth * 2) + prefixColWidth + maxCodeLineWidth + 16.dp
                                val unifiedRowWidth = maxOf(maxWidth, minContentWidth)

                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .then(if (softWrap) Modifier else Modifier.horizontalScroll(hScroll)),
                                ) {
                                    LazyColumn(
                                        modifier = if (softWrap) {
                                            Modifier.fillMaxSize()
                                        } else {
                                            Modifier
                                                .width(unifiedRowWidth)
                                                .fillMaxHeight()
                                        },
                                        contentPadding = PaddingValues(vertical = 8.dp),
                                    ) {
                                        itemsIndexed(
                                            items = summary.lines,
                                            key = { idx, line ->
                                                "$idx:${line.kind.ordinal}:${line.oldLineNo ?: -1}:${line.newLineNo ?: -1}"
                                            },
                                        ) { idx, line ->
                                            val prev = if (idx > 0) summary.lines[idx - 1] else null
                                            val isNewHunk = prev != null && hasLineGap(prev, line)
                                            if (isNewHunk) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(hunkBg)
                                                        .padding(horizontal = 10.dp, vertical = 3.dp),
                                                ) {
                                                    Text(
                                                        text = "@@ -${line.oldLineNo ?: "-"} +${line.newLineNo ?: "-"} @@",
                                                        style = MaterialTheme.typography.labelSmall.copy(
                                                            fontFamily = codeFont,
                                                            fontSize = 11.sp,
                                                        ),
                                                        color = hunkFg,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }

                                            val (rowBg, rowFg, prefix) = when (line.kind) {
                                                DiffLine.Kind.ADD -> Triple(addBg, addFg, "+")
                                                DiffLine.Kind.REMOVE -> Triple(delBg, delFg, "-")
                                                DiffLine.Kind.CONTEXT -> Triple(Color.Transparent, normalFg, " ")
                                            }

                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .background(rowBg)
                                                    .padding(horizontal = 6.dp, vertical = 1.dp),
                                                verticalAlignment = Alignment.Top,
                                            ) {
                                                Text(
                                                    text = line.oldLineNo?.toString() ?: "",
                                                    style = gutterStyle,
                                                    color = gutterFg,
                                                    textAlign = TextAlign.End,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier
                                                        .width(lineNoColWidth)
                                                        .padding(end = 6.dp),
                                                )
                                                Text(
                                                    text = line.newLineNo?.toString() ?: "",
                                                    style = gutterStyle,
                                                    color = gutterFg,
                                                    textAlign = TextAlign.End,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier
                                                        .width(lineNoColWidth)
                                                        .padding(end = 6.dp),
                                                )
                                                Text(
                                                    text = prefix,
                                                    style = prefixStyle,
                                                    color = rowFg,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.width(prefixColWidth),
                                                )
                                                Box(modifier = Modifier.weight(1f)) {
                                                    SelectionContainer {
                                                        Text(
                                                            text = line.text.ifEmpty { " " },
                                                            style = codeStyle,
                                                            color = rowFg,
                                                            softWrap = softWrap,
                                                            modifier = Modifier.fillMaxWidth(),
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
            }
        }

        if (confirmRollback) {
            AlertDialog(
                onDismissRequest = { confirmRollback = false },
                title = { Text("确认回滚文件变更？") },
                text = {
                    val desc = if (checkpoint.existedBefore) {
                        "将把「${checkpoint.relPath}」恢复到 ${formatCheckpointTime(checkpoint.timestamp)} 之前的内容，当前修改会被覆盖。"
                    } else {
                        "「${checkpoint.relPath}」为本次操作新建的文件，回滚将会删除该文件。"
                    }
                    Text(desc)
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            confirmRollback = false
                            onRollback()
                        },
                    ) {
                        Text(
                            text = if (checkpoint.existedBefore) "确认恢复" else "确认删除",
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { confirmRollback = false }) { Text("取消") }
                },
            )
        }
    }
}

/**
 * A5 文件变更检查点历史抽屉：查看所有记录、点击进入 Diff/回滚，以及一键清空历史。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CheckpointHistorySheet(
    checkpoints: List<FileCheckpoint>,
    onInspect: (FileCheckpoint) -> Unit,
    onClearAll: () -> Unit,
    onDismiss: () -> Unit,
) {
    var confirmClear by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val codeFont = LocalCodeFontFamily.current
    val editorialFont = LocalEditorialFontFamily.current

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = claudeSheetContainerColor(),
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Filled.History,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "文件变更记录 (${checkpoints.size})",
                    fontFamily = editorialFont,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Normal,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (checkpoints.isNotEmpty() && !confirmClear) {
                    TextButton(onClick = { confirmClear = true }) {
                        Icon(
                            imageVector = Icons.Filled.DeleteSweep,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = "清空",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }

            if (confirmClear && checkpoints.isNotEmpty()) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = "确定清空全部 ${checkpoints.size} 条快照记录？不影响当前工作区文件，但后续无法回滚历史变更。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        ) {
                            TextButton(onClick = { confirmClear = false }) {
                                Text(
                                    text = "取消",
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            Button(
                                onClick = {
                                    confirmClear = false
                                    onClearAll()
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            ) {
                                Text("确认清空", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            if (checkpoints.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 36.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f),
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "暂无 Agent 文件修改检查点",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "当 Agent 写入或修改工作区文件时会自动记录快照",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(checkpoints, key = { _, item -> item.id }) { _, cp ->
                        val badgeLabel = when {
                            cp.snapshotSkipped -> "仅记录"
                            cp.existedBefore -> "修改"
                            else -> "新建"
                        }
                        val badgeBg = when {
                            cp.snapshotSkipped -> MaterialTheme.colorScheme.surfaceContainerHighest
                            cp.existedBefore -> MaterialTheme.colorScheme.primaryContainer
                            else -> MaterialTheme.colorScheme.tertiaryContainer
                        }
                        val badgeFg = when {
                            cp.snapshotSkipped -> MaterialTheme.colorScheme.onSurfaceVariant
                            cp.existedBefore -> MaterialTheme.colorScheme.onPrimaryContainer
                            else -> MaterialTheme.colorScheme.onTertiaryContainer
                        }

                        ClaudeCardSurface(
                            shape = RoundedCornerShape(12.dp),
                            onClick = { onInspect(cp) },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .background(badgeBg, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 7.dp, vertical = 3.dp),
                                ) {
                                    Text(
                                        text = badgeLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = badgeFg,
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = cp.relPath,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontFamily = codeFont,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Spacer(Modifier.height(2.dp))
                                    Text(
                                        text = buildString {
                                            append(cp.toolName)
                                            append(" · ")
                                            append(formatCheckpointTime(cp.timestamp))
                                            if (cp.existedBefore) {
                                                append(" · ")
                                                append(formatBytesCompact(cp.sizeBefore))
                                            }
                                            if (cp.note.isNotBlank()) {
                                                append(" · ")
                                                append(cp.note)
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(Modifier.width(6.dp))
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                                    contentDescription = "查看 Diff",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiffCountBadge(text: String, bg: Color, fg: Color) {
    Box(
        modifier = Modifier
            .background(bg, RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = LocalCodeFontFamily.current,
            fontWeight = FontWeight.Bold,
            color = fg,
        )
    }
}

private fun hasLineGap(prev: DiffLine, next: DiffLine): Boolean {
    val oldGap = prev.oldLineNo != null && next.oldLineNo != null && (next.oldLineNo - prev.oldLineNo > 1)
    val newGap = prev.newLineNo != null && next.newLineNo != null && (next.newLineNo - prev.newLineNo > 1)
    return oldGap || newGap
}

private fun formatUnifiedDiffText(relPath: String, summary: DiffSummary): String = buildString {
    appendLine("--- a/$relPath")
    appendLine("+++ b/$relPath")
    summary.lines.forEach { line ->
        val p = when (line.kind) {
            DiffLine.Kind.ADD -> "+"
            DiffLine.Kind.REMOVE -> "-"
            DiffLine.Kind.CONTEXT -> " "
        }
        append(p).appendLine(line.text)
    }
}

private fun formatCheckpointTime(ts: Long): String =
    SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date(ts))

private fun formatBytesCompact(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
}
