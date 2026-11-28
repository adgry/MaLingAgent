package cn.adgry.maling.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.ManageSearch
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import cn.adgry.maling.data.BatchExportHelper
import cn.adgry.maling.data.ChatSession
import cn.adgry.maling.data.ProjectSpace
import cn.adgry.maling.theme.LocalCodeFontFamily
import cn.adgry.maling.theme.LocalEditorialFontFamily
import cn.adgry.maling.util.Haptics

/**
 * Wave 18 Claude Mobile 温暖极简风格历史会话抽屉内容（可直接嵌入 `ModalDrawerSheet`）：
 * - 画布背景：`surfaceContainerLow`（Light `#F5F4EE` / Dark `#1F1E1D` / AMOLED `#0A0A09`）；
 * - 顶栏：`LocalEditorialFontFamily` Anthropic Serif 品牌字标「码灵」+ 全局搜索、极简「批量」开关与陶土红 `+` 新建按钮；
 * - 搜索栏：无边框柔色胶囊搜索框（`RoundedCornerShape(20.dp)` + `surfaceContainerHigh`）；
 * - 分组/标签筛选栏：仅在存在分组/标签、开启筛选或输入搜索词时呈现，常态零视觉噪点；
 * - 列表层：无边框时间分组（置顶 / 今天 / 昨天 / 最近 7 天 / 更早），单行 `14.5.sp` Sans 标题、柔色选中胶囊与 `⋯` 菜单；
 * - 批量模式：每项复选框 + `BackHandler` 返回退出 + 底部吸底操作栏（全选、移动分组、导出 ZIP、批量删除确认）。
 */
@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class)
@Composable
fun SessionDrawerContent(
    sessions: List<ChatSession>,
    activeSessionId: String?,
    draftSessionIds: Set<String> = emptySet(),
    folderOf: (ChatSession) -> String = { "" },
    tagsOf: (ChatSession) -> List<String> = { emptyList() },
    query: String? = null,
    onQueryChange: ((String) -> Unit)? = null,
    activeFolder: String? = null,
    onActiveFolderChange: ((String?) -> Unit)? = null,
    activeTag: String? = null,
    onActiveTagChange: ((String?) -> Unit)? = null,
    pinnedOnly: Boolean? = null,
    onPinnedOnlyChange: ((Boolean) -> Unit)? = null,
    batchExportBusy: Boolean = false,
    onNewSession: () -> Unit,
    onSelectSession: (ChatSession) -> Unit,
    onOpenUniversalSearch: (() -> Unit)? = null,
    onOpenCharacters: (() -> Unit)? = null,
    onTogglePin: (ChatSession) -> Unit,
    onRenameSession: (ChatSession) -> Unit,
    onUpdateFolderAndTags: ((session: ChatSession, folder: String, tags: List<String>) -> Unit)? = null,
    onExportMarkdown: (ChatSession) -> Unit,
    onExportJson: (ChatSession) -> Unit,
    onDeleteSession: (ChatSession) -> Unit,
    onBatchMoveFolder: ((sessionIds: Set<String>, targetFolder: String) -> Unit)? = null,
    onBatchExportZip: ((selectedSessions: List<ChatSession>) -> Unit)? = null,
    onBatchDelete: ((sessionIds: Set<String>) -> Unit)? = null,
    onBatchModeChanged: ((Boolean) -> Unit)? = null,
    modifier: Modifier = Modifier,
    projects: List<ProjectSpace> = emptyList(),
    onOpenProjectHub: (ProjectSpace?) -> Unit = {},
    onCreateProject: () -> Unit = { onOpenProjectHub(null) },
    onAiRenameSession: ((String) -> Unit)? = null,
) {
    val view = LocalView.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val isAmoled = MaterialTheme.colorScheme.background == Color.Black
    val drawerBg = if (isAmoled) Color(0xFF0A0A09) else MaterialTheme.colorScheme.surfaceContainerLow
    val searchPillBg = if (isAmoled) Color(0xFF161614) else MaterialTheme.colorScheme.surfaceContainerHigh
    // Wave 19 (#279 P2 #11)：选中行与强调色全部取自当前主题色板（Claude 预设下与原值完全一致：#EAE7DE / #30302E / 陶土橙），
    // 让 Ocean / Miku / Sakura / Minimal 等非 Claude 主题同样呈现协调的抽屉配色
    val activePillBg = when {
        isAmoled -> Color(0xFF1C1C1A)
        isDark -> MaterialTheme.colorScheme.surfaceContainerHigh
        else -> MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val accentColor = MaterialTheme.colorScheme.primary
    val onAccentColor = MaterialTheme.colorScheme.onPrimary

    var localQuery by remember { mutableStateOf("") }
    var localPinnedOnly by remember { mutableStateOf(false) }
    var localActiveFolder by remember { mutableStateOf<String?>(null) }
    var localActiveTag by remember { mutableStateOf<String?>(null) }

    val effectiveQuery = if (onQueryChange != null) (query ?: "") else localQuery
    val effectivePinnedOnly = if (onPinnedOnlyChange != null) (pinnedOnly ?: false) else localPinnedOnly
    val effectiveFolder = if (onActiveFolderChange != null) activeFolder else localActiveFolder
    val effectiveTag = if (onActiveTagChange != null) activeTag else localActiveTag

    fun updateQuery(next: String) {
        if (onQueryChange != null) onQueryChange(next) else localQuery = next
    }
    fun updatePinnedOnly(next: Boolean) {
        if (onPinnedOnlyChange != null) onPinnedOnlyChange(next) else localPinnedOnly = next
    }
    fun updateActiveFolder(next: String?) {
        if (onActiveFolderChange != null) onActiveFolderChange(next) else localActiveFolder = next
    }
    fun updateActiveTag(next: String?) {
        if (onActiveTagChange != null) onActiveTagChange(next) else localActiveTag = next
    }

    var batchMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var editingMetaSession by remember { mutableStateOf<ChatSession?>(null) }
    var showBatchMoveDialog by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }
    var pendingExportExit by remember { mutableStateOf(false) }
    var sawExportBusy by remember { mutableStateOf(false) }

    LaunchedEffect(batchMode) {
        onBatchModeChanged?.invoke(batchMode)
    }

    // 批量模式下优先拦截返回键退出批量选择，而非直接关闭整个抽屉
    BackHandler(enabled = batchMode && !batchExportBusy) {
        batchMode = false
        selectedIds = emptySet()
    }

    // 批量导出 ZIP 完成后自动退出批量模式并清空选择
    LaunchedEffect(batchExportBusy, pendingExportExit) {
        if (!pendingExportExit) {
            sawExportBusy = false
            return@LaunchedEffect
        }
        if (batchExportBusy) {
            sawExportBusy = true
        } else if (sawExportBusy) {
            pendingExportExit = false
            sawExportBusy = false
            batchMode = false
            selectedIds = emptySet()
        }
    }

    val availableFolders = remember(sessions, folderOf) {
        BatchExportHelper.collectDistinctFolders(sessions, folderOf)
    }
    val availableTags = remember(sessions, tagsOf) {
        BatchExportHelper.collectDistinctTags(sessions, tagsOf)
    }
    val hasAnyPinned = remember(sessions) { sessions.any { it.pinned } }

    // 清理已不存在的选中 ID 或筛选条件
    LaunchedEffect(sessions, availableFolders, availableTags) {
        val validIds = sessions.mapTo(HashSet()) { it.id }
        if (selectedIds.any { it !in validIds }) {
            selectedIds = selectedIds.filterTo(LinkedHashSet()) { it in validIds }
        }
        if (effectiveFolder != null && availableFolders.none { it.equals(effectiveFolder, ignoreCase = true) }) {
            updateActiveFolder(null)
        }
        if (effectiveTag != null && availableTags.none { it.equals(effectiveTag, ignoreCase = true) }) {
            updateActiveTag(null)
        }
    }

    val filteredSessions = remember(sessions, effectiveQuery, effectiveFolder, effectiveTag, effectivePinnedOnly, folderOf, tagsOf) {
        BatchExportHelper.filterSessions(
            sessions = sessions,
            query = effectiveQuery,
            folderFilter = effectiveFolder,
            tagFilter = effectiveTag,
            pinnedOnly = effectivePinnedOnly,
            folderOf = folderOf,
            tagsOf = tagsOf,
        )
    }

    val drawerSections = remember(filteredSessions) {
        BatchExportHelper.groupSessionsForDrawer(filteredSessions)
    }

    val showFilterStrip = availableFolders.isNotEmpty() ||
        availableTags.isNotEmpty() ||
        effectiveQuery.isNotBlank() ||
        effectivePinnedOnly ||
        effectiveFolder != null ||
        effectiveTag != null

    val filteredIds = remember(filteredSessions) { filteredSessions.mapTo(LinkedHashSet()) { it.id } }
    val allVisibleSelected = filteredIds.isNotEmpty() && selectedIds.containsAll(filteredIds)
    val selectedSessionList = remember(sessions, selectedIds) {
        sessions.filter { it.id in selectedIds }
    }
    val canBatchManage = onBatchMoveFolder != null || onBatchExportZip != null || onBatchDelete != null

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(drawerBg),
    ) {
        // 1. Claude Mobile 风格顶栏：Anthropic Serif 字标「码灵」+ 极简操作
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 18.dp, end = 12.dp, top = 16.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = "码灵",
                fontFamily = LocalEditorialFontFamily.current,
                fontSize = 22.sp,
                lineHeight = 28.sp,
                fontWeight = FontWeight.Normal,
                letterSpacing = (-0.3).sp,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (onOpenUniversalSearch != null && !batchMode) {
                IconButton(
                    onClick = onOpenUniversalSearch,
                    modifier = Modifier.size(34.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ManageSearch,
                        contentDescription = "全局搜索",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            if (canBatchManage) {
                if (batchMode) {
                    TextButton(
                        onClick = {
                            batchMode = false
                            selectedIds = emptySet()
                        },
                        enabled = !batchExportBusy,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "完成",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 13.sp),
                            fontWeight = FontWeight.Medium,
                            color = accentColor,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                } else {
                    Surface(
                        color = Color.Transparent,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable {
                                batchMode = true
                                selectedIds = emptySet()
                            },
                    ) {
                        Text(
                            text = "批量",
                            style = MaterialTheme.typography.labelMedium.copy(fontSize = 12.5.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.width(2.dp))
            FilledIconButton(
                onClick = onNewSession,
                modifier = Modifier.size(32.dp),
                shape = CircleShape,
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = accentColor,
                    contentColor = onAccentColor,
                ),
            ) {
                Icon(Icons.Filled.Add, contentDescription = "新建会话", modifier = Modifier.size(17.dp))
            }
        }

        // 2. 无边框柔色胶囊搜索栏
        Surface(
            color = searchPillBg,
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp)
                    .padding(start = 14.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                    modifier = Modifier.size(17.dp),
                )
                Box(
                    modifier = Modifier.weight(1f),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (effectiveQuery.isEmpty()) {
                        Text(
                            text = "搜索对话…",
                            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    BasicTextField(
                        value = effectiveQuery,
                        onValueChange = { updateQuery(it) },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface,
                        ),
                        cursorBrush = SolidColor(accentColor),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (effectiveQuery.isNotEmpty()) {
                    IconButton(
                        onClick = { updateQuery("") },
                        modifier = Modifier.size(26.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "清空搜索",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(15.dp),
                        )
                    }
                }
            }
        }

        // 3. 条件显示分组/标签筛选栏（仅在存在分组/标签或搜索/筛选激活时展示，干净会话零干扰）
        if (showFilterStrip) {
            LazyRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 2.dp),
                contentPadding = PaddingValues(horizontal = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val isAll = !effectivePinnedOnly && effectiveFolder == null && effectiveTag == null
                item(key = "chip-all") {
                    DrawerFilterPill(
                        label = "全部",
                        selected = isAll,
                        activeBg = activePillBg,
                        onClick = {
                            updatePinnedOnly(false)
                            updateActiveFolder(null)
                            updateActiveTag(null)
                        },
                    )
                }
                if (hasAnyPinned || effectivePinnedOnly) {
                    item(key = "chip-pinned") {
                        DrawerFilterPill(
                            label = "置顶",
                            selected = effectivePinnedOnly,
                            activeBg = activePillBg,
                            leadingIcon = Icons.Filled.PushPin,
                            onClick = { updatePinnedOnly(!effectivePinnedOnly) },
                        )
                    }
                }
                items(availableFolders, key = { "folder:$it" }) { folder ->
                    val isSelected = effectiveFolder?.equals(folder, ignoreCase = true) == true
                    DrawerFilterPill(
                        label = folder,
                        selected = isSelected,
                        activeBg = activePillBg,
                        leadingIcon = Icons.Filled.Folder,
                        onClick = { updateActiveFolder(if (isSelected) null else folder) },
                    )
                }
                items(availableTags, key = { "tag:$it" }) { tag ->
                    val isSelected = effectiveTag?.equals(tag, ignoreCase = true) == true
                    DrawerFilterPill(
                        label = "#$tag",
                        selected = isSelected,
                        activeBg = activePillBg,
                        onClick = { updateActiveTag(if (isSelected) null else tag) },
                    )
                }
            }
        }

        // 4. 角色卡轻量化入口（保持原抽屉回调完整可达）
        if (onOpenCharacters != null && !batchMode) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onOpenCharacters)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(9.dp))
                Text(
                    text = "角色卡",
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = "管理",
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }

        // 5. Claude 项目空间分区 + 无边框时间分组会话列表（置顶 / 今天 / 昨天 / 最近 7 天 / 更早）
        val showProjectsSection = !batchMode && effectiveQuery.isBlank()
        val projectSessionCounts = remember(sessions, projects) {
            if (projects.isEmpty()) emptyMap()
            else projects.associate { proj ->
                proj.id to sessions.count { it.folder.trim().equals(proj.name.trim(), ignoreCase = true) }
            }
        }
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (showProjectsSection) {
                if (projects.isEmpty()) {
                    item(key = "projects-create-cta") {
                        Surface(
                            onClick = onCreateProject,
                            color = Color.Transparent,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.65f)),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 2.dp, vertical = 4.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    tint = accentColor,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "新建项目空间",
                                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                } else {
                    item(key = "projects-header") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "项目",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontSize = 12.sp,
                                    letterSpacing = 0.2.sp,
                                ),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                onClick = onCreateProject,
                                color = Color.Transparent,
                                shape = RoundedCornerShape(8.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Add,
                                        contentDescription = null,
                                        tint = accentColor,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = "新建项目",
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                        color = accentColor,
                                        maxLines = 1,
                                        softWrap = false,
                                    )
                                }
                            }
                        }
                    }
                    val visibleProjects = projects.take(5)
                    items(visibleProjects, key = { "proj:${it.id}" }) { proj ->
                        val count = projectSessionCounts[proj.id] ?: 0
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { onOpenProjectHub(proj) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(9.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Folder,
                                contentDescription = null,
                                tint = accentColor.copy(alpha = 0.85f),
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = proj.name,
                                style = MaterialTheme.typography.bodyMedium.copy(fontSize = 14.sp),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = count.toString(),
                                fontFamily = LocalCodeFontFamily.current,
                                style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp),
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                maxLines = 1,
                                softWrap = false,
                            )
                        }
                    }
                    if (projects.size > 5) {
                        item(key = "projects-view-all") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable { onOpenProjectHub(null) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "查看全部项目 (${projects.size})",
                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                                    color = accentColor,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
            if (drawerSections.isEmpty()) {
                item(key = "drawer-empty") {
                    Text(
                        text = when {
                            effectiveQuery.isNotBlank() -> "未找到匹配「$effectiveQuery」的对话"
                            effectivePinnedOnly || effectiveFolder != null || effectiveTag != null -> "当前筛选条件下暂无对话"
                            else -> "还没有历史对话，点右上角 + 开始"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.78f),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 22.dp),
                    )
                }
            } else {
                var sectionIdx = 0
                drawerSections.forEach { (group, groupItems) ->
                    val isFirstSection = sectionIdx == 0
                    sectionIdx++
                    val displayGroup = if (group == "7 天内") "最近 7 天" else group
                    item(key = "grp-$group") {
                        Text(
                            text = displayGroup,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 12.sp,
                                letterSpacing = 0.2.sp,
                            ),
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.76f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    start = 12.dp,
                                    top = if (isFirstSection) 6.dp else 14.dp,
                                    bottom = 4.dp,
                                ),
                        )
                    }
                    items(groupItems, key = { it.id }) { s ->
                        val isActive = s.id == activeSessionId
                        val isChecked = s.id in selectedIds
                        val hasDraft = s.id in draftSessionIds
                        val folder = remember(s, folderOf) { BatchExportHelper.normalizeFolderName(folderOf(s)) }
                        val tags = remember(s, tagsOf) { BatchExportHelper.normalizeTags(tagsOf(s)) }
                        val metaLine = remember(folder, tags) {
                            buildList {
                                if (folder.isNotEmpty()) add(folder)
                                tags.take(3).forEach { add("#$it") }
                            }.joinToString(" · ")
                        }
                        var showItemMenu by remember(s.id) { mutableStateOf(false) }

                        fun toggleItemSelection() {
                            selectedIds = if (isChecked) selectedIds - s.id else selectedIds + s.id
                        }

                        Surface(
                            color = when {
                                batchMode && isChecked -> MaterialTheme.colorScheme.primaryContainer.copy(
                                    alpha = if (isDark) 0.45f else 0.65f,
                                )
                                isActive -> activePillBg
                                else -> Color.Transparent
                            },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .combinedClickable(
                                    onClick = {
                                        if (batchMode) toggleItemSelection() else onSelectSession(s)
                                    },
                                    onLongClick = {
                                        Haptics.longPress(view)
                                        if (batchMode) toggleItemSelection() else showItemMenu = true
                                    },
                                ),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = if (batchMode) 4.dp else 12.dp,
                                        end = 4.dp,
                                        top = 7.dp,
                                        bottom = 7.dp,
                                    ),
                            ) {
                                if (batchMode) {
                                    Checkbox(
                                        checked = isChecked,
                                        onCheckedChange = { toggleItemSelection() },
                                    )
                                }
                                Column(Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    ) {
                                        if (s.pinned) {
                                            Icon(
                                                imageVector = Icons.Filled.PushPin,
                                                contentDescription = "已置顶",
                                                modifier = Modifier.size(12.dp),
                                                tint = accentColor.copy(alpha = 0.88f),
                                            )
                                        }
                                        if (hasDraft) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = RoundedCornerShape(4.dp),
                                            ) {
                                                Text(
                                                    text = "草稿",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
                                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                                )
                                            }
                                        }
                                        Text(
                                            text = s.title.ifBlank { "新对话" },
                                            style = MaterialTheme.typography.bodyMedium.copy(
                                                fontSize = 14.5.sp,
                                                lineHeight = 20.sp,
                                            ),
                                            fontWeight = if (isActive) FontWeight.Medium else FontWeight.Normal,
                                            color = if (isActive) {
                                                MaterialTheme.colorScheme.onSurface
                                            } else {
                                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.90f)
                                            },
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f),
                                        )
                                    }
                                    if (metaLine.isNotEmpty()) {
                                        Text(
                                            text = metaLine,
                                            style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.sp),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(top = 1.dp),
                                        )
                                    }
                                }
                                if (!batchMode) {
                                    Box {
                                        IconButton(
                                            onClick = { showItemMenu = true },
                                            modifier = Modifier.size(30.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.MoreHoriz,
                                                contentDescription = "会话操作",
                                                modifier = Modifier.size(17.dp),
                                                tint = if (isActive) {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.56f)
                                                },
                                            )
                                        }
                                        DropdownMenu(
                                            expanded = showItemMenu,
                                            onDismissRequest = { showItemMenu = false },
                                        ) {
                                            DropdownMenuItem(
                                                text = { Text(if (s.pinned) "取消置顶" else "置顶会话") },
                                                leadingIcon = { Icon(Icons.Filled.PushPin, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    showItemMenu = false
                                                    onTogglePin(s)
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("重命名") },
                                                leadingIcon = { Icon(Icons.Filled.Edit, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    showItemMenu = false
                                                    onRenameSession(s)
                                                },
                                            )
                                            if (onAiRenameSession != null) {
                                                DropdownMenuItem(
                                                    text = { Text("AI 重命名") },
                                                    leadingIcon = { Icon(Icons.Filled.AutoAwesome, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        showItemMenu = false
                                                        onAiRenameSession(s.id)
                                                    },
                                                )
                                            }
                                            if (onUpdateFolderAndTags != null) {
                                                DropdownMenuItem(
                                                    text = { Text("设置分组/标签") },
                                                    leadingIcon = { Icon(Icons.Filled.Label, null, Modifier.size(18.dp)) },
                                                    onClick = {
                                                        showItemMenu = false
                                                        editingMetaSession = s
                                                    },
                                                )
                                            }
                                            DropdownMenuItem(
                                                text = { Text("导出 Markdown") },
                                                leadingIcon = { Icon(Icons.Filled.Share, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    showItemMenu = false
                                                    onExportMarkdown(s)
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("导出 JSON") },
                                                leadingIcon = { Icon(Icons.Filled.Code, null, Modifier.size(18.dp)) },
                                                onClick = {
                                                    showItemMenu = false
                                                    onExportJson(s)
                                                },
                                            )
                                            DropdownMenuItem(
                                                text = { Text("删除会话", color = MaterialTheme.colorScheme.error) },
                                                leadingIcon = {
                                                    Icon(
                                                        imageVector = Icons.Filled.Delete,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(18.dp),
                                                        tint = MaterialTheme.colorScheme.error,
                                                    )
                                                },
                                                onClick = {
                                                    showItemMenu = false
                                                    onDeleteSession(s)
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

        // 6. 批量管理吸底操作栏
        if (batchMode) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
            Surface(
                color = searchPillBg,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = "已选 ${selectedIds.size} 项",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = {
                                selectedIds = if (allVisibleSelected) {
                                    selectedIds - filteredIds
                                } else {
                                    selectedIds + filteredIds
                                }
                            },
                            enabled = filteredIds.isNotEmpty(),
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                        ) {
                            Icon(Icons.Filled.SelectAll, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = if (allVisibleSelected) "取消全选" else "全选",
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val hasSelection = selectedIds.isNotEmpty()
                        if (onBatchMoveFolder != null) {
                            DrawerBatchActionButton(
                                icon = Icons.Filled.DriveFileMove,
                                label = "移动分组",
                                enabled = hasSelection && !batchExportBusy,
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = { showBatchMoveDialog = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (onBatchExportZip != null) {
                            DrawerBatchActionButton(
                                icon = Icons.Filled.Archive,
                                label = if (batchExportBusy) "导出中…" else "导出 ZIP",
                                enabled = hasSelection && !batchExportBusy,
                                busy = batchExportBusy,
                                tint = MaterialTheme.colorScheme.primary,
                                onClick = {
                                    val snapshot = selectedSessionList
                                    if (snapshot.isNotEmpty()) {
                                        pendingExportExit = true
                                        onBatchExportZip(snapshot)
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        if (onBatchDelete != null) {
                            DrawerBatchActionButton(
                                icon = Icons.Filled.Delete,
                                label = "批量删除",
                                enabled = hasSelection && !batchExportBusy,
                                tint = MaterialTheme.colorScheme.error,
                                onClick = { showBatchDeleteConfirm = true },
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }

    // 单项分组/标签编辑弹窗
    val editingTarget = editingMetaSession
    if (editingTarget != null && onUpdateFolderAndTags != null) {
        SessionFolderTagDialog(
            sessionTitle = editingTarget.title.ifBlank { "新对话" },
            initialFolder = folderOf(editingTarget),
            initialTags = tagsOf(editingTarget),
            existingFolders = availableFolders,
            existingTags = availableTags,
            onSave = { newFolder, newTags ->
                onUpdateFolderAndTags(editingTarget, newFolder, newTags)
                editingMetaSession = null
            },
            onDismiss = { editingMetaSession = null },
        )
    }

    // 批量移动分组弹窗
    if (showBatchMoveDialog && onBatchMoveFolder != null) {
        BatchMoveFolderDialog(
            selectedCount = selectedIds.size,
            existingFolders = availableFolders,
            onConfirm = { targetFolder ->
                val ids = selectedIds
                onBatchMoveFolder(ids, targetFolder)
                showBatchMoveDialog = false
                batchMode = false
                selectedIds = emptySet()
            },
            onDismiss = { showBatchMoveDialog = false },
        )
    }

    // 批量删除确认弹窗
    if (showBatchDeleteConfirm && onBatchDelete != null) {
        AlertDialog(
            onDismissRequest = { showBatchDeleteConfirm = false },
            title = { Text("批量删除会话？") },
            text = { Text("确定要删除已选中的 ${selectedIds.size} 个会话吗？") },
            confirmButton = {
                TextButton(
                    onClick = {
                        val ids = selectedIds
                        showBatchDeleteConfirm = false
                        batchMode = false
                        selectedIds = emptySet()
                        onBatchDelete(ids)
                    },
                ) {
                    Text("确认删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showBatchDeleteConfirm = false }) { Text("取消") }
            },
        )
    }
}

@Composable
private fun DrawerFilterPill(
    label: String,
    selected: Boolean,
    activeBg: Color,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit,
) {
    Surface(
        color = if (selected) activeBg else Color.Transparent,
        shape = RoundedCornerShape(16.dp),
        border = if (selected) null else BorderStroke(
            0.8.dp,
            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f),
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall.copy(fontSize = 12.sp),
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/**
 * 单个会话的分组与标签设置对话框（带已有分组/标签快选、`verticalScroll` + `imePadding`）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SessionFolderTagDialog(
    sessionTitle: String,
    initialFolder: String,
    initialTags: List<String>,
    existingFolders: List<String> = emptyList(),
    existingTags: List<String> = emptyList(),
    onSave: (folder: String, tags: List<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    var folderInput by remember(initialFolder) { mutableStateOf(BatchExportHelper.normalizeFolderName(initialFolder)) }
    var tagsInput by remember(initialTags) {
        mutableStateOf(BatchExportHelper.normalizeTags(initialTags).joinToString(", "))
    }

    val previewTags = remember(tagsInput) { BatchExportHelper.parseTagsInput(tagsInput) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "设置分组与标签",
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
                    text = sessionTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                OutlinedTextField(
                    value = folderInput,
                    onValueChange = { folderInput = it.take(BatchExportHelper.MAX_FOLDER_LENGTH + 4) },
                    label = { Text("分组（留空表示未分组）") },
                    placeholder = { Text("如：工作、开发、学习") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (existingFolders.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        existingFolders.take(8).forEach { existing ->
                            val selected = folderInput.trim().equals(existing, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { folderInput = if (selected) "" else existing },
                                label = { Text(existing, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
                OutlinedTextField(
                    value = tagsInput,
                    onValueChange = { tagsInput = it },
                    label = { Text("标签（逗号分隔，最多 6 个）") },
                    placeholder = { Text("如：Kotlin, 待办, 灵感") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (existingTags.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        existingTags.take(10).forEach { existing ->
                            val selected = previewTags.any { it.equals(existing, ignoreCase = true) }
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    val next = if (selected) {
                                        previewTags.filterNot { it.equals(existing, ignoreCase = true) }
                                    } else {
                                        BatchExportHelper.normalizeTags(previewTags + existing)
                                    }
                                    tagsInput = next.joinToString(", ")
                                },
                                label = { Text("#$existing", style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        BatchExportHelper.normalizeFolderName(folderInput),
                        BatchExportHelper.parseTagsInput(tagsInput),
                    )
                },
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchMoveFolderDialog(
    selectedCount: Int,
    existingFolders: List<String>,
    onConfirm: (targetFolder: String) -> Unit,
    onDismiss: () -> Unit,
) {
    var folderInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("移动 $selectedCount 个会话到分组") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedTextField(
                    value = folderInput,
                    onValueChange = { folderInput = it.take(BatchExportHelper.MAX_FOLDER_LENGTH + 4) },
                    label = { Text("目标分组（留空移出分组）") },
                    placeholder = { Text("输入新分组名或点击下方已有分组") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (existingFolders.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        existingFolders.take(10).forEach { existing ->
                            val selected = folderInput.trim().equals(existing, ignoreCase = true)
                            FilterChip(
                                selected = selected,
                                onClick = { folderInput = if (selected) "" else existing },
                                label = { Text(existing, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(BatchExportHelper.normalizeFolderName(folderInput)) }) {
                Text("确认移动")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun DrawerBatchActionButton(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color,
    busy: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeColor = if (enabled || busy) tint else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
    ) {
        if (busy) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = tint,
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = activeColor,
                modifier = Modifier.size(18.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = activeColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
