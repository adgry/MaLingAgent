package cn.adgry.maling.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Deselect
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.FileCheckpoint
import cn.adgry.maling.data.WorkspaceBatchHelper
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.preview.FilePreviewClassifier
import cn.adgry.maling.ui.components.CheckpointDiffDialog
import cn.adgry.maling.ui.components.CheckpointHistorySheet
import cn.adgry.maling.ui.components.FilePreviewDialog
import cn.adgry.maling.ui.components.PreviewBadgeStyle
import cn.adgry.maling.ui.components.cleanupExpiredShareFiles
import cn.adgry.maling.ui.components.openWithExternalApp
import cn.adgry.maling.ui.components.previewBadgeStyle
import cn.adgry.maling.util.ChatDraftBridge
import cn.adgry.maling.util.ChatDraftPayload
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class WorkspaceSort(val label: String) {
    NAME("按名称"),
    MODIFIED("按修改时间"),
    SIZE("按大小"),
}

private data class WorkspaceRowItem(
    val entry: WorkspaceRepo.Entry,
    val badge: PreviewBadgeStyle?,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun WorkspaceScreen(vm: AppViewModel, onBack: (() -> Unit)? = null) {
    val repo = remember { vm.workspaceRepo }
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    var currentDir by remember { mutableStateOf("") }
    var searchQuery by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf(WorkspaceSort.NAME) }
    var rows by remember { mutableStateOf<List<WorkspaceRowItem>>(emptyList()) }
    var preview by remember { mutableStateOf<WorkspaceRepo.Entry?>(null) }
    var renaming by remember { mutableStateOf<WorkspaceRepo.Entry?>(null) }
    var deleting by remember { mutableStateOf<WorkspaceRepo.Entry?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var scrollToTopPending by remember { mutableStateOf(false) }
    var scrollToTopSeq by remember { mutableIntStateOf(0) }
    val listState = rememberLazyListState()
    var showNewMenu by remember { mutableStateOf(false) }
    var showOverflowMenu by remember { mutableStateOf(false) }
    var showNewFile by remember { mutableStateOf(false) }
    var showNewDir by remember { mutableStateOf(false) }
    var showCheckpointHistory by remember { mutableStateOf(false) }
    var inspectingCheckpoint by remember { mutableStateOf<Triple<FileCheckpoint, String, String>?>(null) }

    // Wave 8B Multi-Select Batch Mode state
    var batchMode by remember { mutableStateOf(false) }
    var selectedPaths by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchPacking by remember { mutableStateOf(false) }
    var confirmBatchDelete by remember { mutableStateOf(false) }

    val settings by vm.settings.collectAsState(initial = AppSettings())
    val checkpoints by vm.checkpoints.collectAsState()

    val visiblePaths = remember(rows) { rows.map { it.entry.relativePath }.toSet() }
    val allVisibleSelected = visiblePaths.isNotEmpty() && visiblePaths.all { it in selectedPaths }

    // Prune off-screen selections whenever visible rows change so invisible files can never be deleted (#132 P0 #1)
    LaunchedEffect(visiblePaths, batchMode) {
        if (batchMode && selectedPaths.isNotEmpty()) {
            val pruned = selectedPaths.intersect(visiblePaths)
            if (pruned.size != selectedPaths.size) {
                selectedPaths = pruned
            }
        }
    }

    LaunchedEffect(Unit) {
        vm.refreshCheckpoints()
    }

    fun goUpDirectory() {
        val parent = currentDir.substringBeforeLast('/')
        currentDir = if (parent == currentDir) "" else parent
    }

    fun exitBatchMode() {
        if (batchBusy) return
        batchMode = false
        selectedPaths = emptySet()
    }

    fun toggleSelect(relPath: String) {
        if (batchBusy) return
        selectedPaths = if (relPath in selectedPaths) {
            selectedPaths - relPath
        } else {
            selectedPaths + relPath
        }
    }

    fun toggleSelectAllVisible() {
        if (batchBusy || visiblePaths.isEmpty()) return
        selectedPaths = if (allVisibleSelected) {
            emptySet()
        } else {
            visiblePaths
        }
    }

    fun runBatchPackShare() {
        if (batchBusy || selectedPaths.isEmpty()) return
        val targets = selectedPaths.intersect(visiblePaths)
        if (targets.isEmpty()) {
            selectedPaths = emptySet()
            return
        }
        batchBusy = true
        batchPacking = true
        scope.launch {
            try {
                val res = withContext(Dispatchers.IO) {
                    val shareDir = File(context.cacheDir, "preview_share").apply { mkdirs() }
                    cleanupExpiredShareFiles(shareDir)
                    WorkspaceBatchHelper.packSelectionToZip(
                        repo = repo,
                        relPaths = targets,
                        outDir = shareDir,
                    )
                }
                res.onSuccess { packed ->
                    val uri = FileProvider.getUriForFile(
                        context,
                        "${context.packageName}.fileprovider",
                        packed.zipFile,
                    )
                    val shareIntent = Intent(Intent.ACTION_SEND).apply {
                        type = "application/zip"
                        putExtra(Intent.EXTRA_SUBJECT, packed.zipFile.name)
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching {
                        context.startActivity(Intent.createChooser(shareIntent, "分享工作区压缩包"))
                    }.onSuccess {
                        batchMode = false
                        selectedPaths = emptySet()
                        vm.toast.value = "已打包 ${packed.fileCount} 个文件"
                    }.onFailure { err ->
                        vm.toast.value = "无法拉起系统分享：${err.message ?: "未知错误"}"
                    }
                }.onFailure { err ->
                    vm.toast.value = "打包失败：${err.message ?: "未知错误"}"
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                batchPacking = false
                batchBusy = false
            }
        }
    }

    fun runBatchDelete() {
        if (batchBusy || selectedPaths.isEmpty()) return
        val targets = selectedPaths.intersect(visiblePaths)
        if (targets.isEmpty()) {
            selectedPaths = emptySet()
            return
        }
        batchBusy = true
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    WorkspaceBatchHelper.batchDelete(repo, targets)
                }
                refresh++
                batchMode = false
                selectedPaths = emptySet()
                val deletedCount = result.deletedPaths.size
                val failedCount = result.failedPaths.size
                vm.toast.value = when {
                    failedCount == 0 -> "已删除 $deletedCount 项"
                    deletedCount == 0 -> "批量删除失败（$failedCount 项）"
                    else -> "已删除 $deletedCount 项，$failedCount 项失败"
                }
            } catch (ce: CancellationException) {
                throw ce
            } finally {
                batchBusy = false
            }
        }
    }

    // Subdirectory BackHandler (#7 P1 #24, #13 P0-2)
    BackHandler(enabled = currentDir.isNotBlank() && !batchMode) {
        goUpDirectory()
    }
    // Batch mode BackHandler stays active even during batchBusy so Back never pops screen mid-IO (#132 P0 #1)
    BackHandler(enabled = batchMode) {
        if (batchBusy) {
            vm.toast.value = "正在执行批量操作，请稍候…"
        } else {
            exitBatchMode()
        }
    }

    // Load directory / search & classify badges off-main-thread
    LaunchedEffect(currentDir, searchQuery, sortMode, refresh, settings.workspaceDir, checkpoints) {
        rows = withContext(Dispatchers.IO) {
            val raw = if (searchQuery.isNotBlank()) {
                repo.search(searchQuery)
            } else {
                repo.list(currentDir)
            }
            val comparator = when (sortMode) {
                WorkspaceSort.NAME -> compareByDescending<WorkspaceRepo.Entry> { it.isDir }
                    .thenBy { it.name.lowercase() }
                WorkspaceSort.MODIFIED -> compareByDescending<WorkspaceRepo.Entry> { it.isDir }
                    .thenByDescending { it.modified }
                    .thenBy { it.name.lowercase() }
                WorkspaceSort.SIZE -> compareByDescending<WorkspaceRepo.Entry> { it.isDir }
                    .thenByDescending { it.size }
                    .thenBy { it.name.lowercase() }
            }
            raw.sortedWith(comparator).map { e ->
                val badge = if (e.isDir) {
                    null
                } else {
                    val type = FilePreviewClassifier.classify(e.file)
                    previewBadgeStyle(type, e.file.extension)
                }
                WorkspaceRowItem(e, badge)
            }
        }
        if (scrollToTopPending) {
            scrollToTopPending = false
            scrollToTopSeq++
        }
    }

    LaunchedEffect(scrollToTopSeq) {
        if (scrollToTopSeq > 0 && rows.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(0) }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            val targetDir = currentDir
            scope.launch {
                val res = withContext(Dispatchers.IO) {
                    repo.import(uri).mapCatching { imported ->
                        if (targetDir.isNotBlank()) {
                            repo.move(imported.relativePath, targetDir).getOrElse { imported }
                        } else {
                            imported
                        }
                    }
                }
                res.onSuccess { imported ->
                    refresh++
                    vm.toast.value = "已上传：${imported.name}"
                }.onFailure { err ->
                    vm.toast.value = "上传失败：${err.message ?: "无法读取文件"}"
                }
            }
        }
    }

    fun sendToChat(entry: WorkspaceRepo.Entry) {
        ChatDraftBridge.enqueue(ChatDraftPayload(fileRelPaths = listOf(entry.relativePath)))
        vm.toast.value = "已添加 @${entry.name} 到对话"
        vm.navRequest.value = "chat"
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            if (batchMode) {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = { exitBatchMode() },
                            enabled = !batchBusy,
                        ) {
                            Icon(Icons.Filled.Close, "退出多选")
                        }
                    },
                    title = {
                        Text(
                            text = "已选 ${selectedPaths.size} 项",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        TextButton(
                            onClick = { toggleSelectAllVisible() },
                            enabled = !batchBusy && visiblePaths.isNotEmpty(),
                        ) {
                            Text(if (allVisibleSelected) "取消全选" else "全选")
                        }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        when {
                            currentDir.isNotBlank() -> IconButton(onClick = { goUpDirectory() }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回上级目录")
                            }
                            onBack != null -> IconButton(onClick = onBack) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回对话")
                            }
                        }
                    },
                    title = {
                        Text(
                            text = if (currentDir.isBlank()) "工作区" else currentDir,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                batchMode = true
                                selectedPaths = emptySet()
                            },
                            enabled = rows.isNotEmpty(),
                        ) {
                            Icon(Icons.Filled.Checklist, "多选")
                        }
                        // `+` DropdownMenu anchored directly inside the Box wrapping the `+` IconButton (#13 P0-7)
                        Box {
                            IconButton(onClick = { showNewMenu = true }) {
                                Icon(Icons.Filled.Add, "新建")
                            }
                            DropdownMenu(expanded = showNewMenu, onDismissRequest = { showNewMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text("新建文件") },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(18.dp)) },
                                    onClick = { showNewMenu = false; showNewFile = true },
                                )
                                DropdownMenuItem(
                                    text = { Text("新建文件夹") },
                                    leadingIcon = { Icon(Icons.Filled.Folder, null, Modifier.size(18.dp)) },
                                    onClick = { showNewMenu = false; showNewDir = true },
                                )
                            }
                        }
                        // Fold secondary TopAppBar actions into overflow `⋮` so directory titles stay legible (#132 P2 #11)
                        Box {
                            IconButton(onClick = { showOverflowMenu = true }) {
                                Icon(Icons.Filled.MoreVert, "更多")
                            }
                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false },
                            ) {
                                WorkspaceSort.entries.forEach { mode ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (sortMode == mode) "✓ ${mode.label}" else mode.label,
                                                color = if (sortMode == mode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(Icons.AutoMirrored.Filled.Sort, null, Modifier.size(18.dp))
                                        },
                                        onClick = {
                                            sortMode = mode
                                            showOverflowMenu = false
                                        },
                                    )
                                }
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text("变更历史") },
                                    leadingIcon = { Icon(Icons.Filled.History, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        vm.refreshCheckpoints()
                                        showCheckpointHistory = true
                                    },
                                )
                                DropdownMenuItem(
                                    text = { Text("刷新") },
                                    leadingIcon = { Icon(Icons.Filled.Refresh, null, Modifier.size(18.dp)) },
                                    onClick = {
                                        showOverflowMenu = false
                                        refresh++
                                    },
                                )
                            }
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (batchMode) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    tonalElevation = 3.dp,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding(),
                    ) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            WorkspaceBatchActionButton(
                                icon = if (allVisibleSelected) Icons.Filled.Deselect else Icons.Filled.SelectAll,
                                label = if (allVisibleSelected) "取消全选" else "全选",
                                enabled = !batchBusy && visiblePaths.isNotEmpty(),
                                onClick = { toggleSelectAllVisible() },
                                modifier = Modifier.weight(1f),
                            )
                            WorkspaceBatchActionButton(
                                icon = Icons.Filled.Archive,
                                label = if (batchPacking) "打包中…" else "打包分享",
                                enabled = !batchBusy && selectedPaths.isNotEmpty(),
                                loading = batchPacking,
                                onClick = { runBatchPackShare() },
                                modifier = Modifier.weight(1f),
                            )
                            WorkspaceBatchActionButton(
                                icon = Icons.Filled.Delete,
                                label = "批量删除",
                                enabled = !batchBusy && selectedPaths.isNotEmpty(),
                                tint = MaterialTheme.colorScheme.error,
                                onClick = { confirmBatchDelete = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            if (!batchMode) {
                FloatingActionButton(onClick = { picker.launch("*/*") }) {
                    Icon(Icons.Filled.UploadFile, "上传文件")
                }
            }
        },
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            // S3 Search bar + current sort summary
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("搜索工作区文件…", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = { searchQuery = "" }) {
                            Icon(Icons.Filled.Close, "清空搜索", Modifier.size(18.dp))
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                textStyle = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )

            if (rows.isEmpty()) {
                Column(Modifier.fillMaxSize().padding(24.dp)) {
                    val emptyTitle = when {
                        searchQuery.isNotBlank() -> "未找到匹配「$searchQuery」的文件"
                        currentDir.isNotBlank() -> "当前文件夹为空"
                        else -> "工作区是空的"
                    }
                    val emptyBody = when {
                        searchQuery.isNotBlank() -> "可尝试更换关键词或清空搜索框查看全部文件。"
                        currentDir.isNotBlank() -> "点击右上角 + 可在此目录下新建文件或文件夹，或点右下角按钮上传文件。"
                        else -> "点击右下角上传文件（文档/代码/图片…），或点右上角 + 新建文件/文件夹。\n" +
                            "· 在对话中输入 @ 可自动补全并引用工作区文件\n" +
                            "· 点击文件右侧菜单可一键「发送到对话」、重命名或在线编辑\n" +
                            "· AI 工具可直接用相对路径读写工作区文件"
                    }
                    Text(emptyTitle, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    Text(
                        emptyBody,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = if (batchMode) 16.dp else 88.dp),
                ) {
                    items(rows, key = { it.entry.relativePath }) { item ->
                        val e = item.entry
                        val badge = item.badge
                        var itemMenuOpen by remember(e.relativePath) { mutableStateOf(false) }
                        val isSelected = batchMode && e.relativePath in selectedPaths

                        ListItem(
                            colors = ListItemDefaults.colors(
                                containerColor = if (isSelected) {
                                    MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.35f)
                                } else {
                                    Color.Transparent
                                },
                            ),
                            headlineContent = {
                                Text(
                                    e.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            },
                            supportingContent = {
                                if (badge == null) {
                                    Text(
                                        buildString {
                                            append("目录 · ")
                                            append(repo.formatDate(e.modified))
                                            if (searchQuery.isNotBlank() && e.relativePath != e.name) {
                                                append(" · ")
                                                append(e.relativePath)
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .background(badge.color.copy(alpha = 0.13f), RoundedCornerShape(4.dp))
                                                .padding(horizontal = 5.dp, vertical = 1.dp),
                                        ) {
                                            Text(
                                                text = badge.label,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                color = badge.color,
                                                maxLines = 1,
                                                softWrap = false,
                                            )
                                        }
                                        Text(
                                            text = buildString {
                                                append(repo.formatSize(e.size))
                                                append(" · ")
                                                append(repo.formatDate(e.modified))
                                                if (searchQuery.isNotBlank() && e.relativePath != e.name) {
                                                    append(" · ")
                                                    append(e.relativePath)
                                                }
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            leadingContent = {
                                if (badge == null) {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(40.dp)
                                            .background(
                                                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f),
                                                RoundedCornerShape(10.dp),
                                            ),
                                    ) {
                                        Icon(
                                            Icons.Filled.Folder,
                                            contentDescription = "目录",
                                            modifier = Modifier.size(22.dp),
                                            tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                        )
                                    }
                                } else {
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .size(40.dp)
                                            .background(badge.color.copy(alpha = 0.14f), RoundedCornerShape(10.dp)),
                                    ) {
                                        Icon(
                                            imageVector = badge.icon,
                                            contentDescription = badge.label,
                                            modifier = Modifier.size(22.dp),
                                            tint = badge.color,
                                        )
                                    }
                                }
                            },
                            trailingContent = {
                                if (batchMode) {
                                    Checkbox(
                                        checked = isSelected,
                                        onCheckedChange = { toggleSelect(e.relativePath) },
                                        enabled = !batchBusy,
                                    )
                                } else {
                                    Box {
                                        IconButton(onClick = { itemMenuOpen = true }) {
                                            Icon(Icons.Filled.MoreVert, "更多操作", Modifier.size(20.dp))
                                        }
                                        DropdownMenu(
                                            expanded = itemMenuOpen,
                                            onDismissRequest = { itemMenuOpen = false },
                                        ) {
                                            if (!e.isDir) {
                                                DropdownMenuItem(
                                                    text = { Text("发送到对话 (@文件)") },
                                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        itemMenuOpen = false
                                                        sendToChat(e)
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("复制 @引用") },
                                                    leadingIcon = { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        itemMenuOpen = false
                                                        clipboard.setText(AnnotatedString("@${e.relativePath}"))
                                                        vm.toast.value = "已复制 @${e.relativePath}"
                                                    },
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("用其他应用打开") },
                                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        itemMenuOpen = false
                                                        openWithExternalApp(context, e.file)
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("重命名") },
                                                leadingIcon = { Icon(Icons.Filled.DriveFileRenameOutline, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    itemMenuOpen = false
                                                    renaming = e
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("删除", color = MaterialTheme.colorScheme.error) },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Filled.Delete,
                                                        null,
                                                        Modifier.size(18.dp),
                                                        tint = MaterialTheme.colorScheme.error,
                                                    )
                                                },
                                                onClick = {
                                                    itemMenuOpen = false
                                                    deleting = e
                                                },
                                            )
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.combinedClickable(
                                enabled = !batchBusy,
                                onClick = {
                                    if (batchMode) {
                                        toggleSelect(e.relativePath)
                                    } else if (e.isDir) {
                                        searchQuery = ""
                                        currentDir = e.relativePath
                                    } else {
                                        preview = e
                                    }
                                },
                                onLongClick = {
                                    if (!batchMode) {
                                        batchMode = true
                                        selectedPaths = setOf(e.relativePath)
                                    } else {
                                        toggleSelect(e.relativePath)
                                    }
                                },
                            ),
                        )
                    }
                }
            }
        }
    }

    if (confirmBatchDelete) {
        val sortedTargets = selectedPaths.intersect(visiblePaths).sorted()
        val count = sortedTargets.size
        val previewTargets = buildString {
            append("确定要删除以下 ")
            append(count)
            append(" 项吗？文件夹将被递归删除，此操作无法撤销：\n\n")
            sortedTargets.take(6).forEachIndexed { idx, path ->
                if (idx > 0) append('\n')
                append("• ").append(path)
            }
            if (sortedTargets.size > 6) {
                append("\n… 等共 ").append(count).append(" 项")
            }
        }
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            title = { Text("批量删除 $count 项？") },
            text = { Text(previewTargets) },
            confirmButton = {
                TextButton(
                    enabled = count > 0,
                    onClick = {
                        confirmBatchDelete = false
                        runBatchDelete()
                    },
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBatchDelete = false }) { Text("取消") }
            },
        )
    }

    if (showNewFile || showNewDir) {
        var name by remember(showNewFile, showNewDir) { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showNewFile = false; showNewDir = false },
            title = { Text(if (showNewFile) "新建文件" else "新建文件夹") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("名称") },
                    singleLine = true,
                    supportingText = { Text("在 " + (currentDir.ifBlank { "工作区根目录" }) + " 下创建") },
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val trimmed = name.trim()
                    val creatingFile = showNewFile
                    showNewFile = false
                    showNewDir = false
                    if (trimmed.isNotBlank()) {
                        val path = if (currentDir.isNotBlank()) "$currentDir/$trimmed" else trimmed
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                if (creatingFile) repo.createFile(path) else repo.createDir(path)
                            }
                            if (ok) {
                                refresh++
                            } else {
                                vm.toast.value = "创建失败（名称无效或已存在）"
                            }
                        }
                    }
                }) { Text("创建") }
            },
            dismissButton = {
                TextButton(onClick = { showNewFile = false; showNewDir = false }) { Text("取消") }
            },
        )
    }

    renaming?.let { target ->
        var newName by remember(target.relativePath) { mutableStateOf(target.name) }
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重命名") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("新名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    enabled = newName.isNotBlank(),
                    onClick = {
                        val clean = newName.trim()
                        val oldRel = target.relativePath
                        renaming = null
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { repo.rename(oldRel, clean) }
                            res.onSuccess {
                                refresh++
                                vm.toast.value = "已重命名为 ${it.name}"
                            }.onFailure { err ->
                                vm.toast.value = "重命名失败：${err.message ?: "未知错误"}"
                            }
                        }
                    },
                ) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { renaming = null }) { Text("取消") }
            },
        )
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(if (target.isDir) "删除文件夹" else "删除文件") },
            text = {
                Text(
                    if (target.isDir) "确定要递归删除文件夹「${target.name}」及其全部内容吗？此操作无法撤销。"
                    else "确定要删除文件「${target.name}」吗？此操作无法撤销。",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val rel = target.relativePath
                    deleting = null
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { repo.delete(rel) }
                        if (ok) {
                            refresh++
                            vm.toast.value = "已删除 ${target.name}"
                        } else {
                            vm.toast.value = "删除失败"
                        }
                    }
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text("取消") }
            },
        )
    }

    preview?.let { e ->
        FilePreviewDialog(
            file = e.file,
            workspaceRoot = repo.root,
            relativePath = e.relativePath,
            codeTheme = settings.theme.codeTheme,
            onCopyRef = {
                clipboard.setText(AnnotatedString("@${e.relativePath}"))
                vm.toast.value = "已复制引用 @${e.relativePath}"
            },
            onSendToChat = {
                preview = null
                sendToChat(e)
            },
            onSaveText = { newContent ->
                val writeRes = withContext(Dispatchers.IO) {
                    repo.writeTextFile(e.relativePath, newContent)
                }
                writeRes.map { updatedEntry ->
                    preview = updatedEntry
                    refresh++
                    Unit
                }
            },
            onDelete = {
                val rel = e.relativePath
                preview = null
                scope.launch {
                    val ok = withContext(Dispatchers.IO) { repo.delete(rel) }
                    if (ok) {
                        refresh++
                        vm.toast.value = "已删除 ${e.name}"
                    }
                }
            },
            onWorkspaceMutated = {
                scrollToTopPending = true
                refresh++
            },
            onClose = { preview = null },
        )
    }

    if (showCheckpointHistory) {
        CheckpointHistorySheet(
            checkpoints = checkpoints,
            onInspect = { cp ->
                showCheckpointHistory = false
                scope.launch {
                    val (beforeText, afterText) = withContext(Dispatchers.IO) {
                        val before = if (cp.existedBefore) {
                            vm.checkpointRepo.readBeforeContent(cp.id).orEmpty()
                        } else {
                            ""
                        }
                        val target = File(repo.root, cp.relPath)
                        val after = if (target.isFile && target.length() <= 2_000_000L) {
                            runCatching { target.readText(Charsets.UTF_8) }.getOrDefault("")
                        } else {
                            ""
                        }
                        before to after
                    }
                    inspectingCheckpoint = Triple(cp, beforeText, afterText)
                }
            },
            onClearAll = { vm.clearCheckpoints() },
            onDismiss = { showCheckpointHistory = false },
        )
    }

    inspectingCheckpoint?.let { (cp, beforeText, afterText) ->
        CheckpointDiffDialog(
            checkpoint = cp,
            beforeText = beforeText,
            afterText = afterText,
            onRollback = {
                vm.rollbackCheckpoint(cp.id)
                inspectingCheckpoint = null
                refresh++
            },
            onDismiss = { inspectingCheckpoint = null },
        )
    }
}

@Composable
private fun WorkspaceBatchActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    loading: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface,
) {
    val effectiveTint = if (enabled) tint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(vertical = 6.dp, horizontal = 4.dp),
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(20.dp),
                strokeWidth = 2.dp,
                color = MaterialTheme.colorScheme.primary,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = effectiveTint,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = effectiveTint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
