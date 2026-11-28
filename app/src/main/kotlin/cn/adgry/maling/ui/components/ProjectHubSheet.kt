package cn.adgry.maling.ui.components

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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import kotlinx.coroutines.launch
import java.util.UUID

private val PROJECT_REASONING_OPTIONS: List<Pair<String?, String>> = listOf(
    null to "跟随全局",
    "off" to "关",
    "low" to "低",
    "medium" to "中",
    "high" to "高",
)

private fun formatProjectReasoningLabel(raw: String?): String = when (raw?.trim()?.lowercase()) {
    "off" -> "推理关"
    "low" -> "推理低"
    "medium" -> "推理中"
    "high" -> "推理高"
    null, "" -> ""
    else -> "推理 ${raw.trim()}"
}

/**
 * Wave 21 / Wave 22 (#299 #4, #328 P1 #1/#2/#4, P2 #6)：Claude Mobile 风格「项目空间（Projects）」管理与启动面板：
 * - 支持 `startInCreateMode` 直达新建表单，零空态强跳闪屏；
 * - 删除确认采用片内联横幅（零 Android 16 叠加 `DialogWindow`）；
 * - 单层外部滚动（无嵌套 `verticalScroll`）+ `contentWindowInsets = { WindowInsets(0) }` 防双重底栏/键盘留白；
 * - 支持项目专属指令、默认工具方案、默认推理强度、@知识库 RAG 与固定知识文件配置。
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ProjectHubSheet(
    initialProject: ProjectSpace?,
    projects: List<ProjectSpace>,
    sessions: List<ChatSession>,
    workspaceFiles: List<String>,
    onDismiss: () -> Unit,
    onSelectSession: (String) -> Unit,
    onCreateSessionInProject: (String) -> Unit,
    onSaveProject: (ProjectSpace) -> Unit,
    onDeleteProject: (String) -> Unit,
    startInCreateMode: Boolean = false,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val sheetBg = if (isAmoled) Color(0xFF0E0E0D) else MaterialTheme.colorScheme.surface
    val editorialFont = LocalEditorialFontFamily.current
    val codeFont = LocalCodeFontFamily.current

    fun dismissSheet() {
        scope.launch {
            try {
                sheetState.hide()
            } finally {
                onDismiss()
            }
        }
    }

    var selectedProjectId by remember(initialProject?.id) { mutableStateOf(initialProject?.id) }
    var editingMode by remember(initialProject?.id, startInCreateMode) { mutableStateOf(startInCreateMode) }
    var editingExistingId by remember(initialProject?.id) { mutableStateOf<String?>(null) }
    var confirmDeleteProject by remember { mutableStateOf<ProjectSpace?>(null) }

    val activeProject: ProjectSpace? = remember(selectedProjectId, projects, initialProject) {
        val id = selectedProjectId
        if (id == null) null
        else projects.firstOrNull { it.id == id }
            ?: initialProject?.takeIf { it.id == id }
    }

    // 表单草稿状态
    var draftName by remember { mutableStateOf("") }
    var draftDescription by remember { mutableStateOf("") }
    var draftInstructions by remember { mutableStateOf("") }
    var draftPinnedFiles by remember { mutableStateOf<Set<String>>(emptySet()) }
    var draftToolProfile by remember { mutableStateOf("") }
    var draftReasoningEffort by remember { mutableStateOf<String?>(null) }
    var draftRagEnabled by remember { mutableStateOf(false) }
    var fileQuery by remember { mutableStateOf("") }
    var showAllFiles by remember { mutableStateOf(false) }

    fun openCreateForm() {
        confirmDeleteProject = null
        editingExistingId = null
        draftName = ""
        draftDescription = ""
        draftInstructions = ""
        draftPinnedFiles = emptySet()
        draftToolProfile = ""
        draftReasoningEffort = null
        draftRagEnabled = false
        fileQuery = ""
        showAllFiles = false
        editingMode = true
    }

    fun openEditForm(p: ProjectSpace) {
        confirmDeleteProject = null
        editingExistingId = p.id
        draftName = p.name
        draftDescription = p.description
        draftInstructions = p.instructions
        draftPinnedFiles = p.pinnedWorkspaceFiles.toSet()
        draftToolProfile = p.defaultToolProfile
        draftReasoningEffort = p.defaultReasoningEffort?.takeIf { it.isNotBlank() }
        draftRagEnabled = p.workspaceRagEnabled
        fileQuery = ""
        showAllFiles = false
        editingMode = true
    }

    LaunchedEffect(startInCreateMode) {
        if (startInCreateMode) {
            openCreateForm()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = sheetBg,
        contentColor = MaterialTheme.colorScheme.onSurface,
        contentWindowInsets = { WindowInsets(0) },
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp),
        ) {
            // 内联删除确认横幅（绝不在 ModalBottomSheet 之上叠加 AlertDialog）
            confirmDeleteProject?.let { target ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "确定删除项目「${target.name}」吗？项目内历史对话不会被删除。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = { confirmDeleteProject = null },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text("取消", color = MaterialTheme.colorScheme.onErrorContainer)
                            }
                            Spacer(Modifier.width(6.dp))
                            Button(
                                onClick = {
                                    confirmDeleteProject = null
                                    onDeleteProject(target.id)
                                    if (selectedProjectId == target.id) {
                                        selectedProjectId = null
                                    }
                                    editingMode = false
                                },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.error,
                                    contentColor = MaterialTheme.colorScheme.onError,
                                ),
                                shape = RoundedCornerShape(10.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                            ) {
                                Text("确认删除", style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }

            when {
                editingMode -> {
                    val isEdit = editingExistingId != null
                    val trimmedName = draftName.trim()
                    val duplicateName = trimmedName.isNotEmpty() && projects.any { p ->
                        p.id != editingExistingId && p.name.trim().equals(trimmedName, ignoreCase = true)
                    }
                    val canSave = trimmedName.isNotEmpty() && !duplicateName
                    fun cancelEditing() {
                        confirmDeleteProject = null
                        if (startInCreateMode && !isEdit && selectedProjectId == null) {
                            dismissSheet()
                        } else {
                            editingMode = false
                        }
                    }

                    // 表单顶栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        IconButton(
                            onClick = { cancelEditing() },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "返回",
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(4.dp))
                        Text(
                            text = if (isEdit) "编辑项目空间" else "新建项目空间",
                            fontFamily = editorialFont,
                            fontSize = 20.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        IconButton(onClick = onDismiss, modifier = Modifier.size(34.dp)) {
                            Icon(Icons.Filled.Close, contentDescription = "关闭", modifier = Modifier.size(20.dp))
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        OutlinedTextField(
                            value = draftName,
                            onValueChange = { draftName = it.take(40) },
                            label = { Text("项目名称") },
                            placeholder = { Text("例如：Android 重构、论文润色、投资研究") },
                            singleLine = true,
                            isError = duplicateName,
                            supportingText = when {
                                duplicateName -> ({ Text("已存在同名项目，请换一个名称") })
                                else -> null
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftDescription,
                            onValueChange = { draftDescription = it.take(160) },
                            label = { Text("项目简介（可选）") },
                            placeholder = { Text("简短说明项目目标或背景") },
                            maxLines = 2,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = draftInstructions,
                            onValueChange = { draftInstructions = it.take(6_000) },
                            label = { Text("项目专属指令（可选）") },
                            placeholder = { Text("该项目内所有对话自动继承此指令（如代码规范、回答风格、领域约束）") },
                            minLines = 3,
                            maxLines = 6,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        )

                        // 默认工具方案
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "默认工具方案",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                ClaudeFilterChip(
                                    selected = draftToolProfile.isBlank(),
                                    onClick = { draftToolProfile = "" },
                                    label = "跟随全局",
                                )
                                ToolsetProfileId.entries.forEach { prof ->
                                    ClaudeFilterChip(
                                        selected = draftToolProfile == prof.id,
                                        onClick = { draftToolProfile = prof.id },
                                        label = prof.label,
                                    )
                                }
                            }
                        }

                        // 默认推理强度（Wave 22 #328 P2 #6）
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = "默认推理强度",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                PROJECT_REASONING_OPTIONS.forEach { (value, label) ->
                                    ClaudeFilterChip(
                                        selected = draftReasoningEffort == value,
                                        onClick = { draftReasoningEffort = value },
                                        label = label,
                                    )
                                }
                            }
                        }

                        // 默认开启工作区知识库 RAG
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "默认启用工作区知识库（@知识库）",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "进入本项目对话时自动检索本地 BM25 工作区文档",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Spacer(Modifier.width(8.dp))
                                Switch(
                                    checked = draftRagEnabled,
                                    onCheckedChange = { draftRagEnabled = it },
                                )
                            }
                        }

                        // 固定工作区知识文件选择（单层外滚动：默认最多展示 12 条 + 展开更多，绝不嵌套 verticalScroll）
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "固定项目知识文件",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = "已选 ${draftPinnedFiles.size} 个",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            if (workspaceFiles.isEmpty()) {
                                Text(
                                    text = "当前工作区暂无可固定文件，可先在「工作区」放入文档。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                if (workspaceFiles.size > 6) {
                                    ClaudeSearchPill(
                                        value = fileQuery,
                                        onValueChange = {
                                            fileQuery = it
                                            showAllFiles = false
                                        },
                                        placeholder = "筛选工作区文件…",
                                    )
                                }
                                val filteredFiles = remember(workspaceFiles, fileQuery) {
                                    val q = fileQuery.trim()
                                    if (q.isEmpty()) workspaceFiles
                                    else workspaceFiles.filter { it.contains(q, ignoreCase = true) }
                                }
                                val visibleFiles = if (showAllFiles) filteredFiles.take(60) else filteredFiles.take(12)
                                ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        if (visibleFiles.isEmpty()) {
                                            Text(
                                                text = "未找到匹配文件",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(12.dp),
                                            )
                                        } else {
                                            visibleFiles.forEachIndexed { idx, path ->
                                                val checked = path in draftPinnedFiles
                                                if (idx > 0) {
                                                    HorizontalDivider(
                                                        thickness = 0.5.dp,
                                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                                    )
                                                }
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .clickable {
                                                            draftPinnedFiles = if (checked) {
                                                                draftPinnedFiles - path
                                                            } else {
                                                                draftPinnedFiles + path
                                                            }
                                                        }
                                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = if (checked) Icons.Filled.Check else Icons.Filled.Description,
                                                        contentDescription = null,
                                                        tint = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                    Text(
                                                        text = path,
                                                        fontFamily = codeFont,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = if (checked) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                        modifier = Modifier.weight(1f),
                                                    )
                                                }
                                            }
                                            if (filteredFiles.size > 12) {
                                                HorizontalDivider(
                                                    thickness = 0.5.dp,
                                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                                                )
                                                TextButton(
                                                    onClick = { showAllFiles = !showAllFiles },
                                                    modifier = Modifier.fillMaxWidth(),
                                                ) {
                                                    Text(
                                                        text = if (showAllFiles) {
                                                            "收起文件列表"
                                                        } else {
                                                            "展开更多（共 ${filteredFiles.size} 个）"
                                                        },
                                                        style = MaterialTheme.typography.labelMedium,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (isEdit) {
                            val target = projects.firstOrNull { it.id == editingExistingId }
                            if (target != null) {
                                TextButton(
                                    onClick = { confirmDeleteProject = target },
                                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                                ) {
                                    Text("删除")
                                }
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(
                            onClick = { cancelEditing() },
                        ) {
                            Text("取消")
                        }
                        Button(
                            enabled = canSave,
                            onClick = {
                                val existing = editingExistingId?.let { id -> projects.firstOrNull { it.id == id } }
                                val saved = ProjectSpace(
                                    id = existing?.id ?: UUID.randomUUID().toString(),
                                    name = trimmedName,
                                    description = draftDescription.trim(),
                                    instructions = draftInstructions.trim(),
                                    pinnedWorkspaceFiles = draftPinnedFiles.toList(),
                                    defaultToolProfile = draftToolProfile,
                                    defaultReasoningEffort = draftReasoningEffort,
                                    workspaceRagEnabled = draftRagEnabled,
                                    updatedAt = System.currentTimeMillis(),
                                )
                                confirmDeleteProject = null
                                onSaveProject(saved)
                                selectedProjectId = saved.id
                                editingMode = false
                            },
                            shape = RoundedCornerShape(12.dp),
                        ) {
                            Text(if (isEdit) "保存修改" else "创建项目")
                        }
                    }
                }

                activeProject != null -> {
                    val proj = activeProject
                    val projSessions = remember(sessions, proj.name) {
                        sessions
                            .filter { it.folder.trim().equals(proj.name.trim(), ignoreCase = true) }
                            .sortedByDescending { it.updatedAt }
                    }

                    // 详情顶栏
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (projects.size > 1) {
                            IconButton(
                                onClick = {
                                    confirmDeleteProject = null
                                    selectedProjectId = null
                                },
                                modifier = Modifier.size(34.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = "全部项目",
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                        }
                        Icon(
                            imageVector = Icons.Filled.FolderOpen,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = proj.name,
                            fontFamily = editorialFont,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(
                            onClick = { openEditForm(proj) },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(Icons.Filled.Edit, contentDescription = "编辑项目", modifier = Modifier.size(18.dp))
                        }
                        IconButton(
                            onClick = { confirmDeleteProject = proj },
                            modifier = Modifier.size(34.dp),
                        ) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "删除项目",
                                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.85f),
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }

                    Spacer(Modifier.height(10.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        // 项目概览卡
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (proj.description.isNotBlank()) {
                                    Text(
                                        text = proj.description,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                                if (proj.instructions.isNotBlank()) {
                                    Text(
                                        text = "专属指令：${proj.instructions}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 4,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                } else if (proj.description.isBlank()) {
                                    Text(
                                        text = "暂未填写项目说明或专属指令，点击右上角编辑即可配置。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    ProjectMetaPill("知识文件 ${proj.pinnedWorkspaceFiles.size}")
                                    val profileLabel = ToolsetProfileId.fromId(proj.defaultToolProfile)?.label ?: "工具跟随全局"
                                    ProjectMetaPill(profileLabel)
                                    if (proj.workspaceRagEnabled) {
                                        ProjectMetaPill("@知识库已开", highlighted = true)
                                    }
                                    val reasoningLabel = formatProjectReasoningLabel(proj.defaultReasoningEffort)
                                    if (reasoningLabel.isNotEmpty()) {
                                        ProjectMetaPill(reasoningLabel)
                                    }
                                }
                            }
                        }

                        // 主 CTA：在此项目新建对话
                        Button(
                            onClick = {
                                onCreateSessionInProject(proj.id)
                                onDismiss()
                            },
                            shape = RoundedCornerShape(14.dp),
                            contentPadding = PaddingValues(vertical = 12.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("在此项目新建对话", style = MaterialTheme.typography.labelLarge)
                        }

                        // 项目内会话列表
                        Text(
                            text = "项目对话（${projSessions.size}）",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (projSessions.isEmpty()) {
                            Text(
                                text = "还没有属于此项目的对话，点上方按钮立即开始。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 6.dp),
                            )
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                projSessions.forEach { s ->
                                    ClaudeCardSurface(
                                        onClick = {
                                            onSelectSession(s.id)
                                            onDismiss()
                                        },
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.ChatBubbleOutline,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Column(Modifier.weight(1f)) {
                                                Text(
                                                    text = s.title.ifBlank { "未命名对话" },
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = "${s.messages.count { it.role == "user" || it.role == "assistant" }} 条消息",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            Icon(
                                                imageVector = Icons.Filled.ChevronRight,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    // 全部项目空间列表态（含空态安稳引导卡）
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = "项目空间",
                            fontFamily = editorialFont,
                            fontSize = 21.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        OutlinedButton(
                            onClick = { openCreateForm() },
                            shape = RoundedCornerShape(12.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("新建项目", style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "为不同长期任务沉淀专属指令、固定工作区文档与默认工具配置。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    if (projects.isEmpty()) {
                        ClaudeCardSurface(modifier = Modifier.fillMaxWidth()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.FolderOpen,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f),
                                    modifier = Modifier.size(28.dp),
                                )
                                Text(
                                    text = "还没有项目空间",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "创建第一个项目空间，自动共享系统指令、工作区知识文件与默认工具方案。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Button(
                                    onClick = { openCreateForm() },
                                    shape = RoundedCornerShape(12.dp),
                                ) {
                                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("新建项目")
                                }
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            projects.forEach { proj ->
                                val count = remember(sessions, proj.name) {
                                    sessions.count { it.folder.trim().equals(proj.name.trim(), ignoreCase = true) }
                                }
                                ClaudeCardSurface(
                                    onClick = {
                                        confirmDeleteProject = null
                                        selectedProjectId = proj.id
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 14.dp, vertical = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Folder,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(20.dp),
                                        )
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(
                                                text = proj.name,
                                                style = MaterialTheme.typography.titleSmall,
                                                color = MaterialTheme.colorScheme.onSurface,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            val metaLine = buildString {
                                                append("$count 个对话")
                                                if (proj.pinnedWorkspaceFiles.isNotEmpty()) {
                                                    append(" · ${proj.pinnedWorkspaceFiles.size} 份知识文件")
                                                }
                                                if (proj.workspaceRagEnabled) {
                                                    append(" · @知识库")
                                                }
                                            }
                                            Text(
                                                text = proj.description.ifBlank { metaLine },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                        Icon(
                                            imageVector = Icons.Filled.ChevronRight,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
    }
}

@Composable
private fun ProjectMetaPill(
    text: String,
    highlighted: Boolean = false,
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (highlighted) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        },
        border = BorderStroke(
            0.5.dp,
            if (highlighted) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
            else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f),
        ),
    ) {
        Box(modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)) {
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = if (highlighted) {
                    MaterialTheme.colorScheme.onPrimaryContainer
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
