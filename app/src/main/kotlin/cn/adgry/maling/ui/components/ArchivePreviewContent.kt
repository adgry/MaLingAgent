package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.preview.ArchiveEntryInfo
import cn.adgry.maling.preview.ArchiveInspector
import cn.adgry.maling.preview.ArchiveListing
import cn.adgry.maling.preview.ArchivePeekResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

private sealed interface ArchiveLoadUiState {
    data object Loading : ArchiveLoadUiState
    data class Ready(val listing: ArchiveListing) : ArchiveLoadUiState
    data class Error(val message: String) : ArchiveLoadUiState
}

private sealed interface EntryPeekUiState {
    data class Loading(val entryName: String) : EntryPeekUiState
    data class Ready(val result: ArchivePeekResult) : EntryPeekUiState
    data class Error(val entryName: String, val message: String) : EntryPeekUiState
}

/**
 * Wave 8A 压缩包内容浏览、文本条目预览与一键安全解压到工作区视图（用于 `FilePreviewType.ARCHIVE`）。
 *
 * - 全部列表扫描、条目偷看与解压操作均在 `Dispatchers.IO` 执行，显式重抛 `CancellationException`；
 * - Light / Dark / AMOLED 高对比适配，支持按路径搜索条目、点击文本条目弹窗偷看以及一键解压到工作区子目录。
 */
@Composable
fun ArchivePreviewContent(
    file: File,
    workspaceRoot: File,
    onExtracted: (String) -> Unit,
    onToast: (String) -> Unit,
    modifier: Modifier = Modifier,
    reloadTick: Int = 0,
    onBusyChanged: (Boolean) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboard.current

    var query by remember(file.absolutePath) { mutableStateOf("") }
    var extracting by remember(file.absolutePath) { mutableStateOf(false) }
    var peekState by remember(file.absolutePath) { mutableStateOf<EntryPeekUiState?>(null) }
    var peekJob by remember(file.absolutePath) { mutableStateOf<Job?>(null) }
    var peekToken by remember(file.absolutePath) { mutableLongStateOf(0L) }

    fun dismissPeek() {
        peekToken += 1L
        peekJob?.cancel()
        peekJob = null
        peekState = null
    }

    DisposableEffect(file.absolutePath) {
        onDispose {
            peekJob?.cancel()
            peekJob = null
            onBusyChanged(false)
        }
    }

    val loadState by produceState<ArchiveLoadUiState>(
        initialValue = ArchiveLoadUiState.Loading,
        file.absolutePath,
        reloadTick,
    ) {
        value = ArchiveLoadUiState.Loading
        val res = try {
            withContext(Dispatchers.IO) {
                ArchiveInspector.listEntries(file, isCancelled = { !isActive })
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
        value = res.fold(
            onSuccess = { ArchiveLoadUiState.Ready(it) },
            onFailure = { ArchiveLoadUiState.Error(it.message ?: "无法读取压缩包内容") },
        )
    }

    fun triggerExtract() {
        if (extracting) return
        extracting = true
        onBusyChanged(true)
        scope.launch {
            try {
                val res = try {
                    withContext(Dispatchers.IO) {
                        ArchiveInspector.extractToWorkspaceSubdir(
                            archiveFile = file,
                            workspaceRoot = workspaceRoot,
                            isCancelled = { !isActive },
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    Result.failure(err)
                }
                res.fold(
                    onSuccess = { extracted ->
                        onToast("已解压 ${extracted.extractedFiles} 个文件到 ${extracted.relativeDirName}")
                        onExtracted(extracted.relativeDirName)
                    },
                    onFailure = { err ->
                        onToast("解压失败：${err.message ?: "未知错误"}")
                    },
                )
            } finally {
                extracting = false
                onBusyChanged(false)
            }
        }
    }

    fun triggerPeek(entry: ArchiveEntryInfo) {
        if (entry.isDir) return
        if (entry.isSymlink) {
            onToast("为安全起见，不支持预览压缩包内的符号链接条目")
            return
        }
        peekJob?.cancel()
        val token = ++peekToken
        peekState = EntryPeekUiState.Loading(entry.name)
        peekJob = scope.launch {
            val res = try {
                withContext(Dispatchers.IO) {
                    ArchiveInspector.peekTextEntry(
                        archiveFile = file,
                        entryName = entry.name,
                        isCancelled = { !isActive },
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                Result.failure(err)
            }
            if (peekToken != token) return@launch
            peekState = res.fold(
                onSuccess = { EntryPeekUiState.Ready(it) },
                onFailure = { EntryPeekUiState.Error(entry.name, it.message ?: "无法预览此条目") },
            )
        }
    }

    when (val state = loadState) {
        ArchiveLoadUiState.Loading -> {
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "正在扫描压缩包目录…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        is ArchiveLoadUiState.Error -> {
            Box(
                modifier = modifier
                    .fillMaxSize()
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                Card(
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }
        is ArchiveLoadUiState.Ready -> {
            val listing = state.listing
            val filtered = remember(listing.entries, query) {
                val q = query.trim()
                if (q.isEmpty()) listing.entries
                else listing.entries.filter { it.name.contains(q, ignoreCase = true) }
            }

            Column(
                modifier = modifier
                    .fillMaxSize()
                    .imePadding()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // 摘要与一键解压头部卡片
                Card(
                    shape = RoundedCornerShape(14.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow),
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .size(38.dp)
                                    .background(
                                        MaterialTheme.colorScheme.primaryContainer,
                                        RoundedCornerShape(10.dp),
                                    ),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Archive,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = buildString {
                                        append(listing.kind.badgeLabel)
                                        append(" · 共 ")
                                        append(listing.entries.size)
                                        append(" 项")
                                        listing.savedPercent?.let { pct ->
                                            append(" · 压缩率 ")
                                            append(pct)
                                            append("%")
                                        }
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "压缩包 ${formatArchiveBytes(listing.archiveFileBytes)} · 原始约 ${formatArchiveBytes(listing.totalUncompressedBytes)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (listing.truncated) {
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
                                        text = "压缩包条目超过 ${ArchiveInspector.MAX_ENTRIES} 项，列表已截断显示",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }

                        Button(
                            onClick = { triggerExtract() },
                            enabled = !extracting && listing.entries.isNotEmpty(),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (extracting) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = LocalContentColor.current,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text("正在安全解压…")
                            } else {
                                Icon(Icons.Filled.Unarchive, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("解压到工作区")
                            }
                        }
                    }
                }

                // 搜索栏
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = {
                        Text(
                            text = "搜索压缩包内文件…",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, "清空搜索", Modifier.size(16.dp))
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )

                // 条目列表
                if (filtered.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (query.isNotBlank()) "未找到匹配「$query」的条目" else "此压缩包为空",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(filtered, key = { index, it -> "$index:${if (it.isDir) "d" else "f"}:${it.name}" }) { _, entry ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable(enabled = !entry.isDir) { triggerPeek(entry) },
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                ) {
                                    Icon(
                                        imageVector = when {
                                            entry.isDir -> Icons.Filled.Folder
                                            entry.isSymlink -> Icons.Filled.Link
                                            else -> Icons.Filled.Description
                                        },
                                        contentDescription = null,
                                        tint = when {
                                            entry.isDir -> MaterialTheme.colorScheme.primary
                                            entry.isSymlink -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                                        },
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name.trimEnd('/'),
                                            style = MaterialTheme.typography.bodySmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (!entry.isDir) {
                                            Text(
                                                text = if (entry.isSymlink) {
                                                    "符号链接（安全策略跳过）"
                                                } else {
                                                    "${formatArchiveBytes(entry.sizeBytes)} · 点击预览文本"
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                color = if (entry.isSymlink) {
                                                    MaterialTheme.colorScheme.error
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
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

    // 内联条目文本预览弹窗
    val currentPeek = peekState
    if (currentPeek != null) {
        val dialogTitle = when (currentPeek) {
            is EntryPeekUiState.Loading -> currentPeek.entryName.substringAfterLast('/')
            is EntryPeekUiState.Ready -> currentPeek.result.entryName.substringAfterLast('/')
            is EntryPeekUiState.Error -> currentPeek.entryName.substringAfterLast('/')
        }
        AlertDialog(
            onDismissRequest = { dismissPeek() },
            title = {
                Text(
                    text = dialogTitle.ifBlank { "条目预览" },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                when (currentPeek) {
                    is EntryPeekUiState.Loading -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.padding(vertical = 12.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("正在读取条目内容…", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    is EntryPeekUiState.Error -> {
                        Text(
                            text = currentPeek.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    is EntryPeekUiState.Ready -> {
                        val res = currentPeek.result
                        if (res.isBinary) {
                            Text(
                                text = "「${res.entryName}」为二进制文件，请先「解压到工作区」后再用系统或内置预览查看。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        } else {
                            var softWrapPeek by remember(res.entryName) { mutableStateOf(true) }
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text = if (res.truncated) {
                                            "仅预览前 ${ArchiveInspector.MAX_PEEK_BYTES / 1024} KB"
                                        } else {
                                            "文本内容预览"
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (res.truncated) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Text(
                                        text = if (softWrapPeek) "已自动换行" else "不换行",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { softWrapPeek = !softWrapPeek }
                                            .padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 80.dp, max = 320.dp),
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .verticalScroll(rememberScrollState())
                                            .then(if (softWrapPeek) Modifier else Modifier.horizontalScroll(rememberScrollState()))
                                            .padding(10.dp),
                                    ) {
                                        SelectionContainer {
                                            Text(
                                                text = res.text.ifEmpty { "（空文件）" },
                                                style = MaterialTheme.typography.bodySmall.copy(
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 12.sp,
                                                    lineHeight = 18.sp,
                                                ),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                softWrap = softWrapPeek,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { dismissPeek() }) { Text("关闭") }
            },
            dismissButton = {
                val readyText = (currentPeek as? EntryPeekUiState.Ready)
                    ?.result
                    ?.takeIf { !it.isBinary && it.text.isNotEmpty() }
                    ?.text
                if (readyText != null) {
                    TextButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("archive_peek", readyText)))
                                onToast("已复制预览文本")
                            }
                        },
                    ) {
                        Icon(Icons.Filled.ContentCopy, null, Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("复制")
                    }
                }
            },
        )
    }
}

private fun formatArchiveBytes(bytes: Long): String = when {
    bytes < 1024L -> "${bytes}B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1fKB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.1fMB", bytes / 1024.0 / 1024.0)
}
