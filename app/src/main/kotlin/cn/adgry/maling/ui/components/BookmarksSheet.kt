package cn.adgry.maling.ui.components

import android.content.ClipData
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.data.BookmarkRepo
import cn.adgry.maling.data.MessageBookmark
import cn.adgry.maling.util.Haptics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val BookmarkMono = FontFamily.Monospace

/**
 * W15 跨会话消息收藏夹抽屉（非嵌套滚动 Material 3 `ModalBottomSheet`，高对比 Light / Dark / AMOLED）：
 * - 支持关键词全文检索与标签筛选；
 * - 支持一键跳回原会话精准定位、编辑备注与标签、复制正文、取消收藏及 SAF 导出 Markdown；
 * - 内联状态反馈横幅直接渲染在抽屉内部，绝不被底部遮罩挡住。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun BookmarksSheet(
    bookmarks: List<MessageBookmark>,
    onJumpToMessage: (sessionId: String, messageId: String) -> Unit,
    onUpdateMeta: (id: String, note: String, tags: List<String>) -> Unit,
    onRemove: (id: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var searchQuery by remember { mutableStateOf("") }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var editingBookmark by remember { mutableStateOf<MessageBookmark?>(null) }
    var pendingRemoveBookmark by remember { mutableStateOf<MessageBookmark?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var inlineBanner by remember { mutableStateOf<Pair<String, Boolean>?>(null) } // message to isError
    var pendingExportList by remember { mutableStateOf<List<MessageBookmark>>(emptyList()) }

    val allTags = remember(bookmarks) {
        bookmarks.flatMap { it.tags }
            .distinctBy { it.lowercase(Locale.US) }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    LaunchedEffect(allTags) {
        val current = selectedTag
        if (current != null && allTags.none { it.equals(current, ignoreCase = true) }) {
            selectedTag = null
        }
    }

    LaunchedEffect(inlineBanner) {
        if (inlineBanner != null) {
            delay(3_200L)
            inlineBanner = null
        }
    }

    val filtered = remember(bookmarks, searchQuery, selectedTag) {
        val q = searchQuery.trim()
        val tag = selectedTag
        bookmarks.filter { bm ->
            val tagOk = tag == null || bm.tags.any { it.equals(tag, ignoreCase = true) }
            val queryOk = q.isEmpty() ||
                bm.content.contains(q, ignoreCase = true) ||
                bm.note.contains(q, ignoreCase = true) ||
                bm.sessionTitle.contains(q, ignoreCase = true) ||
                bm.model.contains(q, ignoreCase = true) ||
                bm.tags.any { it.contains(q, ignoreCase = true) }
            tagOk && queryOk
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        if (uri == null || exporting) return@rememberLauncherForActivityResult
        val snapshot = pendingExportList.ifEmpty { bookmarks }
        exporting = true
        scope.launch {
            try {
                val resCount = withContext(Dispatchers.IO) {
                    val md = BookmarkRepo(context).exportMarkdown(snapshot)
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("无法打开目标导出文件")
                    out.use { os ->
                        os.write(md.toByteArray(Charsets.UTF_8))
                        os.flush()
                    }
                    snapshot.size
                }
                Haptics.confirm(view)
                inlineBanner = ("已导出 $resCount 条收藏为 Markdown") to false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                inlineBanner = ("导出 Markdown 失败：${e.message ?: "未知错误"}") to true
            } finally {
                exporting = false
            }
        }
    }

    if (editingBookmark == null && pendingRemoveBookmark == null) {
        val sheetState = rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = { !exporting },
        )
        ModalBottomSheet(
            onDismissRequest = { if (!exporting) onDismiss() },
            sheetState = sheetState,
        ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            // 标题栏 + SAF 导出 Markdown
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Bookmark,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "消息收藏夹",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (bookmarks.isEmpty()) {
                            "在任意消息操作栏点击收藏，随时沉淀精选回答"
                        } else {
                            "共 ${bookmarks.size} 条收藏 · 点击卡片快速回跳原对话"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    enabled = !exporting && filtered.isNotEmpty(),
                    onClick = {
                        if (exporting) return@FilledTonalButton
                        Haptics.tick(view)
                        pendingExportList = filtered
                        exportLauncher.launch(BookmarkRepo.defaultExportFileName())
                    },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Filled.FileDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (exporting) "导出中…" else "导出 MD",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // 抽屉内联状态提示横幅（绝不被 Modal 遮罩遮挡）
            inlineBanner?.let { (msg, isError) ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = if (isError) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        val tint = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        }
                        Icon(
                            imageVector = if (isError) Icons.Filled.Warning else Icons.Filled.CheckCircle,
                            contentDescription = null,
                            tint = tint,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelSmall,
                            color = tint,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { inlineBanner = null },
                            modifier = Modifier.size(24.dp),
                        ) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭提示", tint = tint, modifier = Modifier.size(14.dp))
                        }
                    }
                }
            }

            // 搜索框
            if (bookmarks.isNotEmpty()) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = "搜索收藏正文、备注、会话标题或标签…",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "清空", modifier = Modifier.size(16.dp))
                            }
                        }
                    },
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            // 标签筛选栏
            if (allTags.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChip(
                        selected = selectedTag == null,
                        onClick = { selectedTag = null },
                        label = { Text("全部 (${bookmarks.size})", maxLines = 1, softWrap = false) },
                    )
                    allTags.forEach { tag ->
                        FilterChip(
                            selected = selectedTag.equals(tag, ignoreCase = true),
                            onClick = {
                                selectedTag = if (selectedTag.equals(tag, ignoreCase = true)) null else tag
                            },
                            leadingIcon = {
                                Icon(Icons.Filled.Label, contentDescription = null, modifier = Modifier.size(14.dp))
                            },
                            label = { Text(tag, maxLines = 1, softWrap = false) },
                        )
                    }
                }
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

            if (bookmarks.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 26.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Bookmark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(30.dp),
                        )
                        Text(
                            text = "还没有收藏任何消息",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "长按或点击回复底部的书签图标，即可将优质回答、代码片段或结论永久收入此处，支持加密备份同步。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            } else if (filtered.isEmpty()) {
                Text(
                    text = "没有匹配的收藏条目",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp, horizontal = 8.dp),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(filtered, key = { it.id }) { bm ->
                        BookmarkItemCard(
                            bookmark = bm,
                            onJump = {
                                if (exporting) return@BookmarkItemCard
                                Haptics.tick(view)
                                onJumpToMessage(bm.sessionId, bm.messageId)
                                onDismiss()
                            },
                            onTagClick = { tag ->
                                selectedTag = if (selectedTag.equals(tag, ignoreCase = true)) null else tag
                            },
                            onEditMeta = {
                                if (!exporting) editingBookmark = bm
                            },
                            onCopy = {
                                Haptics.tick(view)
                                scope.launch {
                                    clipboard.setClipEntry(
                                        ClipEntry(ClipData.newPlainText("bookmark", bm.content)),
                                    )
                                    inlineBanner = ("已复制收藏正文") to false
                                }
                            },
                            onRemove = {
                                if (exporting) return@BookmarkItemCard
                                Haptics.tick(view)
                                pendingRemoveBookmark = bm
                            },
                        )
                    }
                    item(key = "bm_bottom_spacer") { Spacer(Modifier.height(4.dp)) }
                }
            }
        }
    }
    }

    editingBookmark?.let { target ->
        BookmarkMetaEditorDialog(
            bookmark = target,
            suggestedTags = allTags,
            onSave = { note, tags ->
                Haptics.confirm(view)
                onUpdateMeta(target.id, note, tags)
                editingBookmark = null
                inlineBanner = ("已更新收藏备注与标签") to false
            },
            onDismiss = { editingBookmark = null },
        )
    }

    pendingRemoveBookmark?.let { target ->
        val extraHint = if (target.note.isNotBlank() || target.tags.isNotEmpty()) {
            "（该条收藏包含自定义备注或标签，移除后将一并清除）"
        } else {
            ""
        }
        AlertDialog(
            onDismissRequest = { pendingRemoveBookmark = null },
            title = { Text("取消收藏") },
            text = {
                Text("确定从收藏夹中移除来自「${target.sessionTitle.ifBlank { "未命名对话" }}」的这条消息吗？$extraHint")
            },
            confirmButton = {
                Button(
                    onClick = {
                        Haptics.confirm(view)
                        onRemove(target.id)
                        pendingRemoveBookmark = null
                        inlineBanner = ("已取消收藏") to false
                    },
                ) {
                    Text("确认移除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoveBookmark = null }) { Text("保留") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookmarkItemCard(
    bookmark: MessageBookmark,
    onJump: () -> Unit,
    onTagClick: (String) -> Unit,
    onEditMeta: () -> Unit,
    onCopy: () -> Unit,
    onRemove: () -> Unit,
) {
    val timeLabel = remember(bookmark.createdAt) {
        if (bookmark.createdAt > 0L) {
            SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(bookmark.createdAt))
        } else {
            ""
        }
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            // 顶部会话名 + 模型/角色徽章 + 时间
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = bookmark.sessionTitle.ifBlank { "未命名对话" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (timeLabel.isNotEmpty()) {
                    Text(
                        text = timeLabel,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = BookmarkMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            // 模型与标签行
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    val badgeText = bookmark.model.substringAfterLast('/').ifBlank {
                        if (bookmark.role == "user") "用户提问" else "助手回复"
                    }
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = BookmarkMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
                bookmark.tags.forEach { tag ->
                    Surface(
                        onClick = { onTagClick(tag) },
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f),
                    ) {
                        Text(
                            text = "#$tag",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                }
            }

            // 备注条（如有）
            if (bookmark.note.isNotBlank()) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.72f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "备注：${bookmark.note}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                    )
                }
            }

            // 正文预览
            Text(
                text = bookmark.content.trim().ifEmpty { "（空白内容）" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
            )

            // 底部快捷操作栏
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilledTonalButton(
                    onClick = onJump,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text("跳至原对话", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEditMeta, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = "编辑备注与标签",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onCopy, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = "复制正文",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                IconButton(onClick = onRemove, modifier = Modifier.size(34.dp)) {
                    Icon(
                        imageVector = Icons.Filled.Delete,
                        contentDescription = "取消收藏",
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookmarkMetaEditorDialog(
    bookmark: MessageBookmark,
    suggestedTags: List<String>,
    onSave: (note: String, tags: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var noteText by remember(bookmark.id) { mutableStateOf(bookmark.note) }
    var tagsText by remember(bookmark.id) { mutableStateOf(bookmark.tags.joinToString(", ")) }
    val parsedTags = remember(tagsText) { BookmarkRepo.parseTagsInput(tagsText) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("编辑收藏备注与标签") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = noteText,
                    onValueChange = { noteText = it.take(BookmarkRepo.MAX_NOTE_CHARS) },
                    label = { Text("个人备注（可选）") },
                    placeholder = { Text("记录关键结论、复用场景或待办…") },
                    minLines = 2,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = tagsText,
                    onValueChange = { tagsText = it.take(260) },
                    label = { Text("标签（逗号/空格分隔）") },
                    supportingText = { Text("最多 ${BookmarkRepo.MAX_TAGS} 个标签") },
                    placeholder = { Text("如：代码, 方案, 模板") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                if (parsedTags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        parsedTags.forEach { tag ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.primaryContainer,
                            ) {
                                Text(
                                    text = "#$tag",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                }

                val quickSuggestions = remember(suggestedTags, parsedTags) {
                    suggestedTags.filter { st -> parsedTags.none { it.equals(st, ignoreCase = true) } }.take(8)
                }
                if (quickSuggestions.isNotEmpty()) {
                    Text(
                        text = "快速选用已有标签",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        quickSuggestions.forEach { tag ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    val next = BookmarkRepo.normalizeTags(parsedTags + tag)
                                    tagsText = next.joinToString(", ")
                                },
                                label = { Text("+ $tag", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(noteText.trim(), parsedTags) }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}
