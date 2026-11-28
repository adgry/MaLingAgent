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
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cn.adgry.maling.agent.ToolsetProfileId
import cn.adgry.maling.agent.ToolsetProfiles
import cn.adgry.maling.data.AssistantPreset
import cn.adgry.maling.data.AssistantPresetRepo
import java.util.Locale

private val PresetMono = FontFamily.Monospace
private val TEMP_OPTIONS: List<Pair<Float?, String>> = listOf(
    null to "默认",
    0.2f to "0.2",
    0.3f to "0.3",
    0.4f to "0.4",
    0.7f to "0.7",
    1.0f to "1.0",
)

/**
 * W8-2 智能体预设选择与管理抽屉（非嵌套滚动 Material 3 `ModalBottomSheet`，高对比 Light / Dark / AMOLED）：
 * - 展示内置 6 大预设与用户自定义预设，含工具方案 / 采样温度 / 联网 / 深度思考徽章；
 * - 单击预设卡片即一键发起新会话；
 * - 支持新建、编辑、复制内置预设为自定义版本及安全删除自定义预设。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantPresetSheet(
    presets: List<AssistantPreset>,
    currentToolCount: Int,
    onLaunchPreset: (AssistantPreset) -> Unit,
    onSaveCustomPreset: (AssistantPreset) -> Unit,
    onDuplicatePreset: (AssistantPreset) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var searchQuery by remember { mutableStateOf("") }
    var editingPreset by remember { mutableStateOf<AssistantPreset?>(null) }
    var pendingDelete by remember { mutableStateOf<AssistantPreset?>(null) }

    val filtered = remember(presets, searchQuery) {
        val q = searchQuery.trim()
        if (q.isEmpty()) presets
        else presets.filter { p ->
            p.name.contains(q, ignoreCase = true) ||
                p.subtitle.contains(q, ignoreCase = true) ||
                p.systemPrompt.contains(q, ignoreCase = true)
        }
    }
    val builtinList = remember(filtered) { filtered.filter { it.isBuiltin } }
    val customList = remember(filtered) { filtered.filterNot { it.isBuiltin } }

    // Android 16 窗口分离：打开新建/编辑或删除确认弹窗时卸载 ModalBottomSheet，避免双窗口抢占触控与输入法焦点
    if (editingPreset == null && pendingDelete == null) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
        ) {
            // 外层不套 verticalScroll，避免与内部 LazyColumn 产生手势竞争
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
                            text = "智能体预设",
                            style = MaterialTheme.typography.titleLarge,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "点击任意预设一键开聊，自动绑定提示词与工具方案",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    FilledTonalButton(
                        onClick = {
                            editingPreset = AssistantPreset(
                                id = "",
                                name = "",
                                subtitle = "",
                                iconKey = "spark",
                                toolProfile = ToolsetProfileId.LIGHT_OFFICE.id,
                                isBuiltin = false,
                            )
                        },
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("新建", style = MaterialTheme.typography.labelMedium)
                    }
                }

                if (presets.size >= 6) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = {
                            Text(
                                text = "搜索预设名称或简介…",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Filled.Search, null, Modifier.size(18.dp)) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }, modifier = Modifier.size(28.dp)) {
                                    Icon(Icons.Filled.Close, "清空", Modifier.size(16.dp))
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
                        text = "未找到包含「${searchQuery.trim()}」的预设",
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
                            item(key = "hdr_custom") {
                                PresetSectionLabel("我的自定义预设 (${customList.size})")
                            }
                            items(customList, key = { "custom_${it.id}" }) { preset ->
                                AssistantPresetCard(
                                    preset = preset,
                                    onLaunch = { onLaunchPreset(preset) },
                                    onEdit = { editingPreset = preset },
                                    onDuplicate = { onDuplicatePreset(preset) },
                                    onDelete = { pendingDelete = preset },
                                )
                            }
                        }

                        if (builtinList.isNotEmpty()) {
                            item(key = "hdr_builtin") {
                                PresetSectionLabel("内置精选预设 (${builtinList.size})")
                            }
                            items(builtinList, key = { "builtin_${it.id}" }) { preset ->
                                AssistantPresetCard(
                                    preset = preset,
                                    onLaunch = { onLaunchPreset(preset) },
                                    onEdit = null,
                                    onDuplicate = { onDuplicatePreset(preset) },
                                    onDelete = null,
                                )
                            }
                        }

                        item(key = "bottom_spacer") { Spacer(Modifier.height(4.dp)) }
                    }
                }
            }
        }
    }

    editingPreset?.let { draft ->
        AssistantPresetEditorDialog(
            initial = draft,
            currentToolCount = currentToolCount,
            onSave = { updated ->
                onSaveCustomPreset(updated)
                editingPreset = null
            },
            onDismiss = { editingPreset = null },
        )
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除自定义预设") },
            text = { Text("确定要删除「${target.name}」吗？此操作无法撤销。") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteCustomPreset(target.id)
                        pendingDelete = null
                    },
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("取消")
                }
            },
        )
    }
}

@Composable
private fun PresetSectionLabel(text: String) {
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
private fun AssistantPresetCard(
    preset: AssistantPreset,
    onLaunch: () -> Unit,
    onEdit: (() -> Unit)?,
    onDuplicate: () -> Unit,
    onDelete: (() -> Unit)?,
) {
    val profile = ToolsetProfiles.findById(preset.toolProfile)
    val badges = remember(preset, profile) {
        buildList {
            if (profile != null) {
                add(if (profile.toolCount == 0) "0 工具" else "${profile.id.label} · ${profile.toolCount} 工具")
            } else {
                add("跟随全局工具")
            }
            preset.temperature?.let { t ->
                add(String.format(Locale.US, "T=%.1f", t))
            }
            if (preset.webSearch) add("联网")
            if (preset.deepThink) add("深度思考")
            if (preset.preferredModelId.isNotBlank()) add(preset.preferredModelId.substringAfterLast('/'))
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onLaunch),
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
                    imageVector = presetIconFor(preset.iconKey),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (preset.isBuiltin) {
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

                if (preset.subtitle.isNotBlank()) {
                    Text(
                        text = preset.subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    badges.forEach { badge ->
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            shape = RoundedCornerShape(6.dp),
                        ) {
                            Text(
                                text = badge,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = PresetMono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
            }

            var menuExpanded by remember(preset.id) { mutableStateOf(false) }
            Box {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = "预设操作",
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
                            text = { Text("编辑预设") },
                            leadingIcon = { Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)) },
                            onClick = {
                                menuExpanded = false
                                onEdit()
                            },
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("复制为自定义预设") },
                        leadingIcon = { Icon(Icons.Filled.ContentCopy, null, Modifier.size(18.dp)) },
                        onClick = {
                            menuExpanded = false
                            onDuplicate()
                        },
                    )
                    if (onDelete != null) {
                        DropdownMenuItem(
                            text = { Text("删除预设", color = MaterialTheme.colorScheme.error) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Delete,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AssistantPresetEditorDialog(
    initial: AssistantPreset,
    currentToolCount: Int,
    onSave: (AssistantPreset) -> Unit,
    onDismiss: () -> Unit,
) {
    val isCreate = initial.id.isBlank()
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var subtitle by remember(initial.id) { mutableStateOf(initial.subtitle) }
    var iconKey by remember(initial.id) { mutableStateOf(initial.iconKey) }
    var systemPrompt by remember(initial.id) { mutableStateOf(initial.systemPrompt) }
    var toolProfile by remember(initial.id) { mutableStateOf(initial.toolProfile) }
    var temperature by remember(initial.id) { mutableStateOf(initial.temperature) }
    var webSearch by remember(initial.id) { mutableStateOf(initial.webSearch) }
    var deepThink by remember(initial.id) { mutableStateOf(initial.deepThink) }

    val canSave = name.trim().isNotEmpty()

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isCreate) "新建智能体预设" else "编辑智能体预设") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(AssistantPresetRepo.MAX_NAME_LEN) },
                    label = { Text("名称 *") },
                    placeholder = { Text("例如：前端原型师") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = subtitle,
                    onValueChange = { subtitle = it.take(AssistantPresetRepo.MAX_SUBTITLE_LEN) },
                    label = { Text("一句话简介") },
                    placeholder = { Text("简述适用场景") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text(
                    text = "图标",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    AssistantPresetRepo.ICON_KEYS.forEach { (key, label) ->
                        FilterChip(
                            selected = iconKey == key,
                            onClick = { iconKey = key },
                            leadingIcon = {
                                Icon(
                                    imageVector = presetIconFor(key),
                                    contentDescription = null,
                                    modifier = Modifier.size(15.dp),
                                )
                            },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall) },
                        )
                    }
                }

                Text(
                    text = "默认工具方案",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ToolsetProfilePicker(
                    selectedProfileId = toolProfile,
                    currentToolCount = currentToolCount,
                    onSelectProfile = { toolProfile = it.id },
                    compact = true,
                    allowInheritOption = true,
                    onSelectInherit = { toolProfile = "" },
                )

                Text(
                    text = "采样温度 (Temperature)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val effectiveTempOptions = remember(temperature) {
                    val cur = temperature
                    val hasMatch = cur == null || TEMP_OPTIONS.any { (opt, _) ->
                        opt != null && kotlin.math.abs(opt - cur) < 0.01f
                    }
                    if (hasMatch || cur == null) {
                        TEMP_OPTIONS
                    } else {
                        val customEntry = cur to String.format(Locale.US, "%.1f", cur)
                        listOf(TEMP_OPTIONS.first()) + (TEMP_OPTIONS.drop(1) + customEntry).sortedBy { it.first ?: 0f }
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    effectiveTempOptions.forEach { (tempVal, label) ->
                        val isSelected = if (tempVal == null) {
                            temperature == null
                        } else {
                            temperature != null && kotlin.math.abs(temperature!! - tempVal) < 0.01f
                        }
                        FilterChip(
                            selected = isSelected,
                            onClick = { temperature = tempVal },
                            label = { Text(label, style = MaterialTheme.typography.labelSmall, fontFamily = PresetMono) },
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "默认开启联网搜索",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = webSearch, onCheckedChange = { webSearch = it })
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "默认开启深度思考",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    Switch(checked = deepThink, onCheckedChange = { deepThink = it })
                }

                OutlinedTextField(
                    value = systemPrompt,
                    onValueChange = { systemPrompt = it.take(AssistantPresetRepo.MAX_PROMPT_LEN) },
                    label = { Text("专属系统提示词（留空则沿用默认）") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    onSave(
                        initial.copy(
                            name = name.trim(),
                            subtitle = subtitle.trim(),
                            iconKey = iconKey,
                            systemPrompt = systemPrompt.trim(),
                            toolProfile = toolProfile,
                            temperature = temperature,
                            webSearch = webSearch,
                            deepThink = deepThink,
                            isBuiltin = false,
                        ),
                    )
                },
            ) {
                Text("保存预设")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        },
    )
}

private fun presetIconFor(iconKey: String): ImageVector = when (iconKey) {
    "code" -> Icons.Filled.Code
    "doc" -> Icons.Filled.Description
    "translate" -> Icons.Filled.Notes
    "bolt" -> Icons.Filled.AutoAwesome
    "web" -> Icons.Filled.Public
    "brain" -> Icons.Filled.Psychology
    else -> Icons.Filled.AutoAwesome
}
