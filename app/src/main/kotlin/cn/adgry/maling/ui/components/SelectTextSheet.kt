package cn.adgry.maling.ui.components

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FormatQuote
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.launch

private val FENCE_START_RX = Regex("^(`{3,}|~{3,})(.*)$")
private val WHITESPACE_COLLAPSE_RX = Regex("[\\r\\n\\t]+")

private enum class SelectTextMode(val label: String) {
    PARAGRAPH("按段点选"),
    FREE_SELECT("自由划词"),
}

private data class ReadableTextBlock(
    val text: String,
    val isCode: Boolean = false,
    val codeLang: String = "",
)

/**
 * 将长消息拆分为易读段落与完整围栏代码块，避免按空行把代码块截断。
 */
private fun splitReadableBlocks(raw: String): List<ReadableTextBlock> {
    if (raw.isBlank()) return emptyList()
    val lines = raw.replace("\r\n", "\n").split("\n")
    val out = mutableListOf<ReadableTextBlock>()
    val paraBuf = StringBuilder()
    val codeBuf = StringBuilder()
    var inFence = false
    var fenceMarker = ""
    var fenceLang = ""

    fun flushPara() {
        val text = paraBuf.toString().trim()
        if (text.isNotEmpty()) {
            out += ReadableTextBlock(text = text, isCode = false)
        }
        paraBuf.clear()
    }

    fun flushCode() {
        val code = codeBuf.toString().trimEnd()
        if (code.isNotEmpty()) {
            val fence = fenceMarker.ifBlank { "```" }
            val wrapped = if (fenceLang.isNotBlank()) "$fence$fenceLang\n$code\n$fence" else "$fence\n$code\n$fence"
            out += ReadableTextBlock(text = wrapped, isCode = true, codeLang = fenceLang)
        }
        codeBuf.clear()
    }

    for (line in lines) {
        val trimmedStart = line.trimStart()
        if (!inFence) {
            val fenceMatch = FENCE_START_RX.find(trimmedStart)
            if (fenceMatch != null) {
                flushPara()
                inFence = true
                fenceMarker = fenceMatch.groupValues[1]
                fenceLang = fenceMatch.groupValues[2].trim()
                continue
            }
            if (line.isBlank()) {
                flushPara()
            } else {
                if (paraBuf.isNotEmpty()) paraBuf.append('\n')
                paraBuf.append(line)
            }
        } else {
            val closeChar = fenceMarker.first()
            val isClosing = trimmedStart.length >= fenceMarker.length &&
                trimmedStart.all { it == closeChar || it == ' ' || it == '\t' } &&
                trimmedStart.count { it == closeChar } >= fenceMarker.length
            if (isClosing) {
                flushCode()
                inFence = false
                fenceMarker = ""
                fenceLang = ""
            } else {
                if (codeBuf.isNotEmpty()) codeBuf.append('\n')
                codeBuf.append(line)
            }
        }
    }
    if (inFence) {
        flushCode()
    } else {
        flushPara()
    }
    return out
}

private fun deriveDefaultMemoryKey(snippet: String): String {
    val firstLine = snippet.lineSequence()
        .map { it.trim() }
        .filterNot { it.isBlank() || FENCE_START_RX.matches(it) }
        .map { it.trimStart('#', '-', '*', '>', '`', '~', ' ') }
        .firstOrNull { it.isNotBlank() }
        .orEmpty()
    val cleaned = firstLine
        .replace(WHITESPACE_COLLAPSE_RX, " ")
        .trim()
        .take(18)
    return cleaned.ifBlank { "对话摘录" }
}

/**
 * Wave 32 全屏 Claude 风格自由选词与按段点选阅读器：
 * - 「按段点选」（默认）：单手大拇指友好，点选任意段落/代码块后一键复制、引用回复或存为长期记忆；
 * - 「自由划词」：全屏非 LazyColumn 的 `SelectionContainer`（彻底杜绝嵌套滚动/选区冲突），16.5sp Anthropic Serif 排版；
 * - 内联记忆键名输入区避免 Android 16 叠层弹窗。
 */
@Composable
fun SelectTextSheet(
    text: String,
    onQuoteReply: (String) -> Unit,
    onSaveMemory: (key: String, content: String) -> Unit,
    onToast: (String) -> Unit = {},
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val editorialFont = LocalEditorialFontFamily.current
    val codeFont = LocalCodeFontFamily.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val blocks = remember(text) { splitReadableBlocks(text) }
    var mode by remember(text) { mutableStateOf(SelectTextMode.PARAGRAPH) }
    var selectedIndices by remember(text) { mutableStateOf<Set<Int>>(emptySet()) }
    var showSaveMemoryBar by remember(text) { mutableStateOf(false) }
    var memoryKeyDraft by remember(text) { mutableStateOf("") }

    fun showDialogSnackbar(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    fun handleBackPress() {
        if (showSaveMemoryBar) {
            showSaveMemoryBar = false
        } else {
            onDismiss()
        }
    }

    val selectedSnippet = remember(mode, blocks, selectedIndices, text) {
        if (mode == SelectTextMode.PARAGRAPH && selectedIndices.isNotEmpty()) {
            selectedIndices.sorted().mapNotNull { blocks.getOrNull(it)?.text }.joinToString("\n\n")
        } else {
            text.trim()
        }
    }
    val hasExplicitSelection = mode == SelectTextMode.PARAGRAPH && selectedIndices.isNotEmpty()
    val copyLabel = if (hasExplicitSelection) "复制所选" else "复制全文"
    val subtitle = when {
        mode == SelectTextMode.PARAGRAPH && selectedIndices.isNotEmpty() ->
            "已选 ${selectedIndices.size}/${blocks.size} 段 · ${selectedSnippet.length} 字"
        mode == SelectTextMode.PARAGRAPH ->
            "点选段落快速操作 · 共 ${blocks.size} 段"
        else ->
            "长按文字自由拖动选词 · ${text.length} 字"
    }

    Dialog(
        onDismissRequest = { handleBackPress() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        BackHandler(enabled = showSaveMemoryBar) {
            showSaveMemoryBar = false
        }
        val dialogView = LocalView.current
        SideEffect {
            val dialogWindow = (dialogView.parent as? DialogWindowProvider)?.window
            if (dialogWindow != null) {
                dialogWindow.setDimAmount(0f)
                val controller = WindowCompat.getInsetsController(dialogWindow, dialogView)
                controller.isAppearanceLightStatusBars = !isDark
                controller.isAppearanceLightNavigationBars = !isDark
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
                    ClaudeTopBar(
                        title = "自由选词阅读",
                        subtitle = subtitle,
                        onBack = { handleBackPress() },
                    )
                },
                bottomBar = {
                    Surface(
                        color = MaterialTheme.colorScheme.background,
                        tonalElevation = 0.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .imePadding()
                            .navigationBarsPadding(),
                    ) {
                        Column(Modifier.fillMaxWidth()) {
                            if (showSaveMemoryBar) {
                                HorizontalDivider(
                                    thickness = 0.5.dp,
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                                )
                                Column(
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(claudeSheetContainerColor())
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                ) {
                                    Text(
                                        text = "存为长期记忆",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    OutlinedTextField(
                                        value = memoryKeyDraft,
                                        onValueChange = { memoryKeyDraft = it },
                                        label = { Text("记忆标题 / 键名") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Row(
                                        horizontalArrangement = Arrangement.End,
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        TextButton(onClick = { showSaveMemoryBar = false }) {
                                            Text("取消")
                                        }
                                        Spacer(Modifier.width(6.dp))
                                        Button(
                                            enabled = memoryKeyDraft.isNotBlank() && selectedSnippet.isNotBlank(),
                                            onClick = {
                                                val cleanKey = memoryKeyDraft.trim()
                                                val cleanVal = selectedSnippet.trim()
                                                showSaveMemoryBar = false
                                                if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) {
                                                    Haptics.confirm(view)
                                                    onSaveMemory(cleanKey, cleanVal)
                                                }
                                            },
                                        ) {
                                            Text("保存记忆")
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(
                                thickness = 0.5.dp,
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                            ) {
                                SelectTextBarAction(
                                    icon = Icons.Filled.ContentCopy,
                                    label = copyLabel,
                                    enabled = selectedSnippet.isNotBlank(),
                                    onClick = {
                                        val cm = context.getSystemService(ClipboardManager::class.java)
                                        cm?.setPrimaryClip(ClipData.newPlainText("selected_text", selectedSnippet))
                                        Haptics.confirm(view)
                                        val msg = if (hasExplicitSelection) {
                                            "已复制所选 · ${selectedSnippet.length} 字"
                                        } else {
                                            "已复制全文 · ${selectedSnippet.length} 字"
                                        }
                                        showDialogSnackbar(msg)
                                        onToast(msg)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                SelectTextBarAction(
                                    icon = Icons.Filled.FormatQuote,
                                    label = "引用回复",
                                    enabled = selectedSnippet.isNotBlank(),
                                    onClick = {
                                        Haptics.tick(view)
                                        onQuoteReply(selectedSnippet)
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                                SelectTextBarAction(
                                    icon = Icons.Filled.BookmarkAdd,
                                    label = "存为记忆",
                                    enabled = selectedSnippet.isNotBlank(),
                                    onClick = {
                                        Haptics.tick(view)
                                        memoryKeyDraft = deriveDefaultMemoryKey(selectedSnippet)
                                        showSaveMemoryBar = true
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                },
            ) { innerPadding ->
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                ) {
                    // 模式切换 + 段落快捷全选/清空
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    ) {
                        SelectTextMode.entries.forEach { m ->
                            ClaudeFilterChip(
                                selected = mode == m,
                                onClick = {
                                    Haptics.tick(view)
                                    mode = m
                                },
                                label = m.label,
                            )
                        }
                        Spacer(Modifier.weight(1f))
                        if (mode == SelectTextMode.PARAGRAPH && blocks.size > 1) {
                            val allSelected = selectedIndices.size == blocks.size
                            TextButton(
                                onClick = {
                                    Haptics.tick(view)
                                    selectedIndices = if (allSelected) emptySet() else blocks.indices.toSet()
                                },
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = if (allSelected) "清空" else "全选",
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            }
                        }
                    }

                    when (mode) {
                        SelectTextMode.PARAGRAPH -> {
                            if (blocks.isEmpty()) {
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier.fillMaxSize().padding(24.dp),
                                ) {
                                    Text(
                                        text = "（无文本内容）",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                LazyColumn(
                                    modifier = Modifier.fillMaxSize(),
                                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 20.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    itemsIndexed(blocks, key = { idx, _ -> "blk-$idx" }) { idx, block ->
                                        val isSelected = idx in selectedIndices
                                        ClaudeCardSurface(
                                            selected = isSelected,
                                            shape = RoundedCornerShape(14.dp),
                                            onClick = {
                                                Haptics.tick(view)
                                                selectedIndices = if (isSelected) selectedIndices - idx else selectedIndices + idx
                                            },
                                            modifier = Modifier.fillMaxWidth(),
                                        ) {
                                            Row(
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (isSelected) {
                                                        Icons.Filled.CheckCircle
                                                    } else {
                                                        Icons.Outlined.RadioButtonUnchecked
                                                    },
                                                    contentDescription = if (isSelected) "已选段落" else "未选段落",
                                                    tint = if (isSelected) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                                                    },
                                                    modifier = Modifier
                                                        .padding(top = 3.dp)
                                                        .size(20.dp),
                                                )
                                                Column(
                                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                                    modifier = Modifier.weight(1f),
                                                ) {
                                                    if (block.isCode) {
                                                        if (block.codeLang.isNotBlank()) {
                                                            Surface(
                                                                shape = RoundedCornerShape(6.dp),
                                                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                                                border = BorderStroke(
                                                                    0.5.dp,
                                                                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
                                                                ),
                                                            ) {
                                                                Text(
                                                                    text = block.codeLang,
                                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                                        fontFamily = codeFont,
                                                                        fontSize = 10.5.sp,
                                                                    ),
                                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                                )
                                                            }
                                                        }
                                                        val strippedCode = remember(block.text) {
                                                            block.text.lines()
                                                                .drop(1)
                                                                .dropLastWhile { it.trim().startsWith("```") || it.trim().startsWith("~~~") }
                                                                .joinToString("\n")
                                                                .ifBlank { block.text }
                                                        }
                                                        Text(
                                                            text = strippedCode,
                                                            style = MaterialTheme.typography.bodySmall.copy(
                                                                fontFamily = codeFont,
                                                                fontSize = 13.sp,
                                                                lineHeight = 20.sp,
                                                            ),
                                                            color = MaterialTheme.colorScheme.onSurface,
                                                        )
                                                    } else {
                                                        Text(
                                                            text = block.text,
                                                            style = MaterialTheme.typography.bodyLarge.copy(
                                                                fontFamily = editorialFont,
                                                                fontSize = 16.5.sp,
                                                                lineHeight = 27.sp,
                                                            ),
                                                            color = MaterialTheme.colorScheme.onSurface,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        SelectTextMode.FREE_SELECT -> {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(rememberScrollState())
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                            ) {
                                SelectionContainer {
                                    Text(
                                        text = text.ifBlank { "（无文本内容）" },
                                        style = MaterialTheme.typography.bodyLarge.copy(
                                            fontFamily = editorialFont,
                                            fontSize = 16.5.sp,
                                            lineHeight = 28.sp,
                                        ),
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                Spacer(Modifier.height(24.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectTextBarAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fg = if (enabled) {
        MaterialTheme.colorScheme.onSurface
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
