package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.WrapText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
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
import cn.adgry.maling.util.DiffLine
import cn.adgry.maling.util.DiffLineKind
import cn.adgry.maling.util.Haptics
import cn.adgry.maling.util.TextDiffEngine
import cn.adgry.maling.util.TextDiffResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wave 12 全屏回复 / Arena 双模型行级 Diff 对比弹窗。
 *
 * - 支持直接对比 `leftLabel/leftText` vs `rightLabel/rightText`（Arena 双模型对比），
 *   或在传入 `versionChoices.size >= 2` 时自由切换任意左右历史版本并一键互换；
 * - 差异计算在 `Dispatchers.Default` 异步执行，内置弹窗级 `SnackbarHost`，支持「仅看变更 / 全部对比」、
 *   「自动换行 / 整体横向滚动」、一键复制标准统一 Diff，并完整适配 Light / Dark / AMOLED 高对比主题。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReplyDiffDialog(
    title: String,
    leftLabel: String,
    leftText: String,
    rightLabel: String,
    rightText: String,
    versionChoices: List<Pair<String, String>> = emptyList(),
    initialLeftIndex: Int = 0,
    initialRightIndex: Int = 1,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboard.current
    val hostView = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val darkTheme = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val hasVersionPicker = versionChoices.size >= 2
    var leftIndex by remember(versionChoices, initialLeftIndex) {
        mutableIntStateOf(
            if (hasVersionPicker) initialLeftIndex.coerceIn(0, versionChoices.lastIndex) else 0,
        )
    }
    var rightIndex by remember(versionChoices, initialLeftIndex, initialRightIndex) {
        val safeLeft = if (hasVersionPicker) initialLeftIndex.coerceIn(0, versionChoices.lastIndex) else 0
        val rawRight = if (hasVersionPicker) initialRightIndex.coerceIn(0, versionChoices.lastIndex) else 1
        val distinctRight = if (hasVersionPicker && rawRight == safeLeft) {
            (safeLeft + 1) % versionChoices.size
        } else {
            rawRight
        }
        mutableIntStateOf(distinctRight)
    }
    var onlyChanges by remember { mutableStateOf(false) }
    var softWrap by remember { mutableStateOf(true) }

    val activeLeftLabel = if (hasVersionPicker) versionChoices[leftIndex].first else leftLabel
    val activeLeftText = if (hasVersionPicker) versionChoices[leftIndex].second else leftText
    val activeRightLabel = if (hasVersionPicker) versionChoices[rightIndex].first else rightLabel
    val activeRightText = if (hasVersionPicker) versionChoices[rightIndex].second else rightText

    val diffResult by produceState<TextDiffResult?>(
        initialValue = null,
        activeLeftText,
        activeRightText,
    ) {
        // 保留旧结果直至新计算完成，避免切换版本/互换时短暂闪烁空白加载态
        value = try {
            withContext(Dispatchers.Default) {
                TextDiffEngine.diffLines(activeLeftText, activeRightText)
            }
        } catch (ce: CancellationException) {
            throw ce
        }
    }

    val displayLines = remember(diffResult, onlyChanges) {
        val res = diffResult ?: return@remember emptyList()
        if (onlyChanges) TextDiffEngine.filterChangesWithContext(res.lines, contextLines = 2) else res.lines
    }

    val addBg = if (darkTheme) Color(0xFF143D21) else Color(0xFFDFF6DD)
    val addFg = if (darkTheme) Color(0xFF7EE787) else Color(0xFF116329)
    val delBg = if (darkTheme) Color(0xFF521818) else Color(0xFFFFEBE9)
    val delFg = if (darkTheme) Color(0xFFFF7B72) else Color(0xFF82071E)
    val sepBg = if (darkTheme) Color(0xFF12304D) else Color(0xFFDDF4FF)
    val sepFg = if (darkTheme) Color(0xFF79C0FF) else Color(0xFF0969DA)

    fun showLocalNotice(msg: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg, duration = SnackbarDuration.Short)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler { onDismiss() }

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
                snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                            }
                        },
                        title = {
                            Text(
                                text = title.ifBlank { "回复差异对比" },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        actions = {
                            TextButton(
                                enabled = diffResult != null,
                                onClick = {
                                    val res = diffResult ?: return@TextButton
                                    val snapLeft = activeLeftLabel
                                    val snapRight = activeRightLabel
                                    Haptics.confirm(hostView)
                                    scope.launch {
                                        val unified = try {
                                            withContext(Dispatchers.Default) {
                                                TextDiffEngine.formatUnifiedDiff(
                                                    result = res,
                                                    leftLabel = snapLeft,
                                                    rightLabel = snapRight,
                                                )
                                            }
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        }
                                        clipboard.setClipEntry(
                                            ClipEntry(ClipData.newPlainText("reply_diff", unified)),
                                        )
                                        showLocalNotice("已复制统一 Diff")
                                    }
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp),
                            ) {
                                Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("复制 Diff", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                            }
                        },
                    )
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .imePadding(),
                ) {
                    // 1. 左右版本选择器（多版本支持下拉切换 + 一键互换；双模型直接展示对照条）
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        ) {
                            if (hasVersionPicker) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    VersionSelectorDropdown(
                                        prefix = "左",
                                        selectedLabel = activeLeftLabel,
                                        choices = versionChoices,
                                        selectedIndex = leftIndex,
                                        otherSelectedIndex = rightIndex,
                                        accentColor = delFg,
                                        onSelect = { idx ->
                                            Haptics.tick(hostView)
                                            if (idx == rightIndex) {
                                                val prevLeft = leftIndex
                                                leftIndex = idx
                                                rightIndex = prevLeft
                                            } else {
                                                leftIndex = idx
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                    IconButton(
                                        onClick = {
                                            Haptics.tick(hostView)
                                            val tmp = leftIndex
                                            leftIndex = rightIndex
                                            rightIndex = tmp
                                        },
                                        modifier = Modifier.size(36.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.SwapHoriz,
                                            contentDescription = "互换左右版本",
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                    VersionSelectorDropdown(
                                        prefix = "右",
                                        selectedLabel = activeRightLabel,
                                        choices = versionChoices,
                                        selectedIndex = rightIndex,
                                        otherSelectedIndex = leftIndex,
                                        accentColor = addFg,
                                        onSelect = { idx ->
                                            Haptics.tick(hostView)
                                            if (idx == leftIndex) {
                                                val prevRight = rightIndex
                                                rightIndex = idx
                                                leftIndex = prevRight
                                            } else {
                                                rightIndex = idx
                                            }
                                        },
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            } else {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    DiffSideBadge(
                                        sign = "−",
                                        label = activeLeftLabel.ifBlank { "左侧" },
                                        bg = delBg,
                                        fg = delFg,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = "vs",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    DiffSideBadge(
                                        sign = "+",
                                        label = activeRightLabel.ifBlank { "右侧" },
                                        bg = addBg,
                                        fg = addFg,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }

                            // 2. 摘要统计 + 过滤/换行控制条
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                            ) {
                                val res = diffResult
                                if (res != null) {
                                    StatPill(text = "+${res.addedCount}", bg = addBg, fg = addFg)
                                    StatPill(text = "-${res.removedCount}", bg = delBg, fg = delFg)
                                    StatPill(
                                        text = "相似度 ${res.similarityPercent}%",
                                        bg = MaterialTheme.colorScheme.primaryContainer,
                                        fg = MaterialTheme.colorScheme.onPrimaryContainer,
                                    )
                                }

                                FilterChip(
                                    selected = onlyChanges,
                                    onClick = {
                                        Haptics.tick(hostView)
                                        onlyChanges = !onlyChanges
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Filled.FilterList, contentDescription = null, modifier = Modifier.size(15.dp))
                                    },
                                    label = {
                                        Text(
                                            text = if (onlyChanges) "仅看变更" else "全部对比",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    },
                                )

                                FilterChip(
                                    selected = softWrap,
                                    onClick = {
                                        Haptics.tick(hostView)
                                        softWrap = !softWrap
                                    },
                                    leadingIcon = {
                                        Icon(Icons.Filled.WrapText, contentDescription = null, modifier = Modifier.size(15.dp))
                                    },
                                    label = {
                                        Text(
                                            text = "自动换行",
                                            style = MaterialTheme.typography.labelMedium,
                                            maxLines = 1,
                                            softWrap = false,
                                        )
                                    },
                                )
                            }

                            if (diffResult?.truncated == true) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Info,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = "单侧内容超过 ${TextDiffEngine.MAX_LINES_PER_SIDE} 行，已截断前 ${TextDiffEngine.MAX_LINES_PER_SIDE} 行进行对比",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

                    // 3. Diff 主体内容区
                    val res = diffResult
                    when {
                        res == null -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 3.dp)
                                    Spacer(Modifier.height(10.dp))
                                    Text(
                                        text = "正在计算行级差异…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                        displayLines.isEmpty() -> {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.CheckCircle,
                                        contentDescription = null,
                                        tint = addFg,
                                        modifier = Modifier.size(36.dp),
                                    )
                                    Text(
                                        text = if (res.lines.isEmpty()) {
                                            "两侧内容均为空"
                                        } else {
                                            "两版内容完全一致（相似度 100%）"
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    if (onlyChanges && res.lines.isNotEmpty()) {
                                        TextButton(onClick = { onlyChanges = false }) {
                                            Text("切换为全部对比")
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            ReplyDiffLinesPane(
                                lines = displayLines,
                                softWrap = softWrap,
                                addBg = addBg,
                                addFg = addFg,
                                delBg = delBg,
                                delFg = delFg,
                                sepBg = sepBg,
                                sepFg = sepFg,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionSelectorDropdown(
    prefix: String,
    selectedLabel: String,
    choices: List<Pair<String, String>>,
    selectedIndex: Int,
    otherSelectedIndex: Int,
    accentColor: Color,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(0.8.dp, accentColor.copy(alpha = 0.55f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(
                text = "$prefix:",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = accentColor,
                maxLines = 1,
                softWrap = false,
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = selectedLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Icon(
                imageVector = Icons.Filled.ArrowDropDown,
                contentDescription = null,
                modifier = Modifier.size(16.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            choices.forEachIndexed { idx, (label, _) ->
                val isOther = idx == otherSelectedIndex
                DropdownMenuItem(
                    text = {
                        Text(
                            text = if (isOther) "$label（对侧 · 点击互换）" else label,
                            fontWeight = if (idx == selectedIndex) FontWeight.Bold else FontWeight.Normal,
                            color = when {
                                idx == selectedIndex -> MaterialTheme.colorScheme.primary
                                isOther -> MaterialTheme.colorScheme.onSurfaceVariant
                                else -> MaterialTheme.colorScheme.onSurface
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    onClick = {
                        expanded = false
                        onSelect(idx)
                    },
                )
            }
        }
    }
}

@Composable
private fun DiffSideBadge(
    sign: String,
    label: String,
    bg: Color,
    fg: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = bg,
        modifier = modifier,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
        ) {
            Text(
                text = sign,
                style = MaterialTheme.typography.labelMedium,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                color = fg,
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatPill(
    text: String,
    bg: Color,
    fg: Color,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = bg,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun ReplyDiffLinesPane(
    lines: List<DiffLine>,
    softWrap: Boolean,
    addBg: Color,
    addFg: Color,
    delBg: Color,
    delFg: Color,
    sepBg: Color,
    sepFg: Color,
    modifier: Modifier = Modifier,
) {
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 19.sp,
    )
    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // 按当前 fontScale / uiScale 动态测量 4 位行号与符号列宽，杜绝高缩放截断
    val lineNoColWidth: Dp = remember(density, codeStyle) {
        val px = textMeasurer.measure(
            text = AnnotatedString("9999"),
            style = codeStyle,
            softWrap = false,
            maxLines = 1,
        ).size.width
        with(density) { px.toDp() } + 4.dp
    }
    val signColWidth: Dp = remember(density, codeStyle) {
        val px = textMeasurer.measure(
            text = AnnotatedString("+"),
            style = codeStyle.copy(fontWeight = FontWeight.Bold),
            softWrap = false,
            maxLines = 1,
        ).size.width
        with(density) { px.toDp() } + 4.dp
    }
    val gutterWidth: Dp = lineNoColWidth * 2 + 4.dp + signColWidth

    if (softWrap) {
        SelectionContainer(modifier = modifier) {
            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(lines, key = { idx, item -> "$idx:${item.kind.ordinal}:${item.leftLineNo}:${item.rightLineNo}" }) { _, line ->
                    ReplyDiffRow(
                        line = line,
                        softWrap = true,
                        codeStyle = codeStyle,
                        lineNoColWidth = lineNoColWidth,
                        signColWidth = signColWidth,
                        gutterWidth = gutterWidth,
                        addBg = addBg,
                        addFg = addFg,
                        delBg = delBg,
                        delFg = delFg,
                        sepBg = sepBg,
                        sepFg = sepFg,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    } else {
        // 单一外层 horizontalScroll：按制表符与宽字符实测多条候选行最大像素宽度，切换版本时重置横向滚动
        val hScroll = rememberScrollState()
        LaunchedEffect(lines) {
            hScroll.scrollTo(0)
        }
        val candidateLines = remember(lines) {
            lines
                .asSequence()
                .filter { !TextDiffEngine.isSeparatorLine(it) && it.text.isNotEmpty() }
                .sortedByDescending { line ->
                    var score = 0
                    for (ch in line.text) {
                        score += when {
                            ch == '\t' -> 8
                            ch.code > 0x7F -> 2
                            else -> 1
                        }
                    }
                    score
                }
                .take(8)
                .map { it.text }
                .toList()
        }
        val measuredContentWidth = remember(candidateLines, density, codeStyle, gutterWidth) {
            var maxPx = 0
            for (raw in candidateLines) {
                // 制表符按 8 空格保守展开测宽，避免系统制表位展开后右侧裁切
                val expanded = if ('\t' in raw) raw.replace("\t", "        ") else raw
                val px = textMeasurer.measure(
                    text = AnnotatedString(expanded),
                    style = codeStyle,
                    softWrap = false,
                    maxLines = 1,
                ).size.width
                if (px > maxPx) maxPx = px
            }
            with(density) { maxPx.toDp() } + gutterWidth + 32.dp
        }

        BoxWithConstraints(modifier = modifier) {
            val rowWidth = maxOf(maxWidth, measuredContentWidth)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .horizontalScroll(hScroll),
            ) {
                SelectionContainer {
                    LazyColumn(
                        contentPadding = PaddingValues(vertical = 8.dp),
                        modifier = Modifier
                            .width(rowWidth)
                            .fillMaxHeight(),
                    ) {
                        itemsIndexed(lines, key = { idx, item -> "$idx:${item.kind.ordinal}:${item.leftLineNo}:${item.rightLineNo}" }) { _, line ->
                            ReplyDiffRow(
                                line = line,
                                softWrap = false,
                                codeStyle = codeStyle,
                                lineNoColWidth = lineNoColWidth,
                                signColWidth = signColWidth,
                                gutterWidth = gutterWidth,
                                addBg = addBg,
                                addFg = addFg,
                                delBg = delBg,
                                delFg = delFg,
                                sepBg = sepBg,
                                sepFg = sepFg,
                                modifier = Modifier.width(rowWidth),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReplyDiffRow(
    line: DiffLine,
    softWrap: Boolean,
    codeStyle: TextStyle,
    lineNoColWidth: Dp,
    signColWidth: Dp,
    gutterWidth: Dp,
    addBg: Color,
    addFg: Color,
    delBg: Color,
    delFg: Color,
    sepBg: Color,
    sepFg: Color,
    modifier: Modifier = Modifier,
) {
    if (TextDiffEngine.isSeparatorLine(line)) {
        DisableSelection {
            Box(
                modifier = modifier
                    .background(sepBg)
                    .padding(horizontal = 12.dp, vertical = 5.dp),
            ) {
                Text(
                    text = line.text,
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = sepFg,
                )
            }
        }
        return
    }

    val rowBg = when (line.kind) {
        DiffLineKind.ADDED -> addBg
        DiffLineKind.REMOVED -> delBg
        DiffLineKind.EQUAL -> Color.Transparent
    }
    val textColor = when (line.kind) {
        DiffLineKind.ADDED -> addFg
        DiffLineKind.REMOVED -> delFg
        DiffLineKind.EQUAL -> MaterialTheme.colorScheme.onBackground
    }
    val sign = when (line.kind) {
        DiffLineKind.ADDED -> "+"
        DiffLineKind.REMOVED -> "-"
        DiffLineKind.EQUAL -> " "
    }

    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .background(rowBg)
            .padding(horizontal = 6.dp, vertical = 2.dp),
    ) {
        DisableSelection {
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.width(gutterWidth),
            ) {
                Text(
                    text = line.leftLineNo?.toString().orEmpty(),
                    style = codeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(lineNoColWidth),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = line.rightLineNo?.toString().orEmpty(),
                    style = codeStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(lineNoColWidth),
                )
                Text(
                    text = sign,
                    style = codeStyle.copy(fontWeight = FontWeight.Bold),
                    color = textColor,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.width(signColWidth),
                )
            }
        }
        Text(
            text = line.text.ifEmpty { " " },
            style = codeStyle,
            color = textColor,
            softWrap = softWrap,
            modifier = Modifier.weight(1f),
        )
    }
}
