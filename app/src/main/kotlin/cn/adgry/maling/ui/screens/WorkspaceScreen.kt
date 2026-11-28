package cn.adgry.maling.ui.screens

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.AppViewModel
import cn.adgry.maling.data.WorkspaceRepo
import cn.adgry.maling.preview.FilePreviewClassifier
import cn.adgry.maling.ui.components.FilePreviewDialog
import cn.adgry.maling.ui.components.previewBadgeStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkspaceScreen(vm: AppViewModel) {
    val repo = remember { vm.workspaceRepo }
    var currentDir by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf(repo.list("")) }
    var preview by remember { mutableStateOf<WorkspaceRepo.Entry?>(null) }
    var refresh by remember { mutableStateOf(0) }
    // v0.4.7 修"文件消失"：工作区目录切换（settings.workspaceDir）也要触发重读——
    // 否则设置里换了根目录，本页仍显示旧目录内容，用户以为文件丢了
    val wsDir by vm.settings.collectAsState(
        initial = cn.adgry.maling.data.AppSettings(),
    )
    androidx.compose.runtime.LaunchedEffect(currentDir, refresh, wsDir.workspaceDir) {
        entries = repo.list(currentDir)
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            repo.import(uri).onSuccess { refresh++ }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            // v0.4.11 全屏沉浸式：紧凑 header（44dp）替代 TopAppBar——列表多一屏内容，
            // 返回按钮仅在子目录显示，手势返回随时可用
            Surface(
                color = MaterialTheme.colorScheme.background,
                shadowElevation = 0.dp,
            ) {
                Row(
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                ) {
                    if (currentDir.isNotBlank()) {
                        IconButton(onClick = {
                            val parent = currentDir.substringBeforeLast('/')
                            currentDir = if (parent == currentDir) "" else parent
                        }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回", Modifier.size(20.dp)) }
                    }
                    Text(
                        if (currentDir.isBlank()) "工作区" else currentDir,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.weight(1f).padding(start = 8.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    var showNewMenu by remember { mutableStateOf(false) }
                    var showNewFile by remember { mutableStateOf(false) }
                    var showNewDir by remember { mutableStateOf(false) }
                    IconButton(onClick = { showNewMenu = true }) { Icon(Icons.Filled.Add, "新建", Modifier.size(20.dp)) }
                    DropdownMenu(expanded = showNewMenu, onDismissRequest = { showNewMenu = false }) {
                        DropdownMenuItem(text = { Text("新建文件") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.InsertDriveFile, null, Modifier.size(18.dp)) }, onClick = { showNewMenu = false; showNewFile = true })
                        DropdownMenuItem(text = { Text("新建文件夹") }, leadingIcon = { Icon(Icons.Filled.Folder, null, Modifier.size(18.dp)) }, onClick = { showNewMenu = false; showNewDir = true })
                    }
                    if (showNewFile || showNewDir) {
                        var name by remember(showNewFile, showNewDir) { mutableStateOf("") }
                        AlertDialog(
                            onDismissRequest = { showNewFile = false; showNewDir = false },
                            title = { Text(if (showNewFile) "新建文件" else "新建文件夹") },
                            text = {
                                OutlinedTextField(
                                    value = name, onValueChange = { name = it },
                                    label = { Text("名称") },
                                    singleLine = true,
                                    supportingText = { Text("在 " + (currentDir.ifBlank { "工作区根目录" }) + " 下创建") },
                                )
                            },
                            confirmButton = {
                                TextButton(onClick = {
                                    if (name.isNotBlank()) {
                                        val path = (currentDir.ifBlank { "" }) + (if (currentDir.isNotBlank()) "/" else "") + name.trim()
                                        val ok = if (showNewFile) repo.createFile(path) else repo.createDir(path)
                                        if (ok) refresh++ else vm.toast.value = "创建失败（可能已存在）"
                                    }
                                    showNewFile = false; showNewDir = false
                                }) { Text("创建") }
                            },
                            dismissButton = { TextButton(onClick = { showNewFile = false; showNewDir = false }) { Text("取消") } },
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { picker.launch("*/*") }) {
                Icon(Icons.Filled.UploadFile, "上传文件")
            }
        },
    ) { padding ->
        if (entries.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(padding).padding(24.dp)) {
                Text("工作区是空的", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "点右下角上传文件（文档/代码/图片…）。" +
                        "上传后：\n· 聊天输入栏 📎 可引用文件让 AI 处理\n" +
                        "· AI 工具用相对路径即可读写（fs_read \"文件名\"）\n" +
                        "· 高危路径操作仍需你的授权",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                items(entries, key = { it.relativePath }) { e ->
                    val badge = if (e.isDir) {
                        null
                    } else {
                        remember(e.file.absolutePath, e.modified, e.size) {
                            val type = FilePreviewClassifier.classify(e.file)
                            previewBadgeStyle(type, e.file.extension)
                        }
                    }
                    ListItem(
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
                                    "目录 · " + repo.formatDate(e.modified),
                                    style = MaterialTheme.typography.labelSmall,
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
                                        text = "${repo.formatSize(e.size)} · ${repo.formatDate(e.modified)}",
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
                                        tint = MaterialTheme.colorScheme.primary,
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
                            IconButton(onClick = {
                                repo.delete(e.relativePath); refresh++
                            }) { Icon(Icons.Filled.Delete, "删除", Modifier.size(18.dp)) }
                        },
                        modifier = Modifier.clickable {
                            if (e.isDir) currentDir = e.relativePath
                            else preview = e
                        },
                    )
                }
            }
        }
    }

    val clipboard = LocalClipboardManager.current
    preview?.let { e ->
        FilePreviewDialog(
            file = e.file,
            workspaceRoot = repo.root,
            relativePath = e.relativePath,
            codeTheme = wsDir.theme.codeTheme,
            onCopyRef = {
                clipboard.setText(AnnotatedString("@${e.name}"))
                vm.toast.value = "已复制引用"
            },
            onDelete = {
                repo.delete(e.relativePath)
                preview = null
                refresh++
            },
            onClose = { preview = null },
        )
    }
}
