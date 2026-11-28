package cn.adgry.maling.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.agent.WorkflowMacroRunner
import cn.adgry.maling.agent.WorkflowRunState
import cn.adgry.maling.data.WorkflowMacro
import cn.adgry.maling.data.WorkflowMacroRepo
import cn.adgry.maling.data.WorkflowStep
import cn.adgry.maling.util.Haptics

private val WorkflowMono = FontFamily.Monospace

/**
 * W12-1 多步智能体工作流抽屉（非嵌套滚动 Material 3 `ModalBottomSheet`，高对比 Light / Dark / AMOLED）：
 * - 展示内置精选与自定义多步工作流，含步骤数徽章、工具方案徽章与步骤预览标签；
 * - 带 `{{var}}` 输入变量的工作流启动前弹出交互式填参对话框；
 * - 支持新建、编辑、复制、删除自定义工作流及调整步骤顺序。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowMacrosSheet(
    macros: List<WorkflowMacro>,
    isBusy: Boolean,
    onRunMacro: (WorkflowMacro, Map<String, String>) -> Unit,
    onSaveCustom: (WorkflowMacro) -> Unit,
    onDuplicate: (WorkflowMacro) -> Unit,
    onDeleteCustom: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val view = LocalView.current
    var searchQuery by remember { mutableStateOf("") }
    var pendingRunMacro by remember { mutableStateOf<WorkflowMacro?>(null) }
    var editingMacro by remember { mutableStateOf<WorkflowMacro?>(null) }
    var pendingDelete by remember { mutableStateOf<WorkflowMacro?>(null) }

    val filtered = remember(macros, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) {
            macros
        } else {
            macros.filter { m ->
                m.name.contains(q, ignoreCase = true) ||
                    m.description.contains(q, ignoreCase = true) ||
                    m.steps.any { s ->
                        s.title.contains(q, ignoreCase = true) ||
                            s.promptTemplate.contains(q, ignoreCase = true)
                    }
            }
        }
    }
    val customList = remember(filtered) { filtered.filterNot { it.isBuiltin } }
    val builtinList = remember(filtered) { filtered.filter { it.isBuiltin } }

    if (pendingRunMacro == null && editingMacro == null && pendingDelete == null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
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
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "多步工作流",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "自动串联多轮智能体步骤，上一步产物无缝传给下一步",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                FilledTonalButton(
                    onClick = {
                        Haptics.tick(view)
                        editingMacro = WorkflowMacro(
                            id = "",
                            name = "",
                            description = "",
                            iconKey = "auto_awesome",
                            toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                            steps = listOf(
                                WorkflowStep(title = "第一步", promptTemplate = ""),
                                WorkflowStep(title = "第二步", promptTemplate = "基于上一步结果：\n\n{{prev_output}}\n\n请继续整理终稿。"),
                            ),
                            isBuiltin = false,
                        )
                    },
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("新建", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }

            if (isBusy) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "当前对话正在生成或执行任务中，完成后即可一键启动工作流（仍可新建或编辑模板）",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                        )
                    }
                }
            }

            if (macros.size >= 4) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = {
                        Text(
                            text = "搜索工作流名称、说明或步骤…",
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

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))

            if (filtered.isEmpty()) {
                Text(
                    text = "未找到包含「${searchQuery.trim()}」的工作流",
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
                    if (customList.isNotEmpty()) {
                        item(key = "wf_hdr_custom") {
                            WorkflowSectionLabel("我的自定义工作流 (${customList.size})")
                        }
                        items(customList, key = { "custom_${it.id}" }) { macro ->
                            WorkflowMacroCard(
                                macro = macro,
                                isBusy = isBusy,
                                onLaunch = {
                                    Haptics.tick(view)
                                    val vars = WorkflowMacroRunner.extractUserVariables(macro)
                                    if (vars.isEmpty()) {
                                        onRunMacro(macro, emptyMap())
                                        onDismiss()
                                    } else {
                                        pendingRunMacro = macro
                                    }
                                },
                                onEdit = { editingMacro = macro },
                                onDuplicate = {
                                    Haptics.tick(view)
                                    onDuplicate(macro)
                                },
                                onDelete = { pendingDelete = macro },
                            )
                        }
                    }

                    if (builtinList.isNotEmpty()) {
                        item(key = "wf_hdr_builtin") {
                            WorkflowSectionLabel("内置精选工作流 (${builtinList.size})")
                        }
                        items(builtinList, key = { "builtin_${it.id}" }) { macro ->
                            WorkflowMacroCard(
                                macro = macro,
                                isBusy = isBusy,
                                onLaunch = {
                                    Haptics.tick(view)
                                    val vars = WorkflowMacroRunner.extractUserVariables(macro)
                                    if (vars.isEmpty()) {
                                        onRunMacro(macro, emptyMap())
                                        onDismiss()
                                    } else {
                                        pendingRunMacro = macro
                                    }
                                },
                                onEdit = null,
                                onDuplicate = {
                                    Haptics.tick(view)
                                    onDuplicate(macro)
                                },
                                onDelete = null,
                            )
                        }
                    }

                    item(key = "wf_bottom_spacer") { Spacer(Modifier.height(4.dp)) }
                }
            }
        }
    }
    }

    pendingRunMacro?.let { macro ->
        WorkflowVariablesDialog(
            macro = macro,
            isBusy = isBusy,
            onConfirm = { values ->
                Haptics.confirm(view)
                pendingRunMacro = null
                onRunMacro(macro, values)
                onDismiss()
            },
            onDismiss = { pendingRunMacro = null },
        )
    }

    editingMacro?.let { draft ->
        WorkflowMacroEditorDialog(
            initial = draft,
            onSave = { updated ->
                Haptics.confirm(view)
                onSaveCustom(updated)
                editingMacro = null
            },
            onDismiss = { editingMacro = null },
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除自定义工作流") },
            text = { Text("确定要删除「${target.name}」吗？此操作无法撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        Haptics.confirm(view)
                        onDeleteCustom(target.id)
                        pendingDelete = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            },
        )
    }
}

/**
 * W12-1 顶部紧凑工作流执行进度横幅（高对比 Light / Dark / AMOLED，可直接嵌入聊天页顶部）。
 */
@Composable
fun WorkflowRunHudBanner(
    state: WorkflowRunState,
    onStop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val safeTotal = state.totalSteps.coerceAtLeast(1)
    val displayStep = (state.currentStepIndex + 1).coerceIn(1, safeTotal)
    val progress = (displayStep.toFloat() / safeTotal.toFloat()).coerceIn(0f, 1f)
    val isError = !state.isRunning && !state.error.isNullOrBlank()

    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }
    val borderColor = if (isError) {
        MaterialTheme.colorScheme.error.copy(alpha = 0.4f)
    } else {
        MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = containerColor,
        border = BorderStroke(0.8.dp, borderColor),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isError) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = contentColor,
                        modifier = Modifier.size(16.dp),
                    )
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    val stepTitle = state.stepTitle.ifBlank { "执行中" }
                    Text(
                        text = "工作流：${state.macroName} · 步骤 $displayStep/$safeTotal（$stepTitle）",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = contentColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (isError) {
                        Text(
                            text = state.error.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = contentColor.copy(alpha = 0.88f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                FilledTonalButton(
                    onClick = onStop,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (isError) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.16f)
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.72f)
                        },
                        contentColor = if (isError) {
                            MaterialTheme.colorScheme.onErrorContainer
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    ),
                ) {
                    if (!isError) {
                        Icon(
                            imageVector = Icons.Filled.Stop,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(3.dp))
                    }
                    Text(
                        text = if (isError) "关闭" else "停止",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }

            if (!isError) {
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = contentColor.copy(alpha = 0.18f),
                )
            }
        }
    }
}

@Composable
private fun WorkflowSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp, start = 2.dp),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkflowMacroCard(
    macro: WorkflowMacro,
    isBusy: Boolean,
    onLaunch: () -> Unit,
    onEdit: (() -> Unit)?,
    onDuplicate: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val profile = remember(macro.toolProfile) { ToolsetProfiles.findById(macro.toolProfile) }
    val userVars = remember(macro.steps) { WorkflowMacroRunner.extractUserVariables(macro) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = !isBusy, onClick = onLaunch)
            .alpha(if (isBusy) 0.72f else 1f),
    ) {
        Row(
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer),
            ) {
                Icon(
                    imageVector = workflowIconFor(macro.iconKey),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = macro.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (macro.isBuiltin) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "内置",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                        }
                    }
                }

                if (macro.description.isNotBlank()) {
                    Text(
                        text = macro.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // 元信息徽章：步骤数 + 工具方案 + 变量数
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        color = MaterialTheme.colorScheme.tertiaryContainer,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = "${macro.steps.size} 步",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = WorkflowMono,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        val profileText = if (profile != null) {
                            if (profile.toolCount == 0) "${profile.id.label} · 0 工具" else profile.id.label
                        } else {
                            "跟随全局工具"
                        }
                        Text(
                            text = profileText,
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = WorkflowMono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (userVars.isNotEmpty()) {
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.78f),
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = "${userVars.size} 项输入",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }

                // 步骤预览芯片
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    macro.steps.forEachIndexed { idx, step ->
                        Surface(
                            color = MaterialTheme.colorScheme.surface,
                            shape = RoundedCornerShape(6.dp),
                            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                        ) {
                            Text(
                                text = "${idx + 1}. ${step.title}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            var menuExpanded by remember(macro.id) { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "工作流操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                ) {
                    if (onEdit != null) {
                        DropdownMenuItem(
                            text = { Text("编辑工作流") },
                            leadingIcon = { Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text(if (macro.isBuiltin) "复制为自定义工作流" else "复制工作流") },
                        leadingIcon = { Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    if (onDelete != null) {
                        DropdownMenuItem(
                            text = { Text("删除工作流", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onDelete()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkflowVariablesDialog(
    macro: WorkflowMacro,
    isBusy: Boolean,
    onConfirm: (Map<String, String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val variables = remember(macro.id, macro.steps) {
        WorkflowMacroRunner.extractUserVariables(macro)
    }
    val values = remember(macro.id, variables) {
        mutableStateMapOf<String, String>().apply {
            variables.forEach { put(it, "") }
        }
    }
    var showValidationHint by remember { mutableStateOf(false) }
    val allFilled = variables.all { v -> values[v]?.trim()?.isNotEmpty() == true }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "启动「${macro.name}」",
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "将按顺序自动执行 ${macro.steps.size} 步：${macro.steps.joinToString(" → ") { it.title }}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                variables.forEach { varName ->
                    val label = WorkflowMacroRunner.labelForVariable(varName)
                    val multiline = WorkflowMacroRunner.isMultilineVariable(varName)
                    val current = values[varName].orEmpty()
                    OutlinedTextField(
                        value = current,
                        onValueChange = {
                            values[varName] = it
                            if (showValidationHint) showValidationHint = false
                        },
                        label = { Text("$label ({{$varName}})") },
                        singleLine = !multiline,
                        minLines = if (multiline) 3 else 1,
                        maxLines = if (multiline) 6 else 2,
                        isError = showValidationHint && current.trim().isEmpty(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (showValidationHint && !allFilled) {
                    Text(
                        text = "请先填写全部必填参数后再启动工作流",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !isBusy,
                onClick = {
                    if (!allFilled) {
                        showValidationHint = true
                        return@Button
                    }
                    val trimmed = variables.associateWith { v -> values[v].orEmpty().trim() }
                    onConfirm(trimmed)
                },
            ) {
                Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(4.dp))
                Text("开始执行", maxLines = 1, softWrap = false)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private data class EditableWorkflowStep(
    val uid: Long,
    val step: WorkflowStep,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkflowMacroEditorDialog(
    initial: WorkflowMacro,
    onSave: (WorkflowMacro) -> Unit,
    onDismiss: () -> Unit,
) {
    val isCreate = initial.id.isBlank()
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var description by remember(initial.id) { mutableStateOf(initial.description) }
    var iconKey by remember(initial.id) { mutableStateOf(initial.iconKey) }
    var toolProfile by remember(initial.id) { mutableStateOf(initial.toolProfile) }
    val initialSteps = remember(initial.id) {
        if (initial.steps.isNotEmpty()) initial.steps
        else listOf(WorkflowStep(title = "第一步", promptTemplate = ""))
    }
    var nextStepUid by remember(initial.id) { mutableLongStateOf(initialSteps.size.toLong() + 1L) }
    var steps by remember(initial.id) {
        mutableStateOf(
            initialSteps.mapIndexed { idx, s -> EditableWorkflowStep(uid = idx.toLong() + 1L, step = s) },
        )
    }
    var validationError by remember(initial.id) { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isCreate) "新建自定义工作流" else "编辑工作流") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = {
                            name = it.take(WorkflowMacroRepo.MAX_NAME_LEN)
                            validationError = null
                        },
                        label = { Text("工作流名称 *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    OutlinedTextField(
                        value = description,
                        onValueChange = { description = it.take(WorkflowMacroRepo.MAX_DESC_LEN) },
                        label = { Text("简介说明") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "图标样式",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        WorkflowMacroRepo.ICON_KEYS.forEach { (key, label) ->
                            FilterChip(
                                selected = iconKey == key,
                                onClick = { iconKey = key },
                                leadingIcon = {
                                    Icon(workflowIconFor(key), contentDescription = null, modifier = Modifier.size(16.dp))
                                },
                                label = { Text(label) },
                            )
                        }
                    }

                    Text(
                        text = "工具配置方案",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FilterChip(
                            selected = toolProfile.isEmpty(),
                            onClick = { toolProfile = "" },
                            label = { Text("跟随全局") },
                        )
                        ToolsetProfileId.entries.forEach { pid ->
                            FilterChip(
                                selected = toolProfile == pid.id,
                                onClick = { toolProfile = pid.id },
                                label = { Text(pid.label) },
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "执行步骤 (${steps.size}/${WorkflowMacroRepo.MAX_STEPS})",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        OutlinedButton(
                            enabled = steps.size < WorkflowMacroRepo.MAX_STEPS,
                            onClick = {
                                val nextNo = steps.size + 1
                                val uid = nextStepUid++
                                steps = steps + EditableWorkflowStep(
                                    uid = uid,
                                    step = WorkflowStep(
                                        title = "步骤 $nextNo",
                                        promptTemplate = "基于上一步输出：\n\n{{prev_output}}\n\n请继续完成本步任务。",
                                    ),
                                )
                                validationError = null
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("添加步骤", style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }

                    steps.forEachIndexed { idx, entry ->
                        val step = entry.step
                        key(entry.uid) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerLow,
                                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        Surface(
                                            shape = RoundedCornerShape(6.dp),
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                        ) {
                                            Text(
                                                text = "#${idx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                fontFamily = WorkflowMono,
                                                fontWeight = FontWeight.Bold,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        Spacer(Modifier.weight(1f))
                                        IconButton(
                                            enabled = idx > 0,
                                            onClick = { steps = moveEditableStep(steps, idx, -1) },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(Icons.Filled.ArrowUpward, contentDescription = "上移步骤", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            enabled = idx < steps.lastIndex,
                                            onClick = { steps = moveEditableStep(steps, idx, +1) },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(Icons.Filled.ArrowDownward, contentDescription = "下移步骤", modifier = Modifier.size(16.dp))
                                        }
                                        IconButton(
                                            enabled = steps.size > 1,
                                            onClick = { steps = removeEditableStepAt(steps, idx) },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(
                                                Icons.Filled.Delete,
                                                contentDescription = "删除步骤",
                                                tint = if (steps.size > 1) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        }
                                    }

                                    OutlinedTextField(
                                        value = step.title,
                                        onValueChange = { newTitle ->
                                            steps = steps.map { cur ->
                                                if (cur.uid == entry.uid) {
                                                    cur.copy(step = cur.step.copy(title = newTitle.take(WorkflowMacroRepo.MAX_STEP_TITLE_LEN)))
                                                } else cur
                                            }
                                        },
                                        label = { Text("步骤标题") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    OutlinedTextField(
                                        value = step.promptTemplate,
                                        onValueChange = { newPrompt ->
                                            steps = steps.map { cur ->
                                                if (cur.uid == entry.uid) {
                                                    cur.copy(step = cur.step.copy(promptTemplate = newPrompt.take(WorkflowMacroRepo.MAX_STEP_PROMPT_LEN)))
                                                } else cur
                                            }
                                            validationError = null
                                        },
                                        label = { Text("提示词模板 *") },
                                        placeholder = {
                                            Text(
                                                text = if (idx == 0) "可用 {{topic}} 定义启动变量" else "可用 {{prev_output}} 引用上一步输出",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        },
                                        minLines = 2,
                                        maxLines = 5,
                                        modifier = Modifier.fillMaxWidth(),
                                    )

                                    if (idx > 0 && !step.promptTemplate.contains("{{prev_output}}")) {
                                        FilterChip(
                                            selected = false,
                                            onClick = {
                                                steps = steps.map { cur ->
                                                    if (cur.uid == entry.uid) {
                                                        val prefix = if (cur.step.promptTemplate.isBlank()) "" else "${cur.step.promptTemplate.trimEnd()}\n\n"
                                                        val updated = "${prefix}{{prev_output}}".take(WorkflowMacroRepo.MAX_STEP_PROMPT_LEN)
                                                        cur.copy(step = cur.step.copy(promptTemplate = updated))
                                                    } else cur
                                                }
                                                validationError = null
                                            },
                                            label = { Text("+ 插入 {{prev_output}}", style = MaterialTheme.typography.labelSmall) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 固定展示在滚动区外，避免有 3+ 步骤时校验报错被滚动隐藏
                if (validationError != null) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = validationError.orEmpty(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val trimmedName = name.trim()
                    if (trimmedName.isEmpty()) {
                        validationError = "请输入工作流名称"
                        return@Button
                    }
                    val blankStepIdx = steps.indexOfFirst { it.step.promptTemplate.trim().isEmpty() }
                    if (steps.isEmpty() || blankStepIdx >= 0) {
                        validationError = "第 ${blankStepIdx + 1} 步的提示词模板不能为空"
                        return@Button
                    }
                    onSave(
                        initial.copy(
                            name = trimmedName,
                            description = description.trim(),
                            iconKey = iconKey,
                            toolProfile = toolProfile,
                            steps = steps.mapIndexed { idx, entry ->
                                WorkflowStep(
                                    title = entry.step.title.trim().ifEmpty { "步骤 ${idx + 1}" },
                                    promptTemplate = entry.step.promptTemplate.trim(),
                                )
                            },
                            isBuiltin = false,
                        ),
                    )
                },
            ) {
                Text("保存工作流")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

private fun moveEditableStep(steps: List<EditableWorkflowStep>, index: Int, delta: Int): List<EditableWorkflowStep> {
    val target = index + delta
    if (index !in steps.indices || target !in steps.indices || index == target) return steps
    val mutable = steps.toMutableList()
    val item = mutable.removeAt(index)
    mutable.add(target, item)
    return mutable
}

private fun removeEditableStepAt(steps: List<EditableWorkflowStep>, index: Int): List<EditableWorkflowStep> {
    if (steps.size <= 1 || index !in steps.indices) return steps
    return steps.filterIndexed { i, _ -> i != index }
}

private fun workflowIconFor(iconKey: String): ImageVector = when (iconKey) {
    "search" -> Icons.Filled.Search
    "code" -> Icons.Filled.Code
    "description" -> Icons.Filled.Description
    "translate" -> Icons.Filled.Notes
    "bolt" -> Icons.Filled.Bolt
    else -> Icons.Filled.AutoAwesome
}

/** 纯函数：安全上下移动工作流步骤顺序 */
internal fun moveWorkflowStep(steps: List<WorkflowStep>, index: Int, delta: Int): List<WorkflowStep> {
    val target = index + delta
    if (index !in steps.indices || target !in steps.indices || index == target) return steps
    val mutable = steps.toMutableList()
    val item = mutable.removeAt(index)
    mutable.add(target, item)
    return mutable
}

/** 纯函数：安全删除指定步骤（至少保留 1 个步骤） */
internal fun removeWorkflowStepAt(steps: List<WorkflowStep>, index: Int): List<WorkflowStep> {
    if (steps.size <= 1 || index !in steps.indices) return steps
    return steps.filterIndexed { i, _ -> i != index }
}
