package cn.adgry.maling.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.AppSettings
import cn.adgry.maling.data.MemoryEntry
import cn.adgry.maling.data.MemoryRepo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MemoryVaultScreen(
    vm: AppViewModel,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)

    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by vm.settings.collectAsState(initial = AppSettings())
    val repo = remember(ctx) { MemoryRepo(ctx) }

    var allEntries by remember { mutableStateOf<List<MemoryEntry>>(emptyList()) }
    var totalBytes by remember { mutableStateOf(0L) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }

    var showCreateDialog by remember { mutableStateOf(false) }
    var editingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    var renamingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    var deletingEntry by remember { mutableStateOf<MemoryEntry?>(null) }
    val pendingMemoryKey by vm.pendingMemoryKey.collectAsState()

    LaunchedEffect(refreshTick) {
        loading = true
        val (loaded, bytes) = withContext(Dispatchers.IO) {
            val list = repo.list()
            list to list.sumOf { it.sizeBytes }
        }
        allEntries = loaded
        totalBytes = bytes
        loading = false
    }

    // W6-2 / #103 P2 #12：响应全局搜索跳转到指定记忆条目（预填搜索框并在加载完成后自动定位打开）
    LaunchedEffect(pendingMemoryKey, loading, allEntries) {
        val targetKey = pendingMemoryKey?.trim()?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
        searchQuery = targetKey
        if (!loading) {
            allEntries.firstOrNull { it.key.equals(targetKey, ignoreCase = true) }?.let { match ->
                editingEntry = match
            }
            vm.pendingMemoryKey.value = null
        }
    }

    val filteredEntries = remember(allEntries, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) allEntries
        else allEntries.filter { e ->
            e.key.contains(q, ignoreCase = true) || e.content.contains(q, ignoreCase = true)
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/markdown"),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = true
        scope.launch {
            val res = withContext(Dispatchers.IO) {
                runCatching {
                    val md = repo.exportMarkdown()
                    ctx.contentResolver.openOutputStream(uri)?.use { os ->
                        os.write(md.toByteArray(Charsets.UTF_8))
                        os.flush()
                    } ?: error("无法打开导出文件流")
                }
            }
            busy = false
            res.fold(
                onSuccess = { vm.toast.value = "已导出长期记忆 Markdown" },
                onFailure = { vm.toast.value = "导出失败：${it.message ?: "未知错误"}" },
            )
        }
    }

    val cardBorder = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
    val cardColors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("长期记忆库") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(
                        enabled = !busy,
                        onClick = {
                            if (allEntries.isEmpty()) {
                                vm.toast.value = "暂无记忆可导出"
                            } else {
                                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                                exportLauncher.launch("maling_memories_$stamp.md")
                            }
                        },
                    ) {
                        Icon(Icons.Filled.FileDownload, contentDescription = "导出 Markdown")
                    }
                    IconButton(
                        enabled = !busy,
                        onClick = { showCreateDialog = true },
                    ) {
                        Icon(Icons.Filled.Add, contentDescription = "新建记忆")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // 1. 自动注入开关 + 4KB 预算指示卡
                item(key = "header_budget") {
                    val budget = MemoryRepo.INJECT_BUDGET_BYTES.toLong()
                    val overBudget = totalBytes > budget
                    val ratio = (totalBytes.toFloat() / budget.toFloat()).coerceIn(0f, 1f)

                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        colors = cardColors,
                        border = cardBorder,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Filled.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "自动注入记忆到系统提示词",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        "跨会话自动携带最近更新的长期记忆（AI 也可随时调用 memory_save/memory_read）",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = settings.autoInjectMemory,
                                    onCheckedChange = { vm.updateAutoInjectMemory(it) },
                                )
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        "自动注入预算（按最近修改优先）",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    Text(
                                        "${formatMemorySize(totalBytes)} / 4.0 KB · ${allEntries.size} 条",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (overBudget) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    )
                                }
                                LinearProgressIndicator(
                                    progress = { ratio },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = if (overBudget) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                                )
                                if (overBudget) {
                                    Text(
                                        "总记忆已超出 4KB 自动注入上限：较旧条目将仅在 AI 主动调用 memory_read 时读取，建议定期精简。",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                // 2. 搜索框
                item(key = "search_bar") {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("搜索记忆键名或内容…") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "清除搜索")
                                }
                            }
                        },
                        singleLine = true,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                // 3. 列表状态 / 空态 / 条目卡片
                if (loading) {
                    item(key = "loading") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 40.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (filteredEntries.isEmpty()) {
                    item(key = "empty") {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(18.dp),
                            colors = cardColors,
                            border = cardBorder,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    Icons.Filled.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(36.dp),
                                )
                                Text(
                                    if (allEntries.isEmpty()) "还没有保存任何长期记忆" else "未找到匹配「${searchQuery.trim()}」的记忆",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    if (allEntries.isEmpty()) {
                                        "你可以手动记录个人偏好、项目规范或常用信息，AI 对话中调用 memory_save 也会自动沉淀到这里。"
                                    } else {
                                        "试试其他关键字，或清除搜索词查看全部条目。"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                if (allEntries.isEmpty()) {
                                    Spacer(Modifier.height(4.dp))
                                    Button(onClick = { showCreateDialog = true }) {
                                        Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("新建记忆")
                                    }
                                }
                            }
                        }
                    }
                } else {
                    items(filteredEntries, key = { it.key }) { entry ->
                        MemoryEntryCard(
                            entry = entry,
                            cardColors = cardColors,
                            cardBorder = cardBorder,
                            onEdit = { editingEntry = entry },
                            onRename = { renamingEntry = entry },
                            onDelete = { deletingEntry = entry },
                        )
                    }
                }
            }
        }
    }

    // 新建记忆对话框
    if (showCreateDialog) {
        MemoryEditorDialog(
            title = "新建长期记忆",
            initialKey = "",
            initialContent = "",
            keyEditable = true,
            busy = busy,
            onDismiss = { if (!busy) showCreateDialog = false },
            onSave = { key, content ->
                if (busy) return@MemoryEditorDialog
                busy = true
                scope.launch {
                    val res = withContext(Dispatchers.IO) { repo.save(key, content) }
                    busy = false
                    res.fold(
                        onSuccess = {
                            showCreateDialog = false
                            refreshTick++
                            vm.toast.value = "已保存记忆：${it.key}"
                        },
                        onFailure = { vm.toast.value = it.message ?: "保存失败" },
                    )
                }
            },
        )
    }

    // 编辑记忆对话框
    editingEntry?.let { target ->
        MemoryEditorDialog(
            title = "编辑记忆",
            initialKey = target.key,
            initialContent = target.content,
            keyEditable = false,
            busy = busy,
            onDismiss = { if (!busy) editingEntry = null },
            onSave = { key, content ->
                if (busy) return@MemoryEditorDialog
                busy = true
                scope.launch {
                    val res = withContext(Dispatchers.IO) { repo.save(key, content) }
                    busy = false
                    res.fold(
                        onSuccess = {
                            editingEntry = null
                            refreshTick++
                            vm.toast.value = "已更新记忆：${it.key}"
                        },
                        onFailure = { vm.toast.value = it.message ?: "保存失败" },
                    )
                }
            },
        )
    }

    // 重命名对话框
    renamingEntry?.let { target ->
        var newKeyInput by remember(target.key) { mutableStateOf(target.key) }
        val keyValidation = MemoryRepo.validateKey(newKeyInput)
        val keyError = keyValidation.exceptionOrNull()?.message

        AlertDialog(
            onDismissRequest = { if (!busy) renamingEntry = null },
            title = { Text("重命名记忆") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "原键名：${target.key}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = newKeyInput,
                        onValueChange = { newKeyInput = it },
                        enabled = !busy,
                        label = { Text("新键名") },
                        singleLine = true,
                        isError = newKeyInput.isNotBlank() && keyError != null,
                        supportingText = {
                            Text(keyError ?: "仅支持字母、数字、中文及 . _ -（最多 128 字符）")
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !busy && keyValidation.isSuccess && newKeyInput.trim() != target.key,
                    onClick = {
                        val trimmed = newKeyInput.trim()
                        busy = true
                        scope.launch {
                            val res = withContext(Dispatchers.IO) { repo.rename(target.key, trimmed) }
                            busy = false
                            res.fold(
                                onSuccess = {
                                    renamingEntry = null
                                    refreshTick++
                                    vm.toast.value = "已重命名为：${it.key}"
                                },
                                onFailure = { vm.toast.value = it.message ?: "重命名失败" },
                            )
                        }
                    },
                ) { Text("确认") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { renamingEntry = null }) { Text("取消") }
            },
        )
    }

    // 删除确认对话框
    deletingEntry?.let { target ->
        AlertDialog(
            onDismissRequest = { if (!busy) deletingEntry = null },
            title = { Text("删除长期记忆") },
            text = {
                Text(
                    "确定永久删除记忆「${target.key}」吗？删除后将不再注入对话上下文，且无法撤销。",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    enabled = !busy,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                    onClick = {
                        busy = true
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) { repo.delete(target.key) }
                            busy = false
                            deletingEntry = null
                            if (ok) {
                                refreshTick++
                                vm.toast.value = "已删除记忆：${target.key}"
                            } else {
                                vm.toast.value = "删除失败或记忆已不存在"
                            }
                        }
                    },
                ) { Text("删除") }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { deletingEntry = null }) { Text("取消") }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MemoryEntryCard(
    entry: MemoryEntry,
    cardColors: androidx.compose.material3.CardColors,
    cardBorder: BorderStroke,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val timeText = remember(entry.updatedAt) {
        SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(entry.updatedAt))
    }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onEdit),
        shape = RoundedCornerShape(16.dp),
        colors = cardColors,
        border = cardBorder,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = entry.key,
                    style = MaterialTheme.typography.titleSmall,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = formatMemorySize(entry.sizeBytes),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }

            Text(
                text = entry.content.trim().ifBlank { "（空内容）" },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )

            // FlowRow 自适应换行：窄屏或 1.3× 大字号时操作按钮自动折行，绝不挤压日期文字
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Box(
                    modifier = Modifier.padding(top = 8.dp, bottom = 8.dp, end = 8.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = "更新于 $timeText",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    TextButton(
                        onClick = onEdit,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("编辑", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onRename,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("重命名", style = MaterialTheme.typography.labelMedium)
                    }
                    TextButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                    ) {
                        Icon(Icons.Filled.Delete, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("删除", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun MemoryEditorDialog(
    title: String,
    initialKey: String,
    initialContent: String,
    keyEditable: Boolean,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (key: String, content: String) -> Unit,
) {
    var keyInput by remember(initialKey) { mutableStateOf(initialKey) }
    var contentInput by remember(initialContent) { mutableStateOf(initialContent) }

    val validation = MemoryRepo.validateKey(keyInput)
    val keyErr = if (keyEditable && keyInput.isNotBlank()) validation.exceptionOrNull()?.message else null
    val contentBytes = contentInput.toByteArray(Charsets.UTF_8).size.toLong()

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (keyEditable) {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        enabled = !busy,
                        label = { Text("记忆键名（如 user_profile）") },
                        singleLine = true,
                        isError = keyErr != null,
                        supportingText = {
                            Text(keyErr ?: "支持字母、数字、中文及 . _ -")
                        },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = keyInput,
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
                }
                OutlinedTextField(
                    value = contentInput,
                    onValueChange = { contentInput = it },
                    enabled = !busy,
                    label = { Text("记忆内容（支持 Markdown）") },
                    minLines = 5,
                    maxLines = 12,
                    supportingText = {
                        Text("当前大小：${formatMemorySize(contentBytes)}")
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = !busy && validation.isSuccess,
                onClick = { onSave(keyInput.trim(), contentInput) },
            ) { Text(if (busy) "保存中…" else "保存") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun formatMemorySize(bytes: Long): String = when {
    bytes < 1024L -> "${bytes} B"
    bytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", bytes / 1024.0)
    else -> String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
}
